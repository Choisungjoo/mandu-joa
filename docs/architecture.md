# Architecture

- **Ticket:** 1 — "its extension points are documented"
- **Describes:** `main` at `649f813`, after ADR [0001](decisions/0001-kotlin-for-new-code.md)–[0005](decisions/0005-provider-interface-and-polling-engine.md) and step 1 of ADR [0006](decisions/0006-google-business-profile-provider.md) (encrypted token storage)
- **See also:** [inspection.md](inspection.md) — the state before those ADRs; project rules in `CLAUDE.md` (local)

## 1. Runtime

```
Browser ──HTTP :80──▶ NGINX ──▶ app :8080 (Spring Boot) ──JDBC──▶ PostgreSQL 17
                                  ▲
                    @Scheduled jobs run inside the app
```

- Docker Compose project `mandujoa`: `mandujoa_nginx` (the only published port), `mandujoa_app`, `mandujoa_postgres` (volume `mandujoa_postgres-data`). All use `restart: unless-stopped`.
- NGINX forwards every path for `mandujoa.local` and `localhost` to `app:8080`.
- Local runs use Docker Compose only (`docker compose up -d --build`). Postgres has no host port, so running the app directly on the host is not supported (ADR 0002).
- The schema is owned by Flyway (`src/main/resources/db/migration`, V1–V8). Hibernate only validates (`ddl-auto=validate`); the app does not start if entities and schema differ.

## 2. Layers

Top-level packages under `com.example.helloworld` are layers; inside each, sub-packages are by feature (ADR 0003).

| Package | Holds | Today |
|---|---|---|
| `api` | HTTP controllers: request and response only | `HelloController`, `status.DatabaseStatusController`, `sync.SyncController`, `oauth.OAuthController` |
| `application` | Use cases, business logic, transactions | `retention.RetentionService`, `status.*`, `sync.SyncEngine`, `sync.PollingService`, `sync.ConnectionsService`, `sync.ProviderRegistry`, `sync.DevDataSeeder`, `credentials.TokenCipher`, `credentials.TokenService`, `credentials.EncryptedCredentialStore`, `credentials.ProviderCredentials`, `oauth.OAuthConnectService` |
| `persistence` | Entities, repositories, SQL | `BaseEntity`; `audit`, `integration`, `organization`, `review` (incl. `ProviderRecordUpserter`), `sync` (incl. `SyncStore`, all engine SQL), `credentials.OAuthCredentialRepository`, `credentials.OAuthStateRepository` |
| `provider` | External integrations behind interfaces | `ProviderIntegration` and capability interfaces, models, `ProviderException`, `CredentialStore`, `OAuthTokenSource` / `OAuthConsent` / `TokenSet`; `mock.MockProvider`, `mock.MockRemote`; `google.GoogleBusinessProfileProvider`, `google.GoogleHttp` |
| `job` | `@Scheduled` entry points | `RetentionScheduler`, `PollingScheduler` |
| `config` | Configuration properties and startup checks | `RetentionProperties`, `PollingProperties`, `ProfileSafetyCheck`, `GoogleHosts`, `GoogleProperties` (`app.google.*`) |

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
| Retention job (`app.retention.enabled`) | off | on | on |
| Log level (`com.example.helloworld`) | DEBUG | INFO | INFO |
| Provider mode (`app.provider.mode`) | `mock` | `live` | `live` (`mock` refused) |
| Demo data (`app.mock.seed`) | true | false | false |
| Polling (`app.polling.enabled`) | true | true | true |
| Reply publishing (`app.replies.publish-mode`) | `fake-only` | `fake-only` | `disabled` (anything else refused); `live` refused everywhere until login exists |
| Token encryption key (`TOKEN_ENCRYPTION_KEY`) | optional; unset → temporary key with a warning, tokens need re-authorization after restart | required | required |

- `application.properties` holds shared settings and `spring.profiles.default=dev`. `compose.yaml` sets `SPRING_PROFILES_ACTIVE=dev`.
- **`ProfileSafetyCheck`** (Kotlin, registered in `META-INF/spring.factories`) runs before any bean or database connection. In `staging`/`prod` it refuses a missing URL, user or password and the dev password. In `prod` it also refuses `app.status.enabled` true (including when missing) and `app.provider.mode=mock`.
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
6. Nothing else changes: `SyncEngine` handles leases, paging, incremental sync, backoff and errors (`sync_runs`, `sync_errors`), and the Connections card on `/status/` shows it. `ReplyPublisher` is not called by the engine; only a future approved-draft flow may call it.
Connecting an OAuth account (ADR 0006 Stage 3, section 4 as amended): `GET /api/oauth/google/start` stores a hashed `state` and a PKCE verifier in `oauth_states` (V9; single use, 10 minutes) and redirects to the consent screen; `GET /api/oauth/google/callback` takes that row once, exchanges the code, discovers the accounts, stores the tokens encrypted and upserts `connected_accounts` with a `LOCATIONS` configuration, then returns to `/status/?oauth=connected|failed`. `POST /api/oauth/accounts/{id}/disconnect` revokes the grant and disconnects every account that shares it. Each attempt's result stays in `oauth_states` for 7 days and shows on the Connections card; `oauth.*` events go to `audit_events`. The endpoints follow `app.status.enabled`, and until the login ticket new connections belong to the demo organization.

Google specifics (ADR 0006 step 2): `external_location_id` is `locations/{id}` and `external_resource_name` is `accounts/{a}/locations/{id}`; discovery stores `has_voice_of_merchant` and its reason and disables the REVIEWS config while a location is unverified; owner replies arrive embedded in reviews (`repliesEmbedded`) and are stored as `OWNER_REPLY` `<review name>/reply` with moderation state; `checkConnection` calls Account Management `accounts.get`; there are no INTERACTIONS configs. `ProviderCredentials` refreshes a token due within 5 minutes and retries once on `AUTH_EXPIRED`. Tests use WireMock with fixtures in `src/test/resources/google`.

7. Tests run with `app.polling.enabled=false` and `app.mock.seed=false` (Surefire system properties); a test that needs them sets them explicitly.

### Add a scheduled job

1. Put the `@Scheduled` class in `job/`. It only calls an `application` service.
2. Give it a switch `app.<job>.enabled` and set it **explicitly in all three profile files** (a missing switch means ON).
3. If two instances must not run it at once, take a PostgreSQL advisory lock inside the application service's transaction, as `RetentionService` does (`pg_try_advisory_xact_lock` with a constant key). The job class stays a thin trigger.
4. Record the outcome and failures in the database and show them on a screen, following retention (ADR [0004](decisions/0004-job-outcomes-in-database.md)): `SYSTEM` audit events `<job>.completed`, `<job>.failed` and `<job>.skipped`, with the failure recorded by the application service in a `REQUIRES_NEW` transaction. Provider syncs use `sync_runs` and `sync_errors` instead.

### Add an endpoint

1. Put the controller in `api/<feature>`. It calls `application` services only, never repositories.
2. Record user actions with `AuditEvent.byUser(...)`.
3. No authentication exists yet; anything sensitive must stay off in staging and prod until the login ticket.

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

- Server-rendered pages: Thymeleaf templates in `src/main/resources/templates`, returned by a controller in `api/` (today `/` from `HelloController`).
- The status screen is React + TypeScript in `frontend/`, built by Maven into the jar at `/status/`. It must be removed or put behind login before public release.

### Add a test

- New tests are Kotlin in `src/test/kotlin`.
- Tests that need the database use `@Import(PostgresTestConfiguration::class)`: a real PostgreSQL 17 through Testcontainers, so Docker must be running. `PostgresTestConfiguration` is a Java class in the root test package; Kotlin tests import `com.example.helloworld.PostgresTestConfiguration`, as `EntityNullabilityTest` does.

## 7. Checks before merging

`.\mvnw.cmd clean test` passes with no new compiler warnings, then `docker compose up -d --build` starts the app, Flyway and Hibernate `validate` succeed, and `/status/` and `/api/status/database` respond (ADR 0001 final check). The only known build warning is an HTTP 401 for Flyway's own GitHub package repository, which is harmless.
