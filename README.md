# Social Review & Interaction Management Platform

One dashboard for the reviews and interactions a business gets on social and listing platforms.

The platform connects to external providers and polls them for new and updated reviews. It stores everything in PostgreSQL without duplicates, and lets authorized staff write and publish replies from one place. **Google Business Profile** is the first real provider (Ticket 4): it connects through Google OAuth, syncs reviews and publishes owner replies, proven against a fake Google; real publishing stays off until login exists. A mock provider feeds the development setup. Facebook, Instagram and other providers plug in through one shared interface, without rewriting the core.

![Java](https://img.shields.io/badge/Java-17-orange)
![Kotlin](https://img.shields.io/badge/Kotlin-1.9-7F52FF)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.5-6DB33F)
![PostgreSQL](https://img.shields.io/badge/PostgreSQL-17-336791)
![Flyway](https://img.shields.io/badge/Flyway-V1–V10-CC0200)
![React](https://img.shields.io/badge/React-TypeScript-61DAFB)
![Docker](https://img.shields.io/badge/Docker-Compose-2496ED)

---

## Why

A business with several locations gets reviews on several platforms, and each platform has its own inbox. Unanswered reviews get missed, replies are inconsistent, and nobody can see who replied to what. This project pulls everything into one inbox:

- **One inbox:** reviews from every connected provider and location, in one list.
- **Safe replies:** no reply goes out until an authorized person explicitly approves it, and every action is audited.
- **Built to extend:** each provider implements one shared integration interface, so a new platform does not change the core.
- **Compliant by default:** external content is purged on a schedule to follow each provider's data-retention rules.

## Where the project stands

### Tickets

| Ticket | Scope | Status | Tag |
|---|---|---|---|
| 1 | Review and extend the existing architecture: inspection, Kotlin, layers, profiles, documentation | ✅ Done | `ticket-1-done` |
| 2 | PostgreSQL data foundation: Flyway migrations V1–V5 (organizations, providers, accounts, locations, reviews, interactions, drafts, publications, polling, append-only audit), duplicate-free upserts, 30-day retention, DB status screen | ✅ Done | `ticket-2-done` |
| 3 | Pluggable polling integration engine: provider interface, mock provider, polling, manual sync | ✅ Done | `ticket-3-done` |
| 4 | Google Business Profile integration: encrypted tokens, Google adapter, OAuth connection, reply flow, user screens at `/app/`, publish in one click | ✅ Done | `ticket-4-done` |

Each finished ticket also has a [GitHub Release](https://github.com/Choisungjoo/mandu-joa/releases) that summarizes what it delivered.

Every accepted decision is an ADR in [`docs/decisions`](docs/decisions), and the merge commit that implements it carries an `adr-<nnnn>` tag.

### Features

| Area | What it does | Status |
|---|---|---|
| Persistence | PostgreSQL schema managed by versioned Flyway migrations (V1–V10) | ✅ Done |
| Deduplication | Unique keys on provider IDs plus `INSERT … ON CONFLICT` upserts | ✅ Done |
| Retention | Daily purge of expired provider content (including each location's rating and review count) and old operational data; every run recorded | ✅ Done |
| Audit trail | Append-only `audit_events`; user actions and job outcomes | ✅ Done |
| User screens | One app at `/app/`, light or dark, on desktop and phone: Overview (what to answer first, the latest reviews), Inbox (reviews, filters, replies), Connections (accounts, checks, problems), Locations (each store's rating) and Settings (account, password, display). Analytics and Activity log come later | ✅ Done |
| Status screen | Operators only: DB health, migrations, tables, retention, sync, recent activity | ✅ Done |
| Layers and profiles | Layer-first packages checked by ArchUnit; `dev` / `staging` / `prod` with startup safety checks | ✅ Done |
| Provider interface | Capability-based contract: connection check, discovery, reviews, interactions, replies | ✅ Done |
| Mock provider | Generates and updates fake reviews; simulates rate limits, auth expiry and outages | ✅ Done |
| Polling engine | 15-minute default, pagination, initial + incremental sync, backoff, no overlapping runs | ✅ Done |
| Manual sync | "Check now" and "Test the sign-in" on the Connections page, audited | ✅ Done |
| Google Business Profile | OAuth 2.0 with PKCE, encrypted tokens, discovery, review sync, owner replies (ADR 0006); proven against a fake Google, real publishing stays off until login | ✅ Done |
| Location rating | Each location's average rating and total review count, exactly as Google reports them, on the store tabs and on Locations; cleared after 30 days without a sync (ADR 0008) | ✅ Done |
| Replies | Write → Publish → confirm the exact text in a dialog (that confirmation is the approval, ADR 0011), delete with a confirmation, retries with the same idempotency key, every step audited | ✅ Done |
| Review dashboard | Ticket 5: the pages above are in; saved drafts, filters on the server, more settings and analytics follow ([plan](docs/plans/0009-review-management-dashboard.md)) | 🚧 In progress |
| Security | Login for the dashboard and APIs (today manual actions are recorded as `anonymous`) | 🚧 Planned |
| Staging | HTTPS deployment behind NGINX on a dedicated subdomain | 🚧 Planned |

## Architecture

![Architecture: Browser → NGINX → Spring Boot app → PostgreSQL inside a Docker Compose network, with provider integrations calling external platforms](docs/architecture.svg)

The whole system is three containers on one private Docker network (plus a fake Google, `test-google`, in the dev setup). Only NGINX is published to the host. The app and the database cannot be reached from outside.

### 1. A request, step by step

What happens when the status screen asks for data:

```
Browser                 GET http://mandujoa.local/api/status/database
  │  hosts file: mandujoa.local → 127.0.0.1
  ▼
NGINX :80               the only open port; forwards to app:8080 and adds X-Real-IP / X-Forwarded-*
  ▼
Tomcat → DispatcherServlet     picks the controller for the URL
  ▼
api/        DatabaseStatusController   HTTP only: status code, no-cache header
  ▼
application/ DatabaseStatusService     collects each section separately, so one failing query
  │                                     degrades one card instead of the whole page
  ▼
persistence/ (JdbcTemplate / JPA) → HikariCP pool → JDBC
  ▼
PostgreSQL 17           data lives in the volume mandujoa_postgres-data and survives restarts
```

The answer travels back the same way and Jackson turns it into JSON for the React screen.

### 2. Work that runs without a request

Two scheduled jobs run inside the app. Neither goes through NGINX, and nobody waits for them.

| Job | When | What it does | Where the outcome goes |
|---|---|---|---|
| `PollingScheduler` | every 30 s it looks for due work | syncs each due connection from its provider | `sync_runs`, `sync_errors` |
| `RetentionScheduler` | daily at 03:30 | clears expired provider content, deletes old logs | `audit_events` (`retention.completed` / `failed` / `skipped`) |

The job classes only trigger. The real work, and the decision what to record, sits in the `application` layer.

### 3. One sync run, on the whiteboard

```
1 CLAIM     lock the connected account row (FOR UPDATE)
            take the lease only if no configuration of this account is running
            → two servers can never sync the same connection at the same time
2 CHECK     provider.checkConnection()  → ACTIVE? otherwise stop, store the status
3 FETCH     page 1 ──▶ upsert ──▶ commit + save page token + renew lease
            page 2 ──▶ upsert ──▶ commit + …                (a crash resumes here)
            first run: everything; later runs: only "updated since last watermark − 5 min"
4 FINISH    success → watermark forward, failures = 0, next run = now + 15 min
            failure → sync_errors row, next run = now + min(15 min × 2ⁿ, 6 h) + jitter
                      AUTH_EXPIRED → account REAUTH_REQUIRED (paused until reconnected)
                      RATE_LIMITED → wait for the provider's retry-after
```

Duplicates are impossible by construction: every record is written with `INSERT … ON CONFLICT` on the provider's own ID, so fetching the same review a hundred times leaves one row.

### 4. Layers

```
api ──────▶ application ──────▶ persistence ──▶ PostgreSQL
job ──────▶ application ──────▶ provider    ──▶ Google, Mock, …
config      usable from any layer
```

| Layer | Holds | Rule |
|---|---|---|
| `api` | HTTP controllers | calls `application` only |
| `application` | use cases, transactions, the sync engine | the only layer that uses `persistence` and `provider` |
| `persistence` | entities, repositories, SQL | knows nothing above it |
| `provider` | external platforms | returns plain data; never touches the database |
| `job` | `@Scheduled` triggers | calls `application` only |
| `config` | settings, startup checks | — |

`ArchitectureTest` (ArchUnit) fails the build if an import breaks these rules. Providers returning plain data is what keeps deduplication, retention and auditing in one place, no matter how many providers are added.

### 5. Profiles

| | `dev` (your PC) | `staging` (rehearsal server) | `prod` (customers) |
|---|---|---|---|
| Database password | `noa` | environment variable, required | environment variable, required |
| Status screen (`/status/`) | on | off, can be switched on | off; switching on is refused |
| User screens (`/app/`) and their APIs | on | off, can be switched on | off; switching on is refused |
| Retention job | off | on | on |
| Provider | mock | live | live (mock refused) |
| Demo data | seeded | none | none |
| Logs | DEBUG | INFO | INFO |

`ProfileSafetyCheck` runs before anything connects to the database. A profile other than dev, staging or prod is refused. Staging and production refuse to start with the dev password or the example owner password, without a database URL or user, or (in prod) with the status screen, the user screens or the mock enabled.

### 6. Data model

| Migration | Tables | Purpose |
|---|---|---|
| V1 | `organizations`, `app_users`, `organization_memberships` | Tenants and the people who use the dashboard |
| V2 | `integration_providers`, `connected_accounts`, `business_locations` | Platforms, connected accounts, locations or pages |
| V3 | `reviews`, `interactions`, `response_drafts`, `response_publications` | Synced content and our replies |
| V4 | `polling_configurations`, `sync_cursors`, `sync_runs`, `sync_errors` | Schedules, leases, cursors and sync history |
| V5 | `audit_events` | Append-only record of who did what, and when |
| V6 | `MOCK` provider row, `connected_accounts.last_checked_at` | Mock provider and connection checks |
| V7 | `interactions.external_review_id` | Links a reply to its review even if the reply arrives first |
| V8 | `oauth_credentials`, `response_publications.kind`, `business_locations.has_voice_of_merchant`, `interactions.moderation_state` | Encrypted Google tokens, reply deletes, location verification, Google's moderation of replies |
| V9 | `oauth_states` | One-time OAuth `state` and PKCE verifier for each connection attempt |
| V10 | `business_locations.average_rating`, `total_review_count`, `review_summary_fetched_at` | Each location's rating and review count as the provider reports them (ADR 0008) |

Each record keeps the provider's own identifiers next to the normalized fields, so one organization can manage many accounts and locations on many providers.

### 7. Rules every change follows

- **Visible result:** a feature is done when its result can be seen on a screen.
- **Audit:** user actions go to `audit_events`, which can be appended to but never edited.
- **No silent failures:** errors are stored in the database and shown on screen, not only logged.
- **Human approval:** an AI-drafted reply is published only after a person approves it.
- **No secrets in Git:** tokens and passwords come from environment variables or a secret store.
- **Language:** new code is Kotlin; existing Java stays Java unless a `null` problem justifies moving a package (ADR 0001).

## Project layout

![Project layout: layer packages, database and configuration, tests, frontend, and infrastructure files](docs/project-layout.svg)

```
src/main/java   ┐  both compiled together; Kotlin and Java call each other
src/main/kotlin ┘
  com/example/mandujoa/
    api/          ui/ (user screens), status/ (status screen), sync/, oauth/, replies/
    application/  retention/, status/, sync/ (SyncEngine, PollingService, ProviderRegistry, DevDataSeeder)
    persistence/  audit/, integration/, organization/, review/ (ProviderRecordUpserter), sync/ (SyncStore)
    provider/     interfaces, models, ProviderException, mock/ (MockProvider, MockRemote)
    job/          RetentionScheduler, PollingScheduler
    config/       RetentionProperties, PollingProperties, ProfileSafetyCheck
src/main/resources/
    db/migration/                 V1 – V10
    application.properties        shared settings
    application-{dev,staging,prod}.properties
src/test/{java,kotlin}/           real PostgreSQL via Testcontainers, ArchUnit
frontend/                         React + TypeScript: user screens (/app/) and status screen (/status/), built into the jar
compose.yaml · Dockerfile · nginx/default.conf · nginx/dev/ (dev-only routes)
test-google/mappings/            the fake Google served in dev (WireMock), with the test fixtures
docs/decisions/                   ADR 0001 – 0008
docs/plans/                       Plans 0007 – 0008 (one plan per ADR from 0007 on)
docs/architecture.md              how to add a provider, job, endpoint, table, setting, screen or test
docs/inspection.md                the baseline review from Ticket 1
```

## Getting started

To run the app you need Docker Desktop only. Java, Maven, Node and PostgreSQL run inside the containers.

1. Add the local host name (once, as administrator):

   ```
   127.0.0.1  mandujoa.local
   ```

   in `C:\Windows\System32\drivers\etc\hosts` (or `/etc/hosts`).

2. Start everything:

   ```bash
   docker compose up -d --build
   ```

   Flyway creates the schema, the `dev` profile seeds a demo organization with a mock account, and the polling engine starts syncing on its own.

3. Open **http://mandujoa.local/**: the home page links the user screens and the status screen, and a bar at the top of each screen moves between them. **/app/connections** shows the mock account, its stores and its recent checks; press **Check now** or **Test the sign-in**. On **http://mandujoa.local/app/inbox** you write a reply, press **Publish** and confirm the text. The operator screen **http://mandujoa.local/status/** shows the database, jobs and every action in Recent activity.

4. Connect a (fake) Google account: on **/app/connections** press **Connect an account**. The consent page comes from the `test-google` container, not from Google; press **Allow**. Two fake accounts appear, and within a minute the polling engine syncs the location Mandu Joa Gangnam and its 6 reviews into **/app/inbox**. Publishing there goes to the fake only (`publish-mode=fake-only`).

Running the tests needs a JDK 17 and Docker (the tests start a real PostgreSQL through Testcontainers; `mvnw` downloads Maven and the build downloads Node):

```bash
./mvnw test          # Windows: .\mvnw.cmd test
```

Locally the app runs only through Docker Compose; the database port is not published to the host. A staging or production server sets `SPRING_PROFILES_ACTIVE`, `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME` and `DB_PASSWORD` (or `SPRING_DATASOURCE_PASSWORD`).

## Documentation

- [Architecture and extension points](docs/architecture.md)
- [Decisions (ADRs)](docs/decisions)
- [Baseline inspection](docs/inspection.md)
