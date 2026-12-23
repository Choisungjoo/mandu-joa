package com.example.mandujoa.application.auth

import com.example.mandujoa.application.sync.RequestInfo
import com.example.mandujoa.persistence.audit.AuditEvent
import com.example.mandujoa.persistence.audit.AuditEventRepository
import com.example.mandujoa.persistence.auth.AuthStore
import com.fasterxml.jackson.databind.ObjectMapper
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.time.Duration
import java.time.Instant
import java.util.UUID

data class LoginOutcome(val status: Status, val principal: SessionPrincipal? = null, val actor: Actor? = null) {
    enum class Status { SIGNED_IN, FAILED, LOCKED }
}

data class PasswordChangeOutcome(val status: Status, val message: String? = null, val principal: SessionPrincipal? = null) {
    enum class Status { CHANGED, WRONG_PASSWORD, INVALID }
}

/**
 * Sign-in, throttling and password change (ADR 0009 §2, §4, §5). Every outcome is audited; a
 * password never reaches the log, the database (except as a hash) or an audit event.
 *
 * The session itself belongs to Spring Security; this service decides who may sign in, and on each
 * request whether a session's user is still allowed ([check]).
 */
@Service
class AuthService(
    private val store: AuthStore,
    private val encoder: PasswordEncoder,
    private val auditEvents: AuditEventRepository,
    private val json: ObjectMapper,
    private val tx: TransactionTemplate,
) {
    /** A hash of a random password, checked when the email is unknown, so both answers take as long. */
    private val dummyHash: String = encoder.encode(UUID.randomUUID().toString())

    fun login(email: String?, password: String?, request: RequestInfo): LoginOutcome {
        val typed = email?.trim()?.take(MAX_EMAIL).orEmpty()
        val now = Instant.now()
        val ip = request.ipAddress
        val user = if (typed.isEmpty()) null else store.userByEmail(typed)

        // Stored as failed before the password is checked and counted with the rest, so attempts sent
        // at the same moment see each other: at most EMAIL_LIMIT of them get as far as the password.
        val attempt = store.recordAttempt(typed.ifEmpty { null }, ip, FAILED, now)
        val emailLocked = typed.isNotEmpty() && store.recentEmailFailures(typed, WINDOW, now) > EMAIL_LIMIT
        val ipLocked = ip != null && store.recentIpFailures(ip, WINDOW, now) > IP_LIMIT
        if (emailLocked || ipLocked) {
            store.setAttemptOutcome(attempt, LOCKED)
            audit(user?.organizationId, null, typed, "auth.login_locked",
                mapOf("email" to typed, "lockedBy" to if (emailLocked) "email" else "ip"), request)
            return LoginOutcome(LoginOutcome.Status.LOCKED)
        }

        val hash = user?.passwordHash
        val matches = encoder.matches(password.orEmpty(), hash ?: dummyHash) && hash != null
        val reason = when {
            user == null -> "unknown_email"
            !matches -> "wrong_password"
            user.status != ACTIVE -> "user_disabled"
            user.organizationId == null || user.role == null -> "no_membership"
            else -> null
        }
        if (reason != null) {
            // The email typed, never the password (ADR 0009 §5).
            audit(user?.organizationId, user?.userId, typed, "auth.login_failed", mapOf("email" to typed, "reason" to reason), request)
            return LoginOutcome(LoginOutcome.Status.FAILED)
        }
        user!!
        tx.executeWithoutResult {
            store.setAttemptOutcome(attempt, SUCCEEDED)
            store.markSignedIn(user.userId, now)
        }
        val actor = actorOf(user)!!
        audit(actor.organizationId, actor.userId, actor.email, "auth.login_succeeded", mapOf("role" to actor.role.name), request)
        return LoginOutcome(LoginOutcome.Status.SIGNED_IN, SessionPrincipal(user.userId, user.credentialsVersion, now), actor)
    }

    /**
     * The user behind a session, fresh from the database, or null when the session must end: the user
     * is gone or disabled, has no membership, changed the password since, or signed in over 7 days ago.
     */
    fun check(principal: SessionPrincipal, now: Instant = Instant.now()): Actor? {
        if (principal.signedInAt.plus(ABSOLUTE_LIMIT).isBefore(now)) return null
        val user = store.userById(principal.userId) ?: return null
        if (user.status != ACTIVE || user.credentialsVersion != principal.credentialsVersion) return null
        return actorOf(user)
    }

    fun logout(actor: Actor, request: RequestInfo) {
        audit(actor.organizationId, actor.userId, actor.email, "auth.logout", emptyMap(), request)
    }

    /**
     * Changes the signed-in user's password. The credentials version goes up, which ends every other
     * session of the user; the returned principal keeps the current session signed in.
     */
    fun changePassword(actor: Actor, principal: SessionPrincipal, current: String?, new: String?, request: RequestInfo): PasswordChangeOutcome {
        val user = store.userById(actor.userId)
        if (user?.passwordHash == null || !encoder.matches(current.orEmpty(), user.passwordHash)) {
            audit(actor.organizationId, actor.userId, actor.email, "auth.password_change_failed", mapOf("reason" to "wrong_password"), request)
            return PasswordChangeOutcome(PasswordChangeOutcome.Status.WRONG_PASSWORD, "The current password is not right")
        }
        passwordProblem(new)?.let {
            audit(actor.organizationId, actor.userId, actor.email, "auth.password_change_failed", mapOf("reason" to "new_password_refused"), request)
            return PasswordChangeOutcome(PasswordChangeOutcome.Status.INVALID, it)
        }
        val version = store.changePassword(actor.userId, encoder.encode(new!!))
        audit(actor.organizationId, actor.userId, actor.email, "auth.password_changed", mapOf("otherSessionsEnded" to true), request)
        return PasswordChangeOutcome(PasswordChangeOutcome.Status.CHANGED, principal = principal.copy(credentialsVersion = version))
    }

    private fun actorOf(user: AuthStore.UserRow): Actor? {
        val organizationId = user.organizationId ?: return null
        val role = user.role?.let { r -> Actor.Role.entries.firstOrNull { it.name == r } } ?: return null
        return Actor(user.userId, user.email, user.displayName, organizationId, user.organizationName.orEmpty(), role)
    }

    private fun audit(organizationId: UUID?, userId: UUID?, label: String, action: String, details: Map<String, Any?>, request: RequestInfo) {
        auditEvents.save(
            AuditEvent.byUser(organizationId, userId, label.ifEmpty { NO_ACTOR }, action, "app_user", userId,
                json.writeValueAsString(details + ("at" to Instant.now().toString())))
                .withRequest(request.ipAddress, request.userAgent?.take(512), request.requestId),
        )
    }

    companion object {
        val WINDOW: Duration = Duration.ofMinutes(15)
        val ABSOLUTE_LIMIT: Duration = Duration.ofDays(7)
        const val EMAIL_LIMIT = 5
        const val IP_LIMIT = 20
        const val MIN_PASSWORD_LENGTH = 12
        /** BCrypt reads at most 72 bytes; a longer password is refused rather than cut. */
        const val MAX_PASSWORD_BYTES = 72
        private const val MAX_EMAIL = 320
        private const val ACTIVE = "ACTIVE"
        private const val SUCCEEDED = "SUCCEEDED"
        private const val FAILED = "FAILED"
        private const val LOCKED = "LOCKED"

        /** Null when [password] may be used; otherwise why not, in words for the screen. */
        fun passwordProblem(password: String?): String? = when {
            password == null || password.length < MIN_PASSWORD_LENGTH -> "Use at least $MIN_PASSWORD_LENGTH characters"
            password.toByteArray(Charsets.UTF_8).size > MAX_PASSWORD_BYTES -> "Use at most $MAX_PASSWORD_BYTES bytes (about 72 letters, or 24 in Korean)"
            password.isBlank() -> "The password can't be only spaces"
            else -> null
        }
    }
}
