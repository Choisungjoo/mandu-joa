package com.example.mandujoa.application.auth

import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Component

/**
 * The signed-in user of the current request (ADR 0009 §5). The session check puts a fresh [Actor]
 * into the security context on every request; this reads it back. Null outside a signed-in request.
 */
@Component
class CurrentUser {
    fun actor(): Actor? = SecurityContextHolder.getContext().authentication?.principal as? Actor

    /** The session's [SessionPrincipal], kept as the authentication's details by the session check. */
    fun principal(): SessionPrincipal? = SecurityContextHolder.getContext().authentication?.details as? SessionPrincipal
}
