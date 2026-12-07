package com.example.helloworld.api.replies

import com.example.helloworld.application.replies.DraftOutcome
import com.example.helloworld.application.replies.PublishOutcome
import com.example.helloworld.application.replies.RepliesView
import com.example.helloworld.application.replies.ReplyFilter
import com.example.helloworld.application.replies.ReplyService
import com.example.helloworld.application.sync.RequestInfo
import jakarta.servlet.http.HttpServletRequest
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.CacheControl
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

/**
 * The Replies card's API (ADR 0006, sections 5 and 7). Without login it shares the status screen
 * switch `app.status.enabled`: on in dev, off by default in staging, refused in prod. Whether a reply
 * may actually be sent is decided per request by `app.replies.publish-mode`.
 */
@RestController
@RequestMapping("/api/replies")
@ConditionalOnProperty(prefix = "app.status", name = ["enabled"], havingValue = "true", matchIfMissing = true)
class RepliesController(private val replies: ReplyService) {

    data class TextRequest(val text: String? = null)

    @GetMapping
    fun replies(@RequestParam(defaultValue = "ALL") filter: String): ResponseEntity<RepliesView> {
        val parsed = ReplyFilter.parse(filter) ?: return ResponseEntity.badRequest().build()
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(replies.replies(parsed))
    }

    /** Creates the review's draft or edits its open one. */
    @PutMapping("/reviews/{reviewId}/draft")
    fun saveDraft(@PathVariable reviewId: UUID, @RequestBody body: TextRequest, request: HttpServletRequest) =
        draft(replies.saveDraft(reviewId, body.text, requestInfo(request)))

    /** Approves a draft; `text` is the text the person read. */
    @PostMapping("/drafts/{draftId}/approve")
    fun approve(@PathVariable draftId: UUID, @RequestBody(required = false) body: TextRequest?, request: HttpServletRequest) =
        draft(replies.approve(draftId, body?.text, requestInfo(request)))

    @PostMapping("/drafts/{draftId}/discard")
    fun discard(@PathVariable draftId: UUID, request: HttpServletRequest) =
        draft(replies.discard(draftId, requestInfo(request)))

    /** Publishes an approved draft; `text` must be exactly the text the confirmation showed. */
    @PostMapping("/drafts/{draftId}/publish")
    fun publish(@PathVariable draftId: UUID, @RequestBody body: TextRequest, request: HttpServletRequest) =
        publication(replies.publish(draftId, body.text, requestInfo(request)))

    /** Deletes the review's reply at the provider, after the confirmation. */
    @PostMapping("/reviews/{reviewId}/delete-reply")
    fun deleteReply(@PathVariable reviewId: UUID, request: HttpServletRequest) =
        publication(replies.deleteReply(reviewId, requestInfo(request)))

    /** Stops a publication that waits for a retry. */
    @PostMapping("/publications/{publicationId}/cancel")
    fun cancel(@PathVariable publicationId: UUID, request: HttpServletRequest) =
        publication(replies.cancel(publicationId, requestInfo(request)))

    private fun draft(outcome: DraftOutcome): ResponseEntity<DraftOutcome> = ResponseEntity.status(
        when (outcome.status) {
            DraftOutcome.Status.SAVED, DraftOutcome.Status.APPROVED, DraftOutcome.Status.DISCARDED -> HttpStatus.OK
            DraftOutcome.Status.INVALID -> HttpStatus.BAD_REQUEST
            DraftOutcome.Status.NOT_FOUND -> HttpStatus.NOT_FOUND
            DraftOutcome.Status.CONFLICT -> HttpStatus.CONFLICT
        },
    ).body(outcome)

    private fun publication(outcome: PublishOutcome): ResponseEntity<PublishOutcome> = ResponseEntity.status(
        when (outcome.status) {
            PublishOutcome.Status.SUCCEEDED, PublishOutcome.Status.CANCELLED -> HttpStatus.OK
            PublishOutcome.Status.RETRYING -> HttpStatus.ACCEPTED
            // The request was handled, but the provider refused the reply; the body carries its error.
            PublishOutcome.Status.FAILED -> HttpStatus.BAD_GATEWAY
            PublishOutcome.Status.REFUSED -> HttpStatus.FORBIDDEN
            PublishOutcome.Status.NOT_FOUND -> HttpStatus.NOT_FOUND
            PublishOutcome.Status.CONFLICT -> HttpStatus.CONFLICT
        },
    ).body(outcome)

    /** NGINX passes the client address in X-Real-IP (nginx/default.conf). */
    private fun requestInfo(request: HttpServletRequest) = RequestInfo(
        ipAddress = (request.getHeader("X-Real-IP") ?: request.remoteAddr)?.take(45),
        userAgent = request.getHeader("User-Agent"),
        requestId = request.getHeader("X-Request-Id")?.take(100),
    )
}
