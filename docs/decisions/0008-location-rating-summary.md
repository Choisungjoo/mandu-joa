# 0008. Each location's average rating and total review count

- **Status:** Accepted; implemented in Ticket 4 Stage 7 (tag `adr-0008`)
- **Date:** 2026-12-10
- **Ticket:** 4 — a gap found after sign-off: the requirement "retrieval of reviews, ratings, timestamps, and available response data" was met for each review, but not for the location as a whole
- **Plan:** [docs/plans/0008-location-rating-summary.md](../plans/0008-location-rating-summary.md)

## Context

The owner considers two numbers the most important on the screen: a location's **average rating** and its **total review count**.

**What Google sends** (checked 2026-12-10 against ADR 0006 §9 and the fixtures):

- Every page of the reviews list (v4 `GET …/locations/*/reviews`) carries `averageRating` and `totalReviewCount` for the whole location, beside `reviews[]`.
- The fixtures already hold them (`reviews-list-page1.json`: `averageRating` 3.0, `totalReviewCount` 6).

**What the code does today:**

- `GoogleBusinessProfileProvider.listReviews()` reads `reviews[]` and `nextPageToken` and drops the two values.
- `ReviewSource.listReviews()` returns `Page<ProviderReview>`, which has no place for them.
- `business_locations` has no column for them.

**Why we cannot compute them ourselves:**

- Review content is purged after 30 days (`integration_providers.content_retention_days`), and an incremental sync sees only recent changes. The reviews we hold are a part of the location's reviews, so an average or a count made from them would be wrong.
- Google's content policy (ADR 0006 §9) says stored content must not be manipulated or aggregated. Showing Google's own figures is not aggregation; computing new ones from stored reviews would be.

## Decision

### 1. Only the provider's own figures

- The two values are taken as the provider sends them and shown as they are. The app never computes an average or a count from stored reviews.
- A provider that sends no such figures leaves them empty, and the screen says so.
- The **mock provider** reports figures computed by its fake platform (`MockRemote`) from all of its own reviews, the way Google does for a real location, so the dev demo shows them.

### 2. Carried with the reviews page

- `Page<T>` gains an optional `reviewSummary: ReviewSummary?`, set only by `ReviewSource.listReviews()`.
- `ReviewSummary(averageRating: BigDecimal?, totalReviewCount: Int?)`. Google sends a number such as `4.3`; it is kept as given, rounded to two decimals at most.
- No extra API call: the first page of a review sync is always requested, also when nothing changed, so every review sync brings fresh figures.

### 3. Stored on the location (V10)

`business_locations` gains:

| Column | Type | Meaning |
|---|---|---|
| `average_rating` | `numeric(3,2)`, `CHECK 0–5`, nullable | the provider's average |
| `total_review_count` | `integer`, `CHECK ≥ 0`, nullable | the provider's count |
| `review_summary_fetched_at` | `timestamptz`, nullable | when the provider last sent them |

- The sync engine writes them in the same transaction as the first page's reviews.
- A failed sync leaves the last stored figures and their time unchanged; the failure is already recorded in `sync_errors` and shown (CLAUDE.md §5).

### 4. Retention: the same 30 days

- The figures are Google content, so the daily retention run (`RetentionService`) clears all three columns when `review_summary_fetched_at` is older than the provider's `content_retention_days` (30 for Google), or when the account has been disconnected for `disconnected_purge_days`.
- A location that keeps syncing renews them on every run, so they stay. One that stops syncing (no longer verified, disconnected) loses them after 30 days.
- The run's audit event (ADR 0004) gains a count `ratingSummaries`.

### 5. On screen: the top of Replies

- `/app/replies` opens with one line per location: name, **★ average**, **total reviews**, and how old the figures are, e.g. `Mandu Joa Gangnam  ★ 3.0 · 6 reviews on Google · updated 2 hours ago`.
- No figures yet, or cleared by retention: `No rating from Google yet`.
- A location without Voice of Merchant: `Not verified at Google — no rating`, using the reason already stored.
- `GET /api/replies` gains `locations: [{ id, name, providerCode, averageRating, totalReviewCount, fetchedAt, hasVoiceOfMerchant }]`.

No user action is added, so no new audit event besides §4.

## Architecture tests

These run at the merge against PostgreSQL (Testcontainers), together with ADR 0006's sync and retention tests, because this ADR changes both.

1. **Google's figures as given:** a review sync against the Google fixtures stores `3.00` and `6`, also when the sync stops early on page 1, and not the average or count of the stored reviews.
2. **30 days:** figures older than 30 days are cleared by the retention run and counted; fresher ones stay; a disconnected account's figures are cleared after its purge delay.
3. **On screen:** `GET /api/replies` returns each location's figures and their time, and empty values after a purge.

## Alternatives considered

- **Compute the average and count from stored reviews:** rejected. Wrong after 30 days of retention and incremental sync, and it would aggregate Google content.
- **A separate API call for the figures:** rejected. Among the APIs ADR 0006 §9 uses, the reviews list is the one that returns them, and an extra call would spend quota for figures the sync already receives.
- **A history table of figures over time:** rejected for now. It would keep Google content beyond the latest value and needs its own retention design. Revisit if trends are wanted.
- **A new `ReviewPage` type instead of a field on `Page`:** rejected. One optional field keeps the other providers and the engine's paging unchanged.
- **Show them on the Connections card:** not chosen. That card is about connections and sync state; the owner reads ratings where the reviews are. It can be added later.

## Consequences

- The owner sees each location's rating and review count at the top of Replies, as fresh as the last review sync.
- One migration (V10), one optional field on `Page`, one more retention statement.
- After 30 days without a successful sync, the figures disappear instead of going stale.
- `ticket-4-done` stays on `83fc030` (tags are never moved); this work gets its own tag `adr-0008`.

## Amendments

- **2026-12-15 (ADRs [0010](0010-dashboard-frontend-structure.md), [0012](0012-dashboard-data-rules.md)):** §5 is superseded. The Replies screen gives way to the Ticket 5 dashboard, where each location's figures appear on the Overview (and the Connections page lists the locations); the `GET /api/replies` field moves to the Overview view. §1–§4 stay: the figures are still shown only as the provider sends them. The roadmap's daily counts (C) and analytics (B) keep within this ADR's rejection of a history table of Google's figures.
