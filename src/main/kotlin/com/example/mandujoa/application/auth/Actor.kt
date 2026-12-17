package com.example.mandujoa.application.auth

import com.example.mandujoa.application.sync.RequestInfo
import com.example.mandujoa.persistence.audit.AuditEvent
import java.io.Serializable
import java.time.Instant
import java.util.UUID

/**
 * What the session stores about the signed-in user (ADR 0009): only who and when. Role, status and
 * organization are read from the database on every request ([AuthService.check]), so a changed
 * role or a disabled user takes effect at once.
 */
data class SessionPrincipal(
    val userId: UUID,
    /** `app_users.credentials_version` at sign-in; a password change bumps it and ends this session. */
    val credentialsVersion: Int,
    val signedInAt: Instant,
) : Serializable {
    companion object {
        private const val serialVersionUID = 1L
    }
}

/** The signed-in user as services see it, fresh from the database for this request. */
data class Actor(
    val userId: UUID,
    val email: String,
    val displayName: String?,
    val organizationId: UUID,
    val organizationName: String,
    val role: Role,
) {
    enum class Role { OWNER, ADMIN, MANAGER, VIEWER }

    /** ADR 0009 §6: in Ticket 5's first part every member may do everything, except that a viewer can't publish or delete a reply. */
    val canPublish: Boolean get() = role != Role.VIEWER
}

/** The audit actor label when a service is called without a signed-in user (tests and internal calls). */
const val NO_ACTOR = "unknown"

/**
 * A user action for `audit_events` (CLAUDE.md §1): the signed-in user from [request] as the actor,
 * with the request's address, browser and request ID.
 */
fun userEvent(
    organizationId: UUID?, request: RequestInfo, action: String, entityType: String?, entityId: UUID?, changesJson: String,
): AuditEvent =
    AuditEvent.byUser(organizationId, request.actor?.userId, request.actor?.email ?: NO_ACTOR, action, entityType, entityId, changesJson)
        .withRequest(request.ipAddress, request.userAgent?.take(512), request.requestId)
