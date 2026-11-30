package com.example.helloworld.application.status;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Snapshot of database health, rendered by the status page and returned as JSON. */
public record DatabaseStatus(
        Instant checkedAt,
        Health health,
        List<String> warnings,
        Connection connection,
        Migrations migrations,
        List<TableStat> tables,
        Retention retention,
        Sync sync,
        List<Activity> recentActivity) {

    public enum Health { OK, WARNING, DOWN }

    public record Connection(
            boolean up, String error, Long latencyMs, String serverVersion, String databaseName,
            Long databaseSizeBytes, Instant serverStartedAt, Pool pool) {}

    public record Pool(int active, int idle, int total, int max, int waiting) {}

    public record Migrations(
            String currentVersion, int applied, int pending, int failed, List<Migration> items, String error) {}

    public record Migration(
            String version, String description, String state, Instant installedOn, Integer executionTimeMs) {}

    public record TableStat(String name, long estimatedRows, long totalBytes, Instant lastAnalyzedAt) {}

    /**
     * {@code lastRun*} come from the latest {@code retention.*} audit event (ADR 0004);
     * {@code lastRunResult} is {@code completed}, {@code failed}, {@code skipped} or null if none.
     */
    public record Retention(
            boolean enabled, String cron, Instant nextRunAt,
            Instant lastRunAt, String lastRunResult, Map<String, Integer> lastRunCounts, String lastRunError,
            List<ProviderRetention> providers,
            int syncRunDays, int syncErrorDays, int auditEventDays) {}

    public record ProviderRetention(
            String code, String displayName, Integer contentRetentionDays, int disconnectedPurgeDays,
            long liveRecords, long purgedRecords, long dueForPurge) {}

    public record Sync(
            long pollingConfigs, long enabledConfigs, long dueNow, long failingConfigs,
            Map<String, Long> runsLast24h, long errorsLast24h, List<RecentError> recentErrors) {}

    public record RecentError(
            Instant occurredAt, String providerCode, String errorCode, Integer httpStatus, String message) {}

    /** One row of {@code audit_events}, newest first. */
    public record Activity(
            Instant occurredAt, String actorType, String actorLabel, String action,
            String entityType, UUID entityId, String details) {}
}
