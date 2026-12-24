package com.example.mandujoa.persistence.sync

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Repository
import java.math.BigDecimal
import java.sql.ResultSet
import java.time.Instant
import java.util.UUID

/**
 * SQL for the polling engine (ADR 0005, section 2). Lease, run and outcome updates are SQL
 * guarded by `lease_owner`, never entity state: `polling_configurations` has an optimistic-lock
 * `version`, so every statement here bumps it, and no entity is held across a run.
 *
 * Methods do not open transactions; callers group them (the engine commits per step and per page).
 */
@Repository
class SyncStore(private val jdbc: NamedParameterJdbcTemplate) {

    /** Everything a run needs to know about one configuration. */
    data class Context(
        val configurationId: UUID,
        val organizationId: UUID,
        val accountId: UUID,
        val providerCode: String,
        val externalAccountId: String,
        val credentialRef: String?,
        val accountStatus: String,
        val locationId: UUID?,
        val externalLocationId: String?,
        val externalResourceName: String?,
        val resourceType: String,
        val intervalSeconds: Int,
        val consecutiveFailures: Int,
    )

    data class Cursor(val pageToken: String?, val highWatermark: Instant?)

    data class Counts(val fetched: Int = 0, val created: Int = 0, val updated: Int = 0) {
        operator fun plus(other: Counts) = Counts(fetched + other.fetched, created + other.created, updated + other.updated)
    }

    private fun params(vararg pairs: Pair<String, Any?>) = MapSqlParameterSource().apply {
        pairs.forEach { (k, v) -> addValue(k, if (v is Instant) java.sql.Timestamp.from(v) else v) }
    }

    /**
     * Enabled, due configurations of connected accounts and active locations whose lease is free.
     * An account in `ERROR` (its last connection check failed for a temporary reason) is included:
     * every run starts with the same check, which sets it back to `ACTIVE`. `REAUTH_REQUIRED` and
     * `DISCONNECTED` wait for the user.
     *
     * Within the same minute, locations run before reviews, and reviews before interactions, so an
     * interaction finds the review it belongs to when both are new.
     */
    fun dueConfigurationIds(limit: Int): List<UUID> = jdbc.queryForList(
        """
        SELECT c.id FROM polling_configurations c
        JOIN connected_accounts a ON a.id = c.connected_account_id
        LEFT JOIN business_locations l ON l.id = c.location_id
        WHERE c.enabled AND c.next_run_at <= now()
          AND a.status IN ('ACTIVE', 'ERROR')
          AND (c.location_id IS NULL OR l.status = 'ACTIVE')
          AND (c.lease_owner IS NULL OR c.lease_expires_at < now())
        ORDER BY date_trunc('minute', c.next_run_at),
                 CASE c.resource_type WHEN 'LOCATIONS' THEN 0 WHEN 'REVIEWS' THEN 1 ELSE 2 END,
                 c.next_run_at
        LIMIT :limit
        """.trimIndent(),
        params("limit" to limit), UUID::class.java,
    )

    fun context(configurationId: UUID): Context? = jdbc.query(
        """
        SELECT c.id, c.organization_id, c.connected_account_id, a.provider_code, a.external_account_id,
               a.credential_ref, a.status AS account_status, c.location_id, l.external_location_id,
               l.external_resource_name, c.resource_type, c.interval_seconds, c.consecutive_failures
        FROM polling_configurations c
        JOIN connected_accounts a ON a.id = c.connected_account_id
        LEFT JOIN business_locations l ON l.id = c.location_id
        WHERE c.id = :id
        """.trimIndent(),
        params("id" to configurationId),
    ) { rs, _ ->
        Context(
            configurationId = rs.uuid("id")!!,
            organizationId = rs.uuid("organization_id")!!,
            accountId = rs.uuid("connected_account_id")!!,
            providerCode = rs.getString("provider_code"),
            externalAccountId = rs.getString("external_account_id"),
            credentialRef = rs.getString("credential_ref"),
            accountStatus = rs.getString("account_status"),
            locationId = rs.uuid("location_id"),
            externalLocationId = rs.getString("external_location_id"),
            externalResourceName = rs.getString("external_resource_name"),
            resourceType = rs.getString("resource_type"),
            intervalSeconds = rs.getInt("interval_seconds"),
            consecutiveFailures = rs.getInt("consecutive_failures"),
        )
    }.singleOrNull()

    /**
     * Claims the lease. Call inside one transaction: the `FOR UPDATE` on the account serialises
     * claims for the same connection, so two configurations of one account cannot both pass the
     * "no other unexpired lease" check under READ COMMITTED. With [requireDue] (scheduled runs)
     * the claim also re-checks that the configuration is still enabled and due.
     */
    fun claim(configurationId: UUID, owner: String, leaseSeconds: Long, requireDue: Boolean): Boolean {
        jdbc.query(
            """
            SELECT a.id FROM connected_accounts a
            JOIN polling_configurations c ON c.connected_account_id = a.id
            WHERE c.id = :id
            FOR UPDATE OF a
            """.trimIndent(),
            params("id" to configurationId),
        ) { _, _ -> }
        return jdbc.update(
            """
            UPDATE polling_configurations c SET
                lease_owner = :owner,
                lease_expires_at = now() + make_interval(secs => :lease),
                updated_at = now(), version = c.version + 1
            WHERE c.id = :id
              AND (c.lease_owner IS NULL OR c.lease_expires_at < now())
              AND (NOT :requireDue OR (c.enabled AND c.next_run_at <= now()))
              AND NOT EXISTS (
                  SELECT 1 FROM polling_configurations o
                  WHERE o.connected_account_id = c.connected_account_id AND o.id <> c.id
                    AND o.lease_owner IS NOT NULL AND o.lease_expires_at > now())
            """.trimIndent(),
            params("id" to configurationId, "owner" to owner, "lease" to leaseSeconds, "requireDue" to requireDue),
        ) == 1
    }

    /** Extends the lease. False means another run took it over: the caller must stop. */
    fun renew(configurationId: UUID, owner: String, leaseSeconds: Long): Boolean = jdbc.update(
        """
        UPDATE polling_configurations SET
            lease_expires_at = now() + make_interval(secs => :lease),
            updated_at = now(), version = version + 1
        WHERE id = :id AND lease_owner = :owner
        """.trimIndent(),
        params("id" to configurationId, "owner" to owner, "lease" to leaseSeconds),
    ) == 1

    /** Releases the lease without recording an outcome (used when recording the outcome failed). */
    fun release(configurationId: UUID, owner: String) {
        jdbc.update(
            """
            UPDATE polling_configurations SET lease_owner = NULL, lease_expires_at = NULL,
                updated_at = now(), version = version + 1
            WHERE id = :id AND lease_owner = :owner
            """.trimIndent(),
            params("id" to configurationId, "owner" to owner),
        )
    }

    fun cursor(configurationId: UUID): Cursor {
        jdbc.update(
            "INSERT INTO sync_cursors (polling_configuration_id) VALUES (:id) ON CONFLICT ON CONSTRAINT uq_sync_cursors DO NOTHING",
            params("id" to configurationId),
        )
        return jdbc.query(
            "SELECT page_token, high_watermark FROM sync_cursors WHERE polling_configuration_id = :id AND cursor_key = 'default'",
            params("id" to configurationId),
        ) { rs, _ -> Cursor(rs.getString("page_token"), rs.instant("high_watermark")) }.single()
    }

    fun savePageToken(configurationId: UUID, pageToken: String?) {
        jdbc.update(
            """
            UPDATE sync_cursors SET page_token = :token, updated_at = now(), version = version + 1
            WHERE polling_configuration_id = :id AND cursor_key = 'default'
            """.trimIndent(),
            params("id" to configurationId, "token" to pageToken),
        )
    }

    /**
     * Makes every configuration of the account sync from the beginning, starting now: a reconnected
     * account may have lost its content to retention, and an incremental sync would not fetch it again.
     */
    fun restartFromBeginning(accountId: UUID) {
        jdbc.update(
            """
            UPDATE sync_cursors SET high_watermark = NULL, page_token = NULL, updated_at = now(), version = version + 1
            WHERE polling_configuration_id IN (SELECT id FROM polling_configurations WHERE connected_account_id = :account)
            """.trimIndent(),
            params("account" to accountId),
        )
        jdbc.update(
            """
            UPDATE polling_configurations SET next_run_at = now(), updated_at = now(), version = version + 1
            WHERE connected_account_id = :account
            """.trimIndent(),
            params("account" to accountId),
        )
    }

    /**
     * Ends this configuration's earlier runs that never finished (the app stopped in the middle), with
     * a `sync_errors` row each, so none stays RUNNING for ever. Call with the lease held: no other run
     * of the configuration is then alive.
     */
    fun closeInterruptedRuns(context: Context): Int = jdbc.update(
        """
        WITH interrupted AS (
            UPDATE sync_runs SET status = 'FAILED', finished_at = now(), updated_at = now(), version = version + 1
            WHERE polling_configuration_id = :config AND status = 'RUNNING'
            RETURNING id, organization_id, connected_account_id, location_id
        )
        INSERT INTO sync_errors (organization_id, sync_run_id, connected_account_id, location_id, provider_code,
                                 error_code, message, retryable)
        SELECT organization_id, id, connected_account_id, location_id, :provider,
               'INTERRUPTED', 'The run did not finish (the app may have restarted)', true
        FROM interrupted
        """.trimIndent(),
        params("config" to context.configurationId, "provider" to context.providerCode),
    )

    fun startRun(context: Context, trigger: String, cursorBefore: String?): UUID = jdbc.queryForObject(
        """
        INSERT INTO sync_runs (organization_id, polling_configuration_id, connected_account_id, location_id,
                               resource_type, trigger_type, status, cursor_before)
        VALUES (:org, :config, :account, :location, :resourceType, :trigger, 'RUNNING', :cursor)
        RETURNING id
        """.trimIndent(),
        params(
            "org" to context.organizationId, "config" to context.configurationId, "account" to context.accountId,
            "location" to context.locationId, "resourceType" to context.resourceType, "trigger" to trigger,
            "cursor" to cursorBefore,
        ),
        UUID::class.java,
    )!!

    fun finishRun(runId: UUID, status: String, counts: Counts, cursorAfter: String?) {
        jdbc.update(
            """
            UPDATE sync_runs SET status = :status, finished_at = now(), items_fetched = :fetched,
                items_created = :created, items_updated = :updated, cursor_after = :cursor,
                updated_at = now(), version = version + 1
            WHERE id = :id
            """.trimIndent(),
            params(
                "id" to runId, "status" to status, "fetched" to counts.fetched, "created" to counts.created,
                "updated" to counts.updated, "cursor" to cursorAfter,
            ),
        )
    }

    fun recordError(
        context: Context, runId: UUID?, errorCode: String, httpStatus: Int?, message: String, retryable: Boolean,
    ) {
        jdbc.update(
            """
            INSERT INTO sync_errors (organization_id, sync_run_id, connected_account_id, location_id, provider_code,
                                     error_code, http_status, message, retryable)
            VALUES (:org, :run, :account, :location, :provider, :code, :http, :message, :retryable)
            """.trimIndent(),
            params(
                "org" to context.organizationId, "run" to runId, "account" to context.accountId,
                "location" to context.locationId, "provider" to context.providerCode, "code" to errorCode,
                "http" to httpStatus, "message" to message, "retryable" to retryable,
            ),
        )
    }

    /** Success: advance the watermark, clear the page token, reset failures, schedule, release. */
    fun completeSuccess(configurationId: UUID, accountId: UUID, owner: String, highWatermark: Instant?) {
        jdbc.update(
            """
            UPDATE sync_cursors SET page_token = NULL,
                high_watermark = GREATEST(high_watermark, CAST(:watermark AS timestamptz)),
                updated_at = now(), version = version + 1
            WHERE polling_configuration_id = :id AND cursor_key = 'default'
            """.trimIndent(),
            params("id" to configurationId, "watermark" to highWatermark),
        )
        jdbc.update(
            """
            UPDATE polling_configurations SET last_run_at = now(), last_success_at = now(),
                consecutive_failures = 0, next_run_at = now() + make_interval(secs => interval_seconds),
                lease_owner = NULL, lease_expires_at = NULL, updated_at = now(), version = version + 1
            WHERE id = :id AND lease_owner = :owner
            """.trimIndent(),
            params("id" to configurationId, "owner" to owner),
        )
        jdbc.update(
            "UPDATE connected_accounts SET last_synced_at = now(), updated_at = now(), version = version + 1 WHERE id = :id",
            params("id" to accountId),
        )
    }

    /** Failure: count it, schedule the next attempt after [delaySeconds], release. */
    fun completeFailure(configurationId: UUID, owner: String, consecutiveFailures: Int, delaySeconds: Double) {
        jdbc.update(
            """
            UPDATE polling_configurations SET last_run_at = now(), consecutive_failures = :failures,
                next_run_at = now() + make_interval(secs => :delay),
                lease_owner = NULL, lease_expires_at = NULL, updated_at = now(), version = version + 1
            WHERE id = :id AND lease_owner = :owner
            """.trimIndent(),
            params("id" to configurationId, "owner" to owner, "failures" to consecutiveFailures, "delay" to delaySeconds),
        )
    }

    /** Stores a connection check result. A disconnected account stays disconnected. */
    fun updateAccountStatus(accountId: UUID, status: String) {
        jdbc.update(
            """
            UPDATE connected_accounts SET status = :status, last_checked_at = now(), updated_at = now(),
                version = version + 1
            WHERE id = :id AND status <> 'DISCONNECTED'
            """.trimIndent(),
            params("id" to accountId, "status" to status),
        )
    }

    /** The provider's figures for the whole location (ADR 0008), with the time they arrived. */
    fun saveReviewSummary(locationId: UUID, averageRating: BigDecimal?, totalReviewCount: Int?) {
        jdbc.update(
            """
            UPDATE business_locations SET average_rating = :average, total_review_count = :total,
                review_summary_fetched_at = now(), updated_at = now(), version = version + 1
            WHERE id = :id
            """.trimIndent(),
            params("id" to locationId, "average" to averageRating, "total" to totalReviewCount),
        )
    }

    fun markLocationRemoved(locationId: UUID) {
        jdbc.update(
            """
            UPDATE business_locations SET status = 'REMOVED_AT_PROVIDER', updated_at = now(), version = version + 1
            WHERE id = :id
            """.trimIndent(),
            params("id" to locationId),
        )
    }

    /** Creates a per-location configuration once; later discoveries leave it as it is. */
    fun ensureLocationConfiguration(
        organizationId: UUID, accountId: UUID, locationId: UUID, resourceType: String, intervalSeconds: Long,
    ): Boolean = jdbc.update(
        """
        INSERT INTO polling_configurations (organization_id, connected_account_id, location_id, resource_type,
                                            interval_seconds, next_run_at)
        VALUES (:org, :account, :location, :resourceType, :interval, now())
        ON CONFLICT DO NOTHING
        """.trimIndent(),
        params(
            "org" to organizationId, "account" to accountId, "location" to locationId,
            "resourceType" to resourceType, "interval" to intervalSeconds,
        ),
    ) == 1

    /**
     * Turns a per-location configuration on or off, e.g. review syncing for a location that lost
     * or regained verification (ADR 0006). Returns true when the setting changed.
     */
    fun setLocationConfigurationEnabled(locationId: UUID, resourceType: String, enabled: Boolean): Boolean = jdbc.update(
        """
        UPDATE polling_configurations
        SET enabled = :enabled, next_run_at = CASE WHEN :enabled THEN now() ELSE next_run_at END,
            updated_at = now(), version = version + 1
        WHERE location_id = :location AND resource_type = :resourceType AND enabled <> :enabled
        """.trimIndent(),
        params("location" to locationId, "resourceType" to resourceType, "enabled" to enabled),
    ) == 1

    /**
     * Marks the owner reply to a review as removed at the provider, when a review now arrives
     * without one (ADR 0006). Returns true when a stored reply was newly marked.
     */
    fun markOwnerReplyRemoved(locationId: UUID, externalInteractionId: String): Boolean = jdbc.update(
        """
        UPDATE interactions SET removed_at_provider_at = now(), updated_at = now(), version = version + 1
        WHERE location_id = :location AND interaction_type = 'OWNER_REPLY'
          AND external_interaction_id = :id AND removed_at_provider_at IS NULL
        """.trimIndent(),
        params("location" to locationId, "id" to externalInteractionId),
    ) == 1

    /** The database's clock, which also stamps every row. */
    fun now(): Instant = jdbc.queryForObject("SELECT now()", params(), java.sql.Timestamp::class.java)!!.toInstant()

    /**
     * Reviews of the location whose reply was published or deleted from this app since [since] (a
     * [now]), with the reply status that left: external review ID → `reviews.reply_status`.
     */
    fun repliesChangedSince(locationId: UUID, since: Instant): Map<String, String> = jdbc.query(
        """
        SELECT r.external_review_id, r.reply_status FROM response_publications p
        JOIN reviews r ON r.id = p.review_id
        WHERE r.location_id = :location AND p.status = 'SUCCEEDED' AND p.updated_at >= :since
        """.trimIndent(),
        params("location" to locationId, "since" to since),
    ) { rs, _ -> rs.getString("external_review_id") to rs.getString("reply_status") }.toMap()

    /** One connected account, for a connection check. */
    data class Account(
        val id: UUID,
        val organizationId: UUID,
        val providerCode: String,
        val externalAccountId: String,
        val credentialRef: String?,
        val status: String,
    )

    fun account(accountId: UUID): Account? = jdbc.query(
        """
        SELECT id, organization_id, provider_code, external_account_id, credential_ref, status
        FROM connected_accounts WHERE id = :id
        """.trimIndent(),
        params("id" to accountId),
    ) { rs, _ ->
        Account(
            rs.uuid("id")!!, rs.uuid("organization_id")!!, rs.getString("provider_code"),
            rs.getString("external_account_id"), rs.getString("credential_ref"), rs.getString("status"),
        )
    }.singleOrNull()

    // --- Read model for the Connections card -----------------------------------

    data class AccountRow(
        val id: UUID,
        val organizationName: String,
        val providerCode: String,
        val providerName: String,
        val externalAccountId: String,
        val displayName: String?,
        val status: String,
        val lastCheckedAt: Instant?,
        val lastSyncedAt: Instant?,
    )

    data class ConfigurationRow(
        val id: UUID,
        val accountId: UUID,
        val resourceType: String,
        val locationName: String?,
        val locationStatus: String?,
        val enabled: Boolean,
        val intervalSeconds: Int,
        val nextRunAt: Instant,
        val lastRunAt: Instant?,
        val lastSuccessAt: Instant?,
        val consecutiveFailures: Int,
        val running: Boolean,
        val lastRunStatus: String?,
        val lastError: String?,
    )

    data class RunRow(
        val id: UUID,
        val accountId: UUID,
        val configurationId: UUID?,
        val resourceType: String,
        val locationName: String?,
        val trigger: String,
        val status: String,
        val startedAt: Instant,
        val finishedAt: Instant?,
        val fetched: Int,
        val created: Int,
        val updated: Int,
    )

    fun accountRows(limit: Int): List<AccountRow> = jdbc.query(
        """
        SELECT a.id, o.name AS organization_name, a.provider_code, p.display_name AS provider_name,
               a.external_account_id, a.display_name, a.status, a.last_checked_at, a.last_synced_at
        FROM connected_accounts a
        JOIN organizations o ON o.id = a.organization_id
        JOIN integration_providers p ON p.code = a.provider_code
        ORDER BY o.name, a.provider_code, a.external_account_id
        LIMIT :limit
        """.trimIndent(),
        params("limit" to limit),
    ) { rs, _ ->
        AccountRow(
            rs.uuid("id")!!, rs.getString("organization_name"), rs.getString("provider_code"),
            rs.getString("provider_name"), rs.getString("external_account_id"), rs.getString("display_name"),
            rs.getString("status"), rs.instant("last_checked_at"), rs.instant("last_synced_at"),
        )
    }

    fun configurationRows(accountIds: Collection<UUID>): List<ConfigurationRow> =
        if (accountIds.isEmpty()) emptyList() else jdbc.query(
            """
            SELECT c.id, c.connected_account_id, c.resource_type, l.name AS location_name, l.status AS location_status,
                   c.enabled, c.interval_seconds, c.next_run_at, c.last_run_at, c.last_success_at,
                   c.consecutive_failures,
                   (c.lease_owner IS NOT NULL AND c.lease_expires_at > now()) AS running,
                   r.status AS last_run_status, e.message AS last_error
            FROM polling_configurations c
            LEFT JOIN business_locations l ON l.id = c.location_id
            LEFT JOIN LATERAL (
                SELECT status FROM sync_runs WHERE polling_configuration_id = c.id ORDER BY started_at DESC LIMIT 1
            ) r ON true
            LEFT JOIN LATERAL (
                SELECT se.message FROM sync_errors se JOIN sync_runs sr ON sr.id = se.sync_run_id
                WHERE sr.polling_configuration_id = c.id AND c.consecutive_failures > 0
                ORDER BY se.occurred_at DESC LIMIT 1
            ) e ON true
            WHERE c.connected_account_id IN (:ids)
            ORDER BY CASE c.resource_type WHEN 'LOCATIONS' THEN 0 WHEN 'REVIEWS' THEN 1 ELSE 2 END, l.name
            """.trimIndent(),
            params("ids" to accountIds),
        ) { rs, _ ->
            ConfigurationRow(
                rs.uuid("id")!!, rs.uuid("connected_account_id")!!, rs.getString("resource_type"),
                rs.getString("location_name"), rs.getString("location_status"), rs.getBoolean("enabled"),
                rs.getInt("interval_seconds"), rs.instant("next_run_at")!!, rs.instant("last_run_at"),
                rs.instant("last_success_at"), rs.getInt("consecutive_failures"), rs.getBoolean("running"),
                rs.getString("last_run_status"), rs.getString("last_error"),
            )
        }

    /** The newest [perAccount] runs of each account, so a busy account does not hide the others. */
    fun recentRuns(accountIds: Collection<UUID>, perAccount: Int): List<RunRow> = if (accountIds.isEmpty()) emptyList() else jdbc.query(
        """
        SELECT r.id, r.account_id, r.polling_configuration_id, r.resource_type, l.name AS location_name, r.trigger_type,
               r.status, r.started_at, r.finished_at, r.items_fetched, r.items_created, r.items_updated
        FROM (
            SELECT x.*, c.connected_account_id AS account_id,
                   row_number() OVER (PARTITION BY c.connected_account_id ORDER BY x.started_at DESC) AS n
            FROM polling_configurations c
            CROSS JOIN LATERAL (
                SELECT * FROM sync_runs WHERE polling_configuration_id = c.id ORDER BY started_at DESC LIMIT :limit
            ) x
            WHERE c.connected_account_id IN (:ids)
        ) r
        LEFT JOIN business_locations l ON l.id = r.location_id
        WHERE r.n <= :limit
        ORDER BY r.started_at DESC
        """.trimIndent(),
        params("ids" to accountIds, "limit" to perAccount),
    ) { rs, _ ->
        RunRow(
            rs.uuid("id")!!, rs.uuid("account_id")!!, rs.uuid("polling_configuration_id"), rs.getString("resource_type"),
            rs.getString("location_name"), rs.getString("trigger_type"), rs.getString("status"),
            rs.instant("started_at")!!, rs.instant("finished_at"), rs.getInt("items_fetched"),
            rs.getInt("items_created"), rs.getInt("items_updated"),
        )
    }

    /** A failed sync of an account, as recorded in `sync_errors`. */
    data class ProblemRow(
        val id: UUID,
        val accountId: UUID,
        val locationName: String?,
        val occurredAt: Instant,
        val errorCode: String?,
        val message: String,
    )

    /** The newest [perAccount] errors of each account in the last [days] days. */
    fun recentProblems(accountIds: Collection<UUID>, days: Int, perAccount: Int): List<ProblemRow> = if (accountIds.isEmpty()) emptyList() else jdbc.query(
        """
        SELECT * FROM (
            SELECT e.id, e.connected_account_id, l.name AS location_name, e.occurred_at, e.error_code, e.message,
                   row_number() OVER (PARTITION BY e.connected_account_id ORDER BY e.occurred_at DESC) AS n
            FROM sync_errors e LEFT JOIN business_locations l ON l.id = e.location_id
            WHERE e.connected_account_id IN (:ids) AND e.occurred_at > now() - make_interval(days => :days)
        ) x WHERE n <= :limit
        ORDER BY occurred_at DESC
        """.trimIndent(),
        params("ids" to accountIds, "days" to days, "limit" to perAccount),
    ) { rs, _ ->
        ProblemRow(
            rs.uuid("id")!!, rs.uuid("connected_account_id")!!, rs.getString("location_name"),
            rs.instant("occurred_at")!!, rs.getString("error_code"), rs.getString("message"),
        )
    }

    private fun ResultSet.uuid(column: String): UUID? = getObject(column, UUID::class.java)

    private fun ResultSet.instant(column: String): Instant? = getTimestamp(column)?.toInstant()
}
