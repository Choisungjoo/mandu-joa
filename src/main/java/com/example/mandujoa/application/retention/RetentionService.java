package com.example.mandujoa.application.retention;

import com.example.mandujoa.config.RetentionProperties;
import com.example.mandujoa.persistence.audit.AuditEvent;
import com.example.mandujoa.persistence.audit.AuditEventRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Applies data-retention rules.
 *
 * <p><b>Provider content</b> (review text, ratings, reviewer names and photos,
 * interaction bodies, location contact details, raw API payloads, and each
 * location's average rating and review count from ADR 0008) is cleared
 * when either:
 * <ul>
 *   <li>it has not been re-fetched from the provider within the provider's
 *       {@code content_retention_days} (30 days for Google Business Profile), or</li>
 *   <li>the connected account it came through was disconnected more than
 *       {@code disconnected_purge_days} ago (0 = on the next run).</li>
 * </ul>
 * The row itself, its provider identifiers and our own records that point at
 * it (drafts, publications, audit history) are kept, so a later sync restores
 * the content in place instead of creating a duplicate.
 *
 * <p><b>Operational data</b> (sync runs, sync errors, audit events) is deleted
 * after the ages set in {@link RetentionProperties}.
 *
 * <p>Every run records its outcome as a {@code SYSTEM} audit event (ADR 0004):
 * {@code retention.completed}, {@code retention.failed} or {@code retention.skipped}.
 */
@Service
public class RetentionService {

    private static final Logger log = LoggerFactory.getLogger(RetentionService.class);

    /** Arbitrary constant key for the Postgres advisory lock that serializes runs across instances. */
    public static final long LOCK_KEY = 0x52455445_4E54494FL;

    /** Audit actions for the outcome of a run (ADR 0004). */
    public static final String COMPLETED = "retention.completed";
    public static final String FAILED = "retention.failed";
    public static final String SKIPPED = "retention.skipped";

    public record Report(boolean ran, int locations, int reviews, int interactions, int ratingSummaries,
                         int syncErrors, int syncRuns, int auditEvents, int loginAttempts) {
        static Report skipped() { return new Report(false, 0, 0, 0, 0, 0, 0, 0, 0); }

        /** What the run purged or deleted, keyed for the audit event and the status screen. */
        public Map<String, Integer> counts() {
            Map<String, Integer> counts = new LinkedHashMap<>();
            counts.put("reviews", reviews);
            counts.put("interactions", interactions);
            counts.put("locations", locations);
            counts.put("ratingSummaries", ratingSummaries);
            counts.put("syncErrors", syncErrors);
            counts.put("syncRuns", syncRuns);
            counts.put("auditEvents", auditEvents);
            counts.put("loginAttempts", loginAttempts);
            return counts;
        }
    }

    // Content is purged when it is stale for its provider, or its account has been disconnected.
    private static final String EXPIRED_VIA_LOCATION = """
              EXISTS (SELECT 1 FROM integration_providers p
                       WHERE p.code = t.provider_code
                         AND p.content_retention_days IS NOT NULL
                         AND t.provider_data_fetched_at < now() - make_interval(days => p.content_retention_days))
              OR EXISTS (SELECT 1 FROM business_locations l
                         JOIN connected_accounts a ON a.id = l.connected_account_id
                         JOIN integration_providers p ON p.code = a.provider_code
                         WHERE l.id = t.location_id
                           AND a.status = 'DISCONNECTED'
                           AND a.disconnected_at <= now() - make_interval(days => p.disconnected_purge_days))
            """;

    private static final String PURGE_REVIEWS = """
            UPDATE reviews t SET
                reviewer_display_name = NULL, reviewer_profile_photo_url = NULL, star_rating = NULL,
                comment = NULL, language_code = NULL, raw_payload = NULL,
                content_purged_at = now(), updated_at = now(), version = t.version + 1
            WHERE t.content_purged_at IS NULL AND (
            """ + EXPIRED_VIA_LOCATION + ")";

    private static final String PURGE_INTERACTIONS = """
            UPDATE interactions t SET
                author_display_name = NULL, body = NULL, raw_payload = NULL,
                content_purged_at = now(), updated_at = now(), version = t.version + 1
            WHERE t.content_purged_at IS NULL AND (
            """ + EXPIRED_VIA_LOCATION + ")";

    // The location name is kept as a label so drafts and history stay readable.
    private static final String PURGE_LOCATIONS = """
            UPDATE business_locations t SET
                address = NULL, phone = NULL, website_url = NULL, raw_payload = NULL,
                content_purged_at = now(), updated_at = now(), version = t.version + 1
            WHERE t.content_purged_at IS NULL AND (
              EXISTS (SELECT 1 FROM integration_providers p
                      WHERE p.code = t.provider_code
                        AND p.content_retention_days IS NOT NULL
                        AND t.provider_data_fetched_at < now() - make_interval(days => p.content_retention_days))
              OR EXISTS (SELECT 1 FROM connected_accounts a
                         JOIN integration_providers p ON p.code = a.provider_code
                         WHERE a.id = t.connected_account_id
                           AND a.status = 'DISCONNECTED'
                           AND a.disconnected_at <= now() - make_interval(days => p.disconnected_purge_days)))
            """;

    // ADR 0008: the provider's average rating and review count expire on their own clock, the time
    // they last arrived with a review sync, so a location that keeps syncing keeps them.
    private static final String PURGE_RATING_SUMMARIES = """
            UPDATE business_locations t SET
                average_rating = NULL, total_review_count = NULL, review_summary_fetched_at = NULL,
                updated_at = now(), version = t.version + 1
            WHERE t.review_summary_fetched_at IS NOT NULL AND (
              EXISTS (SELECT 1 FROM integration_providers p
                      WHERE p.code = t.provider_code
                        AND p.content_retention_days IS NOT NULL
                        AND t.review_summary_fetched_at < now() - make_interval(days => p.content_retention_days))
              OR EXISTS (SELECT 1 FROM connected_accounts a
                         JOIN integration_providers p ON p.code = a.provider_code
                         WHERE a.id = t.connected_account_id
                           AND a.status = 'DISCONNECTED'
                           AND a.disconnected_at <= now() - make_interval(days => p.disconnected_purge_days)))
            """;

    private final JdbcTemplate jdbc;
    private final RetentionProperties props;
    private final AuditEventRepository auditEvents;
    private final ObjectMapper json;

    public RetentionService(JdbcTemplate jdbc, RetentionProperties props,
                            AuditEventRepository auditEvents, ObjectMapper json) {
        this.jdbc = jdbc;
        this.props = props;
        this.auditEvents = auditEvents;
        this.json = json;
    }

    @Transactional
    public Report run() {
        Boolean locked = jdbc.queryForObject("SELECT pg_try_advisory_xact_lock(?)", Boolean.class, LOCK_KEY);
        if (!Boolean.TRUE.equals(locked)) {
            log.info("Retention run skipped: another instance holds the lock");
            record(SKIPPED, Map.of("reason", "another instance holds the retention lock"));
            return Report.skipped();
        }

        int reviews = jdbc.update(PURGE_REVIEWS);
        int interactions = jdbc.update(PURGE_INTERACTIONS);
        int locations = jdbc.update(PURGE_LOCATIONS);
        int ratingSummaries = jdbc.update(PURGE_RATING_SUMMARIES);

        int syncErrors = jdbc.update(
                "DELETE FROM sync_errors WHERE occurred_at < now() - make_interval(days => ?)",
                props.syncErrorDays());
        int syncRuns = jdbc.update(
                "DELETE FROM sync_runs WHERE status <> 'RUNNING' AND started_at < now() - make_interval(days => ?)",
                props.syncRunDays());
        int auditEvents = jdbc.update(
                "DELETE FROM audit_events WHERE occurred_at < now() - make_interval(days => ?)",
                props.auditEventDays());

        // Sign-in throttling looks back 15 minutes; a day is plenty (ADR 0009 §4).
        int loginAttempts = jdbc.update("DELETE FROM login_attempts WHERE attempted_at < now() - interval '1 day'");

        var report = new Report(true, locations, reviews, interactions, ratingSummaries, syncErrors, syncRuns, auditEvents,
                loginAttempts);
        log.info("Retention run finished: {}", report);
        // Same transaction as the purge: the event exists only if the purge committed.
        record(COMPLETED, report.counts());
        return report;
    }

    /**
     * Records a failed run. Called from the scheduler after {@link #run()} has rolled back,
     * so it needs its own transaction.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordFailure(Exception e) {
        String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        record(FAILED, Map.of("error", message));
    }

    private void record(String action, Map<String, ?> details) {
        auditEvents.save(AuditEvent.bySystem(null, action, null, null, toJson(details)));
    }

    private String toJson(Map<String, ?> details) {
        try {
            return json.writeValueAsString(details);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not serialize retention details", e);
        }
    }
}
