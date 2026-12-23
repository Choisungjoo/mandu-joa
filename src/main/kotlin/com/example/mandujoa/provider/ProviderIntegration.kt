package com.example.mandujoa.provider

import java.time.Instant

/*
 * Provider integration contract (ADR 0005, section 1).
 *
 * Each provider is one Spring bean that implements ProviderIntegration and LocationSource,
 * plus only the capabilities it supports. Providers return plain data and never touch the
 * database: the application layer maps their records and writes them through
 * ProviderRecordUpserter, which keeps deduplication on provider IDs in one place.
 */

/** Required: who the provider is, and whether an account can still be reached. */
interface ProviderIntegration {
    /** Matches `integration_providers.code`, e.g. `MOCK` or `GOOGLE_BUSINESS_PROFILE`. */
    val code: String
    val displayName: String

    /** Verifies the account's credentials and reachability. Called at the start of every run. */
    fun checkConnection(account: AccountContext): ConnectionStatus
}

/** Required: account and location discovery. */
interface LocationSource {
    fun listLocations(account: AccountContext, pageToken: String?): Page<ProviderLocation>
}

/** Optional: reviews, including ones updated since a point in time. */
interface ReviewSource {
    /**
     * True when each review carries the business's reply ([ProviderReview.ownerReply]) instead of
     * an [InteractionSource] delivering it. Only then does a review without a reply mean the reply
     * was removed at the provider (ADR 0006, section 1).
     */
    val repliesEmbedded: Boolean get() = false

    /** [updatedSince] null means an initial sync: return everything. */
    fun listReviews(location: LocationContext, pageToken: String?, updatedSince: Instant?): Page<ProviderReview>
}

/** Optional: interactions (replies, comments, questions) and their updates. */
interface InteractionSource {
    /** [updatedSince] null means an initial sync: return everything. */
    fun listInteractions(location: LocationContext, pageToken: String?, updatedSince: Instant?): Page<ProviderInteraction>
}

/**
 * Optional: publishes and deletes the business's reply. The polling engine never calls it; only the
 * reply flow (`ReplyService`) does, after a person pressed Publish or Delete (ADR 0007, CLAUDE.md).
 */
interface ReplyPublisher {
    /** Creates or replaces the business's reply to a review. */
    fun publishReply(location: LocationContext, externalReviewId: String, text: String, idempotencyKey: String): PublishResult

    /** Removes the business's reply. A reply that is already gone counts as removed. */
    fun deleteReply(location: LocationContext, externalReviewId: String, idempotencyKey: String)
}

/**
 * Optional: lists the accounts an OAuth grant can reach, before any `connected_accounts` row
 * exists (ADR 0006, section 4). Takes the access token directly for that reason.
 */
interface AccountDiscovery {
    fun listAccounts(accessToken: String, pageToken: String?): Page<ProviderAccount>
}
