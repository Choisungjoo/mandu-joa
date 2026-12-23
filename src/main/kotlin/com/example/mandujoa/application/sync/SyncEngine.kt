package com.example.mandujoa.application.sync

import com.example.mandujoa.application.credentials.ProviderCredentials
import com.example.mandujoa.config.PollingProperties
import com.example.mandujoa.persistence.review.ProviderRecordUpserter
import com.example.mandujoa.persistence.review.ProviderRecordUpserter.InteractionData
import com.example.mandujoa.persistence.review.ProviderRecordUpserter.LocationData
import com.example.mandujoa.persistence.review.ProviderRecordUpserter.ReviewData
import com.example.mandujoa.persistence.review.Review
import com.example.mandujoa.persistence.sync.SyncStore
import com.example.mandujoa.persistence.sync.SyncStore.Context
import com.example.mandujoa.persistence.sync.SyncStore.Counts
import com.example.mandujoa.provider.AccountContext
import com.example.mandujoa.provider.ProviderInteractionType
import com.example.mandujoa.provider.ProviderAuthorType
import com.example.mandujoa.provider.ConnectionStatus
import com.example.mandujoa.provider.InteractionSource
import com.example.mandujoa.provider.LocationContext
import com.example.mandujoa.provider.LocationSource
import com.example.mandujoa.provider.ProviderException
import com.example.mandujoa.provider.ProviderException.Category
import com.example.mandujoa.provider.ProviderIntegration
import com.example.mandujoa.provider.ProviderInteraction
import com.example.mandujoa.provider.ProviderLocation
import com.example.mandujoa.provider.ProviderReview
import com.example.mandujoa.provider.ReviewSource
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.net.InetAddress
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** A value that is either a [Left] or a [Right]. */
sealed interface Either<out L, out R> {
    data class Left<L>(val value: L) : Either<L, Nothing>
    data class Right<R>(val value: R) : Either<Nothing, R>

    fun <T> fold(left: (L) -> T, right: (R) -> T): T = when (this) {
        is Left -> left(value)
        is Right -> right(value)
    }
}

/** What started a run; stored in `sync_runs.trigger_type`. */
enum class SyncTrigger { SCHEDULED, MANUAL, WEBHOOK }

/** Outcome of [SyncEngine.sync]. [runId] is null when no run was started. */
data class SyncResult(val status: Status, val runId: UUID? = null, val counts: Counts = Counts(), val error: String? = null) {
    enum class Status {
        SUCCEEDED, PARTIAL, FAILED,
        /** The connection is already syncing (or, for a scheduled run, the configuration is no longer due). */
        ALREADY_RUNNING,
        NOT_FOUND,
        /** The account is disconnected; it has to be reconnected first. */
        DISCONNECTED,
    }
}

/** A lease held for one run; pass it to [SyncEngine.execute]. */
class ClaimedRun internal constructor(internal val context: Context, internal val owner: String, internal val trigger: SyncTrigger) {
    val configurationId: UUID get() = context.configurationId
    val organizationId: UUID get() = context.organizationId
}

/**
 * Runs one configuration (ADR 0005, section 2). Entry point for scheduled, manual and future
 * webhook syncs: claim the lease, check the connection, fetch page by page (commit per page,
 * renewing the lease), then record success or failure with backoff. Every failure is written to
 * `sync_errors` and the run continues to be visible in `sync_runs`; nothing is only logged.
 */
@Service
class SyncEngine(
    private val store: SyncStore,
    private val registry: ProviderRegistry,
    private val upserter: ProviderRecordUpserter,
    private val credentials: ProviderCredentials,
    private val props: PollingProperties,
    private val tx: TransactionTemplate,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val backoff = Backoff(props.maxBackoff)
    private val instance = runCatching { InetAddress.getLocalHost().hostName }.getOrDefault("app").take(40)

    /** Thrown inside a page transaction when another run has taken the lease over. */
    private class LeaseLost : RuntimeException("The lease was taken over by another run")

    /** Mutable progress of one run, so the failure path knows how far it got. */
    private class Progress {
        var runId: UUID? = null
        var counts = Counts()
        var pagesStored = 0
        var pageToken: String? = null
        var highWatermark: Instant? = null

        fun seen(at: Instant?) {
            if (at != null && (highWatermark == null || at.isAfter(highWatermark))) highWatermark = at
        }
    }

    /** Claims and runs in one go (scheduled and test use). */
    fun sync(configurationId: UUID, trigger: SyncTrigger): SyncResult =
        claim(configurationId, trigger).fold({ execute(it) }, { it })

    /**
     * Claims the lease for one run. Returns the claim, or the reason no run can start. A manual
     * request claims first, so it can answer "already running" at once, then runs in the background.
     */
    fun claim(configurationId: UUID, trigger: SyncTrigger): Either<ClaimedRun, SyncResult> {
        val context = store.context(configurationId) ?: return Either.Right(SyncResult(SyncResult.Status.NOT_FOUND))
        if (context.accountStatus == DISCONNECTED) return Either.Right(SyncResult(SyncResult.Status.DISCONNECTED))
        val owner = "$instance:${UUID.randomUUID()}"
        val claimed = tx.execute {
            store.claim(configurationId, owner, props.leaseSeconds, requireDue = trigger == SyncTrigger.SCHEDULED)
        } == true
        return if (claimed) Either.Left(ClaimedRun(context, owner, trigger))
        else Either.Right(SyncResult(SyncResult.Status.ALREADY_RUNNING))
    }

    /** Gives a claim back without running it (for example when the background queue is full). */
    fun abandon(claimed: ClaimedRun) {
        tx.executeWithoutResult { store.release(claimed.configurationId, claimed.owner) }
    }

    /** Runs a claimed configuration to the end; every outcome is recorded. */
    fun execute(claimed: ClaimedRun): SyncResult {
        val progress = Progress()
        return try {
            run(claimed.context, claimed.trigger, claimed.owner, progress)
        } catch (e: Exception) {
            fail(claimed.context, claimed.owner, progress, e)
        }
    }

    private fun run(context: Context, trigger: SyncTrigger, owner: String, progress: Progress): SyncResult {
        val cursor = tx.execute { store.cursor(context.configurationId) }!!
        progress.pageToken = cursor.pageToken
        progress.runId = tx.execute {
            val interrupted = store.closeInterruptedRuns(context)
            if (interrupted > 0) log.warn("Sync {}: closed {} earlier run(s) that never finished", context.configurationId, interrupted)
            store.startRun(context, trigger.name, cursor.pageToken)
        }

        val provider = registry.find(context.providerCode)
            ?: throw ProviderException(Category.PERMANENT, "No provider is active for ${context.providerCode} (check app.provider.mode)")
        // Refreshes an expiring OAuth token first; an AUTH_EXPIRED call is refreshed and retried once.
        val session = credentials.session(provider, context.accountId, context.externalAccountId, context.credentialRef)
        checkConnection(provider, session, context)

        // Locations are always listed in full; reviews and interactions use the watermark minus an overlap.
        val updatedSince = if (context.resourceType == LOCATIONS) null
        else cursor.highWatermark?.minusSeconds(props.overlapSeconds)

        do {
            val pageToken = progress.pageToken
            val askedAt = store.now()
            val page = session.call { account ->
                when (context.resourceType) {
                    LOCATIONS -> (provider as LocationSource).listLocations(account, pageToken)
                    REVIEWS -> capability<ReviewSource>(provider, context)
                        .listReviews(location(account, context), pageToken, updatedSince)
                    INTERACTIONS -> capability<InteractionSource>(provider, context)
                        .listInteractions(location(account, context), pageToken, updatedSince)
                    else -> throw ProviderException(Category.PERMANENT, "Unknown resource type ${context.resourceType}")
                }
            }
            tx.executeWithoutResult {
                if (!store.renew(context.configurationId, owner, props.leaseSeconds)) throw LeaseLost()
                // A reply published or deleted here while this page was on its way is newer than the page.
                val changedHere = if (context.resourceType != REVIEWS) emptyMap()
                else store.repliesChangedSince(context.locationId!!, askedAt)
                val stored = page.items.fold(Counts()) { counts, item -> counts + store(provider, context, item, progress, changedHere) }
                // Every reviews page carries the location's own figures; the latest one wins (ADR 0008).
                if (context.resourceType == REVIEWS) page.reviewSummary?.let { store.saveReviewSummary(context.locationId!!, it.averageRating, it.totalReviewCount) }
                store.savePageToken(context.configurationId, page.nextPageToken)
                progress.counts += stored
            }
            progress.pagesStored++
            progress.pageToken = page.nextPageToken
        } while (page.nextPageToken != null)

        tx.executeWithoutResult {
            store.finishRun(progress.runId!!, SyncResult.Status.SUCCEEDED.name, progress.counts, null)
            store.completeSuccess(context.configurationId, context.accountId, owner, progress.highWatermark)
        }
        log.debug("Sync {} {} succeeded: {}", context.resourceType, context.configurationId, progress.counts)
        return SyncResult(SyncResult.Status.SUCCEEDED, progress.runId, progress.counts)
    }

    /** Checks the connection first and stores the result; anything but ACTIVE stops the run. */
    private fun checkConnection(provider: ProviderIntegration, session: ProviderCredentials.Session, context: Context) {
        val status = session.call { account ->
            provider.checkConnection(account).also {
                if (it.state == ConnectionStatus.State.REAUTH_REQUIRED) {
                    throw ProviderException(Category.AUTH_EXPIRED, it.message ?: "The connection needs to be re-authorised")
                }
            }
        }
        tx.executeWithoutResult { store.updateAccountStatus(context.accountId, status.state.name) }
        if (status.state == ConnectionStatus.State.ERROR) {
            throw ProviderException(Category.TRANSIENT, status.message ?: "The connection check failed")
        }
    }

    /** [changedHere]: replies this app changed after the page was requested; their stored state stays. */
    private fun store(
        provider: ProviderIntegration, context: Context, item: Any, progress: Progress, changedHere: Map<String, String>,
    ): Counts {
        val result = when (item) {
            is ProviderLocation -> {
                val result = upserter.upsertLocation(
                    LocationData(
                        context.organizationId, context.accountId, context.providerCode, item.type.name,
                        item.externalLocationId, item.externalResourceName, item.externalPlaceId,
                        item.name, item.address, item.phone, item.websiteUrl, item.rawPayloadJson,
                        item.reviewsAvailable, if (item.reviewsAvailable) null else item.unavailableReason,
                    ),
                )
                // Discovery: each location gets its own configurations, created once. Review syncing
                // follows verification: off while the provider says reviews are unavailable.
                val interval = props.defaultInterval.seconds
                if (provider is ReviewSource) {
                    if (item.reviewsAvailable) {
                        store.ensureLocationConfiguration(context.organizationId, context.accountId, result.id(), REVIEWS, interval)
                        store.setLocationConfigurationEnabled(result.id(), REVIEWS, true)
                    } else {
                        store.setLocationConfigurationEnabled(result.id(), REVIEWS, false)
                    }
                }
                if (provider is InteractionSource) {
                    store.ensureLocationConfiguration(context.organizationId, context.accountId, result.id(), INTERACTIONS, interval)
                }
                result
            }
            is ProviderReview -> {
                progress.seen(item.updatedAt ?: item.createdAt)
                val keptStatus = changedHere[item.externalReviewId]?.let(Review.ReplyStatus::valueOf)
                val status = if (item.answered || item.ownerReply != null) Review.ReplyStatus.ANSWERED else Review.ReplyStatus.UNANSWERED
                upserter.upsertReview(
                    ReviewData(
                        context.organizationId, context.locationId, context.providerCode,
                        item.externalReviewId, item.externalResourceName,
                        item.reviewerDisplayName, item.reviewerProfilePhotoUrl, item.reviewerAnonymous,
                        item.starRating?.toShort(), item.comment, item.languageCode,
                        item.createdAt, item.updatedAt,
                        keptStatus ?: status, item.rawPayloadJson,
                    ),
                ).also {
                    if (keptStatus == null && (provider as? ReviewSource)?.repliesEmbedded == true) storeEmbeddedReply(context, item)
                }
            }
            is ProviderInteraction -> {
                progress.seen(item.updatedAt ?: item.occurredAt)
                upserter.upsertInteraction(
                    InteractionData(
                        context.organizationId, context.locationId, context.providerCode,
                        item.externalInteractionId, item.type.name, item.externalReviewId,
                        item.authorType.name, item.authorDisplayName, item.body, item.occurredAt, item.rawPayloadJson,
                        null, null,
                    ),
                )
            }
            else -> throw IllegalArgumentException("Unexpected provider record ${item::class.simpleName}")
        }
        return if (result.inserted()) Counts(fetched = 1, created = 1) else Counts(fetched = 1, updated = 1)
    }

    /**
     * The reply inside a review becomes its `OWNER_REPLY` interaction, `<review name>/reply` (V3
     * convention); a review that arrives without one marks a stored reply as removed (ADR 0006).
     */
    private fun storeEmbeddedReply(context: Context, review: ProviderReview) {
        val replyId = "${review.externalResourceName ?: review.externalReviewId}/reply"
        val reply = review.ownerReply
        if (reply == null) {
            store.markOwnerReplyRemoved(context.locationId!!, replyId)
            return
        }
        upserter.upsertInteraction(
            InteractionData(
                context.organizationId, context.locationId, context.providerCode,
                replyId, ProviderInteractionType.OWNER_REPLY.name, review.externalReviewId,
                ProviderAuthorType.OWNER.name, null, reply.text, reply.updatedAt, null,
                reply.moderationState, reply.policyViolation,
            ),
        )
    }

    /**
     * Records a failure: one `sync_errors` row, the run as FAILED or PARTIAL, the category's
     * reaction, then backoff. Pages already stored stay; the saved page token resumes the next run,
     * unless the provider refused it.
     */
    private fun fail(context: Context, owner: String, progress: Progress, e: Exception): SyncResult {
        val providerError = e as? ProviderException
        val category = providerError?.category
        val status = if (progress.pagesStored > 0 || e is LeaseLost) SyncResult.Status.PARTIAL else SyncResult.Status.FAILED
        val message = e.message ?: e::class.simpleName ?: "error"
        val errorCode = when {
            e is LeaseLost -> "LEASE_LOST"
            providerError != null -> providerError.errorCode
            else -> "INTERNAL"
        }
        if (providerError == null && e !is LeaseLost) log.error("Sync {} failed unexpectedly", context.configurationId, e)
        else log.warn("Sync {} {} failed: {} {}", context.resourceType, context.configurationId, errorCode, message)

        try {
            tx.executeWithoutResult {
                // Refused before the first page: the saved page token may have expired. Without it the next
                // run lists from the start; with it, every later run would fail the same way.
                if (category == Category.PERMANENT && progress.pagesStored == 0 && progress.pageToken != null) {
                    store.savePageToken(context.configurationId, null)
                    progress.pageToken = null
                }
                store.recordError(
                    context, progress.runId, errorCode, providerError?.httpStatus, message,
                    retryable = category?.retryable ?: (e !is LeaseLost),
                )
                progress.runId?.let { store.finishRun(it, status.name, progress.counts, progress.pageToken) }
                when (category) {
                    Category.AUTH_EXPIRED -> store.updateAccountStatus(context.accountId, ConnectionStatus.State.REAUTH_REQUIRED.name)
                    Category.NOT_FOUND -> context.locationId?.let(store::markLocationRemoved)
                    else -> Unit
                }
                // A lost lease belongs to the other run now: leave the configuration to it.
                if (e !is LeaseLost) {
                    val failures = context.consecutiveFailures + 1
                    val retryAfter = providerError?.retryAfter
                    val delay = if (category == Category.RATE_LIMITED && retryAfter != null) retryAfter
                    else backoff.delay(Duration.ofSeconds(context.intervalSeconds.toLong()), failures)
                    store.completeFailure(context.configurationId, owner, failures, delay.toMillis() / 1000.0)
                }
            }
        } catch (recording: Exception) {
            log.error("Could not record the failure of sync {}", context.configurationId, recording)
            runCatching { tx.executeWithoutResult { store.release(context.configurationId, owner) } }
        }
        return SyncResult(status, progress.runId, progress.counts, message)
    }

    private inline fun <reified T> capability(provider: ProviderIntegration, context: Context): T =
        provider as? T ?: throw ProviderException(
            Category.PERMANENT, "Provider ${provider.code} does not support ${context.resourceType}",
        )

    private fun location(account: AccountContext, context: Context) = LocationContext(
        account, context.locationId!!, context.externalLocationId!!, context.externalResourceName,
    )

    private companion object {
        const val DISCONNECTED = "DISCONNECTED"
        const val LOCATIONS = "LOCATIONS"
        const val REVIEWS = "REVIEWS"
        const val INTERACTIONS = "INTERACTIONS"
    }
}
