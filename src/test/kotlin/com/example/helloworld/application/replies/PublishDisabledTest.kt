package com.example.helloworld.application.replies

import com.example.helloworld.PostgresTestConfiguration
import com.example.helloworld.application.sync.RequestInfo
import com.example.helloworld.application.sync.SyncEngine
import com.example.helloworld.application.sync.SyncTrigger
import com.example.helloworld.persistence.integration.ConnectedAccount
import com.example.helloworld.persistence.integration.ConnectedAccountRepository
import com.example.helloworld.persistence.organization.Organization
import com.example.helloworld.persistence.organization.OrganizationRepository
import com.example.helloworld.persistence.sync.PollingConfiguration
import com.example.helloworld.persistence.sync.PollingConfigurationRepository
import com.example.helloworld.provider.mock.MockProvider
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import java.util.UUID

/** With `publish-mode=disabled` (prod) drafts still work, but nothing is ever sent (ADR 0006, section 5). */
@SpringBootTest(properties = ["app.provider.mode=mock", "app.polling.enabled=false", "app.replies.publish-mode=disabled"])
@Import(PostgresTestConfiguration::class)
class PublishDisabledTest(
    @Autowired private val replies: ReplyService,
    @Autowired private val engine: SyncEngine,
    @Autowired private val organizations: OrganizationRepository,
    @Autowired private val accounts: ConnectedAccountRepository,
    @Autowired private val configurations: PollingConfigurationRepository,
    @Autowired private val jdbc: JdbcTemplate,
) {
    @Test
    fun `an approved draft is refused, audited and never queued`() {
        val external = "acc-${UUID.randomUUID()}"
        val org = organizations.save(Organization("Org $external", external))
        val account = accounts.save(ConnectedAccount(org, MockProvider.CODE, external))
        engine.sync(configurations.save(PollingConfiguration.forAccount(account)).id, SyncTrigger.MANUAL)
        jdbc.queryForList("SELECT id FROM polling_configurations WHERE connected_account_id = ? AND resource_type = 'REVIEWS'",
            UUID::class.java, account.id).forEach { engine.sync(it, SyncTrigger.MANUAL) }
        val review = jdbc.queryForObject("SELECT id FROM reviews WHERE external_review_id = ?", UUID::class.java, "$external-loc-1-rev-1")!!
        val request = RequestInfo(null, null)

        val draft = replies.saveDraft(review, "Hello", request).draft!!.id
        replies.approve(draft, "Hello", request)
        val outcome = replies.publish(draft, "Hello", request)

        assertThat(outcome.status).isEqualTo(PublishOutcome.Status.REFUSED)
        assertThat(outcome.message).contains("disabled")
        assertThat(jdbc.queryForObject("SELECT count(*) FROM response_publications WHERE review_id = ?", Int::class.java, review)).isZero()
        assertThat(jdbc.queryForObject(
            "SELECT changes::text FROM audit_events WHERE entity_id = ? AND action = 'reply.publish_requested'", String::class.java, draft,
        )).containsPattern("\"result\":\\s*\"refused\"")

        val view = replies.replies(ReplyFilter.DRAFTS, limit = 100_000)
        assertThat(view.publishMode).isEqualTo("disabled")
        assertThat(view.publishRefusals).containsKey("MOCK")
        assertThat(view.reviews.single { it.review.reviewId == review }.publishBlockedReason).contains("disabled")
    }
}
