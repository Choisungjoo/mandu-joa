package com.example.helloworld.persistence.review;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * Idempotent writes for records pulled from a provider. Each call inserts the
 * record or updates the existing row with the same provider identifiers, in a
 * single statement, so concurrent or repeated syncs cannot create duplicates.
 *
 * <p>Every upsert refreshes {@code provider_data_fetched_at} and clears
 * {@code content_purged_at}: re-fetching from the provider restarts the
 * retention clock.
 */
@Repository
public class ProviderRecordUpserter {

    public record UpsertResult(UUID id, boolean inserted) {}

    public record LocationData(
            UUID organizationId, UUID connectedAccountId, String providerCode, String locationType,
            String externalLocationId, String externalResourceName, String externalPlaceId,
            String name, String address, String phone, String websiteUrl, String rawPayloadJson,
            boolean voiceOfMerchant, String voiceOfMerchantReason) {}

    public record ReviewData(
            UUID organizationId, UUID locationId, String providerCode,
            String externalReviewId, String externalResourceName,
            String reviewerDisplayName, String reviewerProfilePhotoUrl, boolean reviewerAnonymous,
            Short starRating, String comment, String languageCode,
            Instant reviewCreatedAt, Instant reviewUpdatedAt, Review.ReplyStatus replyStatus,
            String rawPayloadJson) {}

    private static final String UPSERT_LOCATION = """
            INSERT INTO business_locations (
                organization_id, connected_account_id, provider_code, location_type,
                external_location_id, external_resource_name, external_place_id,
                name, address, phone, website_url, raw_payload, provider_data_fetched_at,
                has_voice_of_merchant, voice_of_merchant_reason)
            VALUES (
                :organizationId, :connectedAccountId, :providerCode, :locationType,
                :externalLocationId, :externalResourceName, :externalPlaceId,
                :name, :address, :phone, :websiteUrl, CAST(:rawPayload AS jsonb), now(),
                :voiceOfMerchant, :voiceOfMerchantReason)
            ON CONFLICT ON CONSTRAINT uq_business_locations_external DO UPDATE SET
                connected_account_id     = EXCLUDED.connected_account_id,
                location_type            = EXCLUDED.location_type,
                external_resource_name   = EXCLUDED.external_resource_name,
                external_place_id        = EXCLUDED.external_place_id,
                name                     = EXCLUDED.name,
                address                  = EXCLUDED.address,
                phone                    = EXCLUDED.phone,
                website_url              = EXCLUDED.website_url,
                raw_payload              = EXCLUDED.raw_payload,
                has_voice_of_merchant    = EXCLUDED.has_voice_of_merchant,
                voice_of_merchant_reason = EXCLUDED.voice_of_merchant_reason,
                status                   = CASE WHEN business_locations.status = 'REMOVED_AT_PROVIDER'
                                                THEN 'ACTIVE' ELSE business_locations.status END,
                provider_data_fetched_at = now(),
                content_purged_at        = NULL,
                updated_at               = now(),
                version                  = business_locations.version + 1
            RETURNING id, (xmax = 0) AS inserted
            """;

    private static final String UPSERT_REVIEW = """
            INSERT INTO reviews (
                organization_id, location_id, provider_code, external_review_id, external_resource_name,
                reviewer_display_name, reviewer_profile_photo_url, reviewer_is_anonymous,
                star_rating, comment, language_code, review_created_at, review_updated_at,
                reply_status, raw_payload, provider_data_fetched_at)
            VALUES (
                :organizationId, :locationId, :providerCode, :externalReviewId, :externalResourceName,
                :reviewerDisplayName, :reviewerProfilePhotoUrl, :reviewerAnonymous,
                :starRating, :comment, :languageCode, :reviewCreatedAt, :reviewUpdatedAt,
                :replyStatus, CAST(:rawPayload AS jsonb), now())
            ON CONFLICT ON CONSTRAINT uq_reviews_external DO UPDATE SET
                external_resource_name     = EXCLUDED.external_resource_name,
                reviewer_display_name      = EXCLUDED.reviewer_display_name,
                reviewer_profile_photo_url = EXCLUDED.reviewer_profile_photo_url,
                reviewer_is_anonymous      = EXCLUDED.reviewer_is_anonymous,
                star_rating                = EXCLUDED.star_rating,
                comment                    = EXCLUDED.comment,
                language_code              = EXCLUDED.language_code,
                review_created_at          = EXCLUDED.review_created_at,
                review_updated_at          = EXCLUDED.review_updated_at,
                reply_status               = EXCLUDED.reply_status,
                raw_payload                = EXCLUDED.raw_payload,
                provider_data_fetched_at   = now(),
                removed_at_provider_at     = NULL,
                content_purged_at          = NULL,
                updated_at                 = now(),
                version                    = reviews.version + 1
            RETURNING id, (xmax = 0) AS inserted
            """;

    /**
     * An interaction (reply, comment, question...). {@code externalReviewId} links it to its review
     * when that review is already stored; otherwise {@link #upsertReview} links it when the review
     * arrives (ADR 0005 amendment, V7). {@code moderationState} and {@code policyViolation} are the
     * provider's review of our own reply (ADR 0006); null for providers without moderation.
     */
    public record InteractionData(
            UUID organizationId, UUID locationId, String providerCode,
            String externalInteractionId, String interactionType, String externalReviewId,
            String authorType, String authorDisplayName, String body, Instant occurredAt,
            String rawPayloadJson, String moderationState, String policyViolation) {}

    private static final String UPSERT_INTERACTION = """
            INSERT INTO interactions (
                organization_id, location_id, review_id, external_review_id, provider_code, external_interaction_id,
                interaction_type, author_type, author_display_name, body, occurred_at,
                raw_payload, provider_data_fetched_at, moderation_state, policy_violation)
            VALUES (
                :organizationId, :locationId,
                (SELECT r.id FROM reviews r WHERE r.location_id = :locationId AND r.external_review_id = :externalReviewId),
                :externalReviewId, :providerCode, :externalInteractionId,
                :interactionType, :authorType, :authorDisplayName, :body, :occurredAt,
                CAST(:rawPayload AS jsonb), now(), :moderationState, :policyViolation)
            ON CONFLICT ON CONSTRAINT uq_interactions_external DO UPDATE SET
                review_id                = COALESCE(EXCLUDED.review_id, interactions.review_id),
                external_review_id       = EXCLUDED.external_review_id,
                author_type              = EXCLUDED.author_type,
                author_display_name      = EXCLUDED.author_display_name,
                body                     = EXCLUDED.body,
                occurred_at              = EXCLUDED.occurred_at,
                raw_payload              = EXCLUDED.raw_payload,
                moderation_state         = EXCLUDED.moderation_state,
                policy_violation         = EXCLUDED.policy_violation,
                provider_data_fetched_at = now(),
                removed_at_provider_at   = NULL,
                content_purged_at        = NULL,
                updated_at               = now(),
                version                  = interactions.version + 1
            RETURNING id, (xmax = 0) AS inserted
            """;

    private final NamedParameterJdbcTemplate jdbc;

    public ProviderRecordUpserter(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public UpsertResult upsertLocation(LocationData d) {
        var params = new MapSqlParameterSource()
                .addValue("organizationId", d.organizationId())
                .addValue("connectedAccountId", d.connectedAccountId())
                .addValue("providerCode", d.providerCode())
                .addValue("locationType", d.locationType() == null ? "LOCATION" : d.locationType())
                .addValue("externalLocationId", d.externalLocationId())
                .addValue("externalResourceName", d.externalResourceName())
                .addValue("externalPlaceId", d.externalPlaceId())
                .addValue("name", d.name())
                .addValue("address", d.address())
                .addValue("phone", d.phone())
                .addValue("websiteUrl", d.websiteUrl())
                .addValue("rawPayload", d.rawPayloadJson())
                .addValue("voiceOfMerchant", d.voiceOfMerchant())
                .addValue("voiceOfMerchantReason", d.voiceOfMerchantReason());
        return run(UPSERT_LOCATION, params);
    }

    @Transactional
    public UpsertResult upsertReview(ReviewData d) {
        var params = new MapSqlParameterSource()
                .addValue("organizationId", d.organizationId())
                .addValue("locationId", d.locationId())
                .addValue("providerCode", d.providerCode())
                .addValue("externalReviewId", d.externalReviewId())
                .addValue("externalResourceName", d.externalResourceName())
                .addValue("reviewerDisplayName", d.reviewerDisplayName())
                .addValue("reviewerProfilePhotoUrl", d.reviewerProfilePhotoUrl())
                .addValue("reviewerAnonymous", d.reviewerAnonymous())
                .addValue("starRating", d.starRating())
                .addValue("comment", d.comment())
                .addValue("languageCode", d.languageCode())
                .addValue("reviewCreatedAt", ts(d.reviewCreatedAt()))
                .addValue("reviewUpdatedAt", ts(d.reviewUpdatedAt()))
                .addValue("replyStatus", (d.replyStatus() == null ? Review.ReplyStatus.UNANSWERED : d.replyStatus()).name())
                .addValue("rawPayload", d.rawPayloadJson());
        UpsertResult result = run(UPSERT_REVIEW, params);
        // Interactions that were stored before this review now get their link.
        jdbc.update(LINK_WAITING_INTERACTIONS, new MapSqlParameterSource()
                .addValue("reviewId", result.id())
                .addValue("locationId", d.locationId())
                .addValue("externalReviewId", d.externalReviewId()));
        return result;
    }

    private static final String LINK_WAITING_INTERACTIONS = """
            UPDATE interactions SET review_id = :reviewId, updated_at = now(), version = version + 1
            WHERE location_id = :locationId AND external_review_id = :externalReviewId AND review_id IS NULL
            """;

    @Transactional
    public UpsertResult upsertInteraction(InteractionData d) {
        var params = new MapSqlParameterSource()
                .addValue("organizationId", d.organizationId())
                .addValue("locationId", d.locationId())
                .addValue("providerCode", d.providerCode())
                .addValue("externalInteractionId", d.externalInteractionId())
                .addValue("interactionType", d.interactionType())
                .addValue("externalReviewId", d.externalReviewId())
                .addValue("authorType", d.authorType() == null ? "UNKNOWN" : d.authorType())
                .addValue("authorDisplayName", d.authorDisplayName())
                .addValue("body", d.body())
                .addValue("occurredAt", ts(d.occurredAt()))
                .addValue("rawPayload", d.rawPayloadJson())
                .addValue("moderationState", d.moderationState())
                .addValue("policyViolation", d.policyViolation());
        return run(UPSERT_INTERACTION, params);
    }

    private UpsertResult run(String sql, MapSqlParameterSource params) {
        return jdbc.queryForObject(sql, params,
                (rs, i) -> new UpsertResult(rs.getObject("id", UUID.class), rs.getBoolean("inserted")));
    }

    private static Timestamp ts(Instant instant) {
        return instant == null ? null : Timestamp.from(instant);
    }
}
