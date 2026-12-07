package com.example.mandujoa.api.ui

import org.springframework.http.CacheControl
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController

/**
 * The navigation bar's menu: the screens this environment serves. Always on, because it only says
 * which switches are on; with every screen off (prod until the login ticket) the list is empty.
 */
@RestController
class ScreensController(private val switches: ScreenSwitches) {

    data class ScreensView(val screens: List<ScreenSwitches.Screen>)

    @GetMapping("/api/screens")
    fun screens(): ResponseEntity<ScreensView> =
        ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ScreensView(switches.available))
}
