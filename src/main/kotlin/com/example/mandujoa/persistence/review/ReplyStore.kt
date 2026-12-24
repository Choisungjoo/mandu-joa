package com.example.mandujoa.persistence.review

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Repository
import java.math.BigDecimal
import java.sql.ResultSet
import java.time.Instant
import java.util.UUID

/**
 * SQL for the reply flow (ADR 0006, section 5; ADR 0007): drafts as the record of what a person
 * published, publications and the Replies card.
 *
 * Every state change is one guarded statement (`WHERE status = …`), so a double click or a second
 * instance changes nothing instead of overwriting; the caller reads the returned flag. Rows have an
 * optimistic-lock `version`, so every statement bumps it. No entity is held across a provider call.
 *
 * Methods do not open transactions; the reply service groups them.
 */
@Repository
class ReplyStore(private val jdbc: NamedParameterJdbcTemplate) {

    private fun params(vararg pairs: Pair<String, Any?>) = MapSqlParameterSource().apply {
        pairs.forEach { (k, v) -> addValue(k, if (v is Instant) java.sql.Timestamp.from(v) else v) }
    }

    // --- What a reply is for --------------------------------------------------------------

    /** A review with the location and account a provider call needs. */
    data class ReviewTarget(
        val reviewId: UUID,
        val organizationId: UUID,
        val providerCode: String,
        val externalReviewId: String,
        val replyStatus: String,
        val locationId: UUID,
        val externalLocationId: String,
        val locationResourceName: String?,
        val locationStatus: String,
        val hasVoiceOfMerchant: Boolean,
        val accountId: UUID,
        val externalAccountId: String,
        val credentialRef: String?,
        val accountStatus: String,
    )

    fun reviewTarget(reviewId: UUID): ReviewTarget? = jdbc.query(
        """
        SELECT r.id, r.organization_id, r.provider_code, r.external_review_id, r.reply_status,
               l.id AS location_id, l.external_location_id, l.external_resource_name AS location_resource_name,
               l.status AS location_status, l.has_voice_of_merchant,
               a.id AS account_id, a.external_account_id, a.credential_ref, a.status AS account_status
        FROM reviews r
        JOIN business_locations l ON l.id = r.location_id
        JOIN connected_accounts a ON a.id = l.connected_account_id
        WHERE r.id = :id
        """.trimIndent(),
        params("id" to reviewId),
    ) { rs, _ ->
        ReviewTarget(
            rs.uuid("id")!!, rs.uuid("organization_id")!!, rs.getString("provider_code"), rs.getString("external_review_id"),
            rs.getString("reply_status"), rs.uuid("location_id")!!, rs.getString("external_location_id"), rs.getString("location_resource_name"),
            rs.getString("location_status"), rs.getBoolean("has_voice_of_merchant"),
            rs.uuid("account_id")!!, rs.getString("external_account_id"), rs.getString("credential_ref"),
            rs.getString("account_status"),
        )
    }.singleOrNull()

    // --- Drafts ---------------------------------------------------------------------------

    data class Draft(
        val id: UUID,
        val organizationId: UUID,
        val reviewId: UUID,
        val body: String,
        val status: String,
        val approvedAt: Instant?,
        val updatedAt: Instant,
    )

    private val draftColumns = "id, organization_id, review_id, body, status, approved_at, updated_at"

    private fun draftRow(rs: ResultSet) = Draft(
        rs.uuid("id")!!, rs.uuid("organization_id")!!, rs.uuid("review_id")!!, rs.getString("body"),
        rs.getString("status"), rs.instant("approved_at"), rs.instant("updated_at")!!,
    )

    /** The draft whose text is the review's current reply, if this app published it. */
    fun publishedDraft(reviewId: UUID): Draft? = jdbc.query(
        "SELECT $draftColumns FROM response_drafts WHERE review_id = :review AND status = 'PUBLISHED' ORDER BY updated_at DESC LIMIT 1",
        params("review" to reviewId),
    ) { rs, _ -> draftRow(rs) }.singleOrNull()

    /**
     * Before a new publish: any open draft of the review (one left by a failed publish, or by the
     * screen before ADR 0007) is replaced by the new one.
     */
    fun supersedeOpenDrafts(reviewId: UUID): Int = jdbc.update(
        """
        UPDATE response_drafts SET status = 'SUPERSEDED', updated_at = now(), version = version + 1
        WHERE review_id = :review AND status IN ($OPEN_DRAFT)
        """.trimIndent(),
        params("review" to reviewId),
    )

    /**
     * The record of a reply a person published with one press of Publish (ADR 0007): the exact text,
     * already approved, with the signed-in user as author and approver (ADR 0009). Throws
     * `DuplicateKeyException` when the review still has an open draft.
     */
    fun insertApprovedDraft(id: UUID, organizationId: UUID, reviewId: UUID, body: String, at: Instant, approvedBy: UUID?) {
        jdbc.update(
            """
            INSERT INTO response_drafts (id, organization_id, review_id, body, source, status, approved_at,
                                         created_by_user_id, approved_by_user_id)
            VALUES (:id, :organization, :review, :body, 'MANUAL', 'APPROVED', :at, :user, :user)
            """.trimIndent(),
            params("id" to id, "organization" to organizationId, "review" to reviewId, "body" to body, "at" to at, "user" to approvedBy),
        )
    }

    /** The published draft becomes the review's current reply; earlier published ones are superseded. */
    fun markDraftPublished(draftId: UUID, reviewId: UUID) {
        jdbc.update(
            """
            UPDATE response_drafts SET status = 'SUPERSEDED', updated_at = now(), version = version + 1
            WHERE review_id = :review AND status = 'PUBLISHED' AND id <> :draft
            """.trimIndent(),
            params("review" to reviewId, "draft" to draftId),
        )
        jdbc.update(
            "UPDATE response_drafts SET status = 'PUBLISHED', updated_at = now(), version = version + 1 WHERE id = :draft",
            params("draft" to draftId),
        )
    }

    /** After a delete: the published text is no longer the review's reply. */
    fun supersedePublishedDrafts(reviewId: UUID) {
        jdbc.update(
            """
            UPDATE response_drafts SET status = 'SUPERSEDED', updated_at = now(), version = version + 1
            WHERE review_id = :review AND status = 'PUBLISHED'
            """.trimIndent(),
            params("review" to reviewId),
        )
    }

    // --- Publications ---------------------------------------------------------------------

    data class Publication(
        val id: UUID,
        val organizationId: UUID,
        val draftId: UUID,
        val reviewId: UUID,
        val kind: String,
        val status: String,
        val idempotencyKey: String,
        val attemptCount: Int,
        val nextAttemptAt: Instant?,
        val publishedBody: String?,
        val externalReplyId: String?,
        val publishedAt: Instant?,
        val lastErrorCode: String?,
        val lastErrorMessage: String?,
        val createdAt: Instant,
    )

    private val publicationColumnList = listOf(
        "id", "organization_id", "draft_id", "review_id", "kind", "status", "idempotency_key", "attempt_count",
        "next_attempt_at", "published_body", "external_reply_id", "published_at", "last_error_code",
        "last_error_message", "created_at",
    )
    private val publicationColumns = publicationColumnList.joinToString(", ")

    private fun publicationRow(rs: ResultSet) = Publication(
        rs.uuid("id")!!, rs.uuid("organization_id")!!, rs.uuid("draft_id")!!, rs.uuid("review_id")!!,
        rs.getString("kind"), rs.getString("status"), rs.getString("idempotency_key"), rs.getInt("attempt_count"),
        rs.instant("next_attempt_at"), rs.getString("published_body"), rs.getString("external_reply_id"),
        rs.instant("published_at"), rs.getString("last_error_code"), rs.getString("last_error_message"),
        rs.instant("created_at")!!,
    )

    fun publication(id: UUID): Publication? = jdbc.query(
        "SELECT $publicationColumns FROM response_publications WHERE id = :id", params("id" to id),
    ) { rs, _ -> publicationRow(rs) }.singleOrNull()

    private fun publications(ids: Collection<UUID>): Map<UUID, Publication> =
        if (ids.isEmpty()) emptyMap() else jdbc.query(
            "SELECT $publicationColumns FROM response_publications WHERE id IN (:ids)", params("ids" to ids),
        ) { rs, _ -> publicationRow(rs) }.associateBy { it.id }

    /** The review's queued or running publication (at most one: `uq_response_publications_in_flight`). */
    fun inFlight(reviewId: UUID): Publication? = jdbc.query(
        "SELECT $publicationColumns FROM response_publications WHERE review_id = :review AND status IN ('QUEUED', 'IN_PROGRESS')",
        params("review" to reviewId),
    ) { rs, _ -> publicationRow(rs) }.singleOrNull()

    /**
     * Queues a publication, due at once. Its idempotency key is its own ID (ADR 0006, section 5):
     * retries reuse it, a new publish gets a new row and a new key. Throws `DuplicateKeyException`
     * when the review already has one in flight.
     */
    fun insertPublication(id: UUID, organizationId: UUID, draftId: UUID, reviewId: UUID, kind: String, body: String?) {
        jdbc.update(
            """
            INSERT INTO response_publications (
                id, organization_id, draft_id, review_id, kind, status, idempotency_key, next_attempt_at, published_body)
            VALUES (:id, :organization, :draft, :review, :kind, 'QUEUED', CAST(:id AS text), now(), :body)
            """.trimIndent(),
            params("id" to id, "organization" to organizationId, "draft" to draftId, "review" to reviewId, "kind" to kind, "body" to body),
        )
    }

    /**
     * Takes a due publication for one attempt (ADR 0006, section 5). With the in-flight index this
     * is the only guard: whoever updates the row runs the attempt, everyone else gets false.
     */
    fun claim(id: UUID): Boolean = jdbc.update(
        """
        UPDATE response_publications
        SET status = 'IN_PROGRESS', attempt_count = attempt_count + 1, updated_at = now(), version = version + 1
        WHERE id = :id AND status = 'QUEUED' AND (next_attempt_at IS NULL OR next_attempt_at <= now())
        """.trimIndent(),
        params("id" to id),
    ) == 1

    fun succeed(id: UUID, externalReplyId: String?, at: Instant): Boolean = jdbc.update(
        """
        UPDATE response_publications
        SET status = 'SUCCEEDED', external_reply_id = :reply, published_at = :at, next_attempt_at = NULL,
            last_error_code = NULL, last_error_message = NULL, updated_at = now(), version = version + 1
        WHERE id = :id AND status = 'IN_PROGRESS'
        """.trimIndent(),
        params("id" to id, "reply" to externalReplyId, "at" to at),
    ) == 1

    /** A temporary failure: back to QUEUED with the same key, due at [retryAt]. */
    fun requeue(id: UUID, errorCode: String, message: String, retryAt: Instant): Boolean = jdbc.update(
        """
        UPDATE response_publications
        SET status = 'QUEUED', next_attempt_at = :retryAt, last_error_code = :code, last_error_message = :message,
            updated_at = now(), version = version + 1
        WHERE id = :id AND status = 'IN_PROGRESS'
        """.trimIndent(),
        params("id" to id, "retryAt" to retryAt, "code" to errorCode.take(100), "message" to message),
    ) == 1

    /** A final failure; the user can publish again (a new draft and publication, a new key). */
    fun fail(id: UUID, errorCode: String, message: String): Boolean = jdbc.update(
        """
        UPDATE response_publications
        SET status = 'FAILED', next_attempt_at = NULL, last_error_code = :code, last_error_message = :message,
            updated_at = now(), version = version + 1
        WHERE id = :id AND status = 'IN_PROGRESS'
        """.trimIndent(),
        params("id" to id, "code" to errorCode.take(100), "message" to message),
    ) == 1

    /** Stops a publication waiting for a retry; one being attempted right now cannot be cancelled. */
    fun cancel(id: UUID): Boolean = jdbc.update(
        """
        UPDATE response_publications SET status = 'CANCELLED', next_attempt_at = NULL, updated_at = now(), version = version + 1
        WHERE id = :id AND status = 'QUEUED'
        """.trimIndent(),
        params("id" to id),
    ) == 1

    fun duePublicationIds(limit: Int): List<UUID> = jdbc.queryForList(
        """
        SELECT id FROM response_publications
        WHERE status = 'QUEUED' AND (next_attempt_at IS NULL OR next_attempt_at <= now())
        ORDER BY next_attempt_at NULLS FIRST
        LIMIT :limit
        """.trimIndent(),
        params("limit" to limit),
        UUID::class.java,
    )

    data class Interrupted(val id: UUID, val organizationId: UUID, val kind: String, val status: String, val attemptCount: Int)

    /**
     * Attempts still IN_PROGRESS after [staleSeconds] were cut off (a restart, a crash). They go back
     * to QUEUED with the same key, or end as FAILED when no attempt is left. A retry is safe: Google's
     * reply call overwrites, and deleting twice is harmless.
     */
    fun recoverInterrupted(staleSeconds: Long, maxAttempts: Int): List<Interrupted> = jdbc.query(
        """
        UPDATE response_publications
        SET status = CASE WHEN attempt_count >= :max THEN 'FAILED' ELSE 'QUEUED' END,
            next_attempt_at = CASE WHEN attempt_count >= :max THEN NULL ELSE now() END,
            last_error_code = 'INTERRUPTED',
            last_error_message = 'The attempt did not finish (the app may have restarted)',
            updated_at = now(), version = version + 1
        WHERE status = 'IN_PROGRESS' AND updated_at < now() - make_interval(secs => :stale)
        RETURNING id, organization_id, kind, status, attempt_count
        """.trimIndent(),
        params("max" to maxAttempts, "stale" to staleSeconds.toDouble()),
    ) { rs, _ ->
        Interrupted(rs.uuid("id")!!, rs.uuid("organization_id")!!, rs.getString("kind"), rs.getString("status"), rs.getInt("attempt_count"))
    }

    // --- Effects of a successful publication ----------------------------------------------

    fun setReplyStatus(reviewId: UUID, replyStatus: String) {
        jdbc.update(
            """
            UPDATE reviews SET reply_status = :status, updated_at = now(), version = version + 1
            WHERE id = :id AND reply_status <> :status
            """.trimIndent(),
            params("id" to reviewId, "status" to replyStatus),
        )
    }

    /** After a delete: every stored owner reply to the review is gone at the provider. */
    fun markOwnerRepliesRemoved(reviewId: UUID): Int = jdbc.update(
        """
        UPDATE interactions i SET removed_at_provider_at = now(), updated_at = now(), version = i.version + 1
        FROM reviews r
        WHERE r.id = :review AND i.interaction_type = 'OWNER_REPLY' AND i.removed_at_provider_at IS NULL
          AND (i.review_id = r.id OR (i.location_id = r.location_id AND i.external_review_id = r.external_review_id))
        """.trimIndent(),
        params("review" to reviewId),
    )

    // --- Read model for the Replies card --------------------------------------------------

    enum class Filter { ALL, UNANSWERED, REJECTED, PROBLEMS }

    data class ReplyRow(
        val reviewId: UUID,
        val locationId: UUID,
        val providerCode: String,
        val providerName: String,
        val locationName: String?,
        val hasVoiceOfMerchant: Boolean,
        val locationStatus: String,
        val accountStatus: String,
        val reviewerName: String?,
        val reviewerAnonymous: Boolean,
        val starRating: Int?,
        val comment: String?,
        val contentPurged: Boolean,
        val reviewCreatedAt: Instant?,
        val reviewUpdatedAt: Instant?,
        val replyStatus: String,
        val reply: CurrentReply?,
        val latestPublication: Publication?,
        /** True when this app published the current reply, so it may delete it (ADR 0006, section 5). */
        val replyPublishedHere: Boolean,
    )

    /** The provider's current owner reply as last synced or published, with Google's moderation. */
    data class CurrentReply(
        val body: String?,
        val at: Instant?,
        val moderationState: String?,
        val policyViolation: String?,
        val removedAt: Instant?,
    )

    /**
     * The newest [limit] reviews that match [filter], each with its current reply and latest publication.
     * The reviews are picked first and looked up afterwards: with thousands of reviews, looking up every
     * reply before the limit takes seconds.
     */
    fun replyRows(filter: Filter, limit: Int): List<ReplyRow> {
        val newestFirst = "COALESCE(r.review_updated_at, r.review_created_at, r.first_seen_at) DESC, r.id"
        val picked = when (filter) {
            Filter.ALL -> "SELECT r.* FROM reviews r ORDER BY $newestFirst LIMIT :limit"
            Filter.UNANSWERED -> "SELECT r.* FROM reviews r WHERE r.reply_status = 'UNANSWERED' ORDER BY $newestFirst LIMIT :limit"
            // Few replies are ever rejected. Not limited here: only the current reply counts, checked below.
            Filter.REJECTED -> """
                SELECT r.* FROM reviews r WHERE r.id IN (
                    SELECT x.review_id FROM interactions x
                    WHERE x.interaction_type = 'OWNER_REPLY' AND x.moderation_state = 'REJECTED' AND x.removed_at_provider_at IS NULL)
            """.trimIndent()
            // The same for replies that were not sent.
            Filter.PROBLEMS -> """
                SELECT r.* FROM reviews r WHERE r.id IN (
                    SELECT x.review_id FROM interactions x
                    WHERE x.interaction_type = 'OWNER_REPLY' AND x.moderation_state = 'REJECTED' AND x.removed_at_provider_at IS NULL)
                   OR r.id IN (SELECT f.review_id FROM response_publications f WHERE f.status = 'FAILED')
            """.trimIndent()
        }
        val rejected = "i.moderation_state = 'REJECTED' AND i.removed_at_provider_at IS NULL"
        val where = when (filter) {
            Filter.REJECTED -> rejected
            // An old failure on a review that has a reply is over; without a reply it still waits.
            Filter.PROBLEMS -> "(($rejected AND r.reply_status = 'ANSWERED') OR (pub.status = 'FAILED' " +
                "AND (r.reply_status = 'UNANSWERED' OR pub.created_at > now() - interval '$FAILURE_DAYS days')))"
            else -> "true"
        }
        val rows = jdbc.query(
            """
            WITH picked AS ($picked)
            SELECT r.id, r.location_id, r.provider_code, p.display_name AS provider_name, l.name AS location_name,
                   l.has_voice_of_merchant, l.status AS location_status, a.status AS account_status,
                   r.reviewer_display_name, r.reviewer_is_anonymous, r.star_rating, r.comment,
                   r.content_purged_at IS NOT NULL AS content_purged, r.review_created_at, r.review_updated_at, r.reply_status,
                   i.id AS reply_id, i.body AS reply_body, i.occurred_at AS reply_at, i.moderation_state, i.policy_violation,
                   i.removed_at_provider_at AS reply_removed_at,
                   pub.id AS pub_id,
                   EXISTS (SELECT 1 FROM response_drafts pd WHERE pd.review_id = r.id AND pd.status = 'PUBLISHED') AS published_here
            FROM picked r
            JOIN business_locations l ON l.id = r.location_id
            JOIN connected_accounts a ON a.id = l.connected_account_id
            JOIN integration_providers p ON p.code = r.provider_code
            LEFT JOIN LATERAL (
                SELECT x.id, x.body, x.occurred_at, x.moderation_state, x.policy_violation, x.removed_at_provider_at
                FROM interactions x
                WHERE x.interaction_type = 'OWNER_REPLY'
                  AND (x.review_id = r.id OR (x.location_id = r.location_id AND x.external_review_id = r.external_review_id))
                ORDER BY x.removed_at_provider_at IS NULL DESC, x.occurred_at DESC NULLS LAST, x.updated_at DESC
                LIMIT 1
            ) i ON true
            LEFT JOIN LATERAL (
                SELECT id, status, created_at FROM response_publications WHERE review_id = r.id ORDER BY created_at DESC LIMIT 1
            ) pub ON true
            WHERE $where
            ORDER BY $newestFirst
            LIMIT :limit
            """.trimIndent(),
            params("limit" to limit),
        ) { rs, _ ->
            val reviewId = rs.uuid("id")!!
            ReplyRow(
                reviewId = reviewId,
                locationId = rs.uuid("location_id")!!,
                providerCode = rs.getString("provider_code"),
                providerName = rs.getString("provider_name"),
                locationName = rs.getString("location_name"),
                hasVoiceOfMerchant = rs.getBoolean("has_voice_of_merchant"),
                locationStatus = rs.getString("location_status"),
                accountStatus = rs.getString("account_status"),
                reviewerName = rs.getString("reviewer_display_name"),
                reviewerAnonymous = rs.getBoolean("reviewer_is_anonymous"),
                starRating = rs.getObject("star_rating")?.let { (it as Number).toInt() },
                comment = rs.getString("comment"),
                contentPurged = rs.getBoolean("content_purged"),
                reviewCreatedAt = rs.instant("review_created_at"),
                reviewUpdatedAt = rs.instant("review_updated_at"),
                replyStatus = rs.getString("reply_status"),
                reply = rs.uuid("reply_id")?.let {
                    CurrentReply(
                        rs.getString("reply_body"), rs.instant("reply_at"), rs.getString("moderation_state"),
                        rs.getString("policy_violation"), rs.instant("reply_removed_at"),
                    )
                },
                latestPublication = null,
                replyPublishedHere = rs.getBoolean("published_here"),
            ) to rs.uuid("pub_id")
        }
        val latest = publications(rows.mapNotNull { it.second })
        return rows.map { (row, pubId) -> row.copy(latestPublication = pubId?.let(latest::get)) }
    }

    /** A publication with what it was for, for the card's history table. */
    data class PublicationRow(
        val publication: Publication,
        val providerCode: String,
        val locationName: String?,
        val reviewerName: String?,
        val starRating: Int?,
    )

    fun recentPublications(limit: Int): List<PublicationRow> = jdbc.query(
        """
        SELECT ${publicationColumnList.joinToString(", ") { "p.$it" }},
               r.provider_code, l.name AS location_name, r.reviewer_display_name, r.star_rating
        FROM response_publications p
        JOIN reviews r ON r.id = p.review_id
        JOIN business_locations l ON l.id = r.location_id
        ORDER BY p.created_at DESC
        LIMIT :limit
        """.trimIndent(),
        params("limit" to limit),
    ) { rs, _ ->
        PublicationRow(
            publicationRow(rs), rs.getString("provider_code"), rs.getString("location_name"),
            rs.getString("reviewer_display_name"), rs.getObject("star_rating")?.let { (it as Number).toInt() },
        )
    }

    /** A location's figures from its provider (ADR 0008), for the line at the top of Replies. */
    data class LocationRating(
        val locationId: UUID,
        val name: String?,
        val providerCode: String,
        val averageRating: BigDecimal?,
        val totalReviewCount: Int?,
        /** When the provider last sent the figures; null before the first review sync or after retention. */
        val fetchedAt: Instant?,
        val hasVoiceOfMerchant: Boolean,
        val voiceOfMerchantReason: String?,
    )

    /** Active locations of accounts that are still connected. */
    fun locationRatings(): List<LocationRating> = jdbc.query(
        """
        SELECT l.id, l.name, l.provider_code, l.average_rating, l.total_review_count, l.review_summary_fetched_at,
               l.has_voice_of_merchant, l.voice_of_merchant_reason
        FROM business_locations l
        JOIN connected_accounts a ON a.id = l.connected_account_id
        WHERE l.status = 'ACTIVE' AND a.status <> 'DISCONNECTED'
        ORDER BY l.name NULLS LAST, l.id
        """.trimIndent(),
        params(),
    ) { rs, _ ->
        LocationRating(
            rs.uuid("id")!!, rs.getString("name"), rs.getString("provider_code"),
            rs.getBigDecimal("average_rating"), rs.getObject("total_review_count")?.let { (it as Number).toInt() },
            rs.instant("review_summary_fetched_at"), rs.getBoolean("has_voice_of_merchant"), rs.getString("voice_of_merchant_reason"),
        )
    }

    /**
     * Whether a review at an active location of a connected account waits for a reply, or its reply was
     * not accepted. Only yes or no: stored reviews are never counted (ADR 0012 section 5).
     */
    fun anyToAnswer(): Boolean = jdbc.queryForObject(
        """
        SELECT EXISTS (
            SELECT 1 FROM reviews r
            JOIN business_locations l ON l.id = r.location_id
            JOIN connected_accounts a ON a.id = l.connected_account_id
            WHERE l.status = 'ACTIVE' AND a.status <> 'DISCONNECTED'
              AND ((r.reply_status = 'UNANSWERED' AND NOT EXISTS (
                       SELECT 1 FROM response_publications p WHERE p.review_id = r.id AND p.status IN ('QUEUED', 'IN_PROGRESS')))
                   OR (r.reply_status = 'ANSWERED' AND EXISTS (
                       SELECT 1 FROM interactions x
                       WHERE x.review_id = r.id AND x.interaction_type = 'OWNER_REPLY'
                         AND x.moderation_state = 'REJECTED' AND x.removed_at_provider_at IS NULL))))
        """.trimIndent(),
        params(), Boolean::class.java,
    )!!

    /** This app's own publications only: stored reviews are never counted (ADR 0012 section 5). */
    data class Counts(val inFlight: Int, val failedLast7Days: Int)

    fun counts(): Counts = jdbc.query(
        """
        SELECT (SELECT count(*) FROM response_publications WHERE status IN ('QUEUED', 'IN_PROGRESS')) AS in_flight,
               (SELECT count(*) FROM response_publications WHERE status = 'FAILED' AND updated_at > now() - interval '7 days') AS failed
        """.trimIndent(),
        params(),
    ) { rs, _ ->
        Counts(rs.getInt("in_flight"), rs.getInt("failed"))
    }.single()

    private fun ResultSet.uuid(column: String): UUID? = getObject(column, UUID::class.java)

    private fun ResultSet.instant(column: String): Instant? = getTimestamp(column)?.toInstant()

    companion object {
        /** How long a failed publication of a review that already has a reply is still shown as a problem. */
        const val FAILURE_DAYS = 7L
        private const val OPEN_DRAFT = "'DRAFT', 'PENDING_APPROVAL', 'APPROVED'"
    }
}
