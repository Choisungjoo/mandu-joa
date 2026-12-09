package com.example.mandujoa.provider.mock

import com.example.mandujoa.provider.ConnectionStatus
import com.example.mandujoa.provider.Page
import com.example.mandujoa.provider.ReviewSummary
import com.example.mandujoa.provider.ProviderAuthorType
import com.example.mandujoa.provider.ProviderException
import com.example.mandujoa.provider.ProviderInteraction
import com.example.mandujoa.provider.ProviderInteractionType
import com.example.mandujoa.provider.ProviderLocation
import com.example.mandujoa.provider.ProviderReview
import com.example.mandujoa.provider.PublishResult
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.ArrayDeque
import kotlin.random.Random

/**
 * The fake "remote API" behind [MockProvider] (ADR 0005, section 4). It lives in memory and
 * resets on restart, which is intended. Data is seeded deterministically per account, paged like
 * a real API, and filtered by `updatedSince`. Tests and dev tools use [generateReviews],
 * [updateReviews] and [failNext] to drive it.
 */
class MockRemote(
    private val clock: Clock = Clock.systemUTC(),
    private val pageSize: Int = 10,
    private val locationsPerAccount: Int = 2,
    private val initialReviewsPerLocation: Int = 5,
) {
    init {
        require(pageSize > 0) { "pageSize must be positive" }
    }

    private class Review(
        val id: String,
        var reviewer: String,
        var rating: Int,
        var comment: String,
        val createdAt: Instant,
        var updatedAt: Instant,
        var answered: Boolean,
        var edits: Int = 0,
    )

    private class Reply(val id: String, val reviewId: String, val body: String, val at: Instant)

    private class Location(val id: String, val name: String) {
        val reviews = mutableListOf<Review>()
        val replies = mutableListOf<Reply>()
        var nextReview = 1
    }

    private class Account(val id: String) {
        val locations = mutableListOf<Location>()
        var authExpired = false
    }

    private class Failure(val category: ProviderException.Category, val retryAfter: Duration?, var skipCalls: Int)

    private val accounts = mutableMapOf<String, Account>()
    private val failures = ArrayDeque<Failure>()
    private val publishedByKey = mutableMapOf<String, PublishResult>()
    private var lastTimestamp = Instant.EPOCH

    // --- Provider API ------------------------------------------------------

    @Synchronized
    fun checkConnection(accountId: String): ConnectionStatus =
        if (account(accountId).authExpired) ConnectionStatus(ConnectionStatus.State.REAUTH_REQUIRED, "Mock token expired")
        else ConnectionStatus.OK

    @Synchronized
    fun listLocations(accountId: String, pageToken: String?): Page<ProviderLocation> {
        val account = callAs(accountId)
        return page(account.locations, pageToken) { loc ->
            ProviderLocation(
                externalLocationId = loc.id,
                externalResourceName = "accounts/${account.id}/locations/${loc.id}",
                name = loc.name,
                address = "${loc.name} Street 1",
                rawPayloadJson = """{"id":"${loc.id}","mock":true}""",
            )
        }
    }

    @Synchronized
    fun listReviews(accountId: String, locationId: String, pageToken: String?, updatedSince: Instant?): Page<ProviderReview> {
        val location = location(callAs(accountId), locationId)
        val visible = location.reviews
            .filter { updatedSince == null || !it.updatedAt.isBefore(updatedSince) }
            .sortedWith(compareBy({ it.updatedAt }, { it.id }))
        // The fake platform's own figures for the whole location, as Google reports them (ADR 0008).
        val all = location.reviews
        val summary = ReviewSummary.of(all.map { it.rating }.average().takeIf { all.isNotEmpty() }, all.size)
        return page(visible, pageToken, summary) { r ->
            ProviderReview(
                externalReviewId = r.id,
                externalResourceName = "locations/${location.id}/reviews/${r.id}",
                reviewerDisplayName = r.reviewer,
                starRating = r.rating,
                comment = r.comment,
                languageCode = "en",
                createdAt = r.createdAt,
                updatedAt = r.updatedAt,
                answered = r.answered,
                rawPayloadJson = """{"id":"${r.id}","edits":${r.edits}}""",
            )
        }
    }

    @Synchronized
    fun listInteractions(accountId: String, locationId: String, pageToken: String?, updatedSince: Instant?): Page<ProviderInteraction> {
        val location = location(callAs(accountId), locationId)
        val visible = location.replies
            .filter { updatedSince == null || !it.at.isBefore(updatedSince) }
            .sortedWith(compareBy({ it.at }, { it.id }))
        return page(visible, pageToken) { reply ->
            ProviderInteraction(
                externalInteractionId = reply.id,
                type = ProviderInteractionType.OWNER_REPLY,
                externalReviewId = reply.reviewId,
                authorType = ProviderAuthorType.OWNER,
                authorDisplayName = "Owner",
                body = reply.body,
                occurredAt = reply.at,
                updatedAt = reply.at,
            )
        }
    }

    /** Idempotent: the same [idempotencyKey] returns the first result and publishes nothing new. */
    @Synchronized
    fun publishReply(accountId: String, locationId: String, reviewId: String, text: String, idempotencyKey: String): PublishResult {
        publishedByKey[idempotencyKey]?.let { return it }
        val location = location(callAs(accountId), locationId)
        val review = location.reviews.find { it.id == reviewId }
            ?: throw ProviderException(ProviderException.Category.NOT_FOUND, "Mock review $reviewId not found", httpStatus = 404)
        val at = now()
        val reply = Reply("$reviewId-reply-${location.replies.count { it.reviewId == reviewId } + 1}", reviewId, text, at)
        location.replies += reply
        review.answered = true
        review.updatedAt = at
        return PublishResult(reply.id, at).also { publishedByKey[idempotencyKey] = it }
    }

    /** Removes every reply to the review; deleting twice is harmless. */
    @Synchronized
    fun deleteReply(accountId: String, locationId: String, reviewId: String) {
        val location = location(callAs(accountId), locationId)
        val review = location.reviews.find { it.id == reviewId }
            ?: throw ProviderException(ProviderException.Category.NOT_FOUND, "Mock review $reviewId not found", httpStatus = 404)
        location.replies.removeAll { it.reviewId == reviewId }
        review.answered = false
        review.updatedAt = now()
    }

    // --- Controls for tests and dev -----------------------------------------

    /** Adds [count] new reviews at [locationId]; returns their IDs. */
    @Synchronized
    fun generateReviews(accountId: String, locationId: String, count: Int): List<String> {
        val location = location(account(accountId), locationId)
        return List(count) { addReview(location, now()).id }
    }

    /** Edits the [count] least recently updated reviews (text, rating, updated time); returns their IDs. */
    @Synchronized
    fun updateReviews(accountId: String, locationId: String, count: Int): List<String> {
        val location = location(account(accountId), locationId)
        return location.reviews.sortedWith(compareBy({ it.updatedAt }, { it.id })).take(count).map { r ->
            r.edits++
            r.comment = "${r.comment.substringBefore(" (edited")} (edited ${r.edits})"
            r.rating = r.rating % 5 + 1
            r.updatedAt = now()
            r.id
        }
    }

    /**
     * After [afterCalls] successful API calls, the next [times] calls fail with [category] (for
     * example `afterCalls = 1` fails the second page of a listing). `AUTH_EXPIRED` also fails
     * connection checks until [restoreAuth].
     */
    @Synchronized
    fun failNext(category: ProviderException.Category, times: Int = 1, retryAfter: Duration? = null, afterCalls: Int = 0) {
        repeat(times) { i -> failures += Failure(category, retryAfter, if (i == 0) afterCalls else 0) }
    }

    @Synchronized
    fun restoreAuth(accountId: String) {
        account(accountId).authExpired = false
    }

    /** Makes [locationId] disappear at the provider, so calls for it return `NOT_FOUND`. */
    @Synchronized
    fun removeLocation(accountId: String, locationId: String) {
        account(accountId).locations.removeIf { it.id == locationId }
    }

    @Synchronized
    fun reviewCount(accountId: String, locationId: String): Int = location(account(accountId), locationId).reviews.size

    @Synchronized
    fun locationIds(accountId: String): List<String> = account(accountId).locations.map { it.id }

    // --- Internals ------------------------------------------------------------

    /** Every API call first consumes a queued failure, if any. */
    private fun callAs(accountId: String): Account {
        val account = account(accountId)
        if (account.authExpired) throw authExpired()
        failures.peek()?.let { if (it.skipCalls > 0) { it.skipCalls--; return account } }
        failures.poll()?.let { failure ->
            throw when (failure.category) {
                ProviderException.Category.AUTH_EXPIRED -> { account.authExpired = true; authExpired() }
                ProviderException.Category.RATE_LIMITED ->
                    ProviderException(failure.category, "Mock rate limit", httpStatus = 429, retryAfter = failure.retryAfter)
                ProviderException.Category.TRANSIENT -> ProviderException(failure.category, "Mock temporary outage", httpStatus = 503)
                ProviderException.Category.NOT_FOUND -> ProviderException(failure.category, "Mock not found", httpStatus = 404)
                ProviderException.Category.PERMANENT -> ProviderException(failure.category, "Mock bad request", httpStatus = 400)
            }
        }
        return account
    }

    private fun authExpired() =
        ProviderException(ProviderException.Category.AUTH_EXPIRED, "Mock token expired", httpStatus = 401)

    /** Seeds an account the first time it is seen. The same account ID always gets the same data. */
    private fun account(accountId: String): Account = accounts.getOrPut(accountId) {
        val random = Random(accountId.hashCode())
        val start = now().minus((locationsPerAccount * initialReviewsPerLocation).toLong(), ChronoUnit.MINUTES)
        Account(accountId).apply {
            repeat(locationsPerAccount) { i ->
                val location = Location("$accountId-loc-${i + 1}", "Mock store ${i + 1}")
                repeat(initialReviewsPerLocation) { n ->
                    val at = start.plus((i * initialReviewsPerLocation + n).toLong(), ChronoUnit.MINUTES)
                    addReview(location, at, random)
                }
                locations += location
            }
        }
    }

    private fun location(account: Account, locationId: String): Location =
        account.locations.find { it.id == locationId }
            ?: throw ProviderException(ProviderException.Category.NOT_FOUND, "Mock location $locationId not found", httpStatus = 404)

    private fun addReview(location: Location, at: Instant, random: Random = Random(location.nextReview)): Review {
        val n = location.nextReview++
        val review = Review(
            id = "${location.id}-rev-$n",
            reviewer = "Reviewer $n",
            rating = random.nextInt(1, 6),
            comment = "Mock review $n for ${location.name}",
            createdAt = at,
            updatedAt = at,
            answered = n % 3 == 0,
        )
        location.reviews += review
        if (review.answered) location.replies += Reply("${review.id}-reply-1", review.id, "Thank you, reviewer $n!", at)
        return review
    }

    /** Strictly increasing timestamps, so `updatedSince` and ordering behave like a real API. */
    private fun now(): Instant {
        val instant = clock.instant().truncatedTo(ChronoUnit.MICROS)
        lastTimestamp = if (instant.isAfter(lastTimestamp)) instant else lastTimestamp.plus(1, ChronoUnit.MICROS)
        return lastTimestamp
    }

    private fun <T, R> page(items: List<T>, pageToken: String?, summary: ReviewSummary? = null, map: (T) -> R): Page<R> {
        val offset = pageToken?.removePrefix("offset:")?.toIntOrNull()
            ?: if (pageToken == null) 0 else throw ProviderException(
                ProviderException.Category.PERMANENT, "Mock: invalid page token $pageToken", httpStatus = 400,
            )
        val slice = items.drop(offset).take(pageSize)
        val next = if (offset + pageSize < items.size) "offset:${offset + pageSize}" else null
        return Page(slice.map(map), next, summary)
    }
}
