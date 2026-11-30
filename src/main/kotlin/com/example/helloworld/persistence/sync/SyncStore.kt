package com.example.helloworld.persistence.sync

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Repository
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
     * Enabled, due configurations of active accounts and active locations whose lease is free.
     * Within the same minute, locations run before reviews, and reviews before interactions, so an
     * interaction finds the review it belongs to when both are new.
     */
    fun dueConfigurationIds(limit: Int): List<UUID> = jdbc.queryForList(
        """
        SELECT c.id FROM polling_configurations c
        JOIN connected_accounts a ON a.id = c.connected_account_id
        LEFT JOIN business_locations l ON l.id = c.location_id
        WHERE c.enabled AND c.next_run_at <= now()
          AND a.status = 'ACTIVE'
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

    private fun ResultSet.uuid(column: String): UUID? = getObject(column, UUID::class.java)

    private fun ResultSet.instant(column: String): Instant? = getTimestamp(column)?.toInstant()
}
