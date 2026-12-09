package com.example.mandujoa.provider

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.util.UUID

/**
 * One page of provider results. A null [nextPageToken] means this is the last page.
 * [reviewSummary] is set only by [ReviewSource.listReviews], when the provider sends one (ADR 0008).
 */
data class Page<T>(val items: List<T>, val nextPageToken: String?, val reviewSummary: ReviewSummary? = null) {
    init {
        require(nextPageToken == null || nextPageToken.isNotBlank()) { "nextPageToken must be null or non-blank" }
    }

    val isLast: Boolean get() = nextPageToken == null
}

/**
 * A location's average rating and total review count, as the provider itself reports them for the
 * whole location (ADR 0008). Never computed from stored reviews: those are only a part of them.
 */
data class ReviewSummary(val averageRating: BigDecimal?, val totalReviewCount: Int?) {
    init {
        require(averageRating == null || (averageRating >= BigDecimal.ZERO && averageRating <= FIVE)) {
            "averageRating must be 0 to 5, was $averageRating"
        }
        require(totalReviewCount == null || totalReviewCount >= 0) { "totalReviewCount must not be negative, was $totalReviewCount" }
    }

    val isEmpty: Boolean get() = averageRating == null && totalReviewCount == null

    companion object {
        private val FIVE = BigDecimal(5)

        /** Keeps the provider's value, rounded to the two decimals the database stores. */
        fun of(averageRating: Double?, totalReviewCount: Int?) = ReviewSummary(
            averageRating?.let { BigDecimal.valueOf(it).setScale(2, RoundingMode.HALF_UP) },
            totalReviewCount,
        )
    }
}

/** Resolved secrets for one account. Never logged: [toString] hides the values. */
class Credentials(private val values: Map<String, String>) {
    operator fun get(key: String): String? = values[key]
    override fun toString(): String = "Credentials(keys=${values.keys})"

    companion object {
        val NONE = Credentials(emptyMap())

        /** Key of an OAuth access token, for providers that use one (ADR 0006). */
        const val ACCESS_TOKEN = "access_token"
    }
}

/** The account a call is made for. Built by the application layer from `connected_accounts`. */
data class AccountContext(
    val accountId: UUID,
    val providerCode: String,
    val externalAccountId: String,
    val credentials: Credentials,
)

/** The location a call is made for. Built by the application layer from `business_locations`. */
data class LocationContext(
    val account: AccountContext,
    val locationId: UUID,
    val externalLocationId: String,
    val externalResourceName: String?,
)

/** Result of [ProviderIntegration.checkConnection]; [state] maps to `connected_accounts.status`. */
data class ConnectionStatus(val state: State, val message: String? = null) {
    enum class State { ACTIVE, REAUTH_REQUIRED, ERROR }

    companion object {
        val OK = ConnectionStatus(State.ACTIVE)
    }
}

enum class ProviderLocationType { LOCATION, PAGE }

data class ProviderLocation(
    val externalLocationId: String,
    val type: ProviderLocationType = ProviderLocationType.LOCATION,
    val externalResourceName: String? = null,
    val externalPlaceId: String? = null,
    val name: String? = null,
    val address: String? = null,
    val phone: String? = null,
    val websiteUrl: String? = null,
    /** The provider's raw JSON, kept for debugging and later re-mapping. */
    val rawPayloadJson: String? = null,
    /**
     * Whether reviews can be read and answered here (Google: the location is verified, i.e. has
     * Voice of Merchant). Discovery creates or re-enables review syncing only when true (ADR 0006).
     */
    val reviewsAvailable: Boolean = true,
    /** Why reviews are unavailable, as the provider names it (e.g. `verify`); null when available. */
    val unavailableReason: String? = null,
) {
    init {
        requireExternalId("externalLocationId", externalLocationId)
    }
}

/** An account the signed-in user can reach, found right after OAuth (ADR 0006, section 4). */
data class ProviderAccount(
    val externalAccountId: String,
    val name: String? = null,
    val type: String? = null,
    val role: String? = null,
    val verificationState: String? = null,
) {
    init {
        requireExternalId("externalAccountId", externalAccountId)
    }
}

/**
 * The business's reply, delivered inside the review (Google's `reviewReply`, ADR 0006 section 1).
 * [moderationState] is the provider's review of our reply (`PENDING`, `APPROVED`, `REJECTED`);
 * [policyViolation] says why it was rejected.
 */
data class ProviderOwnerReply(
    val text: String,
    val updatedAt: Instant? = null,
    val moderationState: String? = null,
    val policyViolation: String? = null,
)

data class ProviderReview(
    val externalReviewId: String,
    val externalResourceName: String? = null,
    val reviewerDisplayName: String? = null,
    val reviewerProfilePhotoUrl: String? = null,
    val reviewerAnonymous: Boolean = false,
    /** 1 to 5, or null when the provider has no rating. */
    val starRating: Int? = null,
    val comment: String? = null,
    val languageCode: String? = null,
    val createdAt: Instant? = null,
    /** Drives incremental sync: the engine's high watermark is the latest value seen. */
    val updatedAt: Instant? = null,
    /** True when the business has already replied at the provider. */
    val answered: Boolean = false,
    val rawPayloadJson: String? = null,
    /** Set only by providers whose reviews carry the reply ([ReviewSource.repliesEmbedded]). */
    val ownerReply: ProviderOwnerReply? = null,
) {
    init {
        requireExternalId("externalReviewId", externalReviewId)
        require(starRating == null || starRating in 1..5) { "starRating must be 1 to 5, was $starRating" }
    }
}

enum class ProviderInteractionType { OWNER_REPLY, CUSTOMER_COMMENT, QUESTION, ANSWER, REACTION }

enum class ProviderAuthorType { OWNER, CUSTOMER, PROVIDER, UNKNOWN }

data class ProviderInteraction(
    val externalInteractionId: String,
    val type: ProviderInteractionType,
    /** The review this interaction belongs to, if any. */
    val externalReviewId: String? = null,
    val authorType: ProviderAuthorType = ProviderAuthorType.UNKNOWN,
    val authorDisplayName: String? = null,
    val body: String? = null,
    val occurredAt: Instant? = null,
    val updatedAt: Instant? = null,
    val rawPayloadJson: String? = null,
) {
    init {
        requireExternalId("externalInteractionId", externalInteractionId)
        require(externalReviewId == null || externalReviewId.isNotBlank()) { "externalReviewId must be null or non-blank" }
    }
}

/** [moderationState] is set when the provider reviews replies before showing them (Google: `PENDING`). */
data class PublishResult(val externalReplyId: String, val publishedAt: Instant, val moderationState: String? = null) {
    init {
        requireExternalId("externalReplyId", externalReplyId)
    }
}

/** Every record needs a stable, non-blank provider ID: deduplication depends on it (ADR 0005). */
private fun requireExternalId(field: String, value: String) {
    require(value.isNotBlank()) { "$field must not be blank" }
}
