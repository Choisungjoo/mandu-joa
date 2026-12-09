package com.example.mandujoa.provider.google

import com.example.mandujoa.config.GoogleProperties
import com.example.mandujoa.provider.AccountContext
import com.example.mandujoa.provider.AccountDiscovery
import com.example.mandujoa.provider.ConnectionStatus
import com.example.mandujoa.provider.Credentials
import com.example.mandujoa.provider.LocationContext
import com.example.mandujoa.provider.LocationSource
import com.example.mandujoa.provider.OAuthConsent
import com.example.mandujoa.provider.OAuthTokenSource
import com.example.mandujoa.provider.Page
import com.example.mandujoa.provider.ReviewSummary
import com.example.mandujoa.provider.ProviderAccount
import com.example.mandujoa.provider.ProviderException
import com.example.mandujoa.provider.ProviderException.Category
import com.example.mandujoa.provider.ProviderIntegration
import com.example.mandujoa.provider.ProviderLocation
import com.example.mandujoa.provider.ProviderOwnerReply
import com.example.mandujoa.provider.ProviderReview
import com.example.mandujoa.provider.PublishResult
import com.example.mandujoa.provider.ReplyPublisher
import com.example.mandujoa.provider.ReviewSource
import com.example.mandujoa.provider.TokenSet
import com.example.mandujoa.provider.google.GoogleHttp.Companion.query
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.stereotype.Component
import java.time.Instant
import java.time.format.DateTimeParseException

/**
 * Google Business Profile over its official REST APIs (ADR 0006, sections 1 and 2). Plain HTTP and
 * JSON, no database access. Registered only when `app.google.enabled=true`.
 *
 * - `connected_accounts.external_account_id` is the account's resource name, `accounts/{id}`.
 * - A location's `external_location_id` is its Business Information name, `locations/{id}`; its
 *   `external_resource_name` is the v4 name `accounts/{id}/locations/{id}` that reviews use.
 * - Replies arrive inside reviews ([repliesEmbedded]), so this provider has no `InteractionSource`.
 */
@Component
@ConditionalOnProperty(prefix = "app.google", name = ["enabled"], havingValue = "true")
class GoogleBusinessProfileProvider(
    private val settings: GoogleProperties,
    private val json: ObjectMapper,
) : ProviderIntegration, AccountDiscovery, LocationSource, ReviewSource, ReplyPublisher, OAuthTokenSource, OAuthConsent {

    private val http = GoogleHttp(json, settings.connectTimeout, settings.readTimeout)

    override val code = CODE
    override val displayName = "Google Business Profile"
    override val repliesEmbedded = true

    // --- Connection and discovery ----------------------------------------------------------

    /** Reads the account itself (Account Management `accounts.get`); a 401 becomes `AUTH_EXPIRED`. */
    override fun checkConnection(account: AccountContext): ConnectionStatus {
        http.get("${settings.accountManagementBaseUrl}/v1/${account.externalAccountId}", token(account))
        return ConnectionStatus.OK
    }

    override fun listAccounts(accessToken: String, pageToken: String?): Page<ProviderAccount> {
        val body = http.get(
            "${settings.accountManagementBaseUrl}/v1/accounts" + query("pageSize" to ACCOUNTS_PAGE_SIZE, "pageToken" to pageToken),
            accessToken,
        )
        val accounts = body.path("accounts").map {
            ProviderAccount(
                externalAccountId = it.text("name") ?: malformed("account without a name"),
                name = it.text("accountName"),
                type = it.text("type"),
                role = it.text("role"),
                verificationState = it.text("verificationState"),
            )
        }
        return Page(accounts, body.text("nextPageToken"))
    }

    override fun listLocations(account: AccountContext, pageToken: String?): Page<ProviderLocation> {
        val token = token(account)
        val body = http.get(
            "${settings.businessInformationBaseUrl}/v1/${account.externalAccountId}/locations" +
                query("readMask" to READ_MASK, "pageSize" to LOCATIONS_PAGE_SIZE, "pageToken" to pageToken),
            token,
        )
        val locations = body.path("locations").map { location(account, it, token) }
        return Page(locations, body.text("nextPageToken"))
    }

    private fun location(account: AccountContext, node: JsonNode, token: String): ProviderLocation {
        val name = node.text("name") ?: malformed("location without a name")
        // Proto3 JSON leaves out false values: a missing flag means no Voice of Merchant.
        val verified = node.path("metadata").path("hasVoiceOfMerchant").asBoolean(false)
        return ProviderLocation(
            externalLocationId = name,
            externalResourceName = "${account.externalAccountId}/$name",
            name = node.text("title"),
            address = address(node.path("storefrontAddress")),
            phone = node.path("phoneNumbers").text("primaryPhone"),
            websiteUrl = node.text("websiteUri"),
            rawPayloadJson = node.toString(),
            reviewsAvailable = verified,
            unavailableReason = if (verified) null else voiceOfMerchantReason(name, token),
        )
    }

    /**
     * Why a location has no Voice of Merchant (Verifications `getVoiceOfMerchantState`). Only asked
     * when the flag is false. A lookup that fails for a reason other than auth, quota or an outage
     * leaves the reason unknown instead of failing the whole discovery.
     */
    private fun voiceOfMerchantReason(locationName: String, token: String): String? = try {
        val state = http.get("${settings.verificationsBaseUrl}/v1/$locationName/VoiceOfMerchantState", token)
        VOICE_OF_MERCHANT_ACTIONS.firstOrNull { state.has(it) } ?: "unknown"
    } catch (e: ProviderException) {
        if (e.category == Category.PERMANENT || e.category == Category.NOT_FOUND) null else throw e
    }

    // --- Reviews --------------------------------------------------------------------------

    /**
     * Pages newest-first (`updateTime desc`). The API has no "updated since" filter, so once a
     * review is older than [updatedSince] the rest is older too: the page ends there and no further
     * page is requested (ADR 0006, section 1).
     */
    override fun listReviews(location: LocationContext, pageToken: String?, updatedSince: Instant?): Page<ProviderReview> {
        val parent = v4Name(location)
        val body = http.get(
            "${settings.reviewsBaseUrl}/v4/$parent/reviews" +
                query("pageSize" to REVIEWS_PAGE_SIZE, "orderBy" to "updateTime desc", "pageToken" to pageToken),
            token(location.account),
        )
        // Every page carries the whole location's figures (ADR 0008), also when the listing stops early.
        val summary = reviewSummary(body)
        val reviews = mutableListOf<ProviderReview>()
        for (node in body.path("reviews")) {
            val review = review(node)
            val changed = review.updatedAt ?: review.createdAt
            if (updatedSince != null && changed != null && changed.isBefore(updatedSince)) {
                return Page(reviews, null, summary)
            }
            reviews += review
        }
        return Page(reviews, body.text("nextPageToken"), summary)
    }

    private fun reviewSummary(body: JsonNode): ReviewSummary? {
        val average = body.path("averageRating").takeIf { it.isNumber }?.asDouble()
        val total = body.path("totalReviewCount").takeIf { it.isIntegralNumber }?.asInt()
        return ReviewSummary.of(average, total).takeUnless { it.isEmpty }
    }

    private fun review(node: JsonNode): ProviderReview {
        val reviewer = node.path("reviewer")
        val anonymous = reviewer.path("isAnonymous").asBoolean(false)
        val reply = node.path("reviewReply").takeIf { it.isObject }?.let {
            ProviderOwnerReply(
                text = it.text("comment") ?: "",
                updatedAt = it.instant("updateTime"),
                moderationState = it.text("reviewReplyState")?.takeUnless { s -> s == "REVIEW_REPLY_STATE_UNSPECIFIED" },
                policyViolation = it.text("policyViolation"),
            )
        }
        return ProviderReview(
            externalReviewId = node.text("reviewId") ?: malformed("review without a reviewId"),
            externalResourceName = node.text("name"),
            reviewerDisplayName = if (anonymous) null else reviewer.text("displayName"),
            reviewerProfilePhotoUrl = if (anonymous) null else reviewer.text("profilePhotoUrl"),
            reviewerAnonymous = anonymous,
            starRating = STAR_RATINGS[node.text("starRating")],
            comment = node.text("comment"),
            createdAt = node.instant("createTime"),
            updatedAt = node.instant("updateTime"),
            answered = reply != null,
            rawPayloadJson = node.toString(),
            ownerReply = reply,
        )
    }

    // --- Replies --------------------------------------------------------------------------

    /**
     * `PUT …/reviews/{id}/reply` creates or replaces the reply, so a retry with the same text is
     * harmless; [idempotencyKey] needs no header. The 4096-byte limit is checked first, in bytes.
     */
    override fun publishReply(location: LocationContext, externalReviewId: String, text: String, idempotencyKey: String): PublishResult {
        val bytes = text.toByteArray(Charsets.UTF_8).size
        if (text.isBlank() || bytes > MAX_REPLY_BYTES) {
            throw ProviderException(Category.PERMANENT, "A Google reply must be 1 to $MAX_REPLY_BYTES bytes of UTF-8; this one is $bytes")
        }
        val replyName = replyName(location, externalReviewId)
        val body = http.put("${settings.reviewsBaseUrl}/v4/$replyName", token(location.account), mapOf("comment" to text))
        return PublishResult(
            externalReplyId = replyName,
            publishedAt = body.instant("updateTime") ?: Instant.now(),
            moderationState = body.text("reviewReplyState")?.takeUnless { it == "REVIEW_REPLY_STATE_UNSPECIFIED" },
        )
    }

    /** `DELETE …/reviews/{id}/reply`; a reply that is already gone (404) counts as deleted. */
    override fun deleteReply(location: LocationContext, externalReviewId: String, idempotencyKey: String) {
        try {
            http.delete("${settings.reviewsBaseUrl}/v4/${replyName(location, externalReviewId)}", token(location.account))
        } catch (e: ProviderException) {
            if (e.category != Category.NOT_FOUND) throw e
        }
    }

    private fun replyName(location: LocationContext, externalReviewId: String) =
        "${v4Name(location)}/reviews/${GoogleHttp.encode(externalReviewId)}/reply"

    // --- OAuth ----------------------------------------------------------------------------

    /**
     * Google's consent screen: offline access (a refresh token), the one `business.manage` scope,
     * PKCE S256, and `prompt=consent` so a reconnect also returns a new refresh token.
     */
    override fun authorizationUrl(state: String, codeChallenge: String, redirectUri: String): String =
        settings.authUri + query(
            "client_id" to settings.clientId,
            "redirect_uri" to redirectUri,
            "response_type" to "code",
            "scope" to GoogleProperties.SCOPE,
            "access_type" to "offline",
            "prompt" to "consent",
            "include_granted_scopes" to "true",
            "state" to state,
            "code_challenge" to codeChallenge,
            "code_challenge_method" to "S256",
        )

    override fun exchangeCode(code: String, codeVerifier: String, redirectUri: String): TokenSet = tokens(
        http.postForm(
            settings.tokenUri,
            mapOf(
                "grant_type" to "authorization_code", "code" to code, "code_verifier" to codeVerifier,
                "redirect_uri" to redirectUri, "client_id" to settings.clientId, "client_secret" to settings.clientSecret,
            ),
        ),
    )

    override fun refresh(refreshToken: String): TokenSet = tokens(
        http.postForm(
            settings.tokenUri,
            mapOf(
                "grant_type" to "refresh_token", "refresh_token" to refreshToken,
                "client_id" to settings.clientId, "client_secret" to settings.clientSecret,
            ),
        ),
    )

    /** A token Google no longer knows (`invalid_token`, HTTP 400) is already revoked. */
    override fun revoke(token: String) {
        try {
            http.postForm(settings.revokeUri, mapOf("token" to token))
        } catch (e: ProviderException) {
            if (e.category != Category.PERMANENT && e.category != Category.AUTH_EXPIRED) throw e
        }
    }

    private fun tokens(body: JsonNode): TokenSet {
        val accessToken = body.text("access_token") ?: malformed("token response without access_token")
        val expiresIn = body.path("expires_in").takeIf { it.isNumber || it.isTextual }?.asLong()
        return TokenSet(
            accessToken = accessToken,
            refreshToken = body.text("refresh_token"),
            expiresAt = expiresIn?.let { Instant.now().plusSeconds(it) },
            scopes = body.text("scope"),
        )
    }

    // --- Helpers --------------------------------------------------------------------------

    private fun token(account: AccountContext): String =
        account.credentials[Credentials.ACCESS_TOKEN]
            ?: throw ProviderException(Category.AUTH_EXPIRED, "No Google access token is stored for this account (reconnect it)")

    private fun v4Name(location: LocationContext): String =
        location.externalResourceName
            ?: throw ProviderException(Category.PERMANENT, "Location ${location.externalLocationId} has no Google resource name")

    private fun address(node: JsonNode): String? {
        if (!node.isObject) return null
        val parts = node.path("addressLines").map { it.asText() } +
            listOfNotNull(node.text("locality"), node.text("administrativeArea"), node.text("postalCode"))
        return parts.filter { it.isNotBlank() }.joinToString(", ").ifBlank { null }
    }

    private fun malformed(what: String): Nothing = throw ProviderException(Category.PERMANENT, "Google returned a $what")

    private fun JsonNode.text(field: String): String? = path(field).takeIf { it.isValueNode && !it.isNull }?.asText()?.ifBlank { null }

    private fun JsonNode.instant(field: String): Instant? = text(field)?.let {
        try {
            Instant.parse(it)
        } catch (e: DateTimeParseException) {
            null
        }
    }

    companion object {
        /** Matches the `integration_providers` row from V2. */
        const val CODE = "GOOGLE_BUSINESS_PROFILE"

        const val MAX_REPLY_BYTES = 4096
        const val READ_MASK = "name,title,storefrontAddress,phoneNumbers,websiteUri,metadata"
        private const val ACCOUNTS_PAGE_SIZE = 20
        private const val LOCATIONS_PAGE_SIZE = 100
        private const val REVIEWS_PAGE_SIZE = 50

        /** `VoiceOfMerchantState` actions, in the order the reference page lists them. */
        private val VOICE_OF_MERCHANT_ACTIONS = listOf("waitForVoiceOfMerchant", "verify", "resolveOwnershipConflict", "complyWithGuidelines")

        private val STAR_RATINGS = mapOf("ONE" to 1, "TWO" to 2, "THREE" to 3, "FOUR" to 4, "FIVE" to 5)
    }
}
