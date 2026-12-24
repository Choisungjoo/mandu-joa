package com.example.mandujoa.api.ui

import com.example.mandujoa.application.replies.ReplyService
import com.example.mandujoa.application.sync.ConnectionsService
import com.example.mandujoa.application.sync.NavStatus
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.CacheControl
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController

/** The menu's tints (ADR 0010 §4): which pages need the user, decided on the server. */
@RestController
@ConditionalOnProperty(prefix = "app.ui", name = ["enabled"], havingValue = "true", matchIfMissing = true)
class NavController(private val connections: ConnectionsService, private val replies: ReplyService) {

    @GetMapping("/api/app/nav")
    fun nav(): ResponseEntity<NavStatus> {
        val inbox = NavStatus.InboxStatus(if (replies.anyToAnswer()) NavStatus.Tone.ANSWER else null)
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(connections.navStatus().copy(inbox = inbox))
    }
}
