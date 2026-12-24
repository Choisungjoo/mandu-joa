# Architecture

- **Ticket:** 1 — "its extension points are documented"
- **Describes:** `main` after the `adr-0008` merge (Ticket 4 Stage 7), after ADR [0001](decisions/0001-kotlin-for-new-code.md)–[0005](decisions/0005-provider-interface-and-polling-engine.md), Ticket 4 Stages 1–5 of ADR [0006](decisions/0006-google-business-profile-provider.md) (token storage, Google adapter, OAuth connection flow, reply flow, `test-google` dev demo), the split into user screens (`/app/`) and the operator status screen (`/status/`), ADR [0007](decisions/0007-one-click-publish.md) (publish in one click, no drafts on screen) ADR [0008](decisions/0008-location-rating-summary.md) (each location's average rating and review count), and Ticket 5 Stages 1–2: ADR [0009](decisions/0009-login-and-sessions.md) (login and sessions) and ADR [0010](decisions/0010-dashboard-frontend-structure.md) (the app shell, and the Overview, Inbox, Connections, Locations and Settings pages in the Calm look)
- **See also:** [inspection.md](inspection.md) — the state before those ADRs; project rules in `CLAUDE.md` (local)

## 1. Runtime

```
Browser ──HTTP :80──▶ NGINX ──▶ app :8080 (Spring Boot) ──JDBC──▶ PostgreSQL 17
                                  ▲
                    @Scheduled jobs run inside the app
```

- Docker Compose project `mandujoa`: `mandujoa_nginx` (the only published port), `mandujoa_app`, `mandujoa_postgres` (volume `mandujoa_postgres-data`) and, for the dev demo, `mandujoa_test_google` (fake Google, below). All use `restart: unless-stopped`.
- NGINX forwards every path for `mandujoa.local` and `localhost` to `app:8080`. `nginx/default.conf` also includes `/etc/nginx/dev.d/*.conf`; only the dev `compose.yaml` mounts a file there (`nginx/dev/test-google.conf`), so staging and prod get no extra route.
- Local runs use Docker Compose only (`docker compose up -d --build`). Postgres has no host port, so running the app directly on the host is not supported (ADR 0002).
- The schema is owned by Flyway (`src/main/resources/db/migration`, V1–V11). Hibernate only validates (`ddl-auto=validate`); the app does not start if entities and schema differ.
- **Sign-in (ADR [0009](decisions/0009-login-and-sessions.md)):** Spring Security with a server session (cookie `HttpOnly`, `SameSite=Lax`, `Secure` outside dev; 8 h idle, 7 days absolute) and a CSRF cookie `XSRF-TOKEN` sent back as `X-XSRF-TOKEN`. `POST /api/auth/login`, `POST /api/auth/logout`, `GET /api/auth/me`, `POST /api/auth/password`. Open without a session: login, the Google OAuth callback and the dev status API. The session holds only the user ID, the credentials version and the sign-in time; `SessionCheckFilter` reloads the user, role and organization from the database on every request, so a disabled user, a password change or a session older than 7 days ends it. Throttling: 5 failures per email or 20 per IP in 15 minutes lock for 15 minutes (`login_attempts`, purged after a day by the retention run). The first owner comes from `BOOTSTRAP_*` on the first start with no user.

## 2. Layers

Top-level packages under `com.example.mandujoa` are layers; inside each, sub-packages are by feature (ADR 0003).

| Package | Holds | Today |
|---|---|---|
| `api` | HTTP controllers: request and response only | `auth.AuthController`, `auth.SecurityConfig` (security filter chain, session check; here because it wires `AuthService`), `ui.UserScreensController`, `ui.NavController`, `status.DatabaseStatusController`, `sync.SyncController`, `oauth.OAuthController`, `replies.RepliesController` |
| `application` | Use cases, business logic, transactions | `auth.AuthService`, `auth.BootstrapOwner`, `auth.CurrentUser`, `retention.RetentionService`, `status.*`, `sync.SyncEngine`, `sync.PollingService`, `sync.ConnectionsService`, `sync.ProviderRegistry`, `sync.DevDataSeeder`, `credentials.TokenCipher`, `credentials.TokenService`, `credentials.EncryptedCredentialStore`, `credentials.ProviderCredentials`, `oauth.OAuthConnectService`, `replies.ReplyService`, `replies.PublishPolicy` |
| `persistence` | Entities, repositories, SQL | `BaseEntity`; `auth.AuthStore` (sign-in SQL); `audit`, `integration`, `organization`, `review` (incl. `ProviderRecordUpserter`, `ReplyStore`: all reply-flow SQL), `sync` (incl. `SyncStore`, all engine SQL), `credentials.OAuthCredentialRepository`, `credentials.OAuthStateRepository` |
| `provider` | External integrations behind interfaces | `ProviderIntegration` and capability interfaces, models, `ProviderException`, `CredentialStore`, `OAuthTokenSource` / `OAuthConsent` / `TokenSet`; `mock.MockProvider`, `mock.MockRemote`; `google.GoogleBusinessProfileProvider`, `google.GoogleHttp` |
| `job` | `@Scheduled` entry points | `RetentionScheduler`, `PollingScheduler`, `ReplyRetryScheduler` |
| `config` | Configuration properties and startup checks | `RetentionProperties`, `PollingProperties`, `ProfileSafetyCheck`, `GoogleHosts`, `GoogleProperties` (`app.google.*`), `RepliesProperties` (`app.replies.*`), `PasswordConfig` (BCrypt) |

```
api ──▶ application ──▶ persistence
job ──▶ application ──▶ provider (interfaces)
config may be used by any layer
```

`ArchitectureTest.kt` (ArchUnit) enforces these rules on main code (tests are excluded): `api` and `job` are not used by anyone, `application` only by `api` and `job`, `persistence` and `provider` only by `application`. A wrong import fails the build.

## 3. Profiles and configuration

| Setting | `dev` | `staging` | `prod` |
|---|---|---|---|
| Database URL and user | in `application-dev.properties` | environment, required | environment, required |
| Database password | `noa` | environment, required, must not be `noa` | environment, required, must not be `noa` |
| Status screen (`app.status.enabled`) | on | off; `APP_STATUS_ENABLED=true` turns it on | off; turning it on is refused |
| User screens and their APIs (`app.ui.enabled`) | on | off; `APP_UI_ENABLED=true` turns them on | off; turning them on is refused |
| Retention job (`app.retention.enabled`) | off | on | on |
| Log level (`com.example.mandujoa`) | DEBUG | INFO | INFO |
| Provider mode (`app.provider.mode`) | `mock` | `live` | `live` (`mock` refused) |
| Demo data (`app.mock.seed`) | true | false | false |
| Polling (`app.polling.enabled`) | true | true | true |
| Reply publishing (`app.replies.publish-mode`) | `fake-only` | `fake-only` | `disabled` (anything else refused); `live` refused everywhere: the provider's API access is not approved yet (ADR 0009 §7) |
| Reply retry job (`app.replies.retry.enabled`) | true | true | true (finds nothing while publishing is disabled) |
| Token encryption key (`TOKEN_ENCRYPTION_KEY`) | optional; unset → temporary key with a warning, tokens need re-authorization after restart | required | required |

- `application.properties` holds shared settings and `spring.profiles.default=dev`. `compose.yaml` sets `SPRING_PROFILES_ACTIVE=dev`.
- **`ProfileSafetyCheck`** (Kotlin, registered in `META-INF/spring.factories`) runs before any bean or database connection. It refuses a profile other than `dev`, `staging` or `prod`: a typo would skip every other check. In `staging`/`prod` it refuses a missing URL, user or password, the dev password, and the example `BOOTSTRAP_OWNER_PASSWORD` from `.env.example`. In `prod` it also refuses `app.status.enabled` or `app.ui.enabled` true (including when missing) and `app.provider.mode=mock`.
- ADR 0006 checks: in `staging`/`prod` `TOKEN_ENCRYPTION_KEY` must be base64 of exactly 32 bytes. With `app.google.enabled=true`, outside `dev` `GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET` and `GOOGLE_REDIRECT_URI` are required, and in `prod` every `app.google.*` URL must be an https Google host (`GoogleHosts`). `app.replies.publish-mode=live` is refused in every profile; prod requires `disabled`.
- **Feature switches default to ON when missing** (`@ConditionalOnProperty(..., matchIfMissing = true)`).
- Environment variables:

| Variable | Where |
|---|---|
| `SPRING_PROFILES_ACTIVE` | every server |
| `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME` | staging, prod |
| `SPRING_DATASOURCE_PASSWORD` or `DB_PASSWORD` | staging, prod |
| `APP_STATUS_ENABLED` | staging only |
| `TOKEN_ENCRYPTION_KEY` | staging, prod (optional in dev) |
| `GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET`, `GOOGLE_REDIRECT_URI` | staging, prod, when Google is enabled |
| `BOOTSTRAP_ORGANIZATION_NAME`, `BOOTSTRAP_OWNER_EMAIL`, `BOOTSTRAP_OWNER_PASSWORD` | every install, first start only (ADR 0009 §3; `.env` in dev, see `.env.example`) |
| `POSTGRES_PASSWORD`, `NGINX_PORT` | `compose.yaml` only |

## 4. Languages

- New code, new entities and new tests are Kotlin. Existing Java stays Java; a package moves to Kotlin only for a confirmed `null` problem, with its own ADR (ADR 0001).
- `src/main/kotlin` and `src/main/java` compile together (Kotlin 1.9.25, as managed by Spring Boot 3.5.16; `spring`, `jpa` and `all-open` compiler plugins).
- Nullable getters on Java entities carry Spring's `@Nullable`. `EntityNullabilityTest` compares them with the database columns.

## 5. Project rules every change follows

From `CLAUDE.md`:

- **Audit:** user actions are written to `audit_events` with `AuditEvent.byUser(...)` or `AuditEvent.bySystem(...)` (`persistence.audit`). The table is append-only.
- **Failures:** recorded in the database (for example `sync_errors`) and shown on a screen, not only logged.
- **AI drafts** are published only after a person approves them (`response_drafts`).
- **Secrets** never go into code or Git; they come from environment variables or a secret store (`connected_accounts.credential_ref` holds a reference only).
- **Visible result:** a feature is done when its result can be seen on a screen.

## 6. Extension points

### Add a provider integration

The mock provider (`provider/mock`, `MOCK` row in V6) is the simplest example and the Google provider (`provider/google`, ADR [0006](decisions/0006-google-business-profile-provider.md)) the real one; ADR [0005](decisions/0005-provider-interface-and-polling-engine.md) has the full design.

1. Add a row to `integration_providers` with a new migration (`V<n>__….sql`), including `content_retention_days` and `disconnected_purge_days`.
2. Add a Spring bean in `provider/<name>` implementing `ProviderIntegration` and `LocationSource` (required) plus the capabilities it supports: `ReviewSource`, `InteractionSource`, `ReplyPublisher`. Gate it with a property (the mock uses `app.provider.mode=mock`, with no match when missing).
3. Return plain data (`Page<T>`, `ProviderReview`, …) with stable non-blank external IDs and `updated` times; throw `ProviderException` with a category (`AUTH_EXPIRED`, `RATE_LIMITED`, `TRANSIENT`, `NOT_FOUND`, `PERMANENT`). `provider` must not use `persistence`; the engine maps and writes through `ProviderRecordUpserter`.
4. `ProviderRegistry` fails startup on a duplicate code or a missing `LocationSource`, and after Flyway if the code has no `integration_providers` row.
5. Credentials: store only a reference in `connected_accounts.credential_ref`; `CredentialStore` resolves it through `EncryptedCredentialStore`. OAuth tokens live AES-256-GCM encrypted in `oauth_credentials` (V8); `TokenService` refreshes them under a row lock so concurrent runs never refresh twice. An OAuth provider gets its access token through `OAuthTokenSource`.
6. Nothing else changes: `SyncEngine` handles leases, paging, incremental sync, backoff and errors (`sync_runs`, `sync_errors`), and the Connections screen (`/app/connections`) shows it. `ReplyPublisher` is never called by the engine; only `ReplyService` calls it, for a reply a person published by pressing Publish next to its text (below).
Connecting an OAuth account (ADR 0006 Stage 3, section 4 as amended): `GET /api/oauth/google/start` stores a hashed `state` and a PKCE verifier in `oauth_states` (V9; single use, 10 minutes) and redirects to the consent screen; `GET /api/oauth/google/callback` takes that row once, exchanges the code, discovers the accounts, stores the tokens encrypted and upserts `connected_accounts` with a `LOCATIONS` configuration, then returns to `/app/connections?oauth=connected|failed`. An existing account that was not `ACTIVE` starts its sync over at once (cursors cleared, every configuration due now), because retention may have purged its reviews and an incremental sync would not fetch them again. `POST /api/oauth/accounts/{id}/disconnect` revokes the grant and disconnects every account that shares it. Each attempt's result stays in `oauth_states` for 7 days and shows on the Connections screen; `oauth.*` events go to `audit_events`. The endpoints follow `app.ui.enabled`; new connections belong to the signed-in user's organization.

Google specifics (ADR 0006 Stage 2): `external_location_id` is `locations/{id}` and `external_resource_name` is `accounts/{a}/locations/{id}`; discovery stores `has_voice_of_merchant` and its reason and disables the REVIEWS config while a location is unverified; owner replies arrive embedded in reviews (`repliesEmbedded`) and are stored as `OWNER_REPLY` `<review name>/reply` with moderation state; `checkConnection` calls Account Management `accounts.get`; there are no INTERACTIONS configs. `ProviderCredentials` refreshes a token due within 5 minutes and retries once on `AUTH_EXPIRED`. Tests use WireMock with fixtures in `src/test/resources/google`.

Location rating (ADR [0008](decisions/0008-location-rating-summary.md)): every reviews page carries the provider's own figures for the whole location (Google: `averageRating`, `totalReviewCount`), passed on as `Page.reviewSummary`; the mock reports the average and count of all its reviews. `SyncEngine` stores them with `SyncStore.saveReviewSummary` in the page's transaction (`business_locations.average_rating`, `total_review_count`, `review_summary_fetched_at`, V10), also when the listing stops early; a failed sync keeps the last ones. They are never computed from stored reviews (a partial set after retention, and Google forbids aggregating its content). `RetentionService` clears all three once `review_summary_fetched_at` is older than `content_retention_days` (30 for Google) or the account was disconnected past `disconnected_purge_days`, and counts them as `ratingSummaries`. The store tabs of the Overview and the Inbox, and the Locations page, show these figures for each active location of a connected account; without any they say "No rating yet" or "Not verified yet".

Fake Google for the dev demo (ADR 0006 Stage 5, section 6): the `test-google` container (WireMock 3.13.2, the test dependency's version) serves `test-google/mappings/google.json` with the same fixtures mounted as `__files`; the app reaches it at `http://test-google:8080` (`application-dev.properties`) and no host port is published. The browser needs only the consent page, so NGINX routes just `/test-google/o/oauth2/` to it and answers 404 for the rest of `/test-google/` (token endpoint, APIs and WireMock's admin API stay inside the Compose network). The consent page accepts only the dev callback `http://mandujoa.local/api/oauth/google/callback` (another redirect URI gets a 400 that does not echo it) and offers Allow (`code=fake-authorization-code`) and Deny (`error=access_denied`). The token endpoint wants that code with a PKCE verifier; a reply `PUT` echoes the comment with the current time and `PENDING` moderation. `DevFakeGoogleTest` loads the same mapping file and drives consent, callback, discovery, sync, publish and delete. Fixture data is static, so a reply published in the demo stays in the app's database only. Demo: `/app/connections` → Connect an account → Allow → two fake accounts, then the reviews of Mandu Joa Gangnam on `/app/inbox`.

Replying to a review (ADR 0006 Stage 4, section 5, amended by ADR 0007 and ADR 0011 §5) — the Inbox (`/app/inbox`), API `/api/replies`:

- **Publish:** an unanswered review shows a text box with **Publish**; an answered one offers "Write a new reply". Publish opens a dialog with the exact text, the reviewer, the platform and the store; **Confirm publish** in it is the approval (ADR [0011](decisions/0011-drafts-and-publish-confirmation.md) §5): `POST /api/replies/reviews/{id}/publish` with that text. The text is trimmed and must be 1–4096 bytes of UTF-8 (`400 INVALID` otherwise; the screen checks first and sends nothing). In one transaction any open draft of the review is `SUPERSEDED`, the text is inserted as an `APPROVED` `response_drafts` row (`MANUAL`, `approved_at` now, the signed-in user as `created_by_user_id` and `approved_by_user_id`; a `VIEWER` is refused, ADR 0009 §6), and a publication with the same body is queued. There are no saved drafts yet (autosave is Ticket 5 Stage 3): unsent text lives only in the browser. It survives refreshes of the data and moving between conversations; leaving the Inbox or the page asks first. **Delete:** `POST /api/replies/reviews/{id}/delete-reply`, only for a reply this app published (a publication needs a draft), after its own confirmation. **Cancel:** `POST /api/replies/publications/{id}/cancel` stops a waiting retry.
- `PublishPolicy` checks `app.replies.publish-mode` on every request and every attempt: `fake-only` allows the mock, and Google only while none of its URLs points at a Google host (`GoogleHosts.pointsAtGoogle`, scheme-blind, fails closed). The account must be active and the location verified.
- A request inserts a `response_publications` row (`PUBLISH` or `DELETE`, `QUEUED`, idempotency key = its own ID) and attempts it at once. `ReplyStore.claim` (status `QUEUED` and due → `IN_PROGRESS`, `attempt_count + 1`) plus the one-in-flight-per-review index is the only guard. Success: publication `SUCCEEDED`, draft `PUBLISHED` (earlier ones `SUPERSEDED`), review `ANSWERED`, `OWNER_REPLY` interaction upserted under the provider's reply ID with its moderation state; a delete marks the reply removed and the review `UNANSWERED`. `TRANSIENT`/`RATE_LIMITED` go back to `QUEUED` (30 s doubling to 30 min, or `Retry-After`) until `app.replies.retry.max-attempts` (5); anything else ends `FAILED` with the provider's message, and `AUTH_EXPIRED` (after the usual refresh-and-retry once) also marks the account `REAUTH_REQUIRED`.
- `ReplyRetryScheduler` (`app.replies.retry.*`) runs `ReplyService.runDue()`: attempts left `IN_PROGRESS` longer than `stale-after` (a restart) are queued again with the same key, then due publications are attempted.
- **The provider's answer decides:** when the provider accepted a reply but saving that here failed, the publication is never `FAILED`. It stays `IN_PROGRESS`, and the job above repeats it with the same key, which changes nothing at the provider. A reviews page that a sync requested before a publish or delete, but stores after it, keeps the newer reply state (`SyncStore.repliesChangedSince`).
- Audit: `reply.approved` (`via: publish_button`), `reply.publish_requested` / `reply.delete_requested` (refusals too, with the reason), `reply.publish_cancelled` / `reply.delete_cancelled` with the signed-in user as actor; outcomes `reply.published`, `reply.deleted`, `reply.publish_failed`, `reply.delete_failed` as `SYSTEM`.

7. Tests run with `app.polling.enabled=false`, `app.mock.seed=false` and `app.replies.retry.enabled=false` (Surefire system properties); a test that needs them sets them explicitly.

### Add a scheduled job

1. Put the `@Scheduled` class in `job/`. It only calls an `application` service.
2. Give it a switch `app.<job>.enabled` and set it **explicitly in all three profile files** (a missing switch means ON).
3. If two instances must not run it at once, take a PostgreSQL advisory lock inside the application service's transaction, as `RetentionService` does (`pg_try_advisory_xact_lock` with a constant key). The job class stays a thin trigger.
4. Record the outcome and failures in the database and show them on a screen, following retention (ADR [0004](decisions/0004-job-outcomes-in-database.md)): `SYSTEM` audit events `<job>.completed`, `<job>.failed` and `<job>.skipped`, with the failure recorded by the application service in a `REQUIRES_NEW` transaction. Provider syncs use `sync_runs` and `sync_errors` instead.

### Add an endpoint

1. Put the controller in `api/<feature>`. It calls `application` services only, never repositories.
2. Record user actions with the signed-in user: build `RequestInfo` with `api.requestInfo(request, currentUser.actor())` and save `auth.userEvent(...)` (`AuditEvent.byUser` with the actor).
3. Every path under `/api/` needs a session (ADR 0009); an open path is added to `SecurityConfig` on purpose and to the open list in `LoginArchitectureTest`, which checks every other endpoint answers 401 without a session.

### Add a table or column

1. Add a new migration `V<n>__….sql`. Never edit an applied migration.
2. Add or change the entity in `persistence/<feature>`. New entities are Kotlin (ADR 0001); changes to existing Java entities stay Java.
3. Java entity: mark nullable getters with Spring's `@Nullable`; `EntityNullabilityTest` checks them.
4. **Known gap:** `EntityNullabilityTest` does not support Kotlin entities yet. Kotlin nullable types carry `org.jetbrains.annotations.Nullable`, which reflection cannot see. With the first Kotlin entity, extend the test to use `kotlin-reflect` (`returnType.isMarkedNullable`) for Kotlin classes.
5. Hibernate `validate` must still pass at startup.

### Add a setting

1. Shared value → `application.properties`. Environment-specific value → all three profile files.
2. Secrets → environment variables only.
3. A value that matters for safety → assert it in `ProfilePropertiesTest`. A value prod must forbid → add it to `ProfileSafetyCheck`.

### Add a screen

- Every page is part of a React app; the server renders no HTML. `/` redirects to `/app/` (`UserScreensController`), and the operator screen is opened by its own address, `/status/`.
- React + TypeScript pages live in `frontend/`; Vite builds each page (`frontend/<page>/index.html`) into the jar at `/<page>/`, with shared code and styles in `/assets/`.
- **User app** (`frontend/app/`, `src/UserApp.tsx`, ADR 0010): one React app on Mantine (`@mantine/core`) with `react-router` routes. Pages: `/app/` (Overview), `/app/inbox`, `/app/inbox/:id`, `/app/analytics`, `/app/locations`, `/app/connections`, `/app/connections/:id`, `/app/activity`, `/app/settings`, plus `/app/login`; `/app/replies` redirects to `/app/inbox`, and any other address shows Not found. To add a page: add it to `PAGES` in `src/shell/pages.ts`, a route in `UserApp.tsx` and a page component in `src/pages/`. `UserScreensController` forwards every `/app/...` address without a dot (up to three segments) to `/app/index.html`, so deep links work; built files are served as files.
- **Shell** (`src/shell/AppLayout.tsx`): on desktop a sidebar with every page and the account; on a phone (below the `sm` breakpoint) a top bar with the title, bottom tabs Overview / Inbox / Analytics / More, and a drawer for the rest. All colours, sizes and breakpoints come from `src/theme.ts` (`createTheme` and the `--app-*` surface colours for light and dark); `src/app.css` (shell) and `src/pages.css` (pages) use only `--mantine-*` and `--app-*` colours.
- **Pages** (`src/pages/`): Overview, Inbox (`InboxPage.tsx`, with the conversation and the filter dialog in `inbox/`), Connections, Locations and Settings show real data; Analytics and Activity log say "Coming later". `src/data/` loads it (`useLoaded` repeats the request every 15 seconds while the page is visible) and `src/ui/` holds the shared pieces (sheet, rows, tiles, tags, dialog, store tabs). The Inbox filters work on the reviews already loaded, at most 30 per list, and the page says so when there may be older ones; filters and paging on the server are Ticket 5 Stage 3.
- **States decided on the server:** each review carries `state` (`WAITING`, `PUBLISHING`, `NOT_SENT`, `NOT_ACCEPTED`, `PUBLISHED`, `ANSWERED`) and `needsReply`, and `GET /api/replies?filter=PROBLEMS` lists replies that were rejected or not sent. `GET /api/sync/connections` gives each account a `state` (`CONNECTED`, `FIRST_CHECK`, `RECONNECT`, `FAILING`, `DISCONNECTED`), `lastSuccessAt` (the oldest last success among its running syncs, so one silent location cannot hide), its newest 15 runs and, in `recentProblems`, up to 5 errors of the last 7 days.
- **Menu status** (`GET /api/app/nav`, `NavController`): the server decides which page needs the person; the shell polls it every 60 seconds and shows a dot: `ANSWER` (accent) on the Inbox while something waits for a reply, `ATTENTION` (amber) or `FAILED` (red) on Connections. No numbers in the menu; the Inbox answer is only yes or no, because stored reviews are never counted (ADR 0012 §5).
- **Rules stay on the server:** the frontend shows the server's answers (`canPublish`, `publishBlockedReason`, `canReconnect`, `canDisconnect`) and never compares role names or provider codes. Codes turn into words only in `src/labels.ts`; `FrontendRulesTest` fails the build if one appears anywhere else in `frontend/src`.
- The app and its APIs (`/api/app`, `/api/sync`, `/api/oauth`, `/api/replies`) follow `app.ui.enabled`; they stay after public release. `src/api.ts` (`apiFetch`) sends the CSRF header on every change and goes to the login page on a 401.
- **Operator status screen** (`frontend/status/`, `src/StatusApp.tsx`, `/status/`, `app.status.enabled`): database, migrations, retention, sync summary, recent activity and tables. Its API is open without login (dev only); it must be removed before public release.
- **Built files:** the names under `/assets/` carry a hash of the content, so browsers keep them for a year (`api.ui.BuiltFilesConfig`); the pages themselves are never cached. Pages, scripts and styles are sent compressed (`server.compression.*`).

### Add a test

- New tests are Kotlin in `src/test/kotlin`.
- Tests that need the database use `@Import(PostgresTestConfiguration::class)`: a real PostgreSQL 17 through Testcontainers, so Docker must be running. `PostgresTestConfiguration` is a Java class in the root test package; Kotlin tests import `com.example.mandujoa.PostgresTestConfiguration`, as `EntityNullabilityTest` does.
- MockMvc tests of signed-in endpoints also import `SignedInTestConfiguration`: every request then runs as the demo organization's owner, with a CSRF token. `SignedInTestConfiguration.as(...)` signs a request in as another user or role. Tests of sign-in itself (`LoginArchitectureTest`) sign in through `/api/auth/login`.

## 7. Checks before merging

`.\mvnw.cmd clean test` passes with no new compiler warnings, then `docker compose up -d --build` starts the app, Flyway and Hibernate `validate` succeed, and `/status/` and `/api/status/database` respond (ADR 0001 final check). The only known build warning is an HTTP 401 for Flyway's own GitHub package repository, which is harmless.
