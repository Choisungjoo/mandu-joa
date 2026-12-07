# 0007. Reply draft autosave and a single publish confirmation

- **Status:** Proposed
- **Date:** 2026-12-08
- **Ticket:** 4 — follow-up from the owner's review of the Replies screen
- **Plan:** [docs/plans/0007-reply-draft-autosave.md](../plans/0007-reply-draft-autosave.md)

## Context

The Replies screen (ADR [0006](0006-google-business-profile-provider.md) §5) asks for four separate steps: type, **Save draft**, **Approve**, **Publish…**. The owner's review raised two points:

1. Text typed and not saved is lost when the page is left. A draft should survive leaving the page, as it does in writing tools.
2. "Two explicit human actions" was read by the owner as *a person sees the exact text, then presses*. Google's policy forbids replies that are automated or triggered without the user's prior, specific and express consent (checked 2026-12-04, ADR 0006 §9). That is about consent, not a number of clicks. Today's Publish confirmation already shows the exact text, so a separate Approve step adds a click without adding consent.

**How writing tools handle drafts** (researched 2026-12-07; official help pages say little about timing):

| Service | Saving | Getting it back | Discarding |
|---|---|---|---|
| Gmail | automatic while typing, on the server | Drafts folder, on every device | deleted drafts are not kept; sending has a 5–30 s cancel window |
| Naver Blog | automatic temporary save, also when the session expires | counter in the editor opens the saved list | (official help not reachable) |
| Blogger | manual Save (official help); autosave on by default (2016 report) | posts list | an autosave caught an accidentally cleared post and the old text could not be recovered |
| Tumblr | manual "Save as draft" | Drafts page | the help page says a missing draft cannot be recovered |
| Grammarly | documents kept in the cloud without a save button | document list, version history | Undo for a few seconds; trash for 30 days |

The lesson taken: save on the server automatically, never let an autosave destroy text, and make discarding an explicit action. Mandujoa differs from Gmail in one way that matters: a review has **one shared draft** (`uq_response_drafts_open_per_review`), and there is no login, so two windows (the same owner on a phone and a PC, or two staff) can edit the same draft.

**What the code does today** (checked 2026-12-07):

- `ReplyStore.updateDraftBody` updates by `id` and status only; it does not compare `version`, so the last save wins.
- `ReplyService.saveDraft` refuses an empty text and a text over 4096 bytes.
- Publishing requires `APPROVED`, and the confirmed text must equal the stored body.
- `RetentionService` never deletes review rows; it clears Google content and keeps drafts, publications and audit history.
- A publication can be cancelled only while `QUEUED` (waiting for a retry); the first attempt runs right after the confirmation.
- Every save writes a `reply.draft_saved` audit event; the actor is `anonymous (no login)` with the request's IP address and user agent.

## Decision

### 1. Autosave on the server

- The editor saves to `response_drafts` through the existing `PUT /api/replies/reviews/{reviewId}/draft`. Nothing is kept in browser storage.
- **Primary trigger:** 2 seconds after the last keystroke. At most one save is in flight per editor; text typed meanwhile is sent when it returns, latest text only.
- **Secondary trigger:** a best-effort save with `fetch(…, {keepalive: true})` when the page is hidden or left. It may not arrive; the primary trigger does not depend on it.
- A save is sent only when the text differs from the last saved text. Opening an editor without typing creates no draft.
- **Status line** next to the editor: `Saving…`, `Saved 14:02`, `Not saved, retrying` (with backoff), or the conflict state (§2). A failure is always visible.
- **The editor's text is never replaced by a save response.** A response updates only the version and the status line. This keeps the browser's own undo history in the plain `<textarea>` intact, which is the Blogger lesson.
- The **Save draft** button is removed.
- **Length:** a save accepts up to 16 KiB of UTF-8, so a reply that is too long for Google is still kept while it is shortened. Google's 4096-byte limit is checked when publishing, and the byte counter stays on screen.

### 2. Concurrent editing: version check, no lock

- The draft returned by the API carries its `version`. A save sends `expectedVersion` (none when no draft exists yet), and the update is `… WHERE id = :id AND version = :expected AND status IN ('DRAFT', 'APPROVED')`.
- A save with a stale version, or a create that loses to another window's create (the unique index), returns `CONFLICT` with the current draft and changes nothing. The refusal is recorded as `reply.draft_save_refused` with the reason.
- **Conflict state:** autosave stops in that editor. The editor keeps the user's text and shows the newer saved text with its save time. Autosave resumes only after one of two explicit choices:
  - **Use saved text:** loads the saved text and version.
  - **Keep mine:** saves the user's text over the newer version, after the user has seen the newer one. Recorded as `reply.draft_saved` with `overwrote: true`.
- A conflict never resolves itself. In particular, the client never retries with the server's newer version on its own.
- **"Edited in another window" warning:**
  - Each page load gets a random editor-session ID, held in memory and sent with every save.
  - The draft row stores the last saving session (V10, §6). When an editor opens a draft that another session saved within the last 10 minutes, it shows "Edited in another window, saved 14:02".
  - The warning only informs and blocks nothing. The version check applies whether or not it shows.
  - The session ID is not an identity. It is never used as the audit actor, only as a detail.
- **No edit lock.** Without login a lock cannot say who holds it, would often lock the owner out of their own draft on another device, and would need expiry, heartbeats and a take-over action because leaving a page cannot reliably release it.

### 3. Empty drafts, discarding and undo

- **An empty text is a normal `DRAFT`.** Clearing the text to start again is not discarding. An empty draft is not counted or labelled as a draft in the list, and it cannot be published.
- **Discard** is the only way to end a draft, and it acts at once: no confirmation dialog and no Undo (the owner's choice, 2026-12-08).
  - It stays soft in the database: `DISCARDED` keeps the body in the history, but the screen offers no way back.
  - Typing again starts a new draft.
  - Discard sends `expectedVersion` like a save. A stale one is refused, so a window never discards text it has not seen.
- **Undo:**

| Mistake | Recovery | Now |
|---|---|---|
| text deleted while typing | the browser's undo in the `<textarea>` (§1 keeps it intact) | yes |
| Discard pressed by mistake | none on screen (the body stays in the database as `DISCARDED`) | no, by the owner's choice |
| text cleared, then the page left | a stored copy of the cleared text, or an edit history | no |

### 4. One publish confirmation (amends ADR 0006 §5)

ADR 0006 §5's rule "two explicit human actions: approving a draft, and publishing it" becomes: **nothing is published without one explicit human action taken after seeing the exact text that will be sent.**

1. **Publish…** first stops the 2-second timer, saves any pending text, and waits for the result. If that save fails or conflicts, no confirmation opens; the status line shows why.
2. The confirmation is a modal dialog. It shows the text **as saved on the server**, the target, and that the reply becomes public at the provider. The text cannot change while the dialog is open.
3. Confirming sends `confirmedText` and `expectedVersion`. In one transaction the server checks that:
   - the draft is `DRAFT` or `APPROVED`, its version and text match, and the text is 1 to 4096 bytes;
   - the publish policy and target allow it.

   It then sets `APPROVED` (`approved_at` = now, approver `anonymous (no login)` until login) and creates the `QUEUED` publication. The first attempt runs as today.
4. A mismatch returns `CONFLICT`, nothing is approved or queued, and the editor shows the newer text. A version change while the dialog was open is caught here.
5. Audit: `reply.approved` with `via: publish_confirmation`, then `reply.publish_requested`, then the existing outcome events.

The **Approve** button and `POST /api/replies/drafts/{draftId}/approve` are removed. The `APPROVED` status stays as the record of the human approval CLAUDE.md requires. A draft whose publication failed or was cancelled stays `APPROVED`, and editing it puts it back to `DRAFT`, as today. Publishing again always needs a new confirmation.

**AI drafts** (`source = AI_GENERATED`, not built yet) go through the same confirmation, which labels them as AI-written. No code path publishes any draft without this confirmation. Publishing AI drafts automatically still needs a recorded per-organization consent setting and its own ADR (ADR 0006 §5).

### 5. Audit without flooding

Autosave would write an event every few seconds, so saves are recorded once per editing session:

- `reply.draft_saved` is recorded when a draft is created, and on the first save from an editor session other than the draft's last saving session. Its details carry `created`, `editorSession`, `bytes` and `overwrote`.
- Later saves in the same session update only the row: body, `version` and `updated_at`.
- Each of these is always recorded: `reply.draft_save_refused`, `reply.draft_discarded`, `reply.approved`, and the publication events.

### 6. Data (V10)

- `response_drafts.last_editor_session varchar(64)` (nullable): the editor session of the last successful save.
- No other schema change. `version` and the soft `DISCARDED` status already exist.

### 7. Retention

No change. Drafts are the owner's own text, not Google content. They are kept when a review's Google content is purged after 30 days, and they have no expiry of their own.

### 8. Not in this ADR

- **An edit lock:** revisit with login, as a per-person lock with a take-over action.
- **A browser backup** of unsaved text: add only if server saves prove unreliable in use.
- **Recovery after leaving with cleared text:** row 3 of the undo table.
- **A cancel window after Publish:** this would need the first attempt delayed. Today `QUEUED` is cancellable only between retries.
- **Banned-word or profanity rules:** dropped by the owner on 2026-12-07.
- **Deleting replies not published from this app:** open since Ticket 4 Stage 4, unchanged.

## Architecture tests

These prove the decision as a whole. They run against PostgreSQL (Testcontainers) at the last merge, together with ADR 0006's reply-flow tests, because this ADR changes ADR 0006's reply flow:

1. **Autosave round trip:** create a draft, save edits with the right versions, and read back the latest text; a session's later saves add no audit events.
2. **No silent overwrite:** a save with a stale version, and a second create for the same review, return `CONFLICT` and leave the stored body unchanged.
3. **What is confirmed is what is sent:** a confirmation whose text or version differs from the stored draft is refused, with nothing approved or queued. A matching confirmation approves the draft, records `reply.approved`, and creates a publication whose body is exactly the confirmed text.
4. **Empty and discarded drafts:** an empty draft saves but cannot be published. A discarded draft keeps its body and cannot be published, and the next save for that review starts a new draft.

## Alternatives considered

- **Keep the separate Approve step:** rejected. The policy asks for consent, not a second click, and the confirmation showing the exact text is that consent. With autosave, a separate approval would also be withdrawn silently by every keystroke.
- **Last-write-wins autosave:** rejected. Two windows would overwrite each other without notice.
- **An edit lock now:** rejected for the reasons in §2.
- **Drafts in browser storage only:** rejected. They would be invisible to other devices and staff, and absent from the database and the audit trail.
- **Saving only when the page is left:** rejected. Requests sent while leaving are not reliable.
- **Empty text means discard:** rejected. Clearing the text to rewrite is normal, and an autosave must never end a draft.

## Consequences

- At most about 2 seconds of typing are at risk when a page is left. Failed saves are shown, never silent.
- The flow becomes: type → **Publish…** → confirm. Approve and Save draft disappear, and Discard acts at once. A Discard pressed by mistake cannot be undone on screen.
- Two windows can no longer overwrite each other silently. The user who loses a race decides what to keep.
- The audit trail shows editing sessions and every decision, not every autosave.
- Draft text is kept without expiry, so a future account-deletion or withdrawal policy must cover drafts.
- Until login, both the approver and the editor are `anonymous (no login)`, and live publishing stays off (ADR 0006).
- When this ADR is accepted, ADR 0006 gets an amendment line pointing here.
