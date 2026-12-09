package com.example.mandujoa.provider.google

import com.example.mandujoa.provider.AccountContext
import com.example.mandujoa.provider.Credentials
import com.example.mandujoa.provider.LocationContext
import com.example.mandujoa.provider.ProviderException
import com.example.mandujoa.provider.ProviderException.Category
import com.example.mandujoa.provider.google.GoogleFakeServer.error
import com.example.mandujoa.provider.google.GoogleFakeServer.json
import com.example.mandujoa.provider.google.GoogleFakeServer.on
import com.fasterxml.jackson.databind.ObjectMapper
import com.github.tomakehurst.wiremock.WireMockServer
import com.github.tomakehurst.wiremock.client.WireMock.absent
import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.containing
import com.github.tomakehurst.wiremock.client.WireMock.delete
import com.github.tomakehurst.wiremock.client.WireMock.deleteRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.equalTo
import com.github.tomakehurst.wiremock.client.WireMock.equalToJson
import com.github.tomakehurst.wiremock.client.WireMock.get
import com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.post
import com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.put
import com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.anyUrl
import com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.assertj.core.api.Assertions.catchThrowableOfType
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.time.Duration
import com.example.mandujoa.provider.ReviewSummary
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

/** The real Google adapter against a fake Google server (ADR 0006, section 6). No database needed. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class GoogleBusinessProfileProviderTest {

    private val server: WireMockServer = GoogleFakeServer.start()
    private val google = GoogleBusinessProfileProvider(GoogleFakeServer.settings(server), ObjectMapper())

    private val accountName = "accounts/108450000000000000001"
    private val account = AccountContext(UUID.randomUUID(), GoogleBusinessProfileProvider.CODE, accountName, Credentials(mapOf(Credentials.ACCESS_TOKEN to "ya29.test")))
    private val gangnam = LocationContext(account, UUID.randomUUID(), "locations/9001", "$accountName/locations/9001")
    private val reviewsPath = "/v4/$accountName/locations/9001/reviews"

    @BeforeEach
    fun reset() = server.resetAll()

    @AfterAll
    fun stop() = server.stop()

    // --- Discovery ---------------------------------------------------------------------------

    @Test
    fun `accounts are listed page by page with Google's page size`() {
        server.on(get(urlPathEqualTo("/v1/accounts")).withQueryParam("pageToken", absent()), json("accounts-list-page1.json"))
        server.on(get(urlPathEqualTo("/v1/accounts")).withQueryParam("pageToken", equalTo("acc-page-2")), json("accounts-list-page2.json"))

        val first = google.listAccounts("ya29.test", null)
        assertThat(first.items.single().externalAccountId).isEqualTo(accountName)
        assertThat(first.items.single().role).isEqualTo("PRIMARY_OWNER")
        assertThat(first.nextPageToken).isEqualTo("acc-page-2")

        val second = google.listAccounts("ya29.test", first.nextPageToken)
        assertThat(second.items.single().type).isEqualTo("LOCATION_GROUP")
        assertThat(second.isLast).isTrue()

        server.verify(2, getRequestedFor(urlPathEqualTo("/v1/accounts")).withQueryParam("pageSize", equalTo("20"))
            .withHeader("Authorization", equalTo("Bearer ya29.test")))
    }

    @Test
    fun `locations need a readMask, and only unverified ones ask for the Voice of Merchant reason`() {
        val path = "/v1/$accountName/locations"
        server.on(get(urlPathEqualTo(path)).withQueryParam("pageToken", absent()), json("locations-list-page1.json"))
        server.on(get(urlPathEqualTo(path)).withQueryParam("pageToken", equalTo("loc-page-2")), json("locations-list-page2.json"))
        server.on(get(urlPathEqualTo("/v1/locations/9002/VoiceOfMerchantState")), json("voice-of-merchant-state-9002.json"))

        val first = google.listLocations(account, null)
        val gangnam = first.items.single()
        assertThat(gangnam.externalLocationId).isEqualTo("locations/9001")
        assertThat(gangnam.externalResourceName).isEqualTo("$accountName/locations/9001")
        assertThat(gangnam.name).isEqualTo("Mandu Joa Gangnam")
        assertThat(gangnam.address).isEqualTo("테헤란로 123, 강남구, 서울특별시, 06236")
        assertThat(gangnam.phone).isEqualTo("02-555-0101")
        assertThat(gangnam.websiteUrl).isEqualTo("https://example.com/gangnam")
        assertThat(gangnam.reviewsAvailable).isTrue()
        assertThat(gangnam.unavailableReason).isNull()

        val hongdae = google.listLocations(account, first.nextPageToken).items.single()
        assertThat(hongdae.reviewsAvailable).isFalse()
        assertThat(hongdae.unavailableReason).isEqualTo("verify")

        server.verify(2, getRequestedFor(urlPathEqualTo(path))
            .withQueryParam("readMask", equalTo(GoogleBusinessProfileProvider.READ_MASK))
            .withQueryParam("pageSize", equalTo("100")))
        server.verify(0, getRequestedFor(urlPathEqualTo("/v1/locations/9001/VoiceOfMerchantState")))
        server.verify(1, getRequestedFor(urlPathEqualTo("/v1/locations/9002/VoiceOfMerchantState")))
    }

    // --- Reviews -----------------------------------------------------------------------------

    private fun stubReviews() {
        server.on(get(urlPathEqualTo(reviewsPath)).withQueryParam("pageToken", absent()), json("reviews-list-page1.json"))
        server.on(get(urlPathEqualTo(reviewsPath)).withQueryParam("pageToken", equalTo("rev-page-2")), json("reviews-list-page2.json"))
    }

    @Test
    fun `reviews map ratings, anonymous reviewers and the reply inside each review`() {
        stubReviews()
        val first = google.listReviews(gangnam, null, null)
        val reviews = first.items + google.listReviews(gangnam, first.nextPageToken, null).items

        assertThat(reviews.map { it.externalReviewId }).containsExactly("AbFvOqkR5", "AbFvOqkR4", "AbFvOqkR3", "AbFvOqkR2", "AbFvOqkR1", "AbFvOqkR0")
        assertThat(reviews.map { it.starRating }).containsExactly(5, 4, 3, 2, 1, null)

        val five = reviews[0]
        assertThat(five.externalResourceName).isEqualTo("$accountName/locations/9001/reviews/AbFvOqkR5")
        assertThat(five.reviewerDisplayName).isEqualTo("Kim Minji")
        assertThat(five.createdAt).isEqualTo(Instant.parse("2026-11-30T09:12:00Z"))
        assertThat(five.updatedAt).isEqualTo(Instant.parse("2026-12-01T10:00:00Z"))
        assertThat(five.answered).isTrue()
        assertThat(five.ownerReply!!.text).isEqualTo("감사합니다! 또 뵙겠습니다.")
        assertThat(five.ownerReply!!.moderationState).isEqualTo("APPROVED")

        assertThat(reviews[1].ownerReply!!.moderationState).isEqualTo("PENDING")

        val rejected = reviews[2]
        assertThat(rejected.reviewerAnonymous).isTrue()
        assertThat(rejected.reviewerDisplayName).isNull()
        assertThat(rejected.reviewerProfilePhotoUrl).isNull()
        assertThat(rejected.ownerReply!!.moderationState).isEqualTo("REJECTED")
        assertThat(rejected.ownerReply!!.policyViolation).isEqualTo("GENERIC_VIOLATION")

        assertThat(reviews.drop(3)).allSatisfy { assertThat(it.ownerReply).isNull(); assertThat(it.answered).isFalse() }
        assertThat(reviews.last().comment).isNull()
        assertThat(google.repliesEmbedded).isTrue()

        server.verify(2, getRequestedFor(urlPathEqualTo(reviewsPath))
            .withQueryParam("pageSize", equalTo("50")).withQueryParam("orderBy", equalTo("updateTime desc")))
    }

    @Test
    fun `an incremental sync stops at the first older review without asking for more pages`() {
        stubReviews()

        val withinPageOne = google.listReviews(gangnam, null, Instant.parse("2026-11-29T08:00:00Z"))
        assertThat(withinPageOne.items.map { it.externalReviewId }).containsExactly("AbFvOqkR5", "AbFvOqkR4")
        assertThat(withinPageOne.isLast).isTrue()
        server.verify(0, getRequestedFor(urlPathEqualTo(reviewsPath)).withQueryParam("pageToken", equalTo("rev-page-2")))

        // Every review on page 1 is newer, so page 2 is needed; it stops at that page's first review.
        val first = google.listReviews(gangnam, null, Instant.parse("2026-11-29T00:00:00Z"))
        assertThat(first.items).hasSize(3)
        assertThat(first.nextPageToken).isEqualTo("rev-page-2")
        val second = google.listReviews(gangnam, first.nextPageToken, Instant.parse("2026-11-29T00:00:00Z"))
        assertThat(second.items).isEmpty()
        assertThat(second.isLast).isTrue()
    }

    @Test
    fun `every reviews page carries the location's own average and count, also when the listing stops early`() {
        stubReviews()
        val expected = ReviewSummary(BigDecimal("3.00"), 6)

        val first = google.listReviews(gangnam, null, null)
        assertThat(first.reviewSummary).isEqualTo(expected)
        assertThat(google.listReviews(gangnam, first.nextPageToken, null).reviewSummary).isEqualTo(expected)
        // Two reviews returned, but the figures are Google's for all six.
        assertThat(google.listReviews(gangnam, null, Instant.parse("2026-11-29T08:00:00Z")).reviewSummary).isEqualTo(expected)
    }

    // --- Replies -----------------------------------------------------------------------------

    @Test
    fun `a reply is put with its comment and comes back pending moderation`() {
        val replyPath = "$reviewsPath/AbFvOqkR2/reply"
        server.on(put(urlPathEqualTo(replyPath)), json("update-reply-response.json"))
        val text = "소중한 의견 감사합니다. 따뜻하게 드실 수 있도록 개선하겠습니다."

        val result = google.publishReply(gangnam, "AbFvOqkR2", text, "publication-1")

        assertThat(result.externalReplyId).isEqualTo("$accountName/locations/9001/reviews/AbFvOqkR2/reply")
        assertThat(result.publishedAt).isEqualTo(Instant.parse("2026-12-05T09:00:00Z"))
        assertThat(result.moderationState).isEqualTo("PENDING")
        server.verify(putRequestedFor(urlPathEqualTo(replyPath))
            .withHeader("Authorization", equalTo("Bearer ya29.test"))
            .withRequestBody(equalToJson("""{"comment": "$text"}""")))
    }

    @Test
    fun `a reply over 4096 bytes is refused before calling Google, counting bytes not characters`() {
        val korean = "가".repeat(1366) // 1366 characters, 4098 bytes in UTF-8
        assertThat(korean.length).isLessThan(4096)

        assertThatThrownBy { google.publishReply(gangnam, "AbFvOqkR2", korean, "publication-2") }
            .isInstanceOf(ProviderException::class.java).hasMessageContaining("4096 bytes").hasMessageContaining("4098")
        server.verify(0, anyRequestedFor(anyUrl()))
    }

    @Test
    fun `deleting a reply succeeds, also when it is already gone`() {
        server.on(delete(urlPathEqualTo("$reviewsPath/AbFvOqkR5/reply")), json("delete-reply-response.json"))
        server.on(delete(urlPathEqualTo("$reviewsPath/AbFvOqkR4/reply")), error(404))

        google.deleteReply(gangnam, "AbFvOqkR5", "publication-3")
        google.deleteReply(gangnam, "AbFvOqkR4", "publication-4")

        server.verify(2, deleteRequestedFor(com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching("$reviewsPath/.*/reply")))
    }

    // --- Errors ------------------------------------------------------------------------------

    private fun failure(status: Int): ProviderException {
        server.on(get(urlPathEqualTo(reviewsPath)), error(status))
        return catchThrowableOfType(ProviderException::class.java) { google.listReviews(gangnam, null, null) }
    }

    @Test
    fun `Google's errors map to the engine's categories and keep Google's words`() {
        assertThat(failure(401).category).isEqualTo(Category.AUTH_EXPIRED)
        failure(403).let {
            assertThat(it.category).isEqualTo(Category.PERMANENT)
            assertThat(it.message).isEqualTo("Google PERMISSION_DENIED: The caller does not have permission")
            assertThat(it.httpStatus).isEqualTo(403)
        }
        assertThat(failure(404).category).isEqualTo(Category.NOT_FOUND)
        failure(429).let {
            assertThat(it.category).isEqualTo(Category.RATE_LIMITED)
            assertThat(it.retryAfter).isEqualTo(Duration.ofSeconds(30))
            assertThat(it.message).contains("RESOURCE_EXHAUSTED")
        }
        assertThat(failure(500).category).isEqualTo(Category.TRANSIENT)
    }

    @Test
    fun `an unreachable Google is a transient failure`() {
        val closed = GoogleFakeServer.start()
        val settings = GoogleFakeServer.settings(closed) // read the port while it is still open
        closed.stop()
        val unreachable = GoogleBusinessProfileProvider(settings, ObjectMapper())

        assertThatThrownBy { unreachable.listReviews(gangnam, null, null) }
            .isInstanceOf(ProviderException::class.java).extracting("category").isEqualTo(Category.TRANSIENT)
    }

    @Test
    fun `the connection check reads the account, and a rejected token means AUTH_EXPIRED`() {
        server.on(get(urlPathEqualTo("/v1/$accountName")), aResponse().withStatus(200).withBody("""{"name": "$accountName"}"""))
        assertThat(google.checkConnection(account).state.name).isEqualTo("ACTIVE")

        server.on(get(urlPathEqualTo("/v1/$accountName")), error(401))
        assertThatThrownBy { google.checkConnection(account) }
            .isInstanceOf(ProviderException::class.java).extracting("category").isEqualTo(Category.AUTH_EXPIRED)

        val noToken = account.copy(credentials = Credentials.NONE)
        assertThatThrownBy { google.checkConnection(noToken) }.hasMessageContaining("reconnect")
    }

    // --- OAuth -------------------------------------------------------------------------------

    @Test
    fun `a code is exchanged with its PKCE verifier for tokens`() {
        server.on(post(urlPathEqualTo("/token")), json("oauth-token-exchange.json"))

        val tokens = google.exchangeCode("auth-code", "verifier-123", "http://localhost/callback")

        assertThat(tokens.accessToken).isEqualTo("ya29.fake-access-token-1")
        assertThat(tokens.refreshToken).isEqualTo("1//fake-refresh-token")
        assertThat(tokens.scopes).isEqualTo("https://www.googleapis.com/auth/business.manage")
        assertThat(tokens.expiresAt).isBetween(Instant.now().plusSeconds(3500), Instant.now().plusSeconds(3600))
        assertThat(tokens.toString()).doesNotContain("ya29").doesNotContain("1//")
        server.verify(postRequestedFor(urlPathEqualTo("/token"))
            .withHeader("Content-Type", containing("application/x-www-form-urlencoded"))
            .withRequestBody(containing("grant_type=authorization_code"))
            .withRequestBody(containing("code=auth-code"))
            .withRequestBody(containing("code_verifier=verifier-123"))
            .withRequestBody(containing("client_id=test-client")))
    }

    @Test
    fun `a refresh keeps no refresh token when Google sends none, and invalid_grant means reconnect`() {
        server.on(post(urlPathEqualTo("/token")), json("oauth-token-refresh.json"))
        val refreshed = google.refresh("1//fake-refresh-token")
        assertThat(refreshed.accessToken).isEqualTo("ya29.fake-access-token-2")
        assertThat(refreshed.refreshToken).isNull()
        server.verify(postRequestedFor(urlPathEqualTo("/token")).withRequestBody(containing("grant_type=refresh_token")))

        server.on(post(urlPathEqualTo("/token")), json("oauth-invalid-grant.json", 400))
        val e = catchThrowableOfType(ProviderException::class.java) { google.refresh("1//revoked") }
        assertThat(e.category).isEqualTo(Category.AUTH_EXPIRED)
        assertThat(e.message).contains("invalid_grant").contains("reconnect")
    }

    @Test
    fun `revoking succeeds, also for a token Google no longer knows`() {
        server.on(post(urlPathEqualTo("/revoke")), aResponse().withStatus(200))
        google.revoke("ya29.test")
        server.on(post(urlPathEqualTo("/revoke")), aResponse().withStatus(400).withBody("""{"error": "invalid_token"}"""))
        google.revoke("ya29.gone")
        server.verify(2, postRequestedFor(urlPathEqualTo("/revoke")).withRequestBody(containing("token=")))
    }
}
