package com.example.mandujoa.api.ui

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import org.springframework.web.util.UrlPathHelper

/**
 * Makes a switched-off screen gone, its page files included. Spring Boot serves everything under
 * `static/` by itself, so without this filter `/app/index.html` (or `/status/index.html`) would still
 * load while the screen's controller and APIs are off. The switches come from [ScreenSwitches]
 * (a missing switch means on, as for the controllers).
 */
@Component
class SwitchedOffScreensFilter(switches: ScreenSwitches) : OncePerRequestFilter() {

    private val offPrefixes: List<String> = switches.offPrefixes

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
