package com.example.helloworld.api.oauth

import com.example.helloworld.api.ui.UserScreensController
import com.example.helloworld.application.oauth.DisconnectOutcome
import com.example.helloworld.application.oauth.OAuthConnectService
import com.example.helloworld.application.sync.RequestInfo
import jakarta.servlet.http.HttpServletRequest
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.CacheControl
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.util.UriComponentsBuilder
import java.util.UUID

/**
 * Google OAuth connection endpoints (ADR 0006, section 4). Without login they share the user
 * screens switch `app.ui.enabled`: on in dev, off by default in staging, refused in prod.
 */
@RestController
@RequestMapping("/api/oauth")
@ConditionalOnProperty(prefix = "app.ui", name = ["enabled"], havingValue = "true", matchIfMissing = true)
class OAuthController(private val oauth: OAuthConnectService) {

    /** Redirects the browser to Google's consent screen; 503 when Google is not enabled. */
    @GetMapping("/google/start")
    fun start(request: HttpServletRequest): ResponseEntity<Any> {
        val start = oauth.start(requestInfo(request))
        return if (start.redirectUrl != null) redirect(start.redirectUrl)
        else ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(mapOf("error" to start.error))
    }

    /** Google's redirect back; always returns the browser to the Connections screen with the result. */
    @GetMapping("/google/callback")
    fun callback(
        @RequestParam(required = false) state: String?,
        @RequestParam(required = false) code: String?,
        @RequestParam(required = false) error: String?,
        request: HttpServletRequest,
    ): ResponseEntity<Any> {
        val outcome = oauth.callback(state, code, error, requestInfo(request))
        val target = UriComponentsBuilder.fromPath(UserScreensController.CONNECTIONS)
            .queryParam("oauth", outcome.status.name.lowercase())
            .encode().build().toUriString()
        return redirect(target)
    }

    @PostMapping("/accounts/{id}/disconnect")
    fun disconnect(@PathVariable id: UUID, request: HttpServletRequest): ResponseEntity<DisconnectOutcome> {
        val outcome = oauth.disconnect(id, requestInfo(request))
        val status = when (outcome.status) {
            DisconnectOutcome.Status.DISCONNECTED -> HttpStatus.OK
            DisconnectOutcome.Status.NOT_FOUND -> HttpStatus.NOT_FOUND
            DisconnectOutcome.Status.ALREADY_DISCONNECTED, DisconnectOutcome.Status.NOT_OAUTH -> HttpStatus.CONFLICT
        }
        return ResponseEntity.status(status).body(outcome)
    }

    private fun redirect(url: String): ResponseEntity<Any> =
        ResponseEntity.status(HttpStatus.FOUND).header(HttpHeaders.LOCATION, url).cacheControl(CacheControl.noStore()).build()

    /** NGINX passes the client address in X-Real-IP (nginx/default.conf). */
    private fun requestInfo(request: HttpServletRequest) = RequestInfo(
        ipAddress = (request.getHeader("X-Real-IP") ?: request.remoteAddr)?.take(45),
        userAgent = request.getHeader("User-Agent"),
        requestId = request.getHeader("X-Request-Id")?.take(100),
    )
}
