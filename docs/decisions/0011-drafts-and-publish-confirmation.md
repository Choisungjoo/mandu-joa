# 0011. Drafts with autosave, and confirmation before publishing

- **Status:** Accepted (2026-12-17)
- **Date:** 2026-12-15
- **Ticket:** 5 — Review Management Dashboard (Stage 3)
- **Plan:** [docs/plans/0009-review-management-dashboard.md](../plans/0009-review-management-dashboard.md)
- **Supersedes:** ADR [0007](0007-one-click-publish.md) §1 and §2

## Context

Ticket 5's Inbox asks for:

- a **draft response editor**;
- an **explicit confirmation before publishing**;
- publication status: pending, successful or failed.

Its acceptance includes "create a response draft".

ADR 0007 took the opposite turn: no drafts on screen, and publishing in one click. It also left autosave open (§5) and noted that unsent text is lost on a reload.

The owner chose server autosave: text typed and lost to an accidental reload is the worst case.

## Decision

### 1. Server autosave

- While a person types a reply, the app saves the text to `PUT /api/inbox/reviews/{reviewId}/draft`:
  - about 2 seconds after typing stops;
  - and when the editor loses focus.
- The text becomes the review's open `response_drafts` row (`status = DRAFT`, `source = MANUAL`, `created_by_user_id` = the user).
  - The existing unique index keeps at most one open draft per review.
  - An empty box deletes nothing. **Discard draft** sets the row to `DISCARDED`.
- A reload, another tab or another device shows the same draft.
- The editor shows "Saved" with the time, or "Couldn't save. Retrying…" on failure. Failed saves retry, and the leave warning stays while text is unsaved.

### 2. Two people, one draft

- Each save sends the `version` it started from. If the row changed meanwhile, the server answers 409. The editor then shows "Someone else edited this draft", with both texts, and keeps the person's own text.
- This uses the `version` column that `response_drafts` already has.

### 3. Audit without noise

- One `reply.draft_saved` event per **editing session**: the first save after the editor opens, or after 30 minutes without saving.
- Not one event per keystroke save.
- `reply.draft_discarded` is recorded on discard.

### 4. Drafts are visible

- In the Inbox, a review with an open draft shows "Draft" with the author and time.
- A **Drafts** filter lists them (the publication-status filter, ADR 0012 §3).

### 5. Publish asks first

- **Publish** opens a dialog showing:
  - the exact text, as saved;
  - the platform and the location;
  - the reviewer and the review's first line.
- Only **Confirm publish** in that dialog sends it.
- The rule of ADR 0007 §2 becomes: **nothing is published without one explicit human confirmation of the exact text that will be sent.**
- On confirm, the server's transaction is ADR 0007 §2.3 with three changes:
  - the confirmed text must equal the saved draft's text and `version`, otherwise 409;
  - the draft row is marked `APPROVED` by the signed-in user;
  - `reply.approved` carries `via: confirm_dialog`.
- The publication and its first attempt run as today. **Delete reply** keeps its own confirmation.

### 6. Publication status

- Each review shows the state of its publication in plain words:
  - "Publishing…";
  - "Published";
  - "Failed: <reason in plain words>", with the provider's error one click away and a **Retry**.
- A failed publication keeps the draft text, so Retry needs no retyping.

## Architecture tests

At the merge of Stage 3 and again at the end of Ticket 5:

1. **No publish without confirmation:** saving drafts never creates a `response_publications` row. Only the confirm request does, and it records the signed-in user.
2. **Exact text:** a confirm whose text or `version` differs from the saved draft answers 409 and stores nothing.
3. **One open draft:** two autosaves give one `DRAFT` row. A save with an old `version` answers 409.
4. **Survives reload:** a draft saved by one session is returned to another session of the same organization.
5. **Audit:** a burst of autosaves in one editing session gives one `reply.draft_saved`.

## Alternatives considered

- **A Save draft button:** rejected by the owner in favour of autosave. A forgotten click loses text.
- **Keep one-click publish (ADR 0007):** rejected. The ticket asks for an explicit confirmation, and the dialog shows the exact text, so the approval stays meaningful.
- **A browser-only backup (localStorage):** rejected. It would not follow the person to another device, and it keeps review-related text outside the server's retention.
- **Edit locks:** rejected for now. A 409 with both texts is enough for a few staff per business.

## Consequences

- The draft endpoints that ADR 0007 removed come back under `/api/inbox`. The Replies endpoints move there too.
- Unsent replies are no longer lost on a reload.
- Publishing takes one more click, the confirmation, which the ticket requires.
- ADR 0007 §3 (the drafts table as the record of what was sent) and §4 (two windows) stay as they are.
