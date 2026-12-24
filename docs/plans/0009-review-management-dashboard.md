# Plan 0009. Review management dashboard (Ticket 5)

- **Status:** Accepted (2026-12-17)
- **Date:** 2026-12-15
- **ADRs:** [0009 Login and sessions](../decisions/0009-login-and-sessions.md) · [0010 Dashboard frontend structure](../decisions/0010-dashboard-frontend-structure.md) · [0011 Drafts and publish confirmation](../decisions/0011-drafts-and-publish-confirmation.md) · [0012 Dashboard data rules](../decisions/0012-dashboard-data-rules.md)
- **Ticket:** 5 — Review Management Dashboard

## Shape of the ticket

- **Part 1, Stages 1–5:** meets the ticket's twenty minimum items and its acceptance test.
- **Part 2, Stages 6–15:** adds the owner's extensions A–K.
- **All of it stays inside Ticket 5.** The next ticket is "Ticket 6: NGINX and Staging Deployment", so no app work moves to later tickets.
- **Milestones, not ticket numbers:** the end of Part 1 is a milestone (a GitHub Release on the `adr-0012` tag), not a separate ticket. Work outside Ticket 5 (for example a real detection engine) is called a follow-up and never gets a made-up ticket number.

**How each Stage lands:**
- It has its own branch and lands on `main` through a squash-merged pull request once its tests pass.
- Docs it changes (architecture.md, README, this plan) are in its pull request.
- An ADR's tag goes on the squash commit of the Stage that completes it: `adr-0009` (Stage 1), `adr-0010` (Stage 2), `adr-0011` (Stage 3), `adr-0012` (Stage 5).
- `ticket-5-done` is set only after the owner confirms both parts.

**Reading of "filter interactions":** in Part 1 the dashboard's interactions are reviews (with their replies). Comments, questions and mentions join in Part 2 (A, I).

## Part 1: the minimum

### Ticket 5 Stage 1: login (ADR 0009)

Branch `feature/login`. **The heaviest Stage of Part 1:** every existing controller test must run signed in.

- **Dependency:** `pom.xml` gets `spring-boot-starter-security`.
- **V11 migration:** `app_users.password_hash`, `login_attempts`, `user_view_state`.
- **`config/SecurityConfig.kt`:**
  - JSON login, logout and 401 answers;
  - cookie CSRF token;
  - session timeouts;
  - the open paths;
  - a `Secure` cookie outside `dev`.
- **`application/auth/`:**
  - `AuthService` (sign-in, throttling, password change, audit);
  - `BootstrapOwner` (organization and owner from the environment);
  - `CurrentUser`.
- **`api/auth/AuthController.kt`:** `login`, `logout`, `me`, `password`.
- **Existing services:**
  - `AuditEvent.byUser` with the signed-in user wherever the anonymous actor is used;
  - the VIEWER check in publish and delete;
  - `PublishPolicy`'s new reason.
- **Retention:** `login_attempts` older than a day are deleted.
- **Frontend:**
  - the login page;
  - an API client that sends `X-XSRF-TOKEN` and goes to the login page on 401;
  - a "Change password" form (temporary place until Settings).
- **`.env.example`:** `BOOTSTRAP_ORGANIZATION_NAME`, `BOOTSTRAP_OWNER_EMAIL`, `BOOTSTRAP_OWNER_PASSWORD` with placeholders.

**Stage tests:**
- sign-in success and failure, audited with no password in the event;
- throttling by email and by IP;
- password change ends the other sessions;
- 401 and 403 for each protected endpoint;
- bootstrap runs once;
- the VIEWER refusal;
- every existing controller test passes signed in.

### Ticket 5 Stage 2: app shell (ADR 0010)

Branch `feature/app-shell`.

- **Dependencies:** React 19 (from 18), `@mantine/core`, `@mantine/hooks`, `react-router` (ADR 0010, 2026-12-17 amendment). The design-sparx Mantine dashboard is the visual reference only.
- **Routes:** `react-router` with `/app/login`, `/app/`, `/app/inbox`, `/app/inbox/:id` and `/app/connections`. The old addresses lead to the new pages.
- **`UserScreensController`:** forward every non-file `/app/**` address.
- **Layout:**
  - Mantine `AppShell`: dark sidebar on desktop; on phones bottom tabs (Overview, Inbox, Analytics, More) and a top bar with title and notifications only; More opens a drawer;
  - breakpoints at 768 and 1200 px; touch targets at least 44 px;
  - status tints for pages that need attention.
- **Calm look for the frame** (added 2026-12-24): `theme.ts`, the menu, the sheet, buttons and phone tabs; Pretendard is served by the app itself (npm package `pretendard`). A dot replaces the tint. The Ticket 4 cards keep their content until Stages 3 and 4.
- **`theme.ts`:** Mantine `createTheme` with every colour, font size, spacing and radius; components use only the theme.
- **Pages:**
  - the Ticket 4 Connections card moves into the Connections page;
  - Overview and Inbox are empty pages with headers.
- **`FrontendRulesTest`.**

**Stage tests:**
- `UserScreensControllerTest` (routes, deep links, old addresses);
- `FrontendRulesTest`;
- the frontend build;
- screenshots at 375, 768 and 1280 px in the PR (from Stage 2 on, every PR).

### The five pages, brought forward (added 2026-12-24)

Branch `feature/calm-pages`. The owner asked for the five pages in the chosen design at once, instead of one page per Stage. They use the data and the endpoints that exist today, so Stages 3 to 5 keep their server work.

**Built here:**
- **Overview:** the store tabs, what to answer first, the latest reviews, one line on the connections. No chart.
- **Inbox:** the list, the conversation, the filter dialog, and the confirmation before publishing (ADR 0011 §5).
- **Connections:** the state of each account, this week's problems with the raw code folded, the recent checks, Check now, Test the sign-in, Reconnect and Disconnect.
- **Locations:** each store's rating as its platform sends it.
- **Settings:** the own account, the password, light or dark.
- **Server:** the state of each review and account, the problems filter and list, and the Inbox dot in the menu.

**Still open, in the Stage that had it:**
- **Stage 3:** drafts with autosave, `/api/inbox`, filters and paging on the server. Until then the filters cover the newest reviews only, and the page says so.
- **Stage 4:** the managed switch, the polling interval, paging of the recent checks.
- **Stage 5:** "New" since the last visit, `/api/overview`. Until then the Overview's second list is titled "Latest".

### Ticket 5 Stage 3: Inbox (ADR 0011, ADR 0012 §3)

Branch `feature/inbox`.

- **`persistence/inbox/InboxStore.kt`:** one cursor-paged query across providers. Filters:
  - provider;
  - location;
  - star rating (a set of 1–5);
  - date range (when the review was written);
  - Reply status;
  - Publication status.
- **`application/inbox/InboxService.kt`:**
  - list and detail views with `blockedReason` per action;
  - autosave with the `version` check;
  - audit per editing session;
  - discard;
  - confirm publish.
- **`api/inbox/InboxController.kt`:**
  - `GET /api/inbox` (filters in the query string);
  - `GET /api/inbox/reviews/{id}`;
  - `PUT …/draft`;
  - `POST …/draft/discard`;
  - `POST …/publish` (the confirmed text and `version`);
  - delete-reply and cancel-retry moved from `/api/replies`, which is removed.
- **Frontend:**
  - the list with filters kept in the address;
  - the detail with the existing reply and moderation state;
  - the editor with autosave status;
  - the confirmation dialog;
  - publication status with Retry.
- **ADR 0007:** an amendment line (see below).

**Stage tests:**
- `InboxStoreTest`: every filter and their combination, paging, two providers and two locations;
- `InboxServiceTest`: autosave, one open draft, 409 on an old `version`, discard, the audit burst;
- `InboxControllerTest`: no publication before confirm, 409 on a mismatched text, the signed-in approver, conflict while in flight;
- the `ReplyServiceTest` and `RepliesControllerTest` cases moved over.

### Ticket 5 Stage 4: Connections (ADR 0012 §2, §4)

Branch `feature/connections-settings`.

- **V12 migration:** `integration_providers.min_polling_seconds` (Google 900, mock 60) and `reviews.from_backfill`.
- **Managed locations:** `PUT /api/connections/locations/{id}/managed`.
- **Polling interval:** `PUT /api/connections/polling/{configurationId}/interval`, refused below the provider's minimum.
- **Sync engine:** marks reviews stored by a location's first successful review run as `from_backfill`.
- **History and failures:** plain words first, the raw code on demand. Recent checks per account, one row per stored run, with paging.
- **Small Locations page** (moved from Stage 11 on 2026-12-24; the owner left the decision to a review): the platform locations with their last check and the managed switch. Switched-off locations stay listed; one the provider removed cannot be turned on. If the Stage grows too large it is split; the page is not left out, because the switch needs a screen.
- **Switched off means off:** discovery must not enable an archived location's configuration again (`SyncEngine`), and a manual check of it is refused.

**Stage tests:**
- `ConnectionsServiceTest`: an archived location is skipped and leaves the views, turning it on schedules a run, the minimum interval holds, invalid values are refused, every change is audited, recent checks belong to one account and page;
- `SyncEngineTest`: the backfill marking, a rediscovered archived location stays off.

### Ticket 5 Stage 5: Overview and acceptance (ADR 0012 §1, §5)

Branch `feature/overview`.

- **`application/overview/OverviewService.kt`:**
  - connected providers and managed locations;
  - each location's provider figures;
  - New (with the backfill and 7-day rules) and Unanswered, as lists without a number (ADR 0012 §5, amended 2026-12-23);
  - the latest reviews;
  - connected providers, the oldest last successful check and connection health in plain words (ADR 0010, amendment 2026-12-24).
- **API:** `GET /api/overview` (read only) and `POST /api/overview/seen`.
- **Frontend:**
  - links that open the Inbox with the matching filter, with a number only for this app's own records (drafts, publications);
  - a health line tinted by status;
  - recent reviews that open the Inbox item;
  - locations with provider figures;
  - sync health.
- **Docs:**
  - architecture.md: security, pages, V11 and V12;
  - README: the Ticket 5 row in progress, how to set the first owner;
  - ADRs 0009–0012 set to Accepted.

**Stage tests:** `OverviewServiceTest`: New after a backfill, after a late sync and on a first visit; Unanswered; health states; `seen` moves the window.

### End of Part 1 (done criteria)

1. **The acceptance test** (MockMvc, PostgreSQL), with the mock adapter:
   1. sign in;
   2. list the mock reviews;
   3. filter by provider, rating, Reply and Publication;
   4. autosave a draft;
   5. confirm a publish;
   6. see the reply as published in the Inbox and the counts changed on the Overview.
2. **One Playwright end-to-end test** of the same flow in a browser against the `dev` Docker setup. It runs locally (no CI yet), at desktop size and again at phone size (375 px).
3. **The architecture tests** of ADRs 0009–0012, plus `SyncEngineTest`, `GoogleSyncEngineTest`, `RetentionOutcomeTest`, `PersistenceIntegrationTest`, `ArchitectureTest` and `DatabaseStatusApiTest`, because login, V11 and V12 touch them.
4. **Milestone:** the tag `adr-0012` and a GitHub Release "Ticket 5: Part 1".

## Page content and look

Every page follows ADR 0010, amendment 2026-12-23 (page content and the Calm look). It also says what waits for a later Stage.

## Part 2: roadmap (inside Ticket 5)

**Order (confirmed by the owner 2026-12-17):** D → A → G+H → F → E → J → K → I → C → B.

**Why this order:**
- Mentions, the owner's first goal, come early.
- The data (D) comes before mentions (A) and analytics (B).
- Roles (F) come before the demo mode (E).
- Daily counts (C) come before trends (B).

**Before Stage 6:** decide how one shop is linked across platforms (ADR 0010, amendment 2026-12-24).

D, A and B each start with their own ADR, reserved as **0013**, **0014** and **0015**. The others are detailed here when Part 1 is done, and agreed before their branch starts.

| Stage | Piece | Outline | ADR |
|---|---|---|---|
| 6 | D. Mock platforms | one mock engine with six platform settings (Google, Facebook, Instagram, TikTok, Naver, YouTube): reviews, comments and mentions over several months | 0013 |
| 7 | A. Mentions | other people's posts, videos and blog entries about the business as interactions; the Overview alert "Someone is talking about your business"; Mentions view | 0014 |
| 8 | G+H. Handling and views | interaction state new → seen → handled (replied, or "no reply needed", audited); Inbox views New, Mentions, Needs attention, Handled, All; per-item read state and Mark all read (replaces the visit window of ADR 0012 §1) | — |
| 9 | F. Roles | the permission table per role, enforced in every service, shown as `blockedReason` | — |
| 10 | E. Demo mode | `demo` profile: mock providers only, demo accounts per role shown on the login page, nightly reset, account changes disabled | — |
| 11 | J. More pages | Locations (completes the small page of Stage 4: provider figures, connected platforms, per-location detail, one row per shop), Activity log (audit events in plain words, with filters) and Settings (users and roles) | — |
| 12 | K. Policy and states | `integration_providers.aggregation_allowed` (Google off, mock on, unconfirmed off) and cross-provider totals where allowed; every empty, loading and error state reviewed | — |
| 13 | I. Comment replies | replying to comments, with threads in the detail view | — |
| 14 | C. Daily counts | per-day counts by provider, location and type, kept past content retention only where aggregation is allowed (ADR 0008 rejected a history table of Google's figures; this stays within that) | — |
| 15 | B. Analytics | a set of fixed charts: volume and trend, 30-day change, rating distribution, sources (platform, location, time of day), response metrics | 0015 |

**End of Part 2:**
- all architecture tests of ADRs 0009–0015;
- the Playwright test extended with a mentions flow;
- then the owner decides on `ticket-5-done`.

## Decisions confirmed by the owner (2026-12-17)

The owner confirmed these in one sitting, as recommended; scope is frozen with them.

| Decision | Where |
|---|---|
| React kept (not Thymeleaf + htmx) | ADR 0010 §1 |
| Session login with CSRF (not JWT) | ADR 0009 §1 |
| Drafts by server autosave | ADR 0011 |
| Confirmation dialog before publishing, superseding ADR 0007 §1–2 | ADR 0011 §5 |
| No cross-provider totals until roadmap K | ADR 0012 §5 |
| All members equal in Part 1, except that a VIEWER can't publish | ADR 0009 §6 |
| Live Google publishing stays off through Ticket 5 | ADR 0009 §7 |
| Per-item read state and Mark all read in G+H | roadmap |
| The Part 2 order above | roadmap |
| Locations stays its own page (seven pages); not folded into Overview and Connections | roadmap J |
| D is one mock engine with six platform settings | roadmap D |
| B is a fixed set of charts | roadmap B |

**Before the Stages that need them:**
- **Before Stage 2:** the owner picks the design template; Stage 2's tokens and layout follow it.
- **Before ADR 0014 (mentions):** a short feasibility check of what Instagram, TikTok, Naver (blog and cafe search) and YouTube allow for other people's posts. Ticket 5's mentions run on mock data; a real detection engine is a follow-up outside Ticket 5.

## Not in this plan

These are follow-ups outside Ticket 5:
- a real detection engine (relevance classification, Naver blog or YouTube search);
- real integrations with Facebook, Instagram, TikTok or Naver;
- video and speech analysis, sentiment, forecasting and priority ranking;
- accessibility settings and the Korean patch;
- the demo deployment, the license and the v1.0 release.
