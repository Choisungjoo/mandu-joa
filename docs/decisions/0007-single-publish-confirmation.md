# 0007. Replies without drafts: one publish confirmation

- **Status:** Proposed
- **Date:** 2026-12-08
- **Ticket:** 4 — follow-up from the owner's review of the Replies screen
- **Plan:** [docs/plans/0007-single-publish-confirmation.md](../plans/0007-single-publish-confirmation.md)

## Context

The Replies screen (ADR [0006](0006-google-business-profile-provider.md) §5) asks for four separate steps: type, **Save draft**, **Approve**, **Publish…**. The owner's review raised two points:

1. **Leaving the page:** text typed and not saved is lost.
2. **What "two explicit actions" means:** the owner reads ADR 0006's two explicit human actions as *a person sees the exact text, then presses*. Google's policy forbids replies that are automated or triggered without the user's prior, specific and express consent (checked 2026-12-04, ADR 0006 §9). That is about consent, not a number of clicks. Today's Publish confirmation already shows the exact text, so a separate Approve step adds a click without adding consent.

**Server-side autosave was designed first** and set aside by the owner on 2026-12-08 (see Alternatives). Writing tools keep drafts on the server automatically (Gmail, Naver Blog, Grammarly). Here that would mean:

- a version check, because a review has one shared draft and two windows could overwrite each other;
- a conflict screen;
- a new column;
- audit rules for saves every few seconds.

A review reply is usually one to three sentences. The cost does not fit the gain at this stage.

**What the code does today** (checked 2026-12-07):

- `response_drafts` is the record behind publishing. `response_publications.draft_id` is `NOT NULL`, deleting a reply works only for one whose draft is `PUBLISHED` here, and the `APPROVED` status is the human approval CLAUDE.md requires.
- `uq_response_drafts_open_per_review` allows one `DRAFT` or `APPROVED` row per review.
- `uq_response_publications_in_flight` allows one queued or in-flight publication per review.
- A publication can be cancelled only while `QUEUED` (waiting for a retry); the first attempt runs right after the confirmation.

## Decision

### 1. No drafts on screen

- The Replies screen has a text box, a byte counter and **Publish…**. Nothing else is needed to write and send a reply.
- These are removed: **Save draft**, **Approve** and **Discard**, the "draft" label, and the `DRAFTS` filter.
- The text lives only in the browser until it is published. Clearing the box is how a reply is abandoned.
- **Leave warning:** while a box holds unsent text, the browser asks before the page is left (`beforeunload`), and the screen asks before switching to the Connections tab. Leaving on purpose discards the text.
- After a **successful or queued** publish, the box is emptied.
- After a **failed** publish, the text stays in the box, so the reply can be published again through a new confirmation. The failure stays visible as today: publication status and Google's error.

### 2. One publish confirmation (amends ADR 0006 §5)

ADR 0006 §5's rule "two explicit human actions: approving a draft, and publishing it" becomes: **nothing is published without one explicit human action taken after seeing the exact text that will be sent.**

1. **Publish…** opens a modal confirmation. It shows the exact text, the target (provider and location), and that the reply becomes public and replaces any current reply. The text cannot change while the dialog is open.
2. Confirming calls `POST /api/replies/reviews/{reviewId}/publish` with that text. In one transaction the server:
   1. checks the text: after trimming, 1 to 4096 bytes of UTF-8;
   2. checks the publish policy and the target, as today;
   3. marks any open `DRAFT` or `APPROVED` row of the review `SUPERSEDED`, such as one left by a failed publish or by the old screen;
   4. inserts a `response_drafts` row with the text: `source = MANUAL`, `status = APPROVED`, `approved_at` = now, and the approver `anonymous (no login)` until login;
   5. inserts the `QUEUED` publication with the same body.

   The first attempt then runs as today.
3. A publication already queued or in flight for the review returns `CONFLICT` and stores nothing.
4. **Audit:** `reply.approved` with `via: publish_confirmation`, then `reply.publish_requested`, then the existing outcome events. `reply.draft_saved` and `reply.draft_discarded` are no longer produced.

**Removed endpoints:**

- `PUT /api/replies/reviews/{reviewId}/draft`
- `POST /api/replies/drafts/{draftId}/approve`
- `POST /api/replies/drafts/{draftId}/discard`
- `POST /api/replies/drafts/{draftId}/publish`

Delete reply and cancel retry stay as they are.

### 3. `response_drafts` stays, as the internal record

- No schema change.
- The table remains the record of what a person confirmed: approval time, source and exact text. Publications, deleting own replies and the audit trail keep pointing at it.
- `DRAFT` and `DISCARDED` stay in the status list for a later AI-draft feature. Nothing creates them now.
- **AI drafts**, when they come, need their own ADR. An AI text would be shown in the box for a person to read and edit, and would go through this same confirmation. Publishing AI drafts automatically still needs a recorded per-organization consent setting (ADR 0006 §5).

### 4. Two windows

- The in-flight index lets only one publication per review run at a time.
- A second confirmed publish after the first succeeds replaces the reply at the provider (Google's `PUT`), as ADR 0006 §5 already allows for updates. Both are audited.

### 5. Not in this ADR

- Server-side autosave, a browser backup of unsent text, and edit locks. Revisit with AI drafts or several staff per business.
- A cancel window after Publish.
- Banned-word or profanity rules, which the owner dropped on 2026-12-07.
- Deleting replies not published from this app (open since Ticket 4 Stage 4).

## Architecture tests

These run at the last merge against PostgreSQL (Testcontainers), together with ADR 0006's reply-flow tests, because this ADR changes ADR 0006's reply flow:

1. **Confirmed text is published text:**
   - a publish request creates exactly one `APPROVED` draft and one publication, both holding the confirmed text;
   - `reply.approved` and `reply.publish_requested` are recorded;
   - against the fake Google, the reply arrives with that text.
2. **No other way to publish:**
   - the removed draft endpoints are gone;
   - an empty text or one over 4096 bytes is refused, with nothing stored.
3. **One at a time, failures recoverable:**
   - a publish while another is queued or in flight returns `CONFLICT` and stores nothing;
   - after a final failure, a new publish supersedes the failed draft and goes through.

## Alternatives considered

- **Keep Save draft, Approve and Publish:** rejected. Approve adds no consent beyond the confirmation, and the owner found the four steps cumbersome.
- **Server-side autosave** with a version check, a conflict screen, a `last_editor_session` column and audit once per editing session: designed in full and set aside by the owner. Replies are short, and the concurrency handling is more than the screen needs now. This is the first candidate if drafts come back.
- **A browser backup** (local storage) of unsent text: rejected for now. The leave warning prevents most accidental loss, and a backup would be invisible on other devices.
- **Dropping the `response_drafts` table:** rejected. Publications, deleting own replies and the human-approval record depend on it, and AI drafts will need it.

## Consequences

- The flow becomes: type → **Publish…** → confirm. The screen loses three buttons, four endpoints and the draft states.
- Text that is never published is not stored anywhere. Closing the page on purpose, a crash, or a reload after confirming the leave warning loses it.
- Every published reply still has a `response_drafts` row with the confirmed text and approval time, so the audit trail and delete-own-reply work as before.
- Until login, the approver is `anonymous (no login)`, and live publishing stays off (ADR 0006).
- When this ADR is accepted, ADR 0006 gets an amendment line pointing here.
