package com.example.mandujoa.api.ui

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.stereotype.Controller
import org.springframework.web.bind.annotation.GetMapping

/**
 * The user screens: a React app served from `/app/` with one address per screen. The operator
 * screen at `/status/` is separate and is removed before public release; these screens stay.
 *
 * The screens and their APIs (`/api/sync`, `/api/oauth`, `/api/replies`) share the switch
 * `app.ui.enabled`: on in dev, off by default in staging, refused in prod by ProfileSafetyCheck.
 * A missing switch means on, so every profile file sets it. The pages load without a session; the
 * app sends a signed-out user to `/app/login` when an API answers 401 (ADR 0009).
 */
@Controller
@ConditionalOnProperty(prefix = "app.ui", name = ["enabled"], havingValue = "true", matchIfMissing = true)
class UserScreensController {

    /** Every screen address loads the same page; the app picks the screen from the address. */
    @GetMapping("/app", "/app/", LOGIN, CONNECTIONS, REPLIES)
    fun screen(): String = "forward:/app/index.html"

    companion object {
        const val LOGIN = "/app/login"
        const val CONNECTIONS = "/app/connections"
        const val REPLIES = "/app/replies"
    }
}
