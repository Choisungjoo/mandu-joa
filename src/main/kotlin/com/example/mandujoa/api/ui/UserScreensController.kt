package com.example.mandujoa.api.ui

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.CacheControl
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Controller
import org.springframework.web.bind.annotation.GetMapping

/**
 * The user screens: a React app served from `/app/`, one address per page (ADR 0010 §3). The
 * operator screen at `/status/` is separate and is removed before public release; these screens stay.
 *
 * Every `/app/...` address that is not a built file (no dot in its last part) loads the same page,
 * and the app's router picks the page, so a deep link such as `/app/inbox/<id>` works after a reload.
 * An unknown address gets the app's own "Page not found". The bare address `/` leads to the app.
 *
 * The screens and their APIs share the switch `app.ui.enabled`: on in dev, off by default in
 * staging, refused in prod by ProfileSafetyCheck. A missing switch means on, so every profile file
 * sets it. The pages load without a session; the app sends a signed-out user to `/app/login`
 * when an API answers 401 (ADR 0009).
 */
@Controller
@ConditionalOnProperty(prefix = "app.ui", name = ["enabled"], havingValue = "true", matchIfMissing = true)
class UserScreensController {

    @GetMapping("/")
    fun root(): ResponseEntity<Void> =
        ResponseEntity.status(HttpStatus.FOUND).header(HttpHeaders.LOCATION, HOME).cacheControl(CacheControl.noStore()).build()

    @GetMapping(
        "/app", "/app/",
        "/app/{a:[^.]+}",
        "/app/{a:[^.]+}/{b:[^.]+}",
        "/app/{a:[^.]+}/{b:[^.]+}/{c:[^.]+}",
    )
    fun screen(): String = "forward:/app/index.html"

    companion object {
        const val HOME = "/app/"
        const val LOGIN = "/app/login"
        const val CONNECTIONS = "/app/connections"
        /** Ticket 4's Replies screen; the app sends it on to the Inbox. */
        const val REPLIES = "/app/replies"
    }
}
