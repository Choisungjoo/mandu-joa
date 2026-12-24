package com.example.mandujoa.api.replies

import com.example.mandujoa.PostgresTestConfiguration
import com.example.mandujoa.SignedInTestConfiguration
import com.example.mandujoa.application.sync.SyncEngine
import com.example.mandujoa.application.sync.SyncTrigger
import com.example.mandujoa.persistence.integration.ConnectedAccount
import com.example.mandujoa.persistence.integration.ConnectedAccountRepository
import com.example.mandujoa.persistence.organization.Organization
import com.example.mandujoa.persistence.organization.OrganizationRepository
import com.example.mandujoa.persistence.sync.PollingConfiguration
import com.example.mandujoa.persistence.sync.PollingConfigurationRepository
import com.example.mandujoa.provider.mock.MockProvider
import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import org.hamcrest.Matchers.hasItem
import org.hamcrest.Matchers.notNullValue
import org.hamcrest.Matchers.nullValue
import java.math.BigDecimal
import java.util.UUID

/** The Replies card's endpoints and their status codes (ADR 0006, sections 5 and 7; ADR 0007). */
@SpringBootTest(properties = ["app.provider.mode=mock", "app.polling.enabled=false"])
@AutoConfigureMockMvc
@Import(PostgresTestConfiguration::class, SignedInTestConfiguration::class)
class RepliesControllerTest(
    @Autowired private val mvc: MockMvc,
    @Autowired private val engine: SyncEngine,
    @Autowired private val organizations: OrganizationRepository,
    @Autowired private val accounts: ConnectedAccountRepository,
    @Autowired private val configurations: PollingConfigurationRepository,
    @Autowired private val jdbc: JdbcTemplate,
) {
    private val mapper = ObjectMapper()

    /** A synced mock account; returns the ID of its first review. */
    private fun review(): UUID {
        val external = "acc-${UUID.randomUUID()}"
        val org = organizations.save(Organization("Org $external", external))
        val account = accounts.save(ConnectedAccount(org, MockProvider.CODE, external))
        engine.sync(configurations.save(PollingConfiguration.forAccount(account)).id, SyncTrigger.MANUAL)
        jdbc.queryForList(
            "SELECT id FROM polling_configurations WHERE connected_account_id = ? AND resource_type = 'REVIEWS'",
            UUID::class.java, account.id,
        ).forEach { engine.sync(it, SyncTrigger.MANUAL) }
        return jdbc.queryForObject("SELECT id FROM reviews WHERE external_review_id = ?", UUID::class.java, "$external-loc-1-rev-1")!!
    }

    private fun text(value: String?) = mapper.writeValueAsString(mapOf("text" to value))

    @Test
    fun `one press of Publish answers with the outcome, and Delete reply removes it`() {
        val review = review()
        val published = mvc.post("/api/replies/reviews/$review/publish") {
            contentType = MediaType.APPLICATION_JSON
            content = text("Thanks!")
            header("X-Real-IP", "203.0.113.20")
        }.andExpect {
            status { isOk() }
            jsonPath("$.status") { value("SUCCEEDED") }
            jsonPath("$.publication.kind") { value("PUBLISH") }
            jsonPath("$.publication.publishedBody") { value("Thanks!") }
            jsonPath("$.publication.attemptCount") { value(1) }
        }.andReturn().response.contentAsString
        val draft = mapper.readTree(published).path("publication").path("draftId").asText()

        val audit = jdbc.queryForMap(
            "SELECT ip_address, actor_label FROM audit_events WHERE action = 'reply.approved' AND entity_id = ?::uuid", draft,
        )
        assertThat(audit).containsEntry("ip_address", "203.0.113.20").containsEntry("actor_label", SignedInTestConfiguration.OWNER_EMAIL)

        mvc.post("/api/replies/reviews/$review/delete-reply").andExpect {
            status { isOk() }
            jsonPath("$.publication.kind") { value("DELETE") }
        }
    }

    @Test
    fun `the draft endpoints are gone, so Publish is the only way to send a reply`() {
        val review = review()
        val draft = UUID.randomUUID()
        mvc.put("/api/replies/reviews/$review/draft") { contentType = MediaType.APPLICATION_JSON; content = text("Hi") }
            .andExpect { status { is4xxClientError() } }
        listOf("approve", "discard", "publish").forEach { action ->
            mvc.post("/api/replies/drafts/$draft/$action") { contentType = MediaType.APPLICATION_JSON; content = text("Hi") }
                .andExpect { status { is4xxClientError() } }
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM response_drafts WHERE review_id = ?", Int::class.java, review)).isZero()
        assertThat(jdbc.queryForObject("SELECT count(*) FROM response_publications WHERE review_id = ?", Int::class.java, review)).isZero()
    }

    @Test
    fun `bad input and unknown targets get 400 and 404`() {
        val review = review()
        mvc.post("/api/replies/reviews/$review/publish") { contentType = MediaType.APPLICATION_JSON; content = text(" ") }
            .andExpect { status { isBadRequest() }; jsonPath("$.status") { value("INVALID") } }
        mvc.post("/api/replies/reviews/$review/publish") { contentType = MediaType.APPLICATION_JSON; content = text("만".repeat(1366)) }
            .andExpect { status { isBadRequest() }; jsonPath("$.message") { value(org.hamcrest.Matchers.containsString("4098 bytes")) } }
        mvc.post("/api/replies/reviews/${UUID.randomUUID()}/publish") { contentType = MediaType.APPLICATION_JSON; content = text("Hi") }
            .andExpect { status { isNotFound() } }
        mvc.post("/api/replies/publications/${UUID.randomUUID()}/cancel").andExpect { status { isNotFound() } }
        mvc.post("/api/replies/reviews/$review/delete-reply").andExpect { status { isConflict() } }
        mvc.get("/api/replies?filter=nonsense").andExpect { status { isBadRequest() } }
        mvc.get("/api/replies?filter=drafts").andExpect { status { isBadRequest() } }
    }

    @Test
    fun `the card lists reviews, the publish mode and counts`() {
        review()
        mvc.get("/api/replies?filter=unanswered").andExpect {
            status { isOk() }
            header { string("Cache-Control", "no-store") }
            jsonPath("$.publishMode") { value("fake-only") }
            jsonPath("$.maxReplyBytes") { value(4096) }
            jsonPath("$.counts.inFlight") { isNumber() }
            // Stored reviews are not counted until Google answers (ADR 0012 section 5).
            jsonPath("$.counts.unanswered") { doesNotExist() }
            jsonPath("$.reviews[0].review.replyStatus") { value("UNANSWERED") }
            jsonPath("$.reviews[0].publishBlockedReason") { doesNotExist() }
        }
    }

    private fun stateOf(review: UUID, filter: String): String? = mapper.readTree(
        mvc.get("/api/replies?filter=$filter").andReturn().response.contentAsString,
    ).path("reviews").firstOrNull { it.path("review").path("reviewId").asText() == review.toString() }?.path("state")?.asText()

    @Test
    fun `each review says where it stands, and problems have their own list`() {
        val review = review()
        // Newest of all, so other tests' reviews cannot push it out of the list.
        jdbc.update("UPDATE reviews SET review_updated_at = now() + interval '1 hour' WHERE id = ?", review)
        val location = jdbc.queryForObject("SELECT location_id FROM reviews WHERE id = ?", UUID::class.java, review)
        mvc.get("/api/replies").andExpect {
            jsonPath("$.reviews[?(@.review.reviewId == '$review')].review.locationId") { value(hasItem(location.toString())) }
            jsonPath("$.reviews[?(@.review.reviewId == '$review')].needsReply") { value(hasItem(true)) }
        }
        assertThat(stateOf(review, "all")).isEqualTo("WAITING")
        assertThat(stateOf(review, "problems")).isNull()
        mvc.get("/api/app/nav").andExpect { jsonPath("$.inbox.tone") { value("ANSWER") } }

        mvc.post("/api/replies/reviews/$review/publish") { contentType = MediaType.APPLICATION_JSON; content = text("Thanks!") }
            .andExpect { status { isOk() } }
        assertThat(stateOf(review, "all")).isEqualTo("PUBLISHED")

        jdbc.update("UPDATE interactions SET moderation_state = 'REJECTED' WHERE review_id = ?", review)
        assertThat(stateOf(review, "problems")).isEqualTo("NOT_ACCEPTED")
        jdbc.update("UPDATE interactions SET moderation_state = 'APPROVED' WHERE review_id = ?", review)
        assertThat(stateOf(review, "problems")).isNull()

        jdbc.update("UPDATE response_publications SET status = 'FAILED' WHERE review_id = ?", review)
        assertThat(stateOf(review, "problems")).isEqualTo("NOT_SENT")
        // It has a reply, so an old failure is over.
        jdbc.update("UPDATE response_publications SET created_at = now() - interval '8 days' WHERE review_id = ?", review)
        assertThat(stateOf(review, "problems")).isNull()
        assertThat(stateOf(review, "all")).isEqualTo("PUBLISHED")

        jdbc.update("UPDATE response_publications SET status = 'IN_PROGRESS' WHERE review_id = ?", review)
        assertThat(stateOf(review, "all")).isEqualTo("PUBLISHING")
    }

    @Test
    fun `the card shows each location's average and count from its provider, and nothing after retention`() {
        val review = review()
        val location = jdbc.queryForMap(
            """
            SELECT l.id, l.average_rating, l.total_review_count FROM reviews r JOIN business_locations l ON l.id = r.location_id
            WHERE r.id = ?
            """.trimIndent(),
            review,
        )
        val id = location["id"]
        val path = "$.locations[?(@.locationId == '$id')]"
        assertThat(location["total_review_count"]).isNotNull()
        mvc.get("/api/replies").andExpect {
            status { isOk() }
            jsonPath("$path.averageRating") { value(hasItem((location["average_rating"] as BigDecimal).toDouble())) }
            jsonPath("$path.totalReviewCount") { value(hasItem(location["total_review_count"])) }
            jsonPath("$path.fetchedAt") { value(hasItem(notNullValue())) }
            jsonPath("$path.hasVoiceOfMerchant") { value(hasItem(true)) }
        }

        // What the retention run leaves after 30 days.
        jdbc.update(
            "UPDATE business_locations SET average_rating = NULL, total_review_count = NULL, review_summary_fetched_at = NULL WHERE id = ?",
            id,
        )
        mvc.get("/api/replies").andExpect {
            jsonPath("$path.averageRating") { value(hasItem(nullValue())) }
            jsonPath("$path.totalReviewCount") { value(hasItem(nullValue())) }
            jsonPath("$path.fetchedAt") { value(hasItem(nullValue())) }
        }
    }
}
