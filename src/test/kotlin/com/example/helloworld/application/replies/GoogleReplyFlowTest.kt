package com.example.helloworld.application.replies

import com.example.helloworld.PostgresTestConfiguration
import com.example.helloworld.application.credentials.TokenService
import com.example.helloworld.application.sync.RequestInfo
import com.example.helloworld.application.sync.SyncEngine
import com.example.helloworld.application.sync.SyncResult
import com.example.helloworld.application.sync.SyncTrigger
import com.example.helloworld.persistence.integration.ConnectedAccount
import com.example.helloworld.persistence.integration.ConnectedAccountRepository
import com.example.helloworld.persistence.organization.Organization
import com.example.helloworld.persistence.organization.OrganizationRepository
import com.example.helloworld.persistence.sync.PollingConfiguration
import com.example.helloworld.persistence.sync.PollingConfigurationRepository
import com.example.helloworld.provider.TokenSet
import com.example.helloworld.provider.google.GoogleBusinessProfileProvider
import com.example.helloworld.provider.google.GoogleFakeServer
import com.example.helloworld.provider.google.GoogleFakeServer.error
import com.example.helloworld.provider.google.GoogleFakeServer.json
import com.example.helloworld.provider.google.GoogleFakeServer.on
import com.github.tomakehurst.wiremock.client.WireMock.absent
import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.delete
import com.github.tomakehurst.wiremock.client.WireMock.deleteRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.equalTo
import com.github.tomakehurst.wiremock.client.WireMock.equalToJson
import com.github.tomakehurst.wiremock.client.WireMock.get
import com.github.tomakehurst.wiremock.client.WireMock.post
import com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.put
import com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo
import com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.random.Random

/**
 * The reply flow with the real Google adapter against a fake Google server and real PostgreSQL
 * (ADR 0006, sections 5 and 6): `fake-only` allows it because no URL points at Google.
 */
@SpringBootTest(properties = ["app.polling.enabled=false"])
@Import(PostgresTestConfiguration::class)
class GoogleReplyFlowTest(
    @Autowired private val replies: ReplyService,
    @Autowired private val engine: SyncEngine,
    @Autowired private val tokens: TokenService,
    @Autowired private val organizations: OrganizationRepository,
    @Autowired private val accounts: ConnectedAccountRepository,
    @Autowired private val configurations: PollingConfigurationRepository,
    @Autowired private val jdbc: JdbcTemplate,
) {
    companion object {
        private val server = GoogleFakeServer.start()

        @JvmStatic
        @DynamicPropertySource
        fun google(registry: DynamicPropertyRegistry) {
            GoogleFakeServer.properties(server).forEach { (k, v) -> registry.add(k) { v } }
        }

        @JvmStatic
        @AfterAll
        fun stop() = server.stop()

        private const val LOCATIONS_PATH = "/v1/accounts/[0-9]+/locations"
        private const val REVIEWS_PATH = "/v4/accounts/[0-9]+/locations/9001/reviews"
        private const val REPLY_PATH = "/v4/accounts/[0-9]+/locations/9001/reviews/AbFvOqkR2/reply"
        private const val TEXT = "소중한 의견 감사합니다. 따뜻하게 드실 수 있도록 개선하겠습니다."
    }

    private val request = RequestInfo("198.51.100.4", "test-browser")

    /** A fresh Google account with stored tokens, synced from the fixtures. */
    private inner class Fixture {
        val externalAccountId = "accounts/${Random.nextLong(1_000_000_000, Long.MAX_VALUE)}"
        val credentialRef = tokens.store(
            GoogleBusinessProfileProvider.CODE,
            TokenSet("ya29.old", "1//fake-refresh-token", Instant.now().plus(Duration.ofHours(1)), "business.manage"),
        )
        val accountId: UUID

        init {
            val org = organizations.save(Organization("Org $externalAccountId", externalAccountId))
            val account = accounts.save(ConnectedAccount(org, GoogleBusinessProfileProvider.CODE, externalAccountId).apply {
                credentialRef = this@Fixture.credentialRef
            })
            accountId = account.id
            val locations = configurations.save(PollingConfiguration.forAccount(account)).id
            assertThat(engine.sync(locations, SyncTrigger.MANUAL).status).isEqualTo(SyncResult.Status.SUCCEEDED)
            val reviews = jdbc.queryForObject(
                "SELECT id FROM polling_configurations WHERE connected_account_id = ? AND resource_type = 'REVIEWS'",
                UUID::class.java, accountId,
            )!!
            assertThat(engine.sync(reviews, SyncTrigger.MANUAL).status).isEqualTo(SyncResult.Status.SUCCEEDED)
        }

        fun review(reviewId: String): UUID = jdbc.queryForObject(
            """
            SELECT r.id FROM reviews r JOIN business_locations l ON l.id = r.location_id
            WHERE l.connected_account_id = ? AND r.external_review_id = ?
            """.trimIndent(),
            UUID::class.java, accountId, reviewId,
        )!!

        fun approved(review: UUID, text: String = TEXT): UUID {
            val draft = replies.saveDraft(review, text, request).draft!!.id
            replies.approve(draft, text, request)
            return draft
        }
    }

    @BeforeEach
    fun stubGoogle() {
        server.resetAll()
        server.on(get(urlPathMatching("/v1/accounts/[0-9]+")), aResponse().withStatus(200).withBody("{}"))
        server.on(get(urlPathMatching(LOCATIONS_PATH)).withQueryParam("pageToken", absent()), json("locations-list-page1.json"))
        server.on(get(urlPathMatching(LOCATIONS_PATH)).withQueryParam("pageToken", equalTo("loc-page-2")), json("locations-list-page2.json"))
        server.on(get(urlPathEqualTo("/v1/locations/9002/VoiceOfMerchantState")), json("voice-of-merchant-state-9002.json"))
        server.on(get(urlPathMatching(REVIEWS_PATH)).withQueryParam("pageToken", absent()), json("reviews-list-page1.json"))
        server.on(get(urlPathMatching(REVIEWS_PATH)).withQueryParam("pageToken", equalTo("rev-page-2")), json("reviews-list-page2.json"))
        server.on(post(urlPathEqualTo("/token")), json("oauth-token-refresh.json"))
        server.on(put(urlPathMatching(REPLY_PATH)), json("update-reply-response.json"))
        server.on(delete(urlPathMatching(REPLY_PATH)), json("delete-reply-response.json"))
    }

    private fun publication(id: UUID): Map<String, Any?> = jdbc.queryForMap(
        "SELECT status, attempt_count, next_attempt_at, last_error_code, last_error_message, external_reply_id FROM response_publications WHERE id = ?",
        id,
    )

    private fun ownerReply(f: Fixture, review: UUID): Map<String, Any?> = jdbc.queryForMap(
        """
        SELECT external_interaction_id, body, moderation_state, removed_at_provider_at FROM interactions
        WHERE review_id = ? AND interaction_type = 'OWNER_REPLY' AND external_interaction_id LIKE ?
        """.trimIndent(),
        review, "${f.externalAccountId}/%",
    )

    @Test
    fun `an approved reply is sent with PUT and stored with Google's moderation state`() {
        val f = Fixture()
        val review = f.review("AbFvOqkR2")
        val outcome = replies.publish(f.approved(review), TEXT, request)

        assertThat(outcome.status).isEqualTo(PublishOutcome.Status.SUCCEEDED)
        server.verify(
            1,
            putRequestedFor(urlPathEqualTo("/v4/${f.externalAccountId}/locations/9001/reviews/AbFvOqkR2/reply"))
                .withHeader("Authorization", equalTo("Bearer ya29.old"))
                .withRequestBody(equalToJson("""{"comment": "$TEXT"}""")),
        )
        val replyName = "${f.externalAccountId}/locations/9001/reviews/AbFvOqkR2/reply"
        assertThat(publication(outcome.publication!!.id)["external_reply_id"]).isEqualTo(replyName)
        // A fresh reply awaits Google's moderation; the card shows "pending" until the next sync.
        assertThat(ownerReply(f, review)).containsEntry("external_interaction_id", replyName)
            .containsEntry("body", TEXT).containsEntry("moderation_state", "PENDING")
        assertThat(jdbc.queryForObject("SELECT reply_status FROM reviews WHERE id = ?", String::class.java, review)).isEqualTo("ANSWERED")
    }

    @Test
    fun `Google's refusal is stored and shown as Google wrote it`() {
        val f = Fixture()
        server.on(put(urlPathMatching(REPLY_PATH)), error(403))

        val outcome = replies.publish(f.approved(f.review("AbFvOqkR2")), TEXT, request)
        assertThat(outcome.status).isEqualTo(PublishOutcome.Status.FAILED)
        assertThat(publication(outcome.publication!!.id))
            .containsEntry("status", "FAILED")
            .containsEntry("last_error_code", "PERMANENT HTTP 403")
            .containsEntry("last_error_message", "Google PERMISSION_DENIED: The caller does not have permission")
    }

    @Test
    fun `server errors and rate limits are retried, rate limits after Retry-After`() {
        val f = Fixture()
        server.on(put(urlPathMatching(REPLY_PATH)), error(500))
        val failed = replies.publish(f.approved(f.review("AbFvOqkR2")), TEXT, request)
        assertThat(failed.status).isEqualTo(PublishOutcome.Status.RETRYING)
        assertThat(publication(failed.publication!!.id)).containsEntry("last_error_code", "TRANSIENT HTTP 500")

        server.on(put(urlPathMatching("/v4/accounts/[0-9]+/locations/9001/reviews/AbFvOqkR1/reply")), error(429))
        val limited = replies.publish(f.approved(f.review("AbFvOqkR1")), TEXT, request)
        assertThat(limited.status).isEqualTo(PublishOutcome.Status.RETRYING)
        assertThat(limited.publication!!.nextAttemptAt).isCloseTo(Instant.now().plusSeconds(30), within(5, ChronoUnit.SECONDS))
        assertThat(limited.publication!!.lastErrorCode).isEqualTo("RATE_LIMITED HTTP 429")

        // Clean up: both wait for a retry that this test does not need.
        replies.cancel(failed.publication!!.id, request)
        replies.cancel(limited.publication!!.id, request)
    }

    @Test
    fun `a rejected access token is refreshed once and the reply sent with the new one`() {
        val f = Fixture()
        server.on(put(urlPathMatching(REPLY_PATH)).withHeader("Authorization", equalTo("Bearer ya29.old")), error(401))

        val outcome = replies.publish(f.approved(f.review("AbFvOqkR2")), TEXT, request)
        assertThat(outcome.status).isEqualTo(PublishOutcome.Status.SUCCEEDED)
        assertThat(server.countRequestsMatching(postRequestedFor(urlPathEqualTo("/token")).build()).count).isEqualTo(1)
        server.verify(1, putRequestedFor(urlPathMatching(REPLY_PATH)).withHeader("Authorization", equalTo("Bearer ya29.fake-access-token-2")))
        assertThat(outcome.publication!!.attemptCount).isEqualTo(1)
    }

    @Test
    fun `a published reply is deleted with DELETE`() {
        val f = Fixture()
        val review = f.review("AbFvOqkR2")
        replies.publish(f.approved(review), TEXT, request)

        val outcome = replies.deleteReply(review, request)
        assertThat(outcome.status).isEqualTo(PublishOutcome.Status.SUCCEEDED)
        server.verify(1, deleteRequestedFor(urlPathEqualTo("/v4/${f.externalAccountId}/locations/9001/reviews/AbFvOqkR2/reply")))
        assertThat(ownerReply(f, review)["removed_at_provider_at"]).isNotNull()
        assertThat(jdbc.queryForObject("SELECT reply_status FROM reviews WHERE id = ?", String::class.java, review)).isEqualTo("UNANSWERED")
    }

    @Test
    fun `a location without Voice of Merchant cannot receive replies`() {
        val f = Fixture()
        // Reviews of an unverified location are never synced; one stored earlier still cannot be answered.
        val review = jdbc.queryForObject(
            """
            INSERT INTO reviews (organization_id, location_id, provider_code, external_review_id, comment)
            SELECT organization_id, id, provider_code, 'OldReview9002', 'Earlier review' FROM business_locations
            WHERE connected_account_id = ? AND external_location_id = 'locations/9002'
            RETURNING id
            """.trimIndent(),
            UUID::class.java, f.accountId,
        )!!

        val outcome = replies.publish(f.approved(review), TEXT, request)
        assertThat(outcome.status).isEqualTo(PublishOutcome.Status.REFUSED)
        assertThat(outcome.message).contains("not verified")
        server.verify(0, putRequestedFor(urlPathMatching("/v4/.*")))
    }
}
