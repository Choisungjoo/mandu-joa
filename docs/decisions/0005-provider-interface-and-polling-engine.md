# 0005. Provider interface and polling engine

- **Status:** Accepted
- **Date:** 2026-12-01
- **Ticket:** 3 — Pluggable Polling Integration Engine

## Context

Ticket 3 asks for a reusable provider integration interface and a scheduled polling service. Acceptance: *a mock provider can generate reviews, update existing reviews, and synchronize changes to PostgreSQL repeatedly without duplicates.*

What already exists:

- **Schema (V2–V4):** `connected_accounts` (status `ACTIVE`, `REAUTH_REQUIRED`, `DISCONNECTED`, `ERROR`; `credential_ref`), `business_locations`, `reviews` and `interactions` (unique on provider IDs), `polling_configurations` (`interval_seconds` default 900, `next_run_at`, `last_success_at`, `consecutive_failures`, `lease_owner`, `lease_expires_at`), `sync_cursors` (`page_token`, `high_watermark`, `etag`), `sync_runs` (`trigger_type` `SCHEDULED`, `MANUAL`, `WEBHOOK`) and `sync_errors`.
- **Code:** entities for all of these in `persistence`; `PollingConfiguration.recordSuccess/recordFailure/releaseLease`; `ProviderRecordUpserter.upsertLocation/upsertReview` (insert-or-update on provider IDs).
- **Rules:** layers (ADR [0003](0003-layered-packages.md)): `provider` may not use `persistence`, and only `application` may use `provider`. New code is Kotlin (ADR [0001](0001-kotlin-for-new-code.md)). Profiles (ADR [0002](0002-environment-profiles.md)): `app.provider.mode=mock|live` is planned, and prod already refuses `mock`. Job outcomes go to the database (ADR [0004](0004-job-outcomes-in-database.md)).

## Decision

### 1. Provider interface (`provider/`, Kotlin)

Each provider is one Spring bean. It implements a base interface plus only the capabilities it supports:

| Interface | Ticket capability | Methods (sketch) |
|---|---|---|
| `ProviderIntegration` (required) | Authentication and connection verification; reporting connectivity | `code`, `displayName`, `checkConnection(account): ConnectionStatus` |
| `LocationSource` (required) | Account and location discovery | `listLocations(account, pageToken): Page<ProviderLocation>` |
| `ReviewSource` | Retrieving reviews; retrieving updates | `listReviews(location, pageToken, updatedSince): Page<ProviderReview>` |
| `InteractionSource` | Retrieving interactions and their updates | `listInteractions(location, pageToken, updatedSince): Page<ProviderInteraction>` |
| `ReplyPublisher` | Publishing authorized responses | `publishReply(location, externalReviewId, text, idempotencyKey): PublishResult` |

- Providers **return plain data classes**, never entities, and never touch repositories, cursors or audit events. The `application` layer maps them and writes them through `ProviderRecordUpserter`, which keeps deduplication on provider IDs in one place.
- Every record carries a non-blank, stable external ID. A record without one is rejected before it reaches the database.
- `Page<T>(items, nextPageToken)`: a `null` token means the last page.
- Credentials are passed in (`AccountContext` with resolved credentials), never stored by a provider. This ticket defines a `CredentialStore` interface only; a real secret store comes with the Google ticket. The mock needs no credentials.
- Errors are one `ProviderException` with a category:

| Category | Engine reaction |
|---|---|
| `AUTH_EXPIRED` | Account → `REAUTH_REQUIRED`; its configurations stop until it is reconnected |
| `RATE_LIMITED` | Next run at the provider's `retryAfter`, or backoff if none |
| `TRANSIENT` | Retry with exponential backoff |
| `NOT_FOUND` | Location → `REMOVED_AT_PROVIDER` |
| `PERMANENT` | Record, back off, no fast retry |

- **Connection checks:** the engine calls `checkConnection` at the start of every run, and the Connections card can call it through a **Test connection** action. The result updates `connected_accounts.status` (`ACTIVE`, `REAUTH_REQUIRED` or `ERROR`) and a new `connected_accounts.last_checked_at` column (added in the same migration as the `MOCK` row; the Java entity gains the field). The Connections card shows both. A failed check skips the run and is recorded like any other failure (`sync_errors` + backoff).
- **Publishing is not wired in this ticket.** The engine never calls `ReplyPublisher`. Only a future `response_publications` flow will call it, and only after a person approves the `response_drafts` entry (CLAUDE.md). In this ticket it is exercised by the mock's tests only.
- `ProviderRegistry` (in `application/sync`, since it checks the database) collects the beans. Startup fails if two share a `code`. A check that runs after Flyway (on `ApplicationReadyEvent`) fails startup if a provider `code` has no row in `integration_providers`. Neither check lives in `provider/`, which may not use `persistence`.

### 2. Polling engine (`application/sync` + `job/`)

- **Scheduler:** a `job/PollingScheduler` ticks every `app.polling.tick-seconds` and asks `application` for due configurations (`enabled` and `next_run_at <= now`, account `ACTIVE`). The job class stays a thin trigger.
- **Interval:** `polling_configurations.interval_seconds`, default 900 (15 minutes). New configurations take `app.polling.default-interval`.
- **No overlap per connection:** a run first claims a lease. In one transaction:
  1. serialise per account with `SELECT … FROM connected_accounts WHERE id = ? FOR UPDATE` (without it, two claims on different configurations of the same account both pass the check under READ COMMITTED);
  2. `UPDATE polling_configurations SET lease_owner, lease_expires_at, version = version + 1 WHERE id = ?` and its lease is free or expired **and no other configuration of the same account holds an unexpired lease**.
- **Lease handling is SQL, never entity state.** Claim, renew and release are SQL statements guarded by `WHERE id = ? AND lease_owner = ?` that bump `version` (the entity has `@Version`). No `PollingConfiguration` entity is held across the claim or the run's transactions.
- **Lease renewal:** the lease has an expiry (`app.polling.lease-seconds`) so a crashed run frees itself. Every page commit renews it (guarded by `lease_owner`). If renewal finds the lease taken, the run stops and is recorded as `PARTIAL`. The lease is released at the end.
- **One run:**
  1. Insert a `sync_runs` row (`RUNNING`, trigger `SCHEDULED` or `MANUAL`).
  2. Read the cursor. **Initial sync** when there is no `high_watermark`: fetch everything. **Incremental sync** afterwards: `updatedSince = high_watermark − overlap` (`app.polling.overlap-seconds`), so a record updated during the last run is not missed; deduplication absorbs the overlap.
  3. Page loop: fetch a page, map, upsert, save `page_token`; **commit per page**, so a failure keeps the pages already stored and the next run resumes from the saved token.
  4. On success: `high_watermark` = the latest `updated` time seen, clear `page_token`, `last_success_at`, `consecutive_failures = 0`, `next_run_at = now + interval`, run `SUCCEEDED` with created/updated counts from the upsert results.
  5. On failure: one `sync_errors` row (code, HTTP status, message, `retryable`), run `FAILED` (or `PARTIAL` if some pages were stored), the category reaction above, then **exponential backoff**: `next_run_at = now + min(interval × 2^failures, app.polling.max-backoff)` with up to 10 % jitter.
  6. The success and failure updates of `polling_configurations` are SQL too, guarded by `lease_owner`, and release the lease in the same statement. **One backoff formula only:** the existing `PollingConfiguration.recordSuccess/recordFailure` (a fixed `2^min(failures, 6)` cap, no jitter) are removed from the Java entity, so the engine's formula is the single source.
- **Isolation:** each configuration runs in its own try/catch and transactions. A failure is recorded and the scheduler moves on, so one broken integration does not stop the others.
- **Discovery:** a `LOCATIONS` run upserts locations and creates a `REVIEWS` (and, if supported, `INTERACTIONS`) configuration for each new location, idempotently against `uq_polling_configurations_scope` (`INSERT … ON CONFLICT DO NOTHING`).
- **Amendment (2026-12-22, approved by the user):** three cases stayed stuck under the rules above. They now recover by themselves:
  - **An account in `ERROR` stays due** (its last connection check failed for a temporary reason). Every run starts with the same check, which sets it back to `ACTIVE`. Before, nothing polled the account again until someone pressed **Test connection**. `REAUTH_REQUIRED` and `DISCONNECTED` still wait for the user.
  - **A refused saved page token is dropped.** When the first page a run asks for is refused (`PERMANENT`) and it came from a saved `page_token`, the next run lists from the start. Before, every later run sent the same token and failed the same way.
  - **An interrupted run is closed.** A run left `RUNNING` by a crash or a restart is set to `FAILED` by the configuration's next run, with a `sync_errors` row `INTERRUPTED`. Before, it stayed `RUNNING` for ever.
- **Webhook room:** the engine's entry point is `sync(configurationId, trigger)`. A future webhook controller calls it with `WEBHOOK` (already allowed in `sync_runs.trigger_type`); providers may later add an event capability. Polling stays the baseline.

### 3. Manual sync and screens

- `POST /api/sync/configurations/{id}` (`api` → `application`) starts a `MANUAL` run. It returns `409` if the connection is already syncing.
- It writes an audit event: `sync.manual_requested`. There is no login yet, so the actor is recorded as `USER` with label `anonymous (no login)`; the login ticket replaces this.
- The endpoint lives in the status controller family and **shares `app.status.enabled`**: on in `dev`, off by default in `staging`, and already refused in `prod` by `ProfileSafetyCheck`. No new switch, so no new prod check.
- The status screen ("dashboard" until the review dashboard ticket) gets a **Connections** card: each configuration with last success, next run, consecutive failures, current state, a **Sync now** button, and recent `sync_runs` (kept 180 days by retention). The existing Synchronization card keeps showing errors from `sync_errors` (kept 90 days).

### 4. Mock provider (`provider/mock`, Kotlin)

- Implements all capabilities. Active only when `app.provider.mode=mock` (dev).
- Keeps its fake "remote" data in memory, seeded deterministically, with pagination (`app.mock.page-size`) and `updatedSince` filtering like a real API.
- Can **generate** new reviews, **update** existing ones (text, rating, updated time) and simulate failures (`RATE_LIMITED`, `TRANSIENT`, `AUTH_EXPIRED`) for tests.
- A Flyway migration adds the `MOCK` row to `integration_providers` with `content_retention_days = NULL` (mock data is never purged by age in dev) and `disconnected_purge_days = 0`.
- In `dev`, a seeder creates a demo organization, a mock connected account and its `LOCATIONS` configuration, so a fresh `docker compose up` starts syncing.

### 5. Settings

Set explicitly in all three profile files, because a missing switch means ON:

| Setting | dev | staging | prod |
|---|---|---|---|
| `app.provider.mode` | `mock` | `live` | `live` |
| `app.polling.enabled` | true | true | true |
| `app.polling.tick-seconds`, `default-interval`, `lease-seconds`, `overlap-seconds`, `max-backoff` | shared defaults in `application.properties` | | |
| `app.mock.seed` | true | false | false |

`ProfilePropertiesTest` asserts the per-profile values.

### 6. Code placement

- New code is Kotlin: `provider/`, `provider/mock`, `application/sync`, `job/PollingScheduler`, the controller in `api/sync`, tests in `src/test/kotlin`.
- Existing Java stays Java: `ProviderRecordUpserter` gains `upsertInteraction` in Java; `PollingConfiguration` changes, if any, stay Java.
- No new tables for the engine; one migration for the `MOCK` provider row.
- **Amendment (2026-12-01, approved by the user):** an interaction stored before its review stayed unlinked forever, because `interactions` kept no reference to the provider's review ID and incremental syncs do not fetch old interactions again. A V7 migration adds `interactions.external_review_id`. `upsertInteraction` stores it, and `upsertReview` links interactions of the same location that are waiting for that review (`review_id IS NULL`). Due configurations also run in the order locations → reviews → interactions, so the common case links at once.

### 7. Ticket 3 coverage

| Ticket requirement | Where |
|---|---|
| Authentication and connection verification | `ProviderIntegration.checkConnection`, `CredentialStore` (§1) |
| Account and location discovery | `LocationSource`, `LOCATIONS` runs (§1, §2) |
| Retrieving reviews or interactions | `ReviewSource`, `InteractionSource` (§1) |
| Retrieving updated interactions | `updatedSince` + `high_watermark` (§2) |
| Publishing authorized responses | `ReplyPublisher` + mock (§1); the approval flow comes with the dashboard ticket |
| Reporting connectivity and sync status | `checkConnection`, `sync_runs`, Connections card (§1, §3) |
| Configurable interval, default 15 min | `interval_seconds` 900, `app.polling.default-interval` (§2) |
| Paginated responses | `Page<T>` + page loop with `page_token` (§1, §2) |
| Initial and incremental sync | `high_watermark` (§2) |
| Deduplicate on provider IDs | `ProviderRecordUpserter` (§1) |
| Track last successful sync | `last_success_at` (§2, §3) |
| Manual sync from the dashboard | endpoint + Sync now (§3) |
| Rate limits, expired credentials, transient failures, exponential backoff | error categories + backoff (§1, §2) |
| No overlapping jobs per connection | per-account lease (§2) |
| Log failures without stopping others | `sync_errors` + isolation (§2) |
| Room for webhooks | `sync(configurationId, WEBHOOK)` (§2) |
| Acceptance: mock generates, updates, syncs repeatedly without duplicates | §4, §8 |

### 8. Tests

- **Acceptance:** the mock generates reviews → sync → the mock updates some and adds new ones → sync → counts match, no duplicates, and running the sync again changes nothing.
- Pagination and resume after a failure mid-way; initial vs incremental; backoff growth, cap and reset; `AUTH_EXPIRED` → `REAUTH_REQUIRED`; `RATE_LIMITED` → `retryAfter`; overlapping runs on one connection, including two claims on different configurations of the same account at the same time (second is refused); lease renewal and a lost lease stopping the run; a failing configuration does not block others; manual sync endpoint (`409` while running, audit event written); registry startup checks; ArchUnit with the first `provider` classes.

## Alternatives considered

- **One large provider interface:** rejected. Every provider would need dummy methods, and unsupported features would fail only at runtime.
- **Providers write to the database:** rejected. It breaks the layer rule, and deduplication, retention and auditing would depend on every provider.
- **A queue or separate worker service:** rejected for now. The lease on `polling_configurations` already prevents overlap and survives crashes; a queue adds infrastructure for a handful of connections.
- **Session-level advisory lock per connection:** rejected. A run spans many transactions; a lease row with an expiry is visible on screen and frees itself after a crash.
- **Persist the mock's remote data in PostgreSQL:** rejected. It would mix fake provider state with real data; in-memory and seeded is enough for dev and tests.

## Consequences

- Adding Google later means one package in `provider/` and a migration row; the engine does not change.
- The engine depends on providers returning stable IDs and `updated` times; a provider without `updatedSince` falls back to full syncs, which deduplication still handles.
- Manual sync is unauthenticated until the login ticket; it stays off outside `dev` by default.
- Mock data resets on restart; that is intended. Database rows from earlier runs stay and are updated in place.
- Work is delivered in steps, each on its own branch and merged after the full check: interface and registry → mock provider → engine → manual sync and screen.
