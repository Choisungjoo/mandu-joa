package com.example.helloworld.application.replies

import com.example.helloworld.PostgresTestConfiguration
import com.example.helloworld.application.sync.ConnectionsService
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
import com.example.helloworld.provider.ProviderException.Category
import com.example.helloworld.provider.mock.MockProvider
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * The reply flow with the mock provider and real PostgreSQL (ADR 0006, section 5): draft, approve,
 * publish, retry, delete, cancel, and every guard and audit record on the way.
 */
@SpringBootTest(properties = ["app.provider.mode=mock", "app.polling.enabled=false", "app.replies.retry.max-attempts=3"])
@Import(PostgresTestConfiguration::class)
class ReplyServiceTest(
    @Autowired private val replies: ReplyService,
    @Autowired private val engine: SyncEngine,
    @Autowired private val mock: MockProvider,
    @Autowired private val organizations: OrganizationRepository,
    @Autowired private val accounts: ConnectedAccountRepository,
    @Autowired private val configurations: PollingConfigurationRepository,
    @Autowired private val jdbc: JdbcTemplate,
) {
    private val request = RequestInfo("203.0.113.9", "test-browser", "req-1")

    /** A fresh organization and mock account, synced: two locations of five reviews, every third one answered. */
    private inner class Fixture {
        val externalAccountId = "acc-${UUID.randomUUID()}"
        val accountId: UUID
        val location = "$externalAccountId-loc-1"

        init {
            val org = organizations.save(Organization("Org $externalAccountId", externalAccountId))
            val account = accounts.save(ConnectedAccount(org, MockProvider.CODE, externalAccountId))
            accountId = account.id
            val locations = configurations.save(PollingConfiguration.forAccount(account)).id
            assertThat(engine.sync(locations, SyncTrigger.MANUAL).status).isEqualTo(SyncResult.Status.SUCCEEDED)
            listOf("REVIEWS", "INTERACTIONS").forEach { type ->
                jdbc.queryForList(
                    "SELECT id FROM polling_configurations WHERE connected_account_id = ? AND resource_type = ?",
                    UUID::class.java, accountId, type,
                ).forEach { assertThat(engine.sync(it, SyncTrigger.MANUAL).status).isEqualTo(SyncResult.Status.SUCCEEDED) }
            }
        }

        fun review(n: Int): UUID = jdbc.queryForObject(
            "SELECT id FROM reviews WHERE external_review_id = ?", UUID::class.java, "$location-rev-$n",
        )!!

        fun config(type: String): UUID = jdbc.queryForObject(
            """
            SELECT c.id FROM polling_configurations c JOIN business_locations l ON l.id = c.location_id
            WHERE c.connected_account_id = ? AND c.resource_type = ? AND l.external_location_id = ?
            """.trimIndent(),
            UUID::class.java, accountId, type, location,
        )!!

        /** Saves and approves a draft; returns its ID. */
        fun approved(review: UUID, text: String): UUID {
            val draft = replies.saveDraft(review, text, request).draft!!.id
            assertThat(replies.approve(draft, text, request).status).isEqualTo(DraftOutcome.Status.APPROVED)
            return draft
        }
    }

    private fun publication(id: UUID): Map<String, Any?> = jdbc.queryForMap(
        """
        SELECT kind, status, idempotency_key, attempt_count, next_attempt_at, last_error_code, last_error_message,
               external_reply_id, published_at, published_body
        FROM response_publications WHERE id = ?
        """.trimIndent(),
        id,
    )

    private fun draftStatus(id: UUID): String =
        jdbc.queryForObject("SELECT status FROM response_drafts WHERE id = ?", String::class.java, id)!!

    private fun replyStatus(review: UUID): String =
        jdbc.queryForObject("SELECT reply_status FROM reviews WHERE id = ?", String::class.java, review)!!

    private fun ownerReplies(review: UUID): List<Map<String, Any?>> = jdbc.queryForList(
        """
        SELECT external_interaction_id, body, removed_at_provider_at FROM interactions
        WHERE review_id = ? AND interaction_type = 'OWNER_REPLY' ORDER BY created_at
        """.trimIndent(),
        review,
    )

    private fun audits(vararg entityIds: UUID): List<Map<String, Any?>> = jdbc.queryForList(
        """
        SELECT action, actor_type, actor_label, ip_address, changes::text AS changes FROM audit_events
        WHERE entity_id IN (${entityIds.joinToString(", ") { "?" }}) ORDER BY occurred_at, action
        """.trimIndent(),
        *entityIds,
    )

    private fun makeDue(publication: UUID) {
        jdbc.update("UPDATE response_publications SET next_attempt_at = now() - interval '1 second' WHERE id = ?", publication)
    }

    @Test
    fun `a draft is approved, then published once, and every step is recorded`() {
        val f = Fixture()
        val review = f.review(1)
        val draft = replies.saveDraft(review, "  Thank you for visiting!  ", request)
        assertThat(draft.status).isEqualTo(DraftOutcome.Status.SAVED)
        assertThat(draft.draft!!.body).isEqualTo("Thank you for visiting!")
        assertThat(draft.draft!!.status).isEqualTo("DRAFT")

        assertThat(replies.approve(draft.draft!!.id, "Thank you for visiting!", request).draft!!.status).isEqualTo("APPROVED")
        val outcome = replies.publish(draft.draft!!.id, "Thank you for visiting!", request)

        assertThat(outcome.status).isEqualTo(PublishOutcome.Status.SUCCEEDED)
        val p = outcome.publication!!
        // The idempotency key is the publication's own ID (ADR 0006, section 5).
        assertThat(p.idempotencyKey).isEqualTo(p.id.toString())
        assertThat(publication(p.id)).containsEntry("status", "SUCCEEDED").containsEntry("attempt_count", 1)
            .containsEntry("published_body", "Thank you for visiting!")
        assertThat(publication(p.id)["external_reply_id"]).isEqualTo("${f.location}-rev-1-reply-1")
        assertThat(draftStatus(draft.draft!!.id)).isEqualTo("PUBLISHED")
        assertThat(replyStatus(review)).isEqualTo("ANSWERED")
        assertThat(ownerReplies(review).map { it["body"] }).containsExactly("Thank you for visiting!")

        // The next interaction sync sees the same reply under the same ID: no duplicate.
        engine.sync(f.config("INTERACTIONS"), SyncTrigger.MANUAL)
        assertThat(ownerReplies(review)).hasSize(1)

        val trail = audits(draft.draft!!.id, p.id)
        assertThat(trail.map { it["action"] }).containsExactly(
            "reply.draft_saved", "reply.approved", "reply.publish_requested", "reply.published",
        )
        assertThat(trail.take(3)).allSatisfy {
            assertThat(it["actor_type"]).isEqualTo("USER")
            assertThat(it["actor_label"]).isEqualTo(ConnectionsService.ANONYMOUS)
            assertThat(it["ip_address"]).isEqualTo("203.0.113.9")
        }
        assertThat(trail[3]["actor_type"]).isEqualTo("SYSTEM")
        assertThat(trail[1]["changes"] as String).contains(ConnectionsService.ANONYMOUS)
    }

    @Test
    fun `nothing is sent without an approval and the exact confirmed text`() {
        val f = Fixture()
        val review = f.review(2)
        val draft = replies.saveDraft(review, "Not approved yet", request).draft!!.id

        val unapproved = replies.publish(draft, "Not approved yet", request)
        assertThat(unapproved.status).isEqualTo(PublishOutcome.Status.CONFLICT)
        assertThat(unapproved.message).contains("Approve")

        replies.approve(draft, "Not approved yet", request)
        assertThat(replies.publish(draft, "Something else", request).status).isEqualTo(PublishOutcome.Status.CONFLICT)
        assertThat(replies.publish(draft, null, request).status).isEqualTo(PublishOutcome.Status.CONFLICT)

        assertThat(jdbc.queryForObject("SELECT count(*) FROM response_publications WHERE review_id = ?", Int::class.java, review)).isZero()
        assertThat(replyStatus(review)).isEqualTo("UNANSWERED")
        assertThat(audits(draft).map { it["action"] }.filter { it == "reply.publish_requested" }).hasSize(3)
        assertThat(audits(draft).last()["changes"] as String).containsPattern("\"result\":\\s*\"refused\"")
    }

    @Test
    fun `drafts must fit Google's 4096 bytes, counted in UTF-8`() {
        val f = Fixture()
        val review = f.review(1)
        assertThat(replies.saveDraft(review, "   ", request).status).isEqualTo(DraftOutcome.Status.INVALID)
        // 1366 Korean characters are 4098 bytes; 1365 plus one ASCII character are exactly 4096.
        val tooLong = replies.saveDraft(review, "만".repeat(1366), request)
        assertThat(tooLong.status).isEqualTo(DraftOutcome.Status.INVALID)
        assertThat(tooLong.message).contains("4098 bytes")
        assertThat(replies.saveDraft(review, "만".repeat(1365) + "!", request).status).isEqualTo(DraftOutcome.Status.SAVED)
        assertThat(replies.saveDraft(UUID.randomUUID(), "text", request).status).isEqualTo(DraftOutcome.Status.NOT_FOUND)
    }

    @Test
    fun `editing an approved draft withdraws the approval, and approval checks the text that was read`() {
        val f = Fixture()
        val review = f.review(1)
        val draft = f.approved(review, "First text")

        val edited = replies.saveDraft(review, "Second text", request)
        assertThat(edited.draft!!.id).isEqualTo(draft)
        assertThat(edited.draft!!.status).isEqualTo("DRAFT")
        assertThat(edited.draft!!.approvedAt).isNull()
        assertThat(audits(draft).last()["changes"] as String).containsPattern("\"approvalReset\":\\s*true")

        assertThat(replies.approve(draft, "First text", request).status).isEqualTo(DraftOutcome.Status.CONFLICT)
        assertThat(replies.approve(draft, "Second text", request).status).isEqualTo(DraftOutcome.Status.APPROVED)
        assertThat(replies.approve(draft, "Second text", request).status).isEqualTo(DraftOutcome.Status.CONFLICT)
    }

    @Test
    fun `a temporary failure is retried by the job with the same key`() {
        val f = Fixture()
        val review = f.review(1)
        val draft = f.approved(review, "Retried reply")

        mock.remote.failNext(Category.TRANSIENT)
        val first = replies.publish(draft, "Retried reply", request)
        assertThat(first.status).isEqualTo(PublishOutcome.Status.RETRYING)
        val id = first.publication!!.id
        assertThat(publication(id)).containsEntry("status", "QUEUED").containsEntry("attempt_count", 1)
            .containsEntry("last_error_code", "TRANSIENT HTTP 503")
        assertThat((publication(id)["next_attempt_at"] as java.sql.Timestamp).toInstant()).isAfter(Instant.now())
        assertThat(draftStatus(draft)).isEqualTo("APPROVED")

        // Not due yet: the job leaves it alone.
        replies.runDue()
        assertThat(publication(id)["attempt_count"]).isEqualTo(1)

        makeDue(id)
        replies.runDue()
        assertThat(publication(id)).containsEntry("status", "SUCCEEDED").containsEntry("attempt_count", 2)
            .containsEntry("idempotency_key", id.toString()).containsEntry("last_error_code", null)
        assertThat(draftStatus(draft)).isEqualTo("PUBLISHED")
        assertThat(audits(id).map { it["action"] }).containsExactly("reply.publish_requested", "reply.publish_failed", "reply.published")
        assertThat(audits(id)[1]["changes"] as String).containsPattern("\"willRetry\":\\s*true")
    }

    @Test
    fun `retries stop at max attempts, and a new publish gets a new row and key`() {
        val f = Fixture()
        val review = f.review(1)
        val draft = f.approved(review, "Unlucky reply")

        mock.remote.failNext(Category.TRANSIENT, times = 3)
        val id = replies.publish(draft, "Unlucky reply", request).publication!!.id
        repeat(2) { makeDue(id); replies.runDue() }
        assertThat(publication(id)).containsEntry("status", "FAILED").containsEntry("attempt_count", 3)
        assertThat(draftStatus(draft)).isEqualTo("APPROVED")
        assertThat(audits(id).last()["changes"] as String).containsPattern("\"willRetry\":\\s*false")

        val again = replies.publish(draft, "Unlucky reply", request)
        assertThat(again.status).isEqualTo(PublishOutcome.Status.SUCCEEDED)
        assertThat(again.publication!!.id).isNotEqualTo(id)
        assertThat(again.publication!!.idempotencyKey).isEqualTo(again.publication!!.id.toString())
    }

    @Test
    fun `a permanent failure is stored with the provider's message and not retried`() {
        val f = Fixture()
        val draft = f.approved(f.review(1), "Refused reply")
        mock.remote.failNext(Category.PERMANENT)

        val outcome = replies.publish(draft, "Refused reply", request)
        assertThat(outcome.status).isEqualTo(PublishOutcome.Status.FAILED)
        assertThat(outcome.message).isEqualTo("Mock bad request")
        assertThat(publication(outcome.publication!!.id)).containsEntry("status", "FAILED")
            .containsEntry("last_error_code", "PERMANENT HTTP 400").containsEntry("last_error_message", "Mock bad request")
            .containsEntry("next_attempt_at", null)
    }

    @Test
    fun `an expired authorization fails the publication and asks for reconnection`() {
        val f = Fixture()
        val draft = f.approved(f.review(1), "Reply")
        mock.remote.failNext(Category.AUTH_EXPIRED)

        assertThat(replies.publish(draft, "Reply", request).status).isEqualTo(PublishOutcome.Status.FAILED)
        assertThat(jdbc.queryForObject("SELECT status FROM connected_accounts WHERE id = ?", String::class.java, f.accountId))
            .isEqualTo("REAUTH_REQUIRED")
        // Further requests are refused before anything is sent.
        val second = replies.publish(draft, "Reply", request)
        assertThat(second.status).isEqualTo(PublishOutcome.Status.REFUSED)
        assertThat(second.message).contains("reconnected")
        mock.remote.restoreAuth(f.externalAccountId)
    }

    @Test
    fun `a newer reply supersedes the published one, and deleting removes it`() {
        val f = Fixture()
        val review = f.review(1)
        val first = f.approved(review, "First reply")
        replies.publish(first, "First reply", request)
        val second = f.approved(review, "Second reply")
        assertThat(replies.publish(second, "Second reply", request).status).isEqualTo(PublishOutcome.Status.SUCCEEDED)
        assertThat(draftStatus(first)).isEqualTo("SUPERSEDED")
        assertThat(draftStatus(second)).isEqualTo("PUBLISHED")

        val deleted = replies.deleteReply(review, request)
        assertThat(deleted.status).isEqualTo(PublishOutcome.Status.SUCCEEDED)
        assertThat(publication(deleted.publication!!.id)).containsEntry("kind", "DELETE").containsEntry("status", "SUCCEEDED")
        assertThat(replyStatus(review)).isEqualTo("UNANSWERED")
        assertThat(ownerReplies(review)).allSatisfy { assertThat(it["removed_at_provider_at"]).isNotNull() }
        assertThat(draftStatus(second)).isEqualTo("SUPERSEDED")
        assertThat(audits(deleted.publication!!.id).map { it["action"] }).containsExactly("reply.delete_requested", "reply.deleted")

        // Nothing left to delete; the provider agrees at the next review sync.
        assertThat(replies.deleteReply(review, request).status).isEqualTo(PublishOutcome.Status.CONFLICT)
        engine.sync(f.config("REVIEWS"), SyncTrigger.MANUAL)
        assertThat(replyStatus(review)).isEqualTo("UNANSWERED")
    }

    @Test
    fun `a reply not published from this app cannot be deleted here`() {
        val f = Fixture()
        val review = f.review(3) // the mock seeds a reply to every third review
        assertThat(replyStatus(review)).isEqualTo("ANSWERED")

        val outcome = replies.deleteReply(review, request)
        assertThat(outcome.status).isEqualTo(PublishOutcome.Status.CONFLICT)
        assertThat(outcome.message).contains("not published from this app")
        assertThat(ownerReplies(review)).allSatisfy { assertThat(it["removed_at_provider_at"]).isNull() }
        assertThat(audits(review).last()["action"]).isEqualTo("reply.delete_requested")
    }

    @Test
    fun `one reply action per review at a time, and a waiting retry can be cancelled`() {
        val f = Fixture()
        val review = f.review(1)
        val draft = f.approved(review, "Queued reply")
        mock.remote.failNext(Category.RATE_LIMITED, retryAfter = Duration.ofMinutes(10))
        val queued = replies.publish(draft, "Queued reply", request).publication!!
        assertThat(queued.nextAttemptAt).isAfter(Instant.now().plus(Duration.ofMinutes(9)))

        assertThat(replies.saveDraft(review, "Changed meanwhile", request).status).isEqualTo(DraftOutcome.Status.CONFLICT)
        assertThat(replies.discard(draft, request).status).isEqualTo(DraftOutcome.Status.CONFLICT)
        assertThat(replies.attempt(queued.id).status).isEqualTo(PublishOutcome.Status.CONFLICT) // not due

        val cancelled = replies.cancel(queued.id, request)
        assertThat(cancelled.status).isEqualTo(PublishOutcome.Status.CANCELLED)
        assertThat(replies.cancel(queued.id, request).status).isEqualTo(PublishOutcome.Status.CONFLICT)
        assertThat(audits(queued.id).map { it["action"] }).contains("reply.publish_cancelled")

        assertThat(replies.publish(draft, "Queued reply", request).status).isEqualTo(PublishOutcome.Status.SUCCEEDED)
    }

    @Test
    fun `an attempt cut off by a restart is queued again and finished by the job`() {
        val f = Fixture()
        val review = f.review(1)
        val draft = f.approved(review, "Interrupted reply")
        mock.remote.failNext(Category.TRANSIENT)
        val id = replies.publish(draft, "Interrupted reply", request).publication!!.id
        // As if the app died during the second attempt, ten minutes ago.
        jdbc.update(
            "UPDATE response_publications SET status = 'IN_PROGRESS', attempt_count = 2, updated_at = now() - interval '10 minutes' WHERE id = ?",
            id,
        )

        replies.runDue()
        assertThat(publication(id)).containsEntry("status", "SUCCEEDED").containsEntry("attempt_count", 3)
        assertThat(audits(id).map { it["action"] }).containsSubsequence("reply.publish_failed", "reply.publish_failed", "reply.published")
        assertThat(audits(id).map { it["changes"] as String }).anyMatch { it.contains("INTERRUPTED") }
    }

    @Test
    fun `the card lists reviews with drafts, replies and the latest publication`() {
        val f = Fixture()
        val draft = f.approved(f.review(1), "Listed reply")
        mock.remote.failNext(Category.PERMANENT)
        replies.publish(draft, "Listed reply", request)

        // Other tests share the database: list everything rather than the card's usual 30.
        val view = replies.replies(ReplyFilter.DRAFTS, limit = 100_000)
        val row = view.reviews.single { it.review.reviewId == f.review(1) }
        assertThat(row.review.draft!!.status).isEqualTo("APPROVED")
        assertThat(row.review.latestPublication!!.status).isEqualTo("FAILED")
        assertThat(row.review.latestPublication!!.lastErrorMessage).isEqualTo("Mock bad request")
        assertThat(row.publishBlockedReason).isNull()
        assertThat(row.canDeleteReply).isFalse()
        assertThat(view.publishMode).isEqualTo("fake-only")
        assertThat(view.recentPublications.map { it.publication.id }).contains(row.review.latestPublication!!.id)

        val answered = replies.replies(ReplyFilter.ALL, limit = 100_000).reviews.single { it.review.reviewId == f.review(3) }
        assertThat(answered.review.reply!!.body).isNotBlank()
        assertThat(answered.canDeleteReply).isFalse() // not published from this app
        assertThat(replies.replies(ReplyFilter.UNANSWERED, limit = 100_000).reviews.map { it.review.reviewId })
            .contains(f.review(2)).doesNotContain(f.review(3))
    }
}
