package com.example.helloworld.api.sync

import com.example.helloworld.application.sync.ConnectionCheckOutcome
import com.example.helloworld.application.sync.ConnectionsService
import com.example.helloworld.application.sync.ConnectionsView
import com.example.helloworld.application.sync.ManualSyncOutcome
import com.example.helloworld.application.sync.RequestInfo
import jakarta.servlet.http.HttpServletRequest
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.CacheControl
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * The Connections card's API (ADR 0005, section 3). It shares `app.status.enabled` with the
 * status screen: on in dev, off by default in staging, refused in prod by ProfileSafetyCheck,
 * because there is no login yet.
 */
@RestController
@RequestMapping("/api/sync")
@ConditionalOnProperty(prefix = "app.status", name = ["enabled"], havingValue = "true", matchIfMissing = true)
class SyncController(private val connections: ConnectionsService) {

    @GetMapping("/connections")
    fun connections(): ResponseEntity<ConnectionsView> =
        ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(connections.connections())

    /** "Sync now": 202 when started, 409 when the connection is already syncing or disconnected. */
    @PostMapping("/configurations/{id}")
    fun sync(@PathVariable id: UUID, request: HttpServletRequest): ResponseEntity<ManualSyncOutcome> {
        val outcome = connections.requestSync(id, requestInfo(request))
        val status = when (outcome.status) {
            ManualSyncOutcome.Status.STARTED -> HttpStatus.ACCEPTED
            ManualSyncOutcome.Status.ALREADY_RUNNING, ManualSyncOutcome.Status.DISCONNECTED -> HttpStatus.CONFLICT
            ManualSyncOutcome.Status.NOT_FOUND -> HttpStatus.NOT_FOUND
            ManualSyncOutcome.Status.BUSY -> HttpStatus.SERVICE_UNAVAILABLE
        }
        return ResponseEntity.status(status).body(outcome)
    }

    /** "Test connection": runs the provider's check now and stores the result on the account. */
    @PostMapping("/accounts/{id}/check")
    fun check(@PathVariable id: UUID, request: HttpServletRequest): ResponseEntity<ConnectionCheckOutcome> {
        val outcome = connections.checkConnection(id, requestInfo(request))
        val status = when (outcome.status) {
            ConnectionCheckOutcome.Status.CHECKED -> HttpStatus.OK
            ConnectionCheckOutcome.Status.DISCONNECTED -> HttpStatus.CONFLICT
            ConnectionCheckOutcome.Status.NOT_FOUND -> HttpStatus.NOT_FOUND
        }
        return ResponseEntity.status(status).body(outcome)
    }

    /** NGINX passes the client address in X-Real-IP (nginx/default.conf). */
    private fun requestInfo(request: HttpServletRequest) = RequestInfo(
        ipAddress = (request.getHeader("X-Real-IP") ?: request.remoteAddr)?.take(45),
        userAgent = request.getHeader("User-Agent"),
        requestId = request.getHeader("X-Request-Id")?.take(100),
    )
}
