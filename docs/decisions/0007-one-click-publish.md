# 0007. Replies without drafts: publish in one click

- **Status:** Accepted; implemented in Ticket 4 Stage 6 (tag `adr-0007`)
- **Date:** 2026-12-08
- **Ticket:** 4 — follow-up from the owner's review of the Replies screen
- **Plan:** [docs/plans/0007-one-click-publish.md](../plans/0007-one-click-publish.md)

## Context

The Replies screen (ADR [0006](0006-google-business-profile-provider.md) §5) asks for five steps: type, **Save draft**, **Approve**, **Publish…**, and a confirmation dialog. The owner's review raised two points:

1. **Leaving the page:** text typed and not saved is lost.
2. **What "two explicit actions" means:** the owner reads ADR 0006's two explicit human actions as *a person sees the exact text, then presses*.

   Google's policy forbids replies that are automated or triggered without the user's prior, specific and express consent (checked 2026-12-04, ADR 0006 §9). That is about consent, not a number of clicks. The text a person typed is on screen when they press Publish, so that press is the consent. A separate Approve step or a confirmation dialog adds a click without adding consent.

**The owner's target experience** (2026-12-08): write the reply, press **Publish**, and it is published.

**Server-side autosave was designed first** and set aside by the owner on 2026-12-08 (see Alternatives). Writing tools keep drafts on the server automatically (Gmail, Naver Blog, Grammarly). Here that would have needed:

- a version check, because a review has one shared draft and two windows could overwrite each other;
- a conflict screen;
- a new column;
- audit rules for saves every few seconds.

A review reply is usually one to three sentences, so that cost does not fit the gain at this stage.

**What the code does today** (checked 2026-12-07):

- **`response_drafts` is the record behind publishing:**
  - `response_publications.draft_id` is `NOT NULL`;
  - deleting a reply works only for one whose draft is `PUBLISHED` here;
  - the `APPROVED` status is the human approval CLAUDE.md requires.
- `uq_response_drafts_open_per_review` allows one `DRAFT` or `APPROVED` row per review.
- `uq_response_publications_in_flight` allows one queued or in-flight publication per review.
- A publication can be cancelled only while `QUEUED` (waiting for a retry). The first attempt runs as soon as publishing is requested.

## Decision

### 1. No drafts on screen

- The Replies screen has a text box, a byte counter and a **Publish** button. Nothing else is needed to write and send a reply.
- These are removed: **Save draft**, **Approve** and **Discard**, the "draft" label, and the `DRAFTS` filter.
- The text lives only in the browser until it is published. Clearing the box is how a reply is abandoned.
- **Leave warning:** while a box holds unsent text, the browser asks before the page is closed or reloaded (`beforeunload`). The screen also asks before switching to the Connections tab. Leaving on purpose discards the text.
- After a **successful or queued** publish, the box empties and the reply shows under the review.
- After a **failed** publish, the text stays in the box, so pressing Publish again retries. The failure stays visible as today, with the publication status and Google's error.

### 2. Publish in one click (amends ADR 0006 §5)

ADR 0006 §5's rule "two explicit human actions: approving a draft, and publishing it" becomes: **nothing is published without one explicit human action, pressing Publish next to the exact text that will be sent.**

1. **Checks in the browser:** before sending, an empty box or a text over 4096 bytes shows an inline error and sends nothing. The byte counter shows the limit while typing.
2. **Exact text:** pressing **Publish** sends the box's text to `POST /api/replies/reviews/{reviewId}/publish`.
   - The button and the box are locked until the answer arrives, so a double click sends once.
   - Only the button publishes. No key, such as Enter, does.
3. **One transaction on the server:**
   1. check the text: after trimming, 1 to 4096 bytes of UTF-8;
   2. check the publish policy and the target, as today;
   3. mark any open `DRAFT` or `APPROVED` row of the review `SUPERSEDED`, such as one left by a failed publish or by the old screen;
   4. insert a `response_drafts` row holding the text, with `source = MANUAL`, `status = APPROVED`, `approved_at` = now, and the approver `anonymous (no login)` until login;
   5. insert the `QUEUED` publication with the same body.

   The first attempt then runs as today.
4. **Already in flight:** if a publication for the review is already queued or in flight, the server returns `CONFLICT` and stores nothing.
5. **Audit:**
   - `reply.approved` with `via: publish_button`, then `reply.publish_requested`, then the existing outcome events;
   - `reply.draft_saved` and `reply.draft_discarded` are no longer produced.

**Removed endpoints:**

- `PUT /api/replies/reviews/{reviewId}/draft`
- `POST /api/replies/drafts/{draftId}/approve`
- `POST /api/replies/drafts/{draftId}/discard`
- `POST /api/replies/drafts/{draftId}/publish`

**Delete reply** keeps its confirmation dialog (ADR 0006), because it removes text the screen does not show in an editable box. Cancel retry stays as it is.

### 3. `response_drafts` stays, as the internal record

- No schema change.
- The table remains the record of what a person sent: approval time, source and exact text. Publications, deleting own replies and the audit trail keep pointing at it.
- `DRAFT` and `DISCARDED` stay in the status list for a later AI-draft feature. Nothing creates them now.
- **AI drafts** need their own ADR when they come. An AI text would be shown in the box for a person to read and edit before pressing Publish. That ADR decides whether reading AI text needs any extra step. Publishing AI drafts automatically still needs a recorded per-organization consent setting (ADR 0006 §5).

### 4. Two windows

- The in-flight index lets only one publication per review run at a time.
- A second publish after the first succeeds replaces the reply at the provider (Google's `PUT`), as ADR 0006 §5 already allows for updates. Both are audited.

### 5. Not in this ADR

- Server-side autosave, a browser backup of unsent text, and edit locks. Revisit them with AI drafts or several staff per business.
- An "undo send" window (Gmail-style delay before the first attempt).
- Banned-word or profanity rules, which the owner dropped on 2026-12-07.
- Deleting replies not published from this app (open since Ticket 4 Stage 4).

## Architecture tests

These run at the last merge against PostgreSQL (Testcontainers), together with ADR 0006's reply-flow tests, because this ADR changes ADR 0006's reply flow.

1. **Sent text is published text:**
   - a publish request creates exactly one `APPROVED` draft and one publication, both holding the sent text;
   - `reply.approved` and `reply.publish_requested` are recorded;
   - against the fake Google, the reply arrives with that text.
2. **No other way to publish:**
   - the removed draft endpoints are gone;
   - an empty text, or one over 4096 bytes, is refused with nothing stored.
3. **One at a time, failures recoverable:**
   - a publish while another is queued or in flight returns `CONFLICT` and stores nothing;
   - after a final failure, a new publish supersedes the failed draft and goes through.

## Alternatives considered

- **Keep Save draft, Approve and Publish:** rejected. Approve adds no consent beyond pressing Publish next to the text, and the owner found the steps cumbersome.
- **A confirmation dialog before publishing:** rejected by the owner on 2026-12-08. The text is already on screen, so the dialog repeats it and costs a second click without new information.
- **Server-side autosave:** designed in full and set aside by the owner. The design had a version check, a conflict screen, a `last_editor_session` column, and audit once per editing session. Replies are short, and that concurrency handling is more than the screen needs now. It is the first candidate if drafts come back.
- **A browser backup** (local storage) of unsent text: rejected for now. The leave warning prevents most accidental loss, and a backup would be invisible on other devices.
- **Dropping the `response_drafts` table:** rejected. Publications, deleting own replies and the human-approval record depend on it, and AI drafts will need it.

## Consequences

- **Flow:** type, then **Publish**. The screen loses four buttons, a dialog, four endpoints and the draft states.
- **Mis-clicks:** a mis-click on Publish publishes. The way back is Delete reply, which works for replies published from this app.
- **Unsent text:** text that is never published is not stored anywhere. Closing the page on purpose, a crash, or a reload after accepting the leave warning loses it.
- **Records:** every published reply still has a `response_drafts` row with the sent text and approval time, so the audit trail and delete-own-reply work as before.
- **Until login:** the approver is `anonymous (no login)`, and live publishing stays off (ADR 0006).
- **ADR 0006:** when this ADR is accepted, ADR 0006 gets an amendment line pointing here.

## Amendments

- **2026-12-15 (ADR [0011](0011-drafts-and-publish-confirmation.md)):** §1 and §2 are superseded for Ticket 5's Inbox: drafts come back, saved automatically on the server, and Publish opens a dialog where only **Confirm publish** sends the exact saved text. §3 (the drafts table as the record of what was sent) and §4 (two windows) stay.
