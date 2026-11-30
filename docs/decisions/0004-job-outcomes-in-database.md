# 0004. Record scheduled-job outcomes in the database

- **Status:** Accepted
- **Date:** 2026-12-01
- **Ticket:** — (fix for CLAUDE.md rule 5; [inspection](../inspection.md) risk 1)

## Context

`RetentionService` keeps the outcome of its last run in memory (`lastRun`, `recordFailure`). The status screen reads it from there. A restart erases it, so a failed run can go unnoticed. That breaks project rule 5: failures are recorded in the database and shown on a screen, not only logged.

Ticket 3 adds a second scheduled job (polling). It needs a pattern to follow, and [architecture.md](../architecture.md) currently says not to copy retention's handling.

## Decision

1. **Every run of a maintenance job writes one `SYSTEM` audit event** with `AuditEvent.bySystem(...)`:
   - `retention.completed` with the counts it purged or deleted, in the same transaction as the purge, so the event exists only if the purge committed;
   - `retention.failed` with the error message. It is recorded by `RetentionService` in a new transaction (`REQUIRES_NEW`), called from the scheduler's catch after the run has rolled back. The job class only calls `application`; it never writes audit events itself (ArchUnit forbids `job` → `persistence`);
   - `retention.skipped` when another instance holds the advisory lock.
2. **The in-memory `lastRun` is removed.** The status screen reads the latest `retention.*` event from `audit_events`.
3. **The status screen gets a "Recent activity" card** listing the latest audit events: when, actor, action, target, details.
4. **Naming pattern for future maintenance jobs:** `<job>.completed`, `<job>.failed`, `<job>.skipped`.
5. **Sync jobs are different:** polling records each run in `sync_runs` and each error in `sync_errors` (the tables built for it), not as audit events. Audit events stay for user actions and maintenance jobs.

## Alternatives considered

- **A new `job_runs` table:** rejected for now. Retention runs once a day; `audit_events` already holds append-only, timestamped records and is shown on screen.
- **Write retention runs into `sync_runs`:** rejected. Its columns (`resource_type`, account, location) describe provider syncs, not maintenance.
- **Keep it in memory and only log:** rejected; that is the rule 5 violation being fixed.

## Consequences

- Job outcomes survive restarts and are visible without reading logs.
- If the database itself is down, a failure cannot be recorded; the status screen's connection check reports that case.
- `audit_events` grows by about one row per day for retention; retention deletes events older than 730 days.
- Tests cover: a completed run is recorded and shown; a failed run (scheduler path) is recorded and shown as a warning; a skipped run is recorded.
