package com.example.mandujoa.application.sync

import com.example.mandujoa.PostgresTestConfiguration
import com.example.mandujoa.application.credentials.TokenService
import com.example.mandujoa.persistence.integration.ConnectedAccount
import com.example.mandujoa.persistence.integration.ConnectedAccountRepository
import com.example.mandujoa.persistence.organization.Organization
import com.example.mandujoa.persistence.organization.OrganizationRepository
import com.example.mandujoa.persistence.sync.PollingConfiguration
import com.example.mandujoa.persistence.sync.PollingConfigurationRepository
import com.example.mandujoa.provider.TokenSet
import com.example.mandujoa.provider.google.GoogleBusinessProfileProvider
import com.example.mandujoa.provider.google.GoogleFakeServer
import com.example.mandujoa.provider.google.GoogleFakeServer.error
import com.example.mandujoa.provider.google.GoogleFakeServer.json
import com.example.mandujoa.provider.google.GoogleFakeServer.on
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import com.github.tomakehurst.wiremock.client.WireMock.absent
import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.equalTo
import com.github.tomakehurst.wiremock.client.WireMock.get
import com.github.tomakehurst.wiremock.client.WireMock.post
import com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo
import com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.random.Random

/**
 * The polling engine with the real Google adapter, a fake Google server and real PostgreSQL
 * (ADR 0006, sections 1, 3 and 6): discovery and verification, embedded replies and their
 * moderation state, removed replies, no duplicates, and token refresh-and-retry.
 */
@SpringBootTest(properties = ["app.polling.enabled=false", "app.polling.overlap-seconds=0"])
@Import(PostgresTestConfiguration::class)
class GoogleSyncEngineTest(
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

        private const val ACCOUNT_PATH = "/v1/accounts/[0-9]+"
        private const val LOCATIONS_PATH = "/v1/accounts/[0-9]+/locations"
        private const val REVIEWS_PATH = "/v4/accounts/[0-9]+/locations/9001/reviews"
    }

    private val mapper = ObjectMapper()

    /** A fresh organization and Google account with stored tokens, so tests never share data. */
    private inner class Fixture(accessToken: String = "ya29.old", expiresIn: Duration = Duration.ofHours(1)) {
        val externalAccountId = "accounts/${Random.nextLong(1_000_000_000, Long.MAX_VALUE)}"
        val credentialRef = tokens.store(
            GoogleBusinessProfileProvider.CODE,
            TokenSet(accessToken, "1//fake-refresh-token", Instant.now().plus(expiresIn), "business.manage"),
        )
        val accountId: UUID
        val locationsConfig: UUID

        init {
            val org = organizations.save(Organization("Org $externalAccountId", externalAccountId))
            val account = accounts.save(ConnectedAccount(org, GoogleBusinessProfileProvider.CODE, externalAccountId).apply {
                credentialRef = this@Fixture.credentialRef
            })
            accountId = account.id
            locationsConfig = configurations.save(PollingConfiguration.forAccount(account)).id
        }

        fun sync(config: UUID) = engine.sync(config, SyncTrigger.MANUAL)

        fun reviewsConfig(location: String = "locations/9001"): Map<String, Any> = jdbc.queryForMap(
            """
            SELECT c.id, c.enabled FROM polling_configurations c JOIN business_locations l ON l.id = c.location_id
            WHERE c.connected_account_id = ? AND c.resource_type = 'REVIEWS' AND l.external_location_id = ?
            """.trimIndent(),
            accountId, location,
        )

        fun syncReviews() = sync(reviewsConfig()["id"] as UUID)

        fun reply(reviewId: String): Map<String, Any?> = jdbc.queryForMap(
            """
            SELECT i.external_interaction_id, i.body, i.moderation_state, i.policy_violation, i.removed_at_provider_at,
                   i.review_id IS NOT NULL AS linked, r.reply_status
            FROM interactions i JOIN reviews r ON r.location_id = i.location_id AND r.external_review_id = i.external_review_id
            JOIN business_locations l ON l.id = i.location_id
            WHERE l.connected_account_id = ? AND i.interaction_type = 'OWNER_REPLY' AND i.external_review_id = ?
            """.trimIndent(),
            accountId, reviewId,
        )

        fun count(sql: String): Int = jdbc.queryForObject(sql, Int::class.java, accountId)!!

        fun accountStatus(): String = jdbc.queryForObject("SELECT status FROM connected_accounts WHERE id = ?", String::class.java, accountId)!!
    }

    @BeforeEach
    fun stubGoogle() {
        server.resetAll()
        server.on(get(urlPathMatching(ACCOUNT_PATH)), aResponse().withStatus(200).withBody("{}"))
        stubLocations(json("locations-list-page1.json"))
        server.on(get(urlPathMatching(LOCATIONS_PATH)).withQueryParam("pageToken", equalTo("loc-page-2")), json("locations-list-page2.json"))
        server.on(get(urlPathEqualTo("/v1/locations/9002/VoiceOfMerchantState")), json("voice-of-merchant-state-9002.json"))
        stubReviewsPage1(json("reviews-list-page1.json"))
        server.on(get(urlPathMatching(REVIEWS_PATH)).withQueryParam("pageToken", equalTo("rev-page-2")), json("reviews-list-page2.json"))
        server.on(post(urlPathEqualTo("/token")), json("oauth-token-refresh.json"))
    }

    private fun stubLocations(response: com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder) =
        server.on(get(urlPathMatching(LOCATIONS_PATH)).withQueryParam("pageToken", absent()), response)

    private fun stubReviewsPage1(response: com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder) =
        server.on(get(urlPathMatching(REVIEWS_PATH)).withQueryParam("pageToken", absent()), response)

    /** A fixture with one change, served as JSON. */
    private fun edited(fixture: String, edit: (ObjectNode) -> Unit) =
        aResponse().withStatus(200).withHeader("Content-Type", "application/json")
            .withBody((mapper.readTree(GoogleFakeServer.fixture(fixture)) as ObjectNode).also(edit).toString())

    private fun firstReview(page: ObjectNode) = page.withArray("reviews")[0] as ObjectNode

    private fun tokenCalls() = server.countRequestsMatching(postRequestedFor(urlPathEqualTo("/token")).build()).count

    @Test
    fun `discovery stores verification and syncs reviews only for verified locations`() {
        val f = Fixture()
        assertThat(f.sync(f.locationsConfig).status).isEqualTo(SyncResult.Status.SUCCEEDED)

        val locations = jdbc.queryForList(
            """
            SELECT external_location_id, external_resource_name, has_voice_of_merchant, voice_of_merchant_reason
            FROM business_locations WHERE connected_account_id = ? ORDER BY external_location_id
            """.trimIndent(),
            f.accountId,
        )
        assertThat(locations.map { it["external_location_id"] }).containsExactly("locations/9001", "locations/9002")
        assertThat(locations[0]["external_resource_name"]).isEqualTo("${f.externalAccountId}/locations/9001")
        assertThat(locations[0]["has_voice_of_merchant"]).isEqualTo(true)
        assertThat(locations[0]["voice_of_merchant_reason"]).isNull()
        assertThat(locations[1]["has_voice_of_merchant"]).isEqualTo(false)
        assertThat(locations[1]["voice_of_merchant_reason"]).isEqualTo("verify")

        // Review syncing for the verified location only; Google has no separate interaction sync.
        assertThat(f.reviewsConfig()["enabled"]).isEqualTo(true)
        assertThat(f.count("SELECT count(*) FROM polling_configurations WHERE connected_account_id = ? AND location_id IS NOT NULL"))
            .isEqualTo(1)
    }

    @Test
    fun `a location that loses verification stops review syncing until it is verified again`() {
        val f = Fixture()
        f.sync(f.locationsConfig)
        server.on(get(urlPathEqualTo("/v1/locations/9001/VoiceOfMerchantState")),
            aResponse().withStatus(200).withBody("""{"hasVoiceOfMerchant": false, "complyWithGuidelines": {}}"""))

        stubLocations(edited("locations-list-page1.json") { (it.withArray("locations")[0] as ObjectNode).remove("metadata") })
        assertThat(f.sync(f.locationsConfig).status).isEqualTo(SyncResult.Status.SUCCEEDED)
        assertThat(f.reviewsConfig()["enabled"]).isEqualTo(false)
        assertThat(jdbc.queryForObject(
            "SELECT voice_of_merchant_reason FROM business_locations WHERE connected_account_id = ? AND external_location_id = 'locations/9001'",
            String::class.java, f.accountId,
        )).isEqualTo("complyWithGuidelines")

        stubLocations(json("locations-list-page1.json"))
        f.sync(f.locationsConfig)
        assertThat(f.reviewsConfig()["enabled"]).isEqualTo(true)
    }

    @Test
    fun `reviews are stored with their replies and moderation state, without duplicates`() {
        val f = Fixture()
        f.sync(f.locationsConfig)

        val first = f.syncReviews()
        assertThat(first.status).isEqualTo(SyncResult.Status.SUCCEEDED)
        assertThat(first.counts.created).isEqualTo(6)

        val reviews = "SELECT count(*) FROM reviews r JOIN business_locations l ON l.id = r.location_id WHERE l.connected_account_id = ?"
        val replies = """
            SELECT count(*) FROM interactions i JOIN business_locations l ON l.id = i.location_id
            WHERE l.connected_account_id = ? AND i.interaction_type = 'OWNER_REPLY'
        """.trimIndent()
        assertThat(f.count(reviews)).isEqualTo(6)
        assertThat(f.count(replies)).isEqualTo(3)
        assertThat(f.count("$reviews AND r.star_rating IS NULL")).isEqualTo(1)
        assertThat(f.count("$reviews AND r.reply_status = 'ANSWERED'")).isEqualTo(3)

        f.reply("AbFvOqkR5").let {
            assertThat(it["external_interaction_id"]).isEqualTo("accounts/108450000000000000001/locations/9001/reviews/AbFvOqkR5/reply")
            assertThat(it["body"]).isEqualTo("감사합니다! 또 뵙겠습니다.")
            assertThat(it["moderation_state"]).isEqualTo("APPROVED")
            assertThat(it["linked"]).isEqualTo(true)
        }
        assertThat(f.reply("AbFvOqkR4")["moderation_state"]).isEqualTo("PENDING")
        f.reply("AbFvOqkR3").let {
            assertThat(it["moderation_state"]).isEqualTo("REJECTED")
            assertThat(it["policy_violation"]).isEqualTo("GENERIC_VIOLATION")
        }

        // A full resync (the same pages again) updates rows instead of adding new ones.
        jdbc.update("UPDATE sync_cursors SET high_watermark = NULL WHERE polling_configuration_id = ?", f.reviewsConfig()["id"])
        val again = f.syncReviews()
        assertThat(again.counts.created).isZero()
        assertThat(again.counts.updated).isEqualTo(6)
        assertThat(f.count(reviews)).isEqualTo(6)
        assertThat(f.count(replies)).isEqualTo(3)
    }

    @Test
    fun `a review sync stores Google's average and count on the location, and a failed one keeps them`() {
        val f = Fixture()
        f.sync(f.locationsConfig)
        val summary = """
            SELECT average_rating, total_review_count, review_summary_fetched_at FROM business_locations
            WHERE connected_account_id = ? AND external_location_id = 'locations/9001'
        """.trimIndent()
        assertThat(jdbc.queryForMap(summary, f.accountId)["review_summary_fetched_at"]).isNull()

        assertThat(f.syncReviews().status).isEqualTo(SyncResult.Status.SUCCEEDED)
        val stored = jdbc.queryForMap(summary, f.accountId)
        assertThat(stored["average_rating"]).isEqualTo(BigDecimal("3.00"))
        assertThat(stored["total_review_count"]).isEqualTo(6)
        assertThat(stored["review_summary_fetched_at"]).isNotNull()

        // Google's figures, not ours: a page that reports more than the reviews we hold is stored as sent.
        jdbc.update("UPDATE sync_cursors SET high_watermark = NULL WHERE polling_configuration_id = ?", f.reviewsConfig()["id"])
        // Google sends the same figures on every page of a listing.
        stubReviewsPage1(edited("reviews-list-page1.json") { it.put("averageRating", 4.26).put("totalReviewCount", 128) })
        server.on(get(urlPathMatching(REVIEWS_PATH)).withQueryParam("pageToken", equalTo("rev-page-2")),
            edited("reviews-list-page2.json") { it.put("averageRating", 4.26).put("totalReviewCount", 128) })
        f.syncReviews()
        jdbc.queryForMap(summary, f.accountId).let {
            assertThat(it["average_rating"]).isEqualTo(BigDecimal("4.26"))
            assertThat(it["total_review_count"]).isEqualTo(128)
        }

        stubReviewsPage1(error(500))
        assertThat(f.syncReviews().status).isEqualTo(SyncResult.Status.FAILED)
        jdbc.queryForMap(summary, f.accountId).let {
            assertThat(it["average_rating"]).isEqualTo(BigDecimal("4.26"))
            assertThat(it["total_review_count"]).isEqualTo(128)
        }
    }

    @Test
    fun `a reply removed at Google is marked removed, and the mark clears when it comes back`() {
        val f = Fixture()
        f.sync(f.locationsConfig)
        f.syncReviews()

        stubReviewsPage1(edited("reviews-list-page1.json") {
            firstReview(it).put("updateTime", "2026-12-02T00:00:00Z").remove("reviewReply")
        })
        assertThat(f.syncReviews().status).isEqualTo(SyncResult.Status.SUCCEEDED)
        f.reply("AbFvOqkR5").let {
            assertThat(it["removed_at_provider_at"]).isNotNull()
            assertThat(it["reply_status"]).isEqualTo("UNANSWERED")
        }
        // Other replies were not in this incremental page and stay as they were.
        assertThat(f.reply("AbFvOqkR4")["removed_at_provider_at"]).isNull()

        stubReviewsPage1(edited("reviews-list-page1.json") { firstReview(it).put("updateTime", "2026-12-03T00:00:00Z") })
        f.syncReviews()
        f.reply("AbFvOqkR5").let {
            assertThat(it["removed_at_provider_at"]).isNull()
            assertThat(it["reply_status"]).isEqualTo("ANSWERED")
        }
    }

    @Test
    fun `a rejected access token is refreshed once and the call retried`() {
        val f = Fixture(accessToken = "ya29.old")
        server.on(get(urlPathMatching(ACCOUNT_PATH)).withHeader("Authorization", equalTo("Bearer ya29.old")), error(401))

        assertThat(f.sync(f.locationsConfig).status).isEqualTo(SyncResult.Status.SUCCEEDED)
        assertThat(tokenCalls()).isEqualTo(1)
        assertThat(tokens.read(f.credentialRef).accessToken).isEqualTo("ya29.fake-access-token-2")
        assertThat(tokens.read(f.credentialRef).refreshToken).isEqualTo("1//fake-refresh-token")
        assertThat(f.accountStatus()).isEqualTo("ACTIVE")
    }

    @Test
    fun `a token about to expire is refreshed before the run`() {
        val f = Fixture(accessToken = "ya29.expiring", expiresIn = Duration.ofMinutes(2))
        server.on(get(urlPathMatching(ACCOUNT_PATH)).withHeader("Authorization", equalTo("Bearer ya29.expiring")), error(401))

        assertThat(f.sync(f.locationsConfig).status).isEqualTo(SyncResult.Status.SUCCEEDED)
        assertThat(tokenCalls()).isEqualTo(1)
    }

    @Test
    fun `a second rejection after the refresh asks for reconnection`() {
        val f = Fixture()
        server.on(get(urlPathMatching(ACCOUNT_PATH)), error(401))

        assertThat(f.sync(f.locationsConfig).status).isEqualTo(SyncResult.Status.FAILED)
        assertThat(tokenCalls()).isEqualTo(1)
        assertThat(f.accountStatus()).isEqualTo("REAUTH_REQUIRED")
    }

    @Test
    fun `a revoked grant asks for reconnection and the error is recorded as Google wrote it`() {
        val f = Fixture()
        server.on(get(urlPathMatching(ACCOUNT_PATH)), error(401))
        server.on(post(urlPathEqualTo("/token")), json("oauth-invalid-grant.json", 400))

        val result = f.sync(f.locationsConfig)

        assertThat(result.status).isEqualTo(SyncResult.Status.FAILED)
        assertThat(f.accountStatus()).isEqualTo("REAUTH_REQUIRED")
        val error = jdbc.queryForMap("SELECT error_code, message FROM sync_errors WHERE connected_account_id = ?", f.accountId)
        assertThat(error["error_code"]).isEqualTo("AUTH_EXPIRED")
        assertThat(error["message"] as String).contains("invalid_grant").contains("Token has been expired or revoked.")
    }

    @Test
    fun `Google's rate limit delays the next run by Retry-After`() {
        val f = Fixture()
        f.sync(f.locationsConfig)
        stubReviewsPage1(error(429))

        val result = f.syncReviews()

        assertThat(result.status).isEqualTo(SyncResult.Status.FAILED)
        val next = jdbc.queryForObject(
            "SELECT next_run_at FROM polling_configurations WHERE id = ?", java.sql.Timestamp::class.java, f.reviewsConfig()["id"],
        )!!.toInstant()
        assertThat(next).isBetween(Instant.now().plusSeconds(20), Instant.now().plusSeconds(40))
        assertThat(jdbc.queryForObject("SELECT message FROM sync_errors WHERE connected_account_id = ?", String::class.java, f.accountId))
            .contains("RESOURCE_EXHAUSTED")
    }
}
