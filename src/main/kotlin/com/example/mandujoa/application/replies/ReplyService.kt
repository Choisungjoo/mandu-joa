package com.example.mandujoa.application.replies

import com.example.mandujoa.application.credentials.ProviderCredentials
import com.example.mandujoa.application.sync.ProviderRegistry
import com.example.mandujoa.application.sync.RequestInfo
import com.example.mandujoa.config.RepliesProperties
import com.example.mandujoa.application.auth.Actor
import com.example.mandujoa.application.auth.NO_ACTOR
import com.example.mandujoa.application.auth.userEvent
import com.example.mandujoa.persistence.audit.AuditEvent
import com.example.mandujoa.persistence.audit.AuditEventRepository
import com.example.mandujoa.persistence.review.ProviderRecordUpserter
import com.example.mandujoa.persistence.review.ProviderRecordUpserter.InteractionData
import com.example.mandujoa.persistence.review.ReplyStore
import com.example.mandujoa.persistence.review.ReplyStore.Publication
import com.example.mandujoa.persistence.review.ReplyStore.ReviewTarget
import com.example.mandujoa.persistence.sync.SyncStore
import com.example.mandujoa.provider.LocationContext
import com.example.mandujoa.provider.ProviderException
import com.example.mandujoa.provider.PublishResult
import com.example.mandujoa.provider.ReplyPublisher
import com.fasterxml.jackson.databind.ObjectMapper
import org.slf4j.LoggerFactory
import org.springframework.dao.DuplicateKeyException
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** Which reviews the Replies card lists. */
enum class ReplyFilter(internal val store: ReplyStore.Filter) {
    ALL(ReplyStore.Filter.ALL),
    UNANSWERED(ReplyStore.Filter.UNANSWERED),
    /** Reviews whose current reply the provider rejected in moderation (Google `REJECTED`). */
    REJECTED(ReplyStore.Filter.REJECTED),
    /** Reviews whose reply was rejected or could not be sent. */
    PROBLEMS(ReplyStore.Filter.PROBLEMS);

    companion object {
        fun parse(value: String): ReplyFilter? = entries.firstOrNull { it.name.equals(value.trim(), ignoreCase = true) }
    }
}

/**
 * The Replies card: each location's rating and review count from its provider (ADR 0008), publish
 * mode, counts, recent reviews with their reply state, and recent publications.
 */
data class RepliesView(
    val locations: List<ReplyStore.LocationRating>,
    val publishMode: String,
    /** Why nothing can be published right now for each provider, when that is the case. */
    val publishRefusals: Map<String, String>,
    val maxReplyBytes: Int,
    val counts: ReplyStore.Counts,
    val reviews: List<ReviewReplyView>,
    val recentPublications: List<ReplyStore.PublicationRow>,
)

/** Where a review stands, decided here so every screen says the same (ADR 0010 §2). */
enum class ReplyState(
    /** True while the person still has to do something: a reply that was not accepted counts as no reply. */
    val needsReply: Boolean,
) {
    WAITING(true),
    PUBLISHING(false),
    /** The last publication failed. */
    NOT_SENT(true),
    /** The provider's moderation rejected the reply. */
    NOT_ACCEPTED(true),
    /** Answered from this app. */
    PUBLISHED(false),
    /** Answered somewhere else. */
    ANSWERED(false),
}

data class ReviewReplyView(
    val review: ReplyStore.ReplyRow,
    val state: ReplyState,
    val needsReply: Boolean,
    /** Null when Publish and Delete reply can run now; otherwise the reason, shown next to the buttons. */
    val publishBlockedReason: String?,
    /** True when the current reply was published from this app and is still there, so it can be deleted. */
    val canDeleteReply: Boolean,
)

data class PublishOutcome(val status: Status, val publication: Publication? = null, val message: String? = null) {
    enum class Status {
        /** The provider accepted the reply (or its deletion). */
        SUCCEEDED,
        /** A temporary failure; the retry job tries again at `publication.nextAttemptAt` with the same key. */
        RETRYING,
        /** A final failure; Google's error is in `publication.lastErrorMessage`. */
        FAILED,
        CANCELLED,
        /** Not allowed now (publish mode, account or location state); nothing was sent. */
        REFUSED,
        /** The text is empty or longer than the provider allows; nothing was stored. */
        INVALID,
        NOT_FOUND,
        /** Another reply action is in progress, or the publication is not in a state that allows this. */
        CONFLICT,
    }
}

/**
 * The reply flow (ADR 0006, section 5, amended by ADR 0007): a person presses Publish next to the
 * exact text, which is recorded as an approved draft and queued in one step; Delete reply asks for a
 * confirmation first. Every action is audited with the signed-in user (ADR 0009 §5); a viewer can't
 * publish or delete (§6). Every outcome, failures included, is stored on the publication and audited by the system.
 *
 * A publication is attempted at once; a temporary failure (`TRANSIENT`, `RATE_LIMITED`) queues it
 * again with the same idempotency key for [runDue], the retry job's entry point.
 */
@Service
class ReplyService(
    private val store: ReplyStore,
    private val syncStore: SyncStore,
    private val registry: ProviderRegistry,
    private val credentials: ProviderCredentials,
    private val policy: PublishPolicy,
    private val upserter: ProviderRecordUpserter,
    private val auditEvents: AuditEventRepository,
    private val props: RepliesProperties,
    private val json: ObjectMapper,
    private val tx: TransactionTemplate,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    // --- Screen ---------------------------------------------------------------------------

    /** The Replies card for [actor]: a viewer sees why every Publish button is off. */
    fun replies(filter: ReplyFilter = ReplyFilter.ALL, limit: Int = MAX_REVIEWS, actor: Actor? = null): RepliesView {
        val viewerReason = if (actor != null && !actor.canPublish) VIEWER_MESSAGE else null
        val rows = store.replyRows(filter.store, limit)
        val refusals = registry.codes.mapNotNull { code -> policy.refusal(code)?.let { code to it } }.toMap()
        return RepliesView(
            locations = store.locationRatings(),
            publishMode = policy.mode.value,
            publishRefusals = refusals,
            maxReplyBytes = MAX_REPLY_BYTES,
            counts = store.counts(),
            reviews = rows.map { row ->
                val liveReply = row.reply != null && row.reply.removedAt == null && row.replyStatus == ANSWERED
                val state = state(row, liveReply)
                ReviewReplyView(
                    review = row,
                    state = state,
                    needsReply = state.needsReply,
                    publishBlockedReason = viewerReason ?: refusals[row.providerCode] ?: blocked(row.providerCode, row.accountStatus, row.locationStatus, row.hasVoiceOfMerchant),
                    canDeleteReply = liveReply && row.replyPublishedHere,
                )
            },
            recentPublications = store.recentPublications(RECENT_PUBLICATIONS),
        )
    }

    /** Whether the Inbox has something to answer, for its dot in the menu. */
    fun anyToAnswer(): Boolean = store.anyToAnswer()

    private fun state(row: ReplyStore.ReplyRow, liveReply: Boolean): ReplyState {
        val last = row.latestPublication
        val recent = last != null && last.createdAt.isAfter(Instant.now().minus(Duration.ofDays(ReplyStore.FAILURE_DAYS)))
        return when {
            last?.status == "QUEUED" || last?.status == "IN_PROGRESS" -> ReplyState.PUBLISHING
            last?.status == "FAILED" && (!liveReply || recent) -> ReplyState.NOT_SENT
            !liveReply -> ReplyState.WAITING
            row.reply?.moderationState == "REJECTED" -> ReplyState.NOT_ACCEPTED
            row.replyPublishedHere -> ReplyState.PUBLISHED
            else -> ReplyState.ANSWERED
        }
    }

    // --- Publish, delete, cancel ------------------------------------------------------------

    /**
     * Publishes [text] to the review (ADR 0007): the one explicit action is pressing Publish next to
     * the text. In one transaction the text becomes an approved draft (any open draft of the review is
     * superseded) and a queued publication with the same body; the first attempt runs at once.
     */
    fun publishText(reviewId: UUID, text: String?, request: RequestInfo): PublishOutcome {
        val target = store.reviewTarget(reviewId) ?: return PublishOutcome(PublishOutcome.Status.NOT_FOUND, message = "Review not found")
        val body = text?.trim().orEmpty()
        val refuse = { status: PublishOutcome.Status, reason: String ->
            audit(target.organizationId, "reply.publish_requested", REVIEW, reviewId,
                mapOf("provider" to target.providerCode, "bytes" to bytes(body), "result" to "refused", "reason" to reason), request)
            PublishOutcome(status, message = reason)
        }
        if (request.actor?.canPublish == false) return refuse(PublishOutcome.Status.REFUSED, VIEWER_MESSAGE)
        invalidReason(body)?.let { return refuse(PublishOutcome.Status.INVALID, it) }
        refusal(target)?.let { return refuse(PublishOutcome.Status.REFUSED, it) }
        if (store.inFlight(reviewId) != null) return refuse(PublishOutcome.Status.CONFLICT, IN_PROGRESS_MESSAGE)

        val draftId = UUID.randomUUID()
        val id = UUID.randomUUID()
        try {
            tx.executeWithoutResult {
                store.supersedeOpenDrafts(reviewId)
                store.insertApprovedDraft(draftId, target.organizationId, reviewId, body, Instant.now(), request.actor?.userId)
                store.insertPublication(id, target.organizationId, draftId, reviewId, PUBLISH, body)
            }
        } catch (e: DuplicateKeyException) {
            return refuse(PublishOutcome.Status.CONFLICT, IN_PROGRESS_MESSAGE)
        }
        audit(target.organizationId, "reply.approved", DRAFT, draftId,
            mapOf("reviewId" to reviewId, "via" to "publish_button", "approvedBy" to (request.actor?.email ?: NO_ACTOR)), request)
        audit(target.organizationId, "reply.publish_requested", PUBLICATION, id,
            mapOf("draftId" to draftId, "reviewId" to reviewId, "provider" to target.providerCode,
                "bytes" to bytes(body), "idempotencyKey" to id.toString(), "result" to "queued"),
            request)
        return attempt(id)
    }

    /**
     * Deletes the review's reply at the provider. Only a reply this app published can be deleted:
     * a publication belongs to a draft (`response_publications.draft_id`), here the published one.
     */
    fun deleteReply(reviewId: UUID, request: RequestInfo): PublishOutcome {
        val target = store.reviewTarget(reviewId) ?: return PublishOutcome(PublishOutcome.Status.NOT_FOUND, message = "Review not found")
        val refuse = { status: PublishOutcome.Status, reason: String ->
            audit(target.organizationId, "reply.delete_requested", REVIEW, reviewId,
                mapOf("provider" to target.providerCode, "result" to "refused", "reason" to reason), request)
            PublishOutcome(status, message = reason)
        }
        if (request.actor?.canPublish == false) return refuse(PublishOutcome.Status.REFUSED, VIEWER_MESSAGE)
        if (target.replyStatus != ANSWERED) return refuse(PublishOutcome.Status.CONFLICT, "The review has no reply to delete")
        val published = store.publishedDraft(reviewId)
            ?: return refuse(PublishOutcome.Status.CONFLICT,
                "This reply was not published from this app, so it cannot be deleted here; publish a new reply to replace it, or delete it at the provider")
        refusal(target)?.let { return refuse(PublishOutcome.Status.REFUSED, it) }

        val id = UUID.randomUUID()
        try {
            tx.executeWithoutResult { store.insertPublication(id, target.organizationId, published.id, reviewId, DELETE, null) }
        } catch (e: DuplicateKeyException) {
            return refuse(PublishOutcome.Status.CONFLICT, IN_PROGRESS_MESSAGE)
        }
        audit(target.organizationId, "reply.delete_requested", PUBLICATION, id,
            mapOf("draftId" to published.id, "reviewId" to reviewId, "provider" to target.providerCode,
                "idempotencyKey" to id.toString(), "result" to "queued"),
            request)
        return attempt(id)
    }

    /** Stops a publication that waits for a retry. */
    fun cancel(publicationId: UUID, request: RequestInfo): PublishOutcome {
        val publication = store.publication(publicationId)
            ?: return PublishOutcome(PublishOutcome.Status.NOT_FOUND, message = "Publication not found")
        if (tx.execute { store.cancel(publicationId) } != true) {
            return PublishOutcome(PublishOutcome.Status.CONFLICT, publication,
                "Only a publication waiting for a retry can be cancelled; this one is ${publication.status.lowercase().replace('_', ' ')}")
        }
        audit(publication.organizationId, "${prefix(publication.kind)}_cancelled", PUBLICATION, publicationId,
            mapOf("reviewId" to publication.reviewId, "attempts" to publication.attemptCount), request)
        return PublishOutcome(PublishOutcome.Status.CANCELLED, store.publication(publicationId))
    }

    // --- Attempts and the retry job ----------------------------------------------------------

    /**
     * The retry job's tick: queue interrupted attempts again, then attempt every due publication.
     * Returns how many attempts ran. The claim makes two instances safe.
     */
    fun runDue(): Int {
        val retry = props.retry
        val interrupted = tx.execute { store.recoverInterrupted(retry.staleAfter.seconds, retry.maxAttempts) }.orEmpty()
        interrupted.forEach {
            log.warn("Publication {} was interrupted; now {}", it.id, it.status)
            systemAudit(it.organizationId, "${prefix(it.kind)}_failed", it.id,
                mapOf("attempt" to it.attemptCount, "errorCode" to "INTERRUPTED", "willRetry" to (it.status == QUEUED)))
        }
        return store.duePublicationIds(retry.batchSize).count {
            try {
                attempt(it).status != PublishOutcome.Status.CONFLICT
            } catch (e: RuntimeException) {
                // attempt() records provider failures itself; this is for a problem outside it (e.g. the database).
                log.error("Retrying publication {} failed", it, e)
                false
            }
        }
    }

    /** One attempt of a queued publication: claim, check, call the provider, record the outcome. */
    fun attempt(publicationId: UUID): PublishOutcome {
        if (tx.execute { store.claim(publicationId) } != true) {
            return PublishOutcome(PublishOutcome.Status.CONFLICT, store.publication(publicationId),
                "This publication is not due or is already being attempted")
        }
        val publication = store.publication(publicationId)!!
        val target = store.reviewTarget(publication.reviewId)!!
        val result = try {
            call(publication, target)
        } catch (e: Refused) {
            return failed(publication, target, e.code, e.message!!, retryable = false, retryAfter = null)
        } catch (e: ProviderException) {
            if (e.category == ProviderException.Category.AUTH_EXPIRED) {
                tx.executeWithoutResult { syncStore.updateAccountStatus(target.accountId, REAUTH_REQUIRED) }
            }
            val code = e.errorCode + (e.httpStatus?.let { " HTTP $it" } ?: "")
            return failed(publication, target, code, e.message ?: e.errorCode, e.category.retryable, e.retryAfter)
        } catch (e: RuntimeException) {
            log.error("Publication {} failed unexpectedly", publicationId, e)
            return failed(publication, target, "INTERNAL", e.message ?: e::class.simpleName ?: "error", retryable = false, retryAfter = null)
        }
        return try {
            succeeded(publication, target, result)
        } catch (e: RuntimeException) {
            notRecorded(publication, target, e)
        }
    }

    /** A check that fails an attempt without calling the provider. */
    private class Refused(val code: String, message: String) : RuntimeException(message)

    private fun call(publication: Publication, target: ReviewTarget): PublishResult? {
        policy.refusal(target.providerCode)?.let { throw Refused("PUBLISH_MODE", it) }
        if (target.accountStatus == DISCONNECTED) throw Refused("ACCOUNT_DISCONNECTED", "The account is disconnected")
        val provider = registry.find(target.providerCode)
            ?: throw Refused("PROVIDER_INACTIVE", "No provider is active for ${target.providerCode}")
        val publisher = provider as? ReplyPublisher
            ?: throw Refused("NOT_SUPPORTED", "${provider.displayName} cannot publish replies")
        // The same refresh-and-retry-once as a sync run (ADR 0006, section 3).
        return credentials.session(provider, target.accountId, target.externalAccountId, target.credentialRef).call { account ->
            val location = LocationContext(account, target.locationId, target.externalLocationId, target.locationResourceName)
            when (publication.kind) {
                PUBLISH -> publisher.publishReply(location, target.externalReviewId, publication.publishedBody!!, publication.idempotencyKey)
                else -> { publisher.deleteReply(location, target.externalReviewId, publication.idempotencyKey); null }
            }
        }
    }

    private fun succeeded(publication: Publication, target: ReviewTarget, result: PublishResult?): PublishOutcome {
        val now = Instant.now()
        tx.executeWithoutResult {
            if (publication.kind == PUBLISH) {
                result!!
                store.succeed(publication.id, result.externalReplyId, result.publishedAt)
                store.markDraftPublished(publication.draftId, publication.reviewId)
                store.setReplyStatus(publication.reviewId, ANSWERED)
                // The reply as the provider now holds it; the next sync confirms it under the same ID.
                upserter.upsertInteraction(
                    InteractionData(
                        target.organizationId, target.locationId, target.providerCode, result.externalReplyId, OWNER_REPLY,
                        target.externalReviewId, "OWNER", null, publication.publishedBody, result.publishedAt, null,
                        result.moderationState, null,
                    ),
                )
            } else {
                store.succeed(publication.id, null, now)
                store.markOwnerRepliesRemoved(publication.reviewId)
                store.supersedePublishedDrafts(publication.reviewId)
                store.setReplyStatus(publication.reviewId, UNANSWERED)
            }
        }
        val action = if (publication.kind == PUBLISH) "reply.published" else "reply.deleted"
        systemAudit(target.organizationId, action, publication.id,
            mapOf("reviewId" to publication.reviewId, "draftId" to publication.draftId, "attempt" to publication.attemptCount,
                "externalReplyId" to result?.externalReplyId, "moderationState" to result?.moderationState))
        return PublishOutcome(PublishOutcome.Status.SUCCEEDED, store.publication(publication.id))
    }

    /**
     * The provider did it, but the outcome could not be saved here: never a failure. The publication
     * stays IN_PROGRESS, so [runDue] finds it as interrupted and repeats it with the same key, which
     * changes nothing at the provider.
     */
    private fun notRecorded(publication: Publication, target: ReviewTarget, e: RuntimeException): PublishOutcome {
        log.error("Publication {} reached the provider, but recording it failed", publication.id, e)
        systemAudit(target.organizationId, "${prefix(publication.kind)}_failed", publication.id,
            mapOf("reviewId" to publication.reviewId, "attempt" to publication.attemptCount, "errorCode" to "NOT_RECORDED",
                "message" to (e.message ?: e::class.simpleName), "willRetry" to true))
        val checkedAt = Instant.now().plus(props.retry.staleAfter)
        return PublishOutcome(PublishOutcome.Status.RETRYING, publication.copy(nextAttemptAt = checkedAt), NOT_RECORDED_MESSAGE)
    }

    private fun failed(
        publication: Publication, target: ReviewTarget, code: String, message: String, retryable: Boolean, retryAfter: Duration?,
    ): PublishOutcome {
        val retry = retryable && publication.attemptCount < props.retry.maxAttempts
        val retryAt = if (retry) Instant.now().plus(retryAfter ?: delay(publication.attemptCount)) else null
        val recorded = tx.execute {
            if (retryAt != null) store.requeue(publication.id, code, message, retryAt) else store.fail(publication.id, code, message)
        } == true
        if (!recorded) log.error("Could not record the outcome of publication {}: {} {}", publication.id, code, message)
        else log.warn("Publication {} attempt {} failed: {} {}", publication.id, publication.attemptCount, code, message)
        systemAudit(target.organizationId, "${prefix(publication.kind)}_failed", publication.id,
            mapOf("reviewId" to publication.reviewId, "attempt" to publication.attemptCount, "errorCode" to code,
                "message" to message, "willRetry" to retry, "nextAttemptAt" to retryAt?.toString()))
        return PublishOutcome(if (retry) PublishOutcome.Status.RETRYING else PublishOutcome.Status.FAILED, store.publication(publication.id), message)
    }

    /** 30 s, 1 min, 2 min … after the 1st, 2nd, 3rd failure, up to the maximum. */
    private fun delay(failures: Int): Duration {
        val retry = props.retry
        val factor = 1L shl (failures - 1).coerceIn(0, 20)
        return if (retry.baseDelay.seconds > retry.maxDelay.seconds / factor) retry.maxDelay
        else minOf(retry.baseDelay.multipliedBy(factor), retry.maxDelay)
    }

    // --- Helpers --------------------------------------------------------------------------

    /** Why a reply cannot go to this review's provider now, or null. */
    private fun refusal(target: ReviewTarget): String? =
        policy.refusal(target.providerCode)
            ?: blocked(target.providerCode, target.accountStatus, target.locationStatus, target.hasVoiceOfMerchant)

    private fun blocked(providerCode: String, accountStatus: String, locationStatus: String, hasVoiceOfMerchant: Boolean): String? = when {
        registry.publisher(providerCode) == null -> "No active provider can publish to $providerCode"
        accountStatus == DISCONNECTED -> "The account is disconnected; connect it again first"
        accountStatus == REAUTH_REQUIRED -> "The account needs to be reconnected first"
        locationStatus != "ACTIVE" -> "The location is ${locationStatus.lowercase().replace('_', ' ')}"
        !hasVoiceOfMerchant -> "The location is not verified at the provider, so replies are not allowed"
        else -> null
    }

    private fun invalidReason(body: String): String? {
        val size = bytes(body)
        return when {
            body.isEmpty() -> "The reply is empty"
            size > MAX_REPLY_BYTES -> "The reply is $size bytes of UTF-8; at most $MAX_REPLY_BYTES are allowed (Korean text takes 3 bytes per character)"
            else -> null
        }
    }

    private fun bytes(text: String) = text.toByteArray(Charsets.UTF_8).size

    private fun prefix(kind: String) = if (kind == DELETE) "reply.delete" else "reply.publish"

    private fun audit(organizationId: UUID, action: String, entityType: String, entityId: UUID, details: Map<String, Any?>, request: RequestInfo) {
        auditEvents.save(userEvent(organizationId, request, action, entityType, entityId,
            json.writeValueAsString(details + ("at" to Instant.now().toString()))))
    }

    /** Outcomes are the system's: they happen at once or later in the retry job. */
    private fun systemAudit(organizationId: UUID, action: String, publicationId: UUID, details: Map<String, Any?>) {
        try {
            auditEvents.save(AuditEvent.bySystem(organizationId, action, PUBLICATION, publicationId,
                json.writeValueAsString(details + ("at" to Instant.now().toString()))))
        } catch (e: RuntimeException) {
            log.error("Could not audit {} for publication {}", action, publicationId, e)
        }
    }

    companion object {
        /** Google's limit for a reply, in bytes of UTF-8 (ADR 0006, section 1); applied to every provider. */
        const val MAX_REPLY_BYTES = 4096
        private const val MAX_REVIEWS = 30
        private const val RECENT_PUBLICATIONS = 10
        private const val DRAFT = "response_draft"
        private const val PUBLICATION = "response_publication"
        private const val REVIEW = "review"
        const val VIEWER_MESSAGE = "Viewers can't publish replies"
        private const val IN_PROGRESS_MESSAGE = "Another reply action for this review is still in progress"
        private const val NOT_RECORDED_MESSAGE = "The provider accepted it, but saving that here failed"
        private const val ANSWERED = "ANSWERED"
        private const val UNANSWERED = "UNANSWERED"
        private const val PUBLISH = "PUBLISH"
        private const val DELETE = "DELETE"
        private const val QUEUED = "QUEUED"
        private const val OWNER_REPLY = "OWNER_REPLY"
        private const val DISCONNECTED = "DISCONNECTED"
        private const val REAUTH_REQUIRED = "REAUTH_REQUIRED"
    }
}
