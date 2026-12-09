# Plan 0008. Each location's average rating and total review count

- **Status:** Accepted; implemented in Ticket 4 Stage 7 (tag `adr-0008`)
- **Date:** 2026-12-10
- **ADR:** [0008](../decisions/0008-location-rating-summary.md)
- **Ticket:** 4 — Stage 7 (a gap found after sign-off)

One Stage, because the provider, the database, the retention run and the screen must change together. It is built on the branch `feature/location-rating-summary`. After the tests below pass, it lands on `main` through a pull request merged with squash, and the annotated tag `adr-0008` goes on that commit. The docs (architecture.md, README, this plan and the ADR set to Accepted) are part of the same pull request.

## Ticket 4 Stage 7

### 1. Provider

- `ProviderModels.kt`: `ReviewSummary(averageRating, totalReviewCount)`; `Page` gains `reviewSummary: ReviewSummary? = null`.
- `GoogleBusinessProfileProvider.listReviews()`: reads `averageRating` and `totalReviewCount` from each page, also on an early stop.
- `MockRemote.listReviews()`: reports the average and count of all its reviews for the location.

### 2. Database and sync

- `V10__location_rating_summary.sql`: the three columns of ADR §3 with their checks.
- `SyncStore.saveReviewSummary(locationId, averageRating, totalReviewCount)`; `SyncEngine` calls it for every page of a `REVIEWS` run that carries the figures, in that page's transaction (every page carries the same figures, so the latest wins).

### 3. Retention

- `RetentionService`: one more statement clears the three columns (ADR §4); `Report` and the audit event gain `ratingSummaries`.

### 4. Screen

- `ReplyStore` / `ReplyService`: the Replies view gains `locations` (ADR §5).
- `RepliesCard.tsx`: one summary line per location above the review list, with the three empty states.
- `types.ts`: the new fields.

### 5. Docs

- `docs/architecture.md`: the sync and retention sections, V10, the Replies view.
- README: the Persistence badge and row (V1–V10), the Google row.
- ADR 0006: an amendment line pointing here.

### Stage tests

- `GoogleBusinessProfileProviderTest`: the fixtures' `3.0` and `6` are read, also when the listing stops early.
- `GoogleSyncEngineTest`: a review sync stores them on the location with their time; a failed sync keeps the old ones.
- `MockRemoteTest`: the mock's figures match its own reviews.
- `RetentionOutcomeTest`: figures older than 30 days are cleared and counted; fresh ones stay.
- `ReplyServiceTest` / `RepliesControllerTest`: the view returns each location's figures.
- A frontend build, and a manual check on `mandujoa.local`: after a sync of the fake Google account, the Replies screen shows `★ 3.0 · 6 reviews`.

### At the merge

- ADR 0008's three architecture tests.
- ADR 0006's sync and retention tests, because this Stage touches them: `GoogleSyncEngineTest`, `SyncEngineTest`, `RetentionOutcomeTest`, `DevFakeGoogleTest`.

## Not in this plan

A history of the figures over time, showing them on the Connections card, and any figure computed from stored reviews.
