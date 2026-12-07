package com.example.helloworld.provider.google

import com.example.helloworld.PostgresTestConfiguration
import com.example.helloworld.application.replies.PublishOutcome
import com.example.helloworld.application.replies.ReplyService
import com.example.helloworld.application.sync.RequestInfo
import com.example.helloworld.application.sync.SyncEngine
import com.example.helloworld.application.sync.SyncResult
import com.example.helloworld.application.sync.SyncTrigger
import com.github.tomakehurst.wiremock.WireMockServer
import com.github.tomakehurst.wiremock.client.WireMock.deleteRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.equalToJson
import com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor
import com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo
import com.github.tomakehurst.wiremock.core.WireMockConfiguration.options
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.AfterAll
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
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Timestamp
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.io.path.copyTo
import kotlin.io.path.createDirectories
import kotlin.io.path.listDirectoryEntries

/**
 * The fake Google of the dev demo (ADR 0006, section 6), exactly as the `test-google` container
 * serves it: the WireMock mappings in `test-google/mappings` with the fixtures in
 * `src/test/resources/google`. Driven end to end through the real app: consent page, callback,
 * discovery, sync, then draft, approve, publish and delete a reply.
 */
@SpringBootTest(
    properties = [
        "app.polling.enabled=false",
        // The fake consent page only accepts the dev callback, as Google only accepts registered ones.
        "app.google.redirect-uri=$CALLBACK",
    ],
)
@AutoConfigureMockMvc
@Import(PostgresTestConfiguration::class)
class DevFakeGoogleTest(
    @Autowired private val mvc: MockMvc,
    @Autowired private val engine: SyncEngine,
    @Autowired private val replies: ReplyService,
    @Autowired private val jdbc: JdbcTemplate,
) {
    companion object {
        private val server: WireMockServer = WireMockServer(
            options().dynamicPort().usingFilesUnderDirectory(containerLayout().toString()),
        ).also { it.start() }

        /** The container's layout: mappings/ and __files/ under one root. */
        private fun containerLayout(): Path {
            val root = Files.createTempDirectory("test-google")
            for ((from, to) in listOf("test-google/mappings" to "mappings", "src/test/resources/google" to "__files")) {
                val target = root.resolve(to).createDirectories()
                Path.of(from).listDirectoryEntries().forEach { it.copyTo(target.resolve(it.fileName.toString())) }
            }
            return root
        }

        @JvmStatic
        @DynamicPropertySource
        fun google(registry: DynamicPropertyRegistry) {
            GoogleFakeServer.properties(server).forEach { (k, v) -> registry.add(k) { v } }
            registry.add("app.google.auth-uri") { "${server.baseUrl()}/o/oauth2/v2/auth" }
        }

        @JvmStatic
        @AfterAll
        fun stop() = server.stop()

        private const val SEOUL = "accounts/108450000000000000001"
        private const val TEXT = "소중한 의견 감사합니다. \"다음에는\" 더 따뜻하게\n드실 수 있도록 하겠습니다."
    }

    private val http = HttpClient.newHttpClient()
    private val request = RequestInfo("198.51.100.9", "dev-fake-google-test")

    private fun query(url: String, name: String): String? =
        UriComponentsBuilder.fromUriString(url).build().queryParams.getFirst(name)?.let { URLDecoder.decode(it, Charsets.UTF_8) }

    /** Start, then the fake consent page; returns the page and the `state` the app sent. */
    private fun consentPage(): Pair<String, String> {
        val consentUrl = mvc.get("/api/oauth/google/start").andExpect { status { isFound() } }
            .andReturn().response.getHeader("Location")!!
        val page = http.send(HttpRequest.newBuilder(URI(consentUrl)).build(), HttpResponse.BodyHandlers.ofString())
        assertThat(page.statusCode()).isEqualTo(200)
        assertThat(page.body()).contains("FAKE GOOGLE").contains("test-client")
        return page.body() to query(consentUrl, "state")!!
    }

    private fun link(page: String, cssClass: String): String =
        Regex("""<a class="$cssClass" href="([^"]+)">""").find(page)!!.groupValues[1].replace("&amp;", "&")

    private fun follow(link: String): String {
        assertThat(link).startsWith("$CALLBACK?")
        val path = link.removePrefix("http://mandujoa.local")
        return mvc.get(URI(path)).andExpect { status { isFound() } }.andReturn().response.getHeader("Location")!!
    }

    private fun accountId(external: String): UUID = jdbc.queryForObject(
        "SELECT id FROM connected_accounts WHERE provider_code = 'GOOGLE_BUSINESS_PROFILE' AND external_account_id = ?",
        UUID::class.java, external,
    )!!

    private fun configurations(account: UUID, type: String): List<UUID> = jdbc.queryForList(
        "SELECT id FROM polling_configurations WHERE connected_account_id = ? AND resource_type = ? AND enabled",
        UUID::class.java, account, type,
    )

    @Test
    fun `consent, connect, sync, then publish and delete a reply against the dev fake`() {
        // Allow on the consent page returns to the dev callback with the fake code and the same state.
        val (page, state) = consentPage()
        val allow = link(page, "allow")
        assertThat(query(allow, "state")).isEqualTo(state)
        assertThat(follow(allow)).isEqualTo("/app/connections?oauth=connected")

        // Discovery found both fixture accounts; Test connection answers.
        val seoul = accountId(SEOUL)
        accountId("accounts/108450000000000000002")
        mvc.post("/api/sync/accounts/$seoul/check").andExpect { status { isOk() } }

        // Locations, then the reviews of the verified location (9001).
        configurations(seoul, "LOCATIONS").forEach {
            assertThat(engine.sync(it, SyncTrigger.MANUAL).status).isEqualTo(SyncResult.Status.SUCCEEDED)
        }
        val reviewConfigs = configurations(seoul, "REVIEWS")
        assertThat(reviewConfigs).hasSize(1)
        assertThat(engine.sync(reviewConfigs.single(), SyncTrigger.MANUAL).status).isEqualTo(SyncResult.Status.SUCCEEDED)
        assertThat(jdbc.queryForList(
            "SELECT r.external_review_id FROM reviews r JOIN business_locations l ON l.id = r.location_id WHERE l.connected_account_id = ?",
            String::class.java, seoul,
        )).containsExactlyInAnyOrder("AbFvOqkR5", "AbFvOqkR4", "AbFvOqkR3", "AbFvOqkR2", "AbFvOqkR1", "AbFvOqkR0")

        // Draft → approve → publish to the unanswered AbFvOqkR2; the fake echoes the comment.
        val review = jdbc.queryForObject(
            "SELECT r.id FROM reviews r JOIN business_locations l ON l.id = r.location_id WHERE l.connected_account_id = ? AND r.external_review_id = 'AbFvOqkR2'",
            UUID::class.java, seoul,
        )!!
        val draft = replies.saveDraft(review, TEXT, request).draft!!.id
        replies.approve(draft, TEXT, request)
        val published = replies.publish(draft, TEXT, request)
        assertThat(published.status).isEqualTo(PublishOutcome.Status.SUCCEEDED)
        val replyPath = "/v4/$SEOUL/locations/9001/reviews/AbFvOqkR2/reply"
        server.verify(1, putRequestedFor(urlPathEqualTo(replyPath)).withRequestBody(equalToJson("""{"comment": ${json(TEXT)}}""")))
        val reply = jdbc.queryForMap(
            "SELECT body, moderation_state, occurred_at FROM interactions WHERE review_id = ? AND external_interaction_id = ?",
            review, "$SEOUL/locations/9001/reviews/AbFvOqkR2/reply",
        )
        assertThat(reply["body"]).isEqualTo(TEXT)
        assertThat(reply["moderation_state"]).isEqualTo("PENDING")
        assertThat((reply["occurred_at"] as Timestamp).toInstant()).isCloseTo(Instant.now(), within(5, ChronoUnit.MINUTES))

        // Delete the reply this app published.
        assertThat(replies.deleteReply(review, request).status).isEqualTo(PublishOutcome.Status.SUCCEEDED)
        server.verify(1, deleteRequestedFor(urlPathEqualTo(replyPath)))
        assertThat(jdbc.queryForObject("SELECT reply_status FROM reviews WHERE id = ?", String::class.java, review)).isEqualTo("UNANSWERED")
    }

    @Test
    fun `Deny on the consent page is a failed attempt`() {
        val (page, state) = consentPage()
        val deny = link(page, "deny")
        assertThat(query(deny, "error")).isEqualTo("access_denied")
        assertThat(query(deny, "state")).isEqualTo(state)
        assertThat(follow(deny)).isEqualTo("/app/connections?oauth=failed")
    }

    @Test
    fun `the consent page refuses an unregistered redirect URI without echoing it`() {
        val evil = "https://evil.example/steal"
        val url = "${server.baseUrl()}/o/oauth2/v2/auth?response_type=code&state=s&redirect_uri=" + URLEncoder.encode(evil, Charsets.UTF_8)
        val page = http.send(HttpRequest.newBuilder(URI(url)).build(), HttpResponse.BodyHandlers.ofString())
        assertThat(page.statusCode()).isEqualTo(400)
        assertThat(page.body()).doesNotContain("evil.example")
    }

    private fun json(text: String): String = com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(text)
}

private const val CALLBACK = "http://mandujoa.local/api/oauth/google/callback"
