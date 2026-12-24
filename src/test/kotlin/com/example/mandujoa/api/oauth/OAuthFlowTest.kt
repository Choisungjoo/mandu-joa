package com.example.mandujoa.api.oauth

import com.example.mandujoa.PostgresTestConfiguration
import com.example.mandujoa.SignedInTestConfiguration
import com.example.mandujoa.application.credentials.CredentialRef
import com.example.mandujoa.application.credentials.TokenService
import com.example.mandujoa.application.oauth.OAuthConnectService
import com.example.mandujoa.application.retention.RetentionService
import com.example.mandujoa.application.sync.SyncEngine
import com.example.mandujoa.application.sync.SyncResult
import com.example.mandujoa.application.sync.SyncTrigger
import com.example.mandujoa.persistence.integration.ConnectedAccount
import com.example.mandujoa.persistence.integration.ConnectedAccountRepository
import com.example.mandujoa.provider.google.GoogleFakeServer
import com.example.mandujoa.provider.google.GoogleFakeServer.json
import com.example.mandujoa.provider.google.GoogleFakeServer.on
import com.github.tomakehurst.wiremock.client.WireMock.aResponse
import com.github.tomakehurst.wiremock.client.WireMock.absent
import com.github.tomakehurst.wiremock.client.WireMock.containing
import com.github.tomakehurst.wiremock.client.WireMock.equalTo
import com.github.tomakehurst.wiremock.client.WireMock.get
import com.github.tomakehurst.wiremock.client.WireMock.post
import com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.web.util.UriComponentsBuilder
import java.util.UUID
import kotlin.random.Random

/**
 * The Google OAuth connection flow end to end (ADR 0006, section 4): HTTP endpoints, the real
 * adapter against a fake Google server, and real PostgreSQL. Covers state and PKCE checks
 * (reuse, expiry, mismatch), `invalid_grant`, declined consent, reconnect (with the reviews that
 * come back after it) and disconnect.
 */
@SpringBootTest(properties = ["app.polling.enabled=false", "app.google.redirect-uri=http://localhost/api/oauth/google/callback"])
@AutoConfigureMockMvc
@Import(PostgresTestConfiguration::class, SignedInTestConfiguration::class)
class OAuthFlowTest(
    @Autowired private val mvc: MockMvc,
    @Autowired private val accounts: ConnectedAccountRepository,
    @Autowired private val tokens: TokenService,
    @Autowired private val engine: SyncEngine,
    @Autowired private val retention: RetentionService,
    @Autowired private val jdbc: JdbcTemplate,
) {
    companion object {
        private val server = GoogleFakeServer.start()

        @JvmStatic
        @DynamicPropertySource
        fun google(registry: DynamicPropertyRegistry) {
            GoogleFakeServer.properties(server).forEach { (k, v) -> registry.add(k) { v } }
            registry.add("app.google.auth-uri") { "${server.baseUrl()}/o/oauth2/v2/auth" }
        }

        @JvmStatic
        @AfterAll
        fun stop() = server.stop()
    }

    /** Unique Google account IDs per test, so tests never share accounts. */
    private val accountA = "accounts/${Random.nextLong(1_000_000_000, Long.MAX_VALUE)}"
    private val accountB = "accounts/${Random.nextLong(1_000_000_000, Long.MAX_VALUE)}"
    private val code = "code-${UUID.randomUUID()}"

    @BeforeEach
    fun stubGoogle() {
        server.resetAll()
        server.on(post(urlPathEqualTo("/token")).withRequestBody(containing("code=$code")), json("oauth-token-exchange.json"))
        server.on(post(urlPathEqualTo("/revoke")), aResponse().withStatus(200))
        server.on(
            get(urlPathEqualTo("/v1/accounts")),
            aResponse().withHeader("Content-Type", "application/json").withBody(
                """{"accounts":[{"name":"$accountA","accountName":"Mandu Joa Seoul","type":"PERSONAL"},
                   {"name":"$accountB","accountName":"Mandu Joa Group","type":"LOCATION_GROUP"}]}""",
            ),
        )
    }

    /** Calls start and returns the `state` and `code_challenge` sent to Google. */
    private fun start(): Pair<String, String> {
        val location = mvc.get("/api/oauth/google/start").andExpect { status { isFound() } }
            .andReturn().response.getHeader("Location")!!
        assertThat(location).startsWith("${server.baseUrl()}/o/oauth2/v2/auth?")
        val params = UriComponentsBuilder.fromUriString(location).build().queryParams
        assertThat(params.getFirst("code_challenge_method")).isEqualTo("S256")
        assertThat(params.getFirst("access_type")).isEqualTo("offline")
        assertThat(params.getFirst("scope")).isEqualTo("https%3A%2F%2Fwww.googleapis.com%2Fauth%2Fbusiness.manage")
        return params.getFirst("state")!! to params.getFirst("code_challenge")!!
    }

    private fun callback(vararg params: Pair<String, String>): String =
        mvc.get("/api/oauth/google/callback") { params.forEach { (k, v) -> param(k, v) } }
            .andExpect { status { isFound() } }.andReturn().response.getHeader("Location")!!

    private fun attempt(state: String): Map<String, Any?> =
        jdbc.queryForMap("SELECT * FROM oauth_states WHERE state_hash = ?", OAuthConnectService.hash(state))

    private fun audits(action: String, entityId: Any): Int =
        jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE action = ? AND entity_id = ?", Int::class.java, action, entityId)!!

    private fun account(external: String): ConnectedAccount =
        accounts.findAll().single { it.externalAccountId == external && it.providerCode == OAuthConnectService.PROVIDER }

    @Test
    fun `a completed flow stores encrypted tokens, upserts the accounts and their LOCATIONS configurations`() {
        val (state, challenge) = start()
        val row = attempt(state)
        assertThat(row["status"]).isEqualTo("PENDING")
        assertThat(OAuthConnectService.challenge(row["code_verifier"] as String)).isEqualTo(challenge)
        assertThat(audits("oauth.connect_started", row["id"]!!)).isEqualTo(1)

        assertThat(callback("state" to state, "code" to code)).isEqualTo("/app/connections?oauth=connected")

        // The PKCE verifier went to Google with the code, and the row is now a record.
        server.verify(postRequestedFor(urlPathEqualTo("/token")).withRequestBody(containing("code_verifier=")))
        val done = attempt(state)
        assertThat(done["status"]).isEqualTo("CONNECTED")
        assertThat(done["code_verifier"]).isNull()
        assertThat(done["accounts_found"]).isEqualTo(2)
        assertThat(audits("oauth.connected", done["id"]!!)).isEqualTo(1)

        val a = account(accountA)
        val b = account(accountB)
        assertThat(a.status).isEqualTo(ConnectedAccount.Status.ACTIVE)
        assertThat(a.displayName).isEqualTo("Mandu Joa Seoul")
        assertThat(a.credentialRef).isEqualTo(b.credentialRef).startsWith("oauth:")
        assertThat(tokens.read(a.credentialRef!!).refreshToken).isEqualTo("1//fake-refresh-token")
        // No token in clear text anywhere in the row.
        val raw = jdbc.queryForObject("SELECT encode(ciphertext, 'escape') FROM oauth_credentials WHERE id = ?::uuid",
            String::class.java, CredentialRef.idOf(a.credentialRef!!).toString())
        assertThat(raw).doesNotContain("fake-refresh-token").doesNotContain("ya29")
        for (account in listOf(a, b)) {
            assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM polling_configurations WHERE connected_account_id = ? AND resource_type = 'LOCATIONS'",
                Int::class.java, account.id)).isEqualTo(1)
        }
    }

    @Test
    fun `a state works only once`() {
        val (state, _) = start()
        callback("state" to state, "code" to code)
        assertThat(callback("state" to state, "code" to code)).isEqualTo("/app/connections?oauth=failed")
        assertThat(attempt(state)["status"]).isEqualTo("CONNECTED") // the record of the first use stays
        server.verify(1, postRequestedFor(urlPathEqualTo("/token")))
    }

    @Test
    fun `an expired state is refused without calling Google`() {
        val (state, _) = start()
        jdbc.update("UPDATE oauth_states SET expires_at = now() - interval '1 second' WHERE state_hash = ?", OAuthConnectService.hash(state))
        assertThat(callback("state" to state, "code" to code)).isEqualTo("/app/connections?oauth=failed")
        val row = attempt(state)
        assertThat(row["status"]).isEqualTo("EXPIRED")
        assertThat(row["code_verifier"]).isNull()
        server.verify(0, postRequestedFor(urlPathEqualTo("/token")))
    }

    @Test
    fun `an unknown or missing state is refused and audited`() {
        val before = jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE action = 'oauth.failed'", Int::class.java)!!
        assertThat(callback("state" to "forged-${UUID.randomUUID()}", "code" to code)).isEqualTo("/app/connections?oauth=failed")
        assertThat(callback("code" to code)).isEqualTo("/app/connections?oauth=failed")
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE action = 'oauth.failed'", Int::class.java)).isEqualTo(before + 2)
        server.verify(0, postRequestedFor(urlPathEqualTo("/token")))
    }

    @Test
    fun `invalid_grant on the code exchange is recorded and shown on the Connections card`() {
        server.on(post(urlPathEqualTo("/token")).withRequestBody(containing("code=bad-code")), json("oauth-invalid-grant.json", 400))
        val (state, _) = start()
        assertThat(callback("state" to state, "code" to "bad-code")).isEqualTo("/app/connections?oauth=failed")
        val row = attempt(state)
        assertThat(row["status"]).isEqualTo("FAILED")
        assertThat(row["error_code"]).isEqualTo("invalid_grant")
        assertThat(audits("oauth.failed", row["id"]!!)).isEqualTo(1)
        assertThat(accounts.findAll().none { it.externalAccountId == accountA }).isTrue()

        mvc.get("/api/sync/connections").andExpect {
            jsonPath("$.googleConnectAvailable") { value(true) }
            jsonPath("$.oauthAttempts[?(@.id == '${row["id"]}')].errorCode") { value("invalid_grant") }
        }
    }

    @Test
    fun `declined consent is recorded as Google's error`() {
        val (state, _) = start()
        callback("state" to state, "error" to "access_denied")
        val row = attempt(state)
        assertThat(row["status"]).isEqualTo("FAILED")
        assertThat(row["error_code"]).isEqualTo("access_denied")
        server.verify(0, postRequestedFor(urlPathEqualTo("/token")))
    }

    @Test
    fun `reconnecting an account that needs reauthorisation replaces its grant`() {
        val (first, _) = start()
        callback("state" to first, "code" to code)
        val old = account(accountA)
        val oldRef = old.credentialRef!!
        jdbc.update("UPDATE connected_accounts SET status = 'REAUTH_REQUIRED' WHERE id = ?", old.id)

        val (second, _) = start()
        callback("state" to second, "code" to code)

        val now = account(accountA)
        assertThat(now.status).isEqualTo(ConnectedAccount.Status.ACTIVE)
        assertThat(now.credentialRef).isNotEqualTo(oldRef)
        // The old grant is gone once no account points at it.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM oauth_credentials WHERE id = ?::uuid",
            Int::class.java, CredentialRef.idOf(oldRef).toString())).isZero()
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM polling_configurations WHERE connected_account_id = ? AND resource_type = 'LOCATIONS'",
            Int::class.java, now.id)).isEqualTo(1)
    }

    /** Google's side of a sync for [accountA]: one verified location with the six fixture reviews on two pages. */
    private fun stubReviews() {
        val location = "locations/${Random.nextLong(1_000_000_000, Long.MAX_VALUE)}"
        server.on(get(urlPathEqualTo("/v1/$accountA")), aResponse().withStatus(200).withBody("{}"))
        server.on(
            get(urlPathEqualTo("/v1/$accountA/locations")),
            aResponse().withHeader("Content-Type", "application/json").withBody(
                """{"locations":[{"name":"$location","title":"Mandu Joa Gangnam","metadata":{"hasVoiceOfMerchant":true}}]}""",
            ),
        )
        val reviews = "/v4/$accountA/$location/reviews"
        server.on(get(urlPathEqualTo(reviews)).withQueryParam("pageToken", absent()), json("reviews-list-page1.json"))
        server.on(get(urlPathEqualTo(reviews)).withQueryParam("pageToken", equalTo("rev-page-2")), json("reviews-list-page2.json"))
    }

    private fun connect() {
        val (state, _) = start()
        assertThat(callback("state" to state, "code" to code)).isEqualTo("/app/connections?oauth=connected")
    }

    private fun configuration(accountId: UUID, resourceType: String): UUID = jdbc.queryForObject(
        "SELECT id FROM polling_configurations WHERE connected_account_id = ? AND resource_type = ?",
        UUID::class.java, accountId, resourceType)!!

    private fun sync(configurationId: UUID) =
        assertThat(engine.sync(configurationId, SyncTrigger.MANUAL).status).isEqualTo(SyncResult.Status.SUCCEEDED)

    /** Connects [accountA], finds its location and syncs its reviews; returns the account's ID. */
    private fun connectAndSyncReviews(): UUID {
        stubReviews()
        connect()
        val id = account(accountA).id
        sync(configuration(id, "LOCATIONS"))
        sync(configuration(id, "REVIEWS"))
        return id
    }

    /** What the screens show of each review, with its reply. */
    private fun reviews(accountId: UUID): List<Map<String, Any?>> = jdbc.queryForList(
        """
        SELECT r.external_review_id, r.reviewer_display_name, r.reviewer_profile_photo_url, r.reviewer_is_anonymous,
               r.star_rating, r.comment, r.reply_status, i.body AS reply, r.content_purged_at
        FROM reviews r JOIN business_locations l ON l.id = r.location_id
        LEFT JOIN interactions i ON i.review_id = r.id AND i.interaction_type = 'OWNER_REPLY'
        WHERE l.connected_account_id = ? ORDER BY r.external_review_id
        """.trimIndent(), accountId)

    private fun due(configurationId: UUID): Boolean = jdbc.queryForObject(
        "SELECT next_run_at <= now() FROM polling_configurations WHERE id = ?", Boolean::class.java, configurationId)!!

    @Test
    fun `reconnecting after a disconnect brings back every review that retention purged`() {
        val id = connectAndSyncReviews()
        val before = reviews(id)
        assertThat(before).hasSize(6)
        assertThat(before.map { it["content_purged_at"] }).containsOnlyNulls()

        mvc.post("/api/oauth/accounts/$id/disconnect").andExpect { status { isOk() } }
        assertThat(retention.run().ran()).isTrue()
        assertThat(reviews(id)).hasSize(6).allSatisfy {
            assertThat(it["content_purged_at"]).isNotNull()
            assertThat(listOf(it["reviewer_display_name"], it["star_rating"], it["comment"], it["reply"])).containsOnlyNulls()
        }

        connect()
        val dueAtOnce = listOf("LOCATIONS", "REVIEWS").associateWith { due(configuration(id, it)) }
        sync(configuration(id, "REVIEWS"))

        val after = reviews(id)
        assertThat(after.filter { it["content_purged_at"] != null }.map { it["external_review_id"] })
            .describedAs("reviews still empty after the reconnect").isEmpty()
        assertThat(after).isEqualTo(before)
        assertThat(dueAtOnce).describedAs("the scheduler starts at once").isEqualTo(mapOf("LOCATIONS" to true, "REVIEWS" to true))
    }

    @Test
    fun `a reconnect starts the sync over only when the account was not active`() {
        val id = connectAndSyncReviews()
        val config = configuration(id, "REVIEWS")
        jdbc.update("UPDATE sync_cursors SET page_token = 'half-way' WHERE polling_configuration_id = ?", config)
        fun position() = jdbc.queryForMap("SELECT high_watermark, page_token FROM sync_cursors WHERE polling_configuration_id = ?", config)
        val before = position()
        assertThat(before["high_watermark"]).isNotNull()

        connect() // still active: nothing was missed or purged
        assertThat(position()).isEqualTo(before)
        assertThat(due(config)).isFalse()

        jdbc.update("UPDATE connected_accounts SET status = 'REAUTH_REQUIRED' WHERE id = ?", id)
        connect()
        assertThat(position().values).containsOnlyNulls()
        assertThat(due(config)).isTrue()
    }

    @Test
    fun `disconnect revokes at Google, deletes the tokens and disconnects every account of the grant`() {
        val (state, _) = start()
        callback("state" to state, "code" to code)
        val a = account(accountA)
        val ref = a.credentialRef!!

        mvc.post("/api/oauth/accounts/${a.id}/disconnect").andExpect {
            status { isOk() }
            jsonPath("$.status") { value("DISCONNECTED") }
            jsonPath("$.accountIds.length()") { value(2) }
        }

        server.verify(postRequestedFor(urlPathEqualTo("/revoke")).withRequestBody(equalTo("token=1%2F%2Ffake-refresh-token")))
        for (external in listOf(accountA, accountB)) {
            val account = account(external)
            assertThat(account.status).isEqualTo(ConnectedAccount.Status.DISCONNECTED)
            assertThat(account.disconnectedAt).isNotNull()
            assertThat(account.credentialRef).isNull()
            assertThat(audits("oauth.disconnected", account.id)).isEqualTo(1)
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM oauth_credentials WHERE id = ?::uuid",
            Int::class.java, CredentialRef.idOf(ref).toString())).isZero()

        mvc.post("/api/oauth/accounts/${a.id}/disconnect").andExpect { status { isConflict() } }
    }

    @Test
    fun `a failed revoke still disconnects and says so`() {
        val (state, _) = start()
        callback("state" to state, "code" to code)
        server.on(post(urlPathEqualTo("/revoke")), GoogleFakeServer.error(500))
        val a = account(accountA)

        mvc.post("/api/oauth/accounts/${a.id}/disconnect").andExpect {
            status { isOk() }
            jsonPath("$.message") { value(org.hamcrest.Matchers.containsString("revoking at the provider failed")) }
        }
        assertThat(account(accountA).status).isEqualTo(ConnectedAccount.Status.DISCONNECTED)
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM audit_events WHERE action = 'oauth.disconnected' AND entity_id = ? AND changes::text LIKE '%\"revoked\": false%'",
            Int::class.java, a.id)).isEqualTo(1)
    }
}
