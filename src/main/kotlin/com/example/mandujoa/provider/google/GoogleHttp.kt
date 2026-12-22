package com.example.mandujoa.provider.google

import com.example.mandujoa.provider.ProviderException
import com.example.mandujoa.provider.ProviderException.Category
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import java.time.Duration
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Plain HTTP and JSON for the Google adapter (ADR 0006, section 2). Maps Google's responses to
 * [ProviderException] categories and keeps Google's own `status` and `message`, so they reach
 * `sync_errors` and the screen as Google wrote them.
 *
 * | Google response                         | Category       |
 * |-----------------------------------------|----------------|
 * | 401, or `invalid_grant` on the token URL | `AUTH_EXPIRED` |
 * | 429 / `RESOURCE_EXHAUSTED`               | `RATE_LIMITED` (with `Retry-After`) |
 * | 5xx, timeouts, connection errors         | `TRANSIENT`    |
 * | 2xx with a body that is not a JSON object | `TRANSIENT`   |
 * | 404                                      | `NOT_FOUND`    |
 * | 400, 403, other 4xx                      | `PERMANENT`    |
 */
internal class GoogleHttp(
    private val json: ObjectMapper,
    connectTimeout: Duration,
    private val readTimeout: Duration,
) {
    /** For the whole call: the request's own timeout ends when the headers arrive, so a stalled body needs this. */
    private val callLimit: Duration = connectTimeout.plus(readTimeout)

    private val client: HttpClient = HttpClient.newBuilder()
        .connectTimeout(connectTimeout)
        .followRedirects(HttpClient.Redirect.NEVER)
        .build()

    fun get(url: String, accessToken: String): JsonNode = send(request(url, accessToken).GET())

    fun put(url: String, accessToken: String, body: Any): JsonNode =
        send(request(url, accessToken).header("Content-Type", "application/json").PUT(jsonBody(body)))

    fun delete(url: String, accessToken: String): JsonNode = send(request(url, accessToken).DELETE())

    /** POSTs a form to Google's OAuth endpoints; their errors use the OAuth `error` field. */
    fun postForm(url: String, form: Map<String, String>): JsonNode {
        val body = form.entries.joinToString("&") { (k, v) -> "${encode(k)}=${encode(v)}" }
        val builder = HttpRequest.newBuilder(URI.create(url)).timeout(readTimeout)
            .header("Content-Type", "application/x-www-form-urlencoded")
            .header("Accept", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body))
        return send(builder, oauth = true)
    }

    private fun request(url: String, accessToken: String): HttpRequest.Builder =
        HttpRequest.newBuilder(URI.create(url)).timeout(readTimeout)
            .header("Authorization", "Bearer $accessToken")
            .header("Accept", "application/json")

    private fun jsonBody(body: Any) = HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))

    private fun send(builder: HttpRequest.Builder, oauth: Boolean = false): JsonNode {
        val request = builder.build()
        val response = exchange(request)
        val body = parse(response.body())
        if (response.statusCode() in 200..299) {
            // Never read as "no data": an empty review list would look like a successful sync.
            return body ?: throw ProviderException(
                Category.TRANSIENT, "Google's answer could not be read as JSON (${request.method()} ${path(request)})",
                httpStatus = response.statusCode(),
            )
        }
        val error = body ?: json.createObjectNode()
        throw if (oauth) oauthError(response, error) else apiError(response, error)
    }

    private fun exchange(request: HttpRequest): HttpResponse<String> {
        val call = client.sendAsync(request, HttpResponse.BodyHandlers.ofString())
        return try {
            call.get(callLimit.toMillis(), TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            call.cancel(true)
            throw timedOut(request, e)
        } catch (e: InterruptedException) {
            call.cancel(true)
            Thread.currentThread().interrupt()
            throw ProviderException(Category.TRANSIENT, "Interrupted while calling Google", cause = e)
        } catch (e: ExecutionException) {
            throw when (val cause = e.cause) {
                is HttpTimeoutException -> timedOut(request, cause)
                is IOException -> ProviderException(Category.TRANSIENT, "Could not reach Google: ${cause.message ?: cause::class.simpleName}", cause = cause)
                else -> cause ?: e
            }
        }
    }

    private fun timedOut(request: HttpRequest, cause: Exception) =
        ProviderException(Category.TRANSIENT, "Google did not answer in time (${request.method()} ${path(request)})", cause = cause)

    private fun apiError(response: HttpResponse<String>, body: JsonNode): ProviderException {
        val code = response.statusCode()
        val error = body.path("error")
        val status = error.path("status").asText("").ifBlank { null }
        val message = error.path("message").asText("").ifBlank { null } ?: "HTTP $code"
        val category = when {
            code == 401 -> Category.AUTH_EXPIRED
            code == 429 || status == "RESOURCE_EXHAUSTED" -> Category.RATE_LIMITED
            code >= 500 -> Category.TRANSIENT
            code == 404 -> Category.NOT_FOUND
            else -> Category.PERMANENT
        }
        val text = "Google ${status ?: code}: $message"
        return ProviderException(category, text, httpStatus = code, retryAfter = retryAfter(response))
    }

    private fun oauthError(response: HttpResponse<String>, body: JsonNode): ProviderException {
        val code = response.statusCode()
        val error = body.path("error").let { if (it.isTextual) it.asText() else it.path("status").asText("") }.ifBlank { "HTTP $code" }
        val description = body.path("error_description").asText("").ifBlank { null }
        val category = when {
            error == "invalid_grant" -> Category.AUTH_EXPIRED
            code == 429 -> Category.RATE_LIMITED
            code >= 500 -> Category.TRANSIENT
            else -> Category.PERMANENT
        }
        val suffix = if (category == Category.AUTH_EXPIRED) " (reconnect the account)" else ""
        return ProviderException(
            category, "Google OAuth $error${description?.let { ": $it" } ?: ""}$suffix",
            httpStatus = code, retryAfter = retryAfter(response),
        )
    }

    /** The body as a JSON object: empty for a blank body (DELETE, revoke), null when it is anything else. */
    private fun parse(text: String): JsonNode? =
        if (text.isBlank()) json.createObjectNode()
        else runCatching { json.readTree(text) }.getOrNull()?.takeIf { it.isObject }

    private fun path(request: HttpRequest) = request.uri().path

    companion object {
        fun encode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8).replace("+", "%20")

        /** `?a=1&b=2`, skipping null values. */
        fun query(vararg params: Pair<String, Any?>): String =
            params.filter { it.second != null }
                .joinToString("&", prefix = "?") { (k, v) -> "${encode(k)}=${encode(v.toString())}" }

        /** `Retry-After` as seconds or an HTTP date; null when absent or unreadable. */
        fun retryAfter(response: HttpResponse<*>): Duration? {
            val value = response.headers().firstValue("Retry-After").orElse(null)?.trim() ?: return null
            value.toLongOrNull()?.let { return Duration.ofSeconds(it.coerceAtLeast(0)) }
            return try {
                Duration.between(java.time.Instant.now(), ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant())
                    .takeIf { !it.isNegative } ?: Duration.ZERO
            } catch (e: DateTimeParseException) {
                null
            }
        }
    }
}
