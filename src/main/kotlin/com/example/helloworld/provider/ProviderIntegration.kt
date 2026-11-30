package com.example.helloworld.provider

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
    /** [updatedSince] null means an initial sync: return everything. */
    fun listReviews(location: LocationContext, pageToken: String?, updatedSince: Instant?): Page<ProviderReview>
}

/** Optional: interactions (replies, comments, questions) and their updates. */
interface InteractionSource {
    /** [updatedSince] null means an initial sync: return everything. */
    fun listInteractions(location: LocationContext, pageToken: String?, updatedSince: Instant?): Page<ProviderInteraction>
}

/**
 * Optional: publishes an approved reply. Not wired into the engine in Ticket 3: only a future
 * `response_publications` flow calls it, after a person approves the draft (CLAUDE.md).
 */
interface ReplyPublisher {
    fun publishReply(location: LocationContext, externalReviewId: String, text: String, idempotencyKey: String): PublishResult
}
