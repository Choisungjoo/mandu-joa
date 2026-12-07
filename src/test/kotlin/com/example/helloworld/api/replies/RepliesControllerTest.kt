package com.example.helloworld.api.replies

import com.example.helloworld.PostgresTestConfiguration
import com.example.helloworld.application.sync.SyncEngine
import com.example.helloworld.application.sync.SyncTrigger
import com.example.helloworld.persistence.integration.ConnectedAccount
import com.example.helloworld.persistence.integration.ConnectedAccountRepository
import com.example.helloworld.persistence.organization.Organization
import com.example.helloworld.persistence.organization.OrganizationRepository
import com.example.helloworld.persistence.sync.PollingConfiguration
import com.example.helloworld.persistence.sync.PollingConfigurationRepository
import com.example.helloworld.provider.mock.MockProvider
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
import java.util.UUID

/** The Replies card's endpoints and their status codes (ADR 0006, sections 5 and 7). */
@SpringBootTest(properties = ["app.provider.mode=mock", "app.polling.enabled=false"])
@AutoConfigureMockMvc
@Import(PostgresTestConfiguration::class)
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
    fun `draft, approve and publish answer with the outcome`() {
        val review = review()
        val saved = mvc.put("/api/replies/reviews/$review/draft") {
            contentType = MediaType.APPLICATION_JSON
            content = text("Thanks!")
            header("X-Real-IP", "203.0.113.20")
        }.andExpect {
            status { isOk() }
            jsonPath("$.status") { value("SAVED") }
            jsonPath("$.draft.status") { value("DRAFT") }
        }.andReturn().response.contentAsString
        val draft = mapper.readTree(saved).path("draft").path("id").asText()

        mvc.post("/api/replies/drafts/$draft/publish") { contentType = MediaType.APPLICATION_JSON; content = text("Thanks!") }
            .andExpect { status { isConflict() } }
        mvc.post("/api/replies/drafts/$draft/approve") { contentType = MediaType.APPLICATION_JSON; content = text("Thanks!") }
            .andExpect { status { isOk() }; jsonPath("$.draft.status") { value("APPROVED") } }
        mvc.post("/api/replies/drafts/$draft/publish") { contentType = MediaType.APPLICATION_JSON; content = text("Thanks!") }
            .andExpect {
                status { isOk() }
                jsonPath("$.status") { value("SUCCEEDED") }
                jsonPath("$.publication.kind") { value("PUBLISH") }
                jsonPath("$.publication.attemptCount") { value(1) }
            }

        val audit = jdbc.queryForMap(
            "SELECT ip_address, actor_label FROM audit_events WHERE action = 'reply.draft_saved' AND entity_id = ?::uuid", draft,
        )
        assertThat(audit).containsEntry("ip_address", "203.0.113.20").containsEntry("actor_label", "anonymous (no login)")

        mvc.post("/api/replies/reviews/$review/delete-reply").andExpect {
            status { isOk() }
            jsonPath("$.publication.kind") { value("DELETE") }
        }
    }

    @Test
    fun `bad input and unknown targets get 400 and 404`() {
        val review = review()
        mvc.put("/api/replies/reviews/$review/draft") { contentType = MediaType.APPLICATION_JSON; content = text(" ") }
            .andExpect { status { isBadRequest() }; jsonPath("$.status") { value("INVALID") } }
        mvc.put("/api/replies/reviews/${UUID.randomUUID()}/draft") { contentType = MediaType.APPLICATION_JSON; content = text("Hi") }
            .andExpect { status { isNotFound() } }
        mvc.post("/api/replies/drafts/${UUID.randomUUID()}/approve").andExpect { status { isNotFound() } }
        mvc.post("/api/replies/publications/${UUID.randomUUID()}/cancel").andExpect { status { isNotFound() } }
        mvc.post("/api/replies/reviews/$review/delete-reply").andExpect { status { isConflict() } }
        mvc.get("/api/replies?filter=nonsense").andExpect { status { isBadRequest() } }
    }

    @Test
    fun `the card lists reviews, the publish mode and counts`() {
        review()
        mvc.get("/api/replies?filter=unanswered").andExpect {
            status { isOk() }
            header { string("Cache-Control", "no-store") }
            jsonPath("$.publishMode") { value("fake-only") }
            jsonPath("$.maxReplyBytes") { value(4096) }
            jsonPath("$.counts.unanswered") { exists() }
            jsonPath("$.reviews[0].review.replyStatus") { value("UNANSWERED") }
            jsonPath("$.reviews[0].publishBlockedReason") { doesNotExist() }
        }
    }
}
