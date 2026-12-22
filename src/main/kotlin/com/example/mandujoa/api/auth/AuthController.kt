package com.example.mandujoa.api.auth

import com.example.mandujoa.api.requestInfo
import com.example.mandujoa.application.auth.Actor
import com.example.mandujoa.application.auth.AuthService
import com.example.mandujoa.application.auth.CurrentUser
import com.example.mandujoa.application.auth.LoginOutcome
import com.example.mandujoa.application.auth.PasswordChangeOutcome
import com.example.mandujoa.application.auth.SessionPrincipal
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.CacheControl
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.web.context.SecurityContextRepository
import org.springframework.security.web.csrf.CsrfTokenRepository
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/** Sign-in, sign-out, who is signed in, and password change (ADR 0009 §1, §2). */
@RestController
@RequestMapping("/api/auth")
class AuthController(
    private val auth: AuthService,
    private val currentUser: CurrentUser,
    private val contexts: SecurityContextRepository,
    private val csrfTokens: CsrfTokenRepository,
) {
    data class LoginRequest(val email: String? = null, val password: String? = null)
    data class PasswordRequest(val currentPassword: String? = null, val newPassword: String? = null)
    data class Message(val message: String)

    /** The signed-in user, as the app shows it. */
    data class Me(
        val userId: UUID,
        val email: String,
        val displayName: String?,
        val organizationId: UUID,
        val organizationName: String,
        val role: Actor.Role,
        val canPublish: Boolean,
    ) {
        companion object {
            fun of(a: Actor) = Me(a.userId, a.email, a.displayName, a.organizationId, a.organizationName, a.role, a.canPublish)
        }
    }

    @PostMapping("/login")
    fun login(@RequestBody body: LoginRequest, request: HttpServletRequest, response: HttpServletResponse): ResponseEntity<Any> {
        val outcome = auth.login(body.email, body.password, requestInfo(request, null))
        return when (outcome.status) {
            LoginOutcome.Status.SIGNED_IN -> {
                // A new session for the signed-in user (no fixation), and a new CSRF token.
                request.getSession(false)?.invalidate()
                signIn(outcome.principal!!, request, response)
                csrfTokens.saveToken(null, request, response)
                noStore(HttpStatus.OK, Me.of(outcome.actor!!))
            }
            // Never says whether the email exists.
            LoginOutcome.Status.FAILED -> noStore(HttpStatus.UNAUTHORIZED, Message("The email or password is not right"))
            LoginOutcome.Status.LOCKED -> noStore(HttpStatus.UNAUTHORIZED, Message(LOCKED_MESSAGE))
        }
    }

    @PostMapping("/logout")
    fun logout(request: HttpServletRequest, response: HttpServletResponse): ResponseEntity<Any> {
        currentUser.actor()?.let { auth.logout(it, requestInfo(request, it)) }
        request.getSession(false)?.invalidate()
        SecurityContextHolder.clearContext()
        csrfTokens.saveToken(null, request, response)
        return ResponseEntity.noContent().build()
    }

    @GetMapping("/me")
    fun me(): ResponseEntity<Any> {
        val actor = currentUser.actor() ?: return noStore(HttpStatus.UNAUTHORIZED, Message("Sign in to continue"))
        return noStore(HttpStatus.OK, Me.of(actor))
    }

    /** Changes the password and ends the user's other sessions; this one stays signed in. */
    @PostMapping("/password")
    fun password(@RequestBody body: PasswordRequest, request: HttpServletRequest, response: HttpServletResponse): ResponseEntity<Any> {
        val actor = currentUser.actor()
        val principal = currentUser.principal()
        if (actor == null || principal == null) return noStore(HttpStatus.UNAUTHORIZED, Message("Sign in to continue"))
        val outcome = auth.changePassword(actor, principal, body.currentPassword, body.newPassword, requestInfo(request, actor))
        return when (outcome.status) {
            PasswordChangeOutcome.Status.CHANGED -> {
                // A new ID for this session: a copied cookie would otherwise stay signed in along with it.
                if (request.getSession(false) != null) request.changeSessionId()
                signIn(outcome.principal!!, request, response)
                ResponseEntity.noContent().build()
            }
            PasswordChangeOutcome.Status.WRONG_PASSWORD, PasswordChangeOutcome.Status.INVALID ->
                noStore(HttpStatus.BAD_REQUEST, Message(outcome.message!!))
        }
    }

    private fun signIn(principal: SessionPrincipal, request: HttpServletRequest, response: HttpServletResponse) {
        val context = SecurityContextHolder.createEmptyContext()
        context.authentication = UsernamePasswordAuthenticationToken.authenticated(principal, null, emptyList())
        contexts.saveContext(context, request, response)
    }

    private fun noStore(status: HttpStatus, body: Any): ResponseEntity<Any> =
        ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(body)

    companion object {
        const val LOCKED_MESSAGE = "Too many attempts. Try again in a few minutes."
    }
}
