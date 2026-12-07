package com.example.mandujoa.api.ui

import org.springframework.core.env.Environment
import org.springframework.stereotype.Component

/**
 * Which screens this environment serves, read once from the same switches the screen controllers
 * use (a missing switch means on). The home page, the navigation bar of both React pages
 * (`GET /api/screens`) and [SwitchedOffScreensFilter] all ask here, so a link is shown exactly when
 * its screen answers.
 */
@Component
class ScreenSwitches(env: Environment) {

    data class Screen(val id: String, val path: String, val label: String, val description: String)

    val userScreens: Boolean = env.getProperty("app.ui.enabled", Boolean::class.java, true)
    val statusScreen: Boolean = env.getProperty("app.status.enabled", Boolean::class.java, true)

    /** The screens a visitor can open here, in menu order. */
    val available: List<Screen> = buildList {
        if (userScreens) add(Screen("app", "/app/", "User screens", "Connections and Replies"))
        if (statusScreen) add(Screen("status", "/status/", "Status", "Database, jobs and recent activity, for operators"))
    }

    /** Path prefixes of the screens that are off; [SwitchedOffScreensFilter] answers 404 under them. */
    val offPrefixes: List<String> = buildList {
        if (!userScreens) add("/app")
        if (!statusScreen) add("/status")
    }
}
