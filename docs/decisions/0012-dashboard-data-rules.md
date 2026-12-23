# 0012. Dashboard data rules

- **Status:** Accepted (2026-12-17)
- **Date:** 2026-12-15
- **Ticket:** 5 — Review Management Dashboard (Stages 3–5)
- **Plan:** [docs/plans/0009-review-management-dashboard.md](../plans/0009-review-management-dashboard.md)

## Context

The dashboard's counts, filters and settings depend on a few server rules. Each would be costly to change once owners rely on it:

- what counts as **New**;
- how often a provider may be **polled**;
- what the **status filters** mean;
- what turning a location **off** does;
- which **totals** may be shown.

ADR 0010 keeps all such rules on the server; this ADR states them.

## Decision

### 1. New

- **New** = reviews first stored since this user's previous visit to the Overview.
  - On a user's first visit: those first stored in the last 7 days.
- **No flood on the first sync:**
  - A location's first successful review sync is a backfill. The reviews it stores are marked `from_backfill = true` (V12) and are never New.
  - A later sync that stores reviews written days ago (after an outage or an expired token) still counts them as New. They are new to the owner.
- **The visit is recorded by the app, not by reading:**
  - `GET /api/overview` only reads.
  - The app calls `POST /api/overview/seen` once the Overview has been shown.
  - That call moves `user_view_state.overview_seen_at` (V11) into `previous_overview_seen_at` and sets the new time.
  - It is a user's own reading position, so it is not audited.
- Later in Ticket 5 (roadmap G+H), per-item read state replaces the visit window: New becomes "unread", with "Mark all read". The backfill and 7-day rules stay.

### 2. Polling intervals

- A person picks one of 5 min, 15 min, 1 h, 6 h or 24 h per account (amended 2026-12-24; it was per account and resource). It applies to all of the account's configurations, and a location found later gets the same interval.
- **Each provider has a minimum, enforced on the server:** `integration_providers.min_polling_seconds` (V12).
  - Google: 900 (15 min) until its real rate limit is known (ADR 0006 §9).
  - Mock: 60.
  - Unconfirmed providers: 900.
- A faster value is refused with "Google allows checking every 15 minutes at most".
- A change sets `next_run_at` to the last run plus the new interval, or now if that is in the past. Audit: `polling.interval_changed`.

### 3. Two status filters

Inbox filtering uses two separate dimensions:

| Filter | Values | Meaning |
|---|---|---|
| **Reply** | `unanswered`, `answered` | whether the review has an owner reply at the provider (`reviews.reply_status`) |
| **Publication** | `none`, `draft`, `publishing`, `failed`, `published` | the state of this app's own work on the review: open draft, publication in flight, last publication failed or succeeded |

- Each is a set; filters combine with AND.
- **Unanswered** on the Overview opens Inbox with Reply = `unanswered`. **Drafts** opens Publication = `draft`.

### 4. Managed locations

- Turning a location **off** sets `business_locations.status = 'ARCHIVED'` and disables its polling configurations in the same transaction.
  - No new content is fetched.
  - Stored content ages out by the normal retention run. Nothing is deleted at once.
  - The location leaves the Overview, the Inbox and the filters. Connections still lists it so it can be turned back on. (Since 2026-12-23 the switch belongs to the Locations page, ADR 0010. That page lists switched-off locations.)
- Turning it **on** sets `ACTIVE`, enables its configurations and schedules a run now.
- Audit: `location.managed_changed`.
- A location the provider removed (`REMOVED_AT_PROVIDER`) cannot be turned on.

### 5. Totals and statistics in the first part of Ticket 5

- Ratings and review counts are shown **per location and provider, as the provider sends them** (ADR 0008).
- No total across locations or providers is computed yet.
  - Google's policy forbids manipulating or aggregating stored content (ADR 0006 §9), and the owner's question to Google is open (posted 2026-12-15).
  - Totals arrive with the per-provider `aggregation_allowed` value (roadmap K): Google off, mock on, unconfirmed providers off.
- **New and Unanswered are lists without a number** (amended 2026-12-23) until Google confirms in writing that counting them is allowed. Both would be counted from stored reviews. This covers the Overview, the Inbox filters and the menu.
- **Counts of this app's own records stay:** drafts, publications in progress, failed publications.

### Amendment 2026-12-23: no number for New and Unanswered

- Until now §5 allowed these two counts as the owner's own work queue.
- An unofficial answer to the owner's question (its author is not from Google) calls counting unreplied reviews from the cache "closer to aggregation". It sees no problem with Google's own figures or with metrics from the app's own publication records.
- The owner chose the cautious reading: show the lists, not the numbers. It applies to every provider for now, because the lists mix providers.
- "New = 0" and "New = 1" in the tests below mean the reviews in the New list; the API sends no count.
- If Google allows the counts in writing, record the answer here and bring the numbers back.

## Architecture tests

At the merge of Stage 5 and again at the end of Ticket 5:

1. **New:** a backfill of 100 old reviews gives New = 0. A later sync that stores a review written 3 days ago gives New = 1. `GET /api/overview` changes nothing, and `POST /api/overview/seen` moves the window.
2. **Minimum interval:** a Google configuration cannot be set below 900 seconds. Mock can be set to 60.
3. **Filters:** the Reply and Publication filters and their combination return exactly the matching reviews across two providers and two locations.
4. **Managed:** an archived location is skipped by the scheduler and leaves the Overview and Inbox. Turning it on schedules a run. Both changes are audited with the user.

## Alternatives considered

- **New = review date after the previous visit:** rejected. Reviews synced late after an outage would never be New, and that is when the owner most needs the alert.
- **Marking the visit inside `GET /api/overview`:** rejected. A GET must not change state: prefetching, a reload or a second tab would move the window.
- **One combined status filter:** rejected. "Unanswered" (the provider's state) and "failed" (our work) are different questions and can be true together.
- **A global minimum interval:** rejected. Providers differ, and the mock should poll fast in demos.
- **Deleting an archived location's content at once:** rejected. Retention already removes it. Turning a location back on by mistake should not have lost anything.

## Consequences

- V12 adds `reviews.from_backfill` and `integration_providers.min_polling_seconds`.
- The Overview's numbers stay steady on reload and calm after the first connection.
- Cross-provider totals wait for roadmap K and for Google's answer.
