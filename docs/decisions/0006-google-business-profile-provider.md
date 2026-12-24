# 0006. Google Business Profile provider

- **Status:** Accepted
- **Date:** 2026-12-03
- **Ticket:** 4 — Google Business Profile Integration

## Context

Ticket 4 asks for the first production provider on the official Google Business Profile APIs:

- an OAuth 2.0 connection flow with secure token storage and refresh;
- discovery of accessible business accounts and verified locations;
- retrieval of reviews, ratings, timestamps and reply data, with pagination;
- creating and updating owner replies through the official API;
- syncing external reply state and errors, and showing API errors and moderation states where available.

Google has no Business Profile sandbox, so a mock Google provider built from representative API responses must exist next to the real implementation. Every real outgoing reply requires an explicit action by an authorized user. **Acceptance:** the Google adapter passes mocked integration tests and is ready for live authorization once API access is granted. The Google API project, approval, business authorization and OAuth credentials come separately.

What exists (ADR [0005](0005-provider-interface-and-polling-engine.md)):

- the capability interfaces (`ProviderIntegration`, `LocationSource`, `ReviewSource`, `InteractionSource`, `ReplyPublisher`) and `ProviderException` categories;
- the polling engine; `CredentialStore` (read-only, in `provider/`), implemented today by `ReferenceOnlyCredentialStore`;
- the `GOOGLE_BUSINESS_PROFILE` provider row;
- the V3 tables `response_drafts` (`DRAFT`, `PENDING_APPROVAL`, `APPROVED`, `REJECTED`, `PUBLISHED`, `SUPERSEDED`, `DISCARDED`; one open draft per review) and `response_publications` (`QUEUED`, `IN_PROGRESS`, `SUCCEEDED`, `FAILED`, `CANCELLED`; unique idempotency key; one in flight per review).

There is no login yet. The layer rule allows only `application` to use `provider` (ADR [0003](0003-layered-packages.md)).

The owner made three choices before this ADR:

1. Tokens are encrypted with AES-GCM and stored in the database; the key comes only from an environment variable.
2. The draft → approve → publish flow is built now, but real outgoing Google replies stay refused until login exists.
3. The mock is the real adapter pointed at a fake Google server that returns representative, official-format responses.

## Decision

### 1. Google APIs used

The adapter calls the official REST APIs. The calls and fields below were **checked against Google's public reference documentation on 2026-12-04** (§9 lists the pages); what the public docs do not state is confirmed once API access is granted.

| Capability | API and call |
|---|---|
| OAuth 2.0 | Authorization code flow, `access_type=offline`, scope `https://www.googleapis.com/auth/business.manage` (the one scope all calls below accept), PKCE; token endpoint `oauth2.googleapis.com/token`; revoke |
| Account discovery | Account Management v1: `GET https://mybusinessaccountmanagement.googleapis.com/v1/accounts` (`pageSize` default and max 20, `pageToken`). Fields used: `name` (`accounts/{id}`), `accountName`, `type`, `role`, `verificationState` |
| Connection check | Account Management v1: `GET https://mybusinessaccountmanagement.googleapis.com/v1/{name=accounts/*}` (`accounts.get`), used by `checkConnection` (amended 2026-12-06) |
| Location discovery | Business Information v1: `GET https://mybusinessbusinessinformation.googleapis.com/v1/{parent=accounts/*}/locations` with a **required** `readMask` (e.g. `name,title,storefrontAddress,phoneNumbers,websiteUri,metadata`), `pageSize` max 100 |
| Verification | `Location.metadata.hasVoiceOfMerchant`; when false, Verifications v1 `GET https://mybusinessverifications.googleapis.com/v1/{name=locations/*}/VoiceOfMerchantState` gives the reason (`verify`, `waitForVoiceOfMerchant`, `resolveOwnershipConflict`, `complyWithGuidelines`) |
| Reviews | v4: `GET https://mybusiness.googleapis.com/v4/{parent=accounts/*/locations/*}/reviews` (`pageSize` max 50, `pageToken`, `orderBy` default `updateTime desc`); response `reviews[]`, `averageRating`, `totalReviewCount`, `nextPageToken` (absent on the last page). Valid only for verified locations |
| Owner reply | v4 `PUT https://mybusiness.googleapis.com/v4/{name=accounts/*/locations/*/reviews/*}/reply` (creates or updates; body `{ "comment": … }`, at most 4096 bytes; returns the `ReviewReply`) and `DELETE …/reply` (returns an empty object). Valid only for verified locations |

**Verified locations:** discovery stores every location it can see. `ProviderLocation` gains `reviewsAvailable` (from `hasVoiceOfMerchant`) and `unavailableReason` (from `VoiceOfMerchantState`, fetched only when `hasVoiceOfMerchant` is false). V8 adds `business_locations.has_voice_of_merchant` and `voice_of_merchant_reason`, so the screen can show and filter them. Discovery creates review configurations only when `reviewsAvailable` is true. **A location that later loses verification** has its `REVIEWS` configuration disabled at the next discovery run (no failing review calls); it is re-enabled when verification returns. Providers without this concept (the mock) report `reviewsAvailable = true`.

**Quotas:** Account Management, Business Information and Verifications allow 300 requests per minute once the project is approved, and **0 before approval**. The reviews API states no separate limit. Exceeding a quota returns HTTP 429.

Mapping to our model:

- Star ratings arrive as words (`ONE` … `FIVE`) and map to 1–5; `STAR_RATING_UNSPECIFIED` maps to no rating. `reviewer.isAnonymous` maps to `reviewer_is_anonymous`.
- The review's `name` is stored as `external_resource_name`; its `reviewId` as `external_review_id`.
- **Replies are embedded in the review** (`reviewReply`), not a separate resource. `ProviderReview` gains an optional `ownerReply` (text, update time, moderation state, policy violation). The engine stores it as an `OWNER_REPLY` interaction with the ID `<review name>/reply` (the V3 convention), linked through `external_review_id` (V7). The Google provider does **not** implement `InteractionSource`, which avoids a second call per page. **The Ticket 3 mock keeps `InteractionSource` and never sets `ownerReply`**, so no reply is stored twice under two IDs.
- **A reply removed at Google:** when a review arrives without a reply but we hold an `OWNER_REPLY` for it, the engine marks that interaction `removed_at_provider_at` (a new SQL step; `upsertInteraction` already clears the mark if the reply comes back). **This step runs only for providers that deliver replies through `ownerReply`** (Google); otherwise the mock's replies would be marked removed on every review sync.
- **Incremental sync:** the reviews call has no "updated since" filter. The adapter pages newest-first and stops once `updateTime` is older than the engine's `updatedSince`, so the engine contract does not change.
- **Out of scope:** detecting reviews deleted at Google. Newest-first incremental sync cannot see them; a periodic full resync can be added later if needed.
- **Moderation state exists on replies only.** `ReviewReply.reviewReplyState` is `PENDING`, `APPROVED` or `REJECTED` (or `REVIEW_REPLY_STATE_UNSPECIFIED`), and `ReviewReply.policyViolation` (e.g. `HARASSMENT`, `FAKE_ENGAGEMENT`) is set only when the state is `REJECTED`. `Review` itself has no moderation field. A published reply may therefore start as `PENDING`; the next sync updates its state. V8 adds `interactions.moderation_state` and `interactions.policy_violation`; the engine stores them with the `OWNER_REPLY` interaction, and the Replies card shows them and can filter rejected replies. They are columns rather than `raw_payload` fields because retention clears `raw_payload` after 30 days, and the state of our own reply should stay visible; they describe our reply, not the customer's content.
- `Reviewer.displayName` and `profilePhotoUrl` are only present when `isAnonymous` is false.
- `reviewMediaItems` (photos and videos) are not synced in this ticket.

### 2. Adapter (`provider/google`, Kotlin)

- `GoogleBusinessProfileProvider` implements `ProviderIntegration`, `LocationSource`, `ReviewSource`, `ReplyPublisher` and a new **`OAuthTokenSource`** capability: `exchangeCode`, `refresh(refreshToken): TokenSet`, `revoke`. Token calls are HTTP to Google, so they live in the provider and return plain data; storing tokens is the application's job.
- It is plain HTTP and JSON, with no database access (ADR 0003). It is registered only when `app.google.enabled=true`; in `dev` it coexists with the mock provider.
- **Every base URL is configurable:** OAuth, Account Management, Business Information, v4. Tests and dev point them at a fake server; staging and prod use Google's hosts.
- HTTP errors map to `ProviderException` categories:

| Google response | Category |
|---|---|
| 401, or `invalid_grant` when refreshing | `AUTH_EXPIRED` |
| 429 / `RESOURCE_EXHAUSTED` | `RATE_LIMITED` (uses `Retry-After`) |
| 5xx, timeouts | `TRANSIENT` |
| 404 | `NOT_FOUND` |
| 400, 403 `PERMISSION_DENIED`, other 4xx | `PERMANENT` |

- Google's error `status` and `message` go into `sync_errors` (or the publication's `last_error_code` / `last_error_message`) and are shown on screen as Google wrote them.

### 3. Token storage and refresh

**Where each piece lives** (the layer rule allows only `application` to use `provider`):

| Piece | Package | Role |
|---|---|---|
| `OAuthCredentialRepository` | `persistence/credentials` | SQL on `oauth_credentials`; handles ciphertext only |
| `EncryptedCredentialStore` | `application/credentials` | implements the read-only `CredentialStore`: decrypts and returns `Credentials` |
| `TokenService` | `application/credentials` | the write path: encrypt and save, refresh, revoke |
| `OAuthTokenSource` | `provider/google` | HTTP calls to Google's token and revoke endpoints |

Providers never call `CredentialStore`; the engine resolves credentials and passes them in `AccountContext`, as today.

- **V8** (with the columns from §1 and §5) adds `oauth_credentials`: `id`, `provider_code`, `ciphertext`, `nonce`, `key_id`, `access_token_expires_at`, `granted_scopes`, `created_at`, `updated_at`, `version`. No token is ever stored in clear text.
- The payload (access token, refresh token, expiry) is encrypted with **AES-256-GCM**, with a fresh random nonce per write. GCM also detects tampering; a modified row fails to decrypt instead of producing a wrong token.
- The key comes from `TOKEN_ENCRYPTION_KEY` (base64 of exactly 32 bytes). `key_id` records which key encrypted each row, so the key can be rotated later.
- `connected_accounts.credential_ref` holds `oauth:<id>`. One OAuth grant can reach several Google accounts, so several `connected_accounts` rows may share one reference.
- **Refresh is serialised on the token row**, not on the sync lease (accounts sharing a grant lease different configurations). In one transaction: `SELECT … FROM oauth_credentials WHERE id = ? FOR UPDATE`, re-check the expiry after the lock (another thread may just have refreshed), then refresh through `OAuthTokenSource` and save. Before a run or a publish, a token expiring within 5 minutes is refreshed this way.
- **One retry on `AUTH_EXPIRED`:** today `SyncEngine` turns `AUTH_EXPIRED` straight into `REAUTH_REQUIRED`. It changes to: on `AUTH_EXPIRED` from a call (including `checkConnection`), refresh once and retry the call once. Only a second `AUTH_EXPIRED`, or `invalid_grant` on refresh, sets `REAUTH_REQUIRED`. The publish path behaves the same.
- **Disconnect** revokes the token at Google, deletes the `oauth_credentials` row and marks the accounts `DISCONNECTED`, so the existing retention purge applies.
- **Dev key:** no key is committed, not even a dev one. If `TOKEN_ENCRYPTION_KEY` is missing in `dev`, a temporary key is generated with a warning. After a restart, fake-server accounts then show `REAUTH_REQUIRED` and are reconnected in one click; this is accepted. A developer who wants them to survive restarts puts a key in a local `.env` (already in `.gitignore`).

### 4. OAuth connection flow

- `GET /api/oauth/google/start` creates a short-lived `state` and PKCE verifier, stored server-side in the V9 table `oauth_states` (single use, 10 minutes; used and expired rows are cleaned up; amended 2026-12-06) and redirects to the consent screen.
- `GET /api/oauth/google/callback` checks `state`, exchanges the code through `OAuthTokenSource`, stores the encrypted tokens, discovers the accounts, upserts `connected_accounts` (provider `GOOGLE_BUSINESS_PROFILE`) and creates their `LOCATIONS` polling configurations. From then on the existing engine syncs them.
- The redirect URI comes from `GOOGLE_REDIRECT_URI`. Google requires HTTPS for it, except for `localhost`, so live authorization happens on staging or through a `localhost` redirect. In `dev` it is `http://mandujoa.local/api/oauth/google/callback` against the fake server.
- Audit events: `oauth.connect_started`, `oauth.connected` (with the accounts found), `oauth.failed`, `oauth.disconnected`.
- Without login, the endpoints share the status screen switch (`app.status.enabled`): on in `dev`, off by default in `staging`, refused in `prod`.

### 5. Replies: draft → approve → publish

Nothing is published without two explicit human actions: approving a draft, and publishing it.

1. **Draft:** create or edit a `response_drafts` row (`DRAFT`). The text must fit Google's 4096-byte reply limit (checked in bytes, not characters, since Korean text is 3 bytes per character in UTF-8). Audit `reply.draft_saved`.
2. **Approve:** a separate action moves it to `APPROVED`. `ResponseDraft.approve(user, at)` is called with `null` for the user while there is no login; the audit event `reply.approved` records `anonymous (no login)`.
3. **Publish:** a separate action, with an on-screen confirmation that shows the exact text, creates a `response_publications` row (`QUEUED`) and runs it at once.
   - **Idempotency key = the publication row's own ID.** Retries of the same publication reuse it; a new publish after a final failure gets a new row and a new key, so `uq_response_publications_idempotency` is never violated.
   - **Claim:** `UPDATE response_publications SET status = 'IN_PROGRESS', attempt_count = attempt_count + 1, version = version + 1 WHERE id = ? AND status = 'QUEUED' AND (next_attempt_at IS NULL OR next_attempt_at <= now())`. Together with `uq_response_publications_in_flight` (one queued or in-flight publication per review) this is the guard; the sync lease is not used.
   - `ReplyPublisher.publishReply` → `SUCCEEDED` (draft `PUBLISHED`, review `ANSWERED`, `OWNER_REPLY` interaction upserted) or `FAILED` (Google's error stored and shown). `TRANSIENT` or `RATE_LIMITED` puts it back to `QUEUED` with `next_attempt_at`; a small job retries it with the same key.
   - Audit `reply.publish_requested`, `reply.published`, `reply.publish_failed`.
4. **Update** a published reply: a new draft (allowed, since the open-draft index ignores `PUBLISHED`) supersedes the old one and goes through the same steps; Google's `PUT` overwrites the reply.
5. **Delete** a reply: V8 adds `response_publications.kind` (`PUBLISH` or `DELETE`, default `PUBLISH`). A delete is a publication of kind `DELETE` with the same confirmation, claim, retry and audit (`reply.delete_requested`, `reply.deleted`); on success the `OWNER_REPLY` interaction is marked removed and the review goes back to `UNANSWERED`.
6. **External reply state:** the polling engine keeps syncing `reviewReply`. A reply edited or removed at Google shows up on the next sync and on screen.

**Why live publishing is off in this ticket:** CLAUDE.md requires a person to approve every reply. Without login, an approval is recorded as `anonymous (no login)`, which proves that an action happened but not that an authorized person took it. That is acceptable for fake targets, not for a real customer's Google profile. Google's policy also forbids automating or triggering replies without the user's prior, specific and express consent: any future feature that publishes AI drafts automatically needs a recorded, per-organization consent setting and its own ADR.

`app.replies.publish-mode`, checked at startup by `ProfileSafetyCheck` **and again at publish time**:

| Value | Meaning | dev | staging | prod |
|---|---|---|---|---|
| `fake-only` | publish only when the provider is `MOCK`, or when the Google base URL is **not** a Google host (i.e. the fake server) | ✅ | ✅ | |
| `disabled` | publishing refused | | | ✅ |
| `live` | real Google replies | refused in every profile until the login ticket | | |

On staging, whose base URLs are Google's, `fake-only` therefore refuses every Google publish.

### 6. Fake Google server and tests

- **Fixtures** in `src/test/resources/google/`, built from the documented resource shapes (§9), never from guessed fields: representative responses for accounts, locations (paged), reviews (paged, with and without replies, every star value, anonymous reviewer), replies in each moderation state (`PENDING`, `APPROVED`, `REJECTED` with a `policyViolation`), a location without Voice of Merchant, reply create, update and delete, errors (401, 403, 404, 429 with `Retry-After`, 500), and OAuth token, refresh and `invalid_grant` responses.
- **Integration tests** run the real adapter against **WireMock**, as the test dependency `org.wiremock:wiremock-standalone`: the shaded build, so its Jetty and Jackson do not clash with Spring Boot 3.5's. Boot does not manage its version, so an exact version is pinned in `pom.xml`. Covered: discovery, paging, newest-first early stop, rating mapping, embedded replies and removed replies, reply create, update and delete, every error mapping, token refresh under concurrency, refresh-and-retry once, `invalid_grant` → `REAUTH_REQUIRED`, and the full engine sync with Google into PostgreSQL without duplicates.
- **Dev demo (infrastructure change):** a `test-google` WireMock container in `compose.yaml`, serving the same fixtures. The browser must reach its fake consent page, so NGINX gets a route `/test-google/` → `test-google:8080` on `mandujoa.local`, in the dev Compose setup only (staging and prod NGINX have no such route); no new host port is published. The callback returns to `http://mandujoa.local/api/oauth/google/callback`.

### 7. Screens

The status screen remains the dashboard until the review dashboard ticket:

- **Connections card:** "Connect Google account", "Reconnect" for `REAUTH_REQUIRED`, and "Disconnect".
- **New Replies card:** recent reviews with reply state; a draft editor; Approve, Publish and Delete reply buttons (publish and delete show a confirmation with the exact effect); publication status, Google's error message, and moderation state where available.

### 8. Settings and startup checks

Set explicitly in all three profile files:

| Setting | dev | staging | prod |
|---|---|---|---|
| `app.google.enabled` | true (fake server) | true | true |
| `app.google.*-base-url` | fake server | Google | Google (enforced) |
| `app.replies.publish-mode` | `fake-only` | `fake-only` | `disabled` |

`ProfileSafetyCheck` (runs before any bean, reads the environment):

- `staging` and `prod`: `TOKEN_ENCRYPTION_KEY` present **and** valid (base64 decoding to exactly 32 bytes).
- When `app.google.enabled=true` outside `dev`: `GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET` and `GOOGLE_REDIRECT_URI` required.
- `app.replies.publish-mode=live` refused in every profile; in `prod` only `disabled` is allowed.
- `prod`: every `app.google.*-base-url` must be an HTTPS Google host (`googleapis.com`, `oauth2.googleapis.com`, `accounts.google.com`).

### 9. Sources and what is still open

**Checked on 2026-12-04** against Google's public documentation (no API access needed to read it):

- v4 reviews: `developers.google.com/my-business/reference/rest/v4/accounts.locations.reviews` (resource, `list`, `updateReply`, `deleteReply`)
- Account Management v1: `…/reference/accountmanagement/rest/v1/accounts` and `/list`
- Business Information v1: `…/reference/businessinformation/rest/v1/accounts.locations` and `/list`
- Verifications v1: `…/reference/verifications/rest/v1/locations/getVoiceOfMerchantState`
- Limits: `developers.google.com/my-business/content/limits`; access prerequisites: `…/content/prereqs`; policies: `…/content/policies`

**Policy points that shape this design** (from the policies page):

- **Content may be stored for no more than 30 calendar days**, securely, and not manipulated or aggregated. This confirms the 30-day `content_retention_days` for `GOOGLE_BUSINESS_PROFILE`, which CLAUDE.md marked as a placeholder to verify.
- **Review replies must not be automated or triggered without the user's prior, specific and express consent** — the reason for the two-step approve and publish flow (§5).
- Replying for an end client requires that client's authorization first.

**Access prerequisites** (owner's side, not code): a Business Profile that is verified and active for 60+ days, a website for the business, an application for basic API access, and seven APIs enabled in the Cloud project. There is no sandbox, and quota stays 0 until approval.

**Still open until API access is granted:** whether real responses match the documented shapes in every detail (fixtures are built from the documentation), the reviews API's practical rate limit, and the exact `readMask` fields the Replies and Connections cards need.

### 10. Delivery

Steps, each on its own branch and merged after the full check:

1. Token store: V8 (`oauth_credentials`, `response_publications.kind`, `business_locations.has_voice_of_merchant` / `voice_of_merchant_reason`, `interactions.moderation_state` / `policy_violation`), AES-GCM, `OAuthCredentialRepository`, `EncryptedCredentialStore`, `TokenService`, key handling and safety checks.
2. Google adapter (`ProviderReview.ownerReply`, `OAuthTokenSource`), fixtures and WireMock tests; engine refresh-and-retry and removed-reply handling.
3. OAuth connection flow and the Connections card changes.
4. Reply flow (draft, approve, publish, delete, retry job) and the Replies card.
5. `test-google` container, NGINX route and dev demo; `adr-0006` on the last merge.

## Alternatives considered

- **External secret store (Vault, cloud KMS) now:** rejected for now. It adds infrastructure before any deployment exists. `CredentialStore` and `TokenService` let a KMS replace the table later, for example with envelope encryption.
- **RSA for tokens:** rejected. The same application encrypts and decrypts, so asymmetric keys add nothing; RSA is slow, limits the payload size and needs a separate integrity check. AES-GCM is fast, has no size limit and detects tampering.
- **A fixed dev key in `application-dev.properties`:** rejected. The owner's rule is that no secret is committed, dev ones included; reconnecting fake accounts after a restart is a small cost.
- **Reuse the sync lease for refresh and publishing:** rejected. Accounts that share a grant hold different leases, and a publish would be refused whenever a sync runs. The token row lock and the publication claim guard exactly what they need to.
- **A Kotlin-only fake like the Ticket 3 mock:** rejected. It would not test the real adapter's HTTP, OAuth, paging and error handling, which the acceptance criterion requires.
- **Google's Java client libraries:** rejected for now. The few REST calls are simple to make directly, and plain HTTP keeps the fake server and fixtures straightforward.
- **Wait for the login ticket before the reply flow:** rejected. The flow, its audit trail and its screen can be built and shown now with the fake server, while live publishing stays refused.

## Consequences

- Once credentials arrive, going live is configuration: real client ID and secret, redirect URI, encryption key, Google base URLs, and (after the login ticket) `publish-mode=live`.
- A leaked database backup does not expose tokens without the key; the key is never in Git or the database.
- Losing `TOKEN_ENCRYPTION_KEY` means every Google account must reconnect.
- Reviews deleted at Google are not detected by incremental sync.
- The fixtures must be kept in line with Google's real responses; §9 lists what to check.
- Manual actions (connect, draft, approve, publish, delete) are recorded as `anonymous (no login)` until the security ticket, and real publishing waits for it.

## Amendments

- **2026-12-06 (Stage 3):** the OAuth `state` and PKCE verifier live in a new table `oauth_states` (V9): one row per started connection, consumed once by the callback, expiring after 10 minutes; used and expired rows are deleted by cleanup. A table rather than the HTTP session keeps the flow working across app restarts and instances and keeps failures inspectable. The API table also lists Account Management `accounts.get`, which `checkConnection` has used since Stage 2.
- **2026-12-08 (ADR [0007](0007-one-click-publish.md)):** §5's two explicit actions (approve, then publish) become one: pressing Publish next to the exact text, which records the text as an approved draft and queues it in one step. Drafts are no longer shown or saved on screen; the draft endpoints and the Approve step are removed. Delete reply keeps its confirmation.
- **2026-12-10 (ADR [0008](0008-location-rating-summary.md)):** the `averageRating` and `totalReviewCount` that §1's reviews list returns are now kept on the location (V10, `business_locations.average_rating`, `total_review_count`, `review_summary_fetched_at`) and shown at the top of Replies. They are Google content under the same 30-day retention, and they are never computed from stored reviews.
- **2026-12-15 (§9, policy re-read; ADRs [0011](0011-drafts-and-publish-confirmation.md), [0012](0012-dashboard-data-rules.md)):**
  - The policy's "Content storage" section also says content may be stored only in limited amounts, and only to improve the project's performance. Whether syncing every review for 30 days fits that clause is to be confirmed with Google before live access.
  - On 2026-12-15 the owner asked the Business Profile community forum (Google lists no policy e-mail) about four cases: showing Google's own figures, work-queue counts, statistics computed from cached reviews, and the owner's own reply metrics. Until Google answers, ADR 0012 §5 keeps cross-provider totals off.
  - §5's publish step now asks for an explicit confirmation of the exact text (ADR 0011).
- **2026-12-25 (§4, reconnect):** reconnecting an account that was not `ACTIVE` clears the `high_watermark` and `page_token` of all its polling configurations and makes them due at once, so the next sync lists every review again. Before, the old watermark stayed, and the reviews that retention had purged after a disconnect stayed empty.
