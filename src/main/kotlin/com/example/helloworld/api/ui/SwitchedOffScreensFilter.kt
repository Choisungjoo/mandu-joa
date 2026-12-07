package com.example.helloworld.api.ui

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.core.env.Environment
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import org.springframework.web.util.UrlPathHelper

/**
 * Makes a switched-off screen gone, its page files included. Spring Boot serves everything under
 * `static/` by itself, so without this filter `/app/index.html` (or `/status/index.html`) would still
 * load while the screen's controller and APIs are off. Same defaults as the controllers: a missing
 * switch means on.
 */
@Component
class SwitchedOffScreensFilter(env: Environment) : OncePerRequestFilter() {

    private val offPrefixes: List<String> = buildList {
        if (!env.getProperty("app.ui.enabled", Boolean::class.java, true)) add("/app")
        if (!env.getProperty("app.status.enabled", Boolean::class.java, true)) add("/status")
    }

    override fun shouldNotFilter(request: HttpServletRequest): Boolean {
        if (offPrefixes.isEmpty()) return true
        // Decoded, without ;params and duplicate slashes, as the resource handler resolves it.
        val path = UrlPathHelper.defaultInstance.getPathWithinApplication(request).lowercase()
        return offPrefixes.none { path == it || path.startsWith("$it/") }
    }

    override fun doFilterInternal(request: HttpServletRequest, response: HttpServletResponse, chain: FilterChain) {
        response.sendError(HttpServletResponse.SC_NOT_FOUND)
    }
}
