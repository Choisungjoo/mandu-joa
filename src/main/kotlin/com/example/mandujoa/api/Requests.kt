package com.example.mandujoa.api

import com.example.mandujoa.application.auth.Actor
import com.example.mandujoa.application.sync.RequestInfo
import jakarta.servlet.http.HttpServletRequest

/**
 * Who asked and from where, for the audit trail: the signed-in [actor] (ADR 0009 §5) and the
 * client address, which NGINX passes in X-Real-IP (nginx/default.conf).
 */
fun requestInfo(request: HttpServletRequest, actor: Actor?) = RequestInfo(
    ipAddress = (request.getHeader("X-Real-IP") ?: request.remoteAddr)?.take(45),
    userAgent = request.getHeader("User-Agent"),
    requestId = request.getHeader("X-Request-Id")?.take(100),
    actor = actor,
)
