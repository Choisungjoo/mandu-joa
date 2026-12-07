# Plan 0007. Replies without drafts: one publish confirmation

- **Status:** Proposed
- **Date:** 2026-12-08
- **ADR:** [0007](../decisions/0007-single-publish-confirmation.md)
- **Ticket:** 4 — Stage 6 (follow-up to Stages 1–5 of ADR 0006)

The change is small and the server and the screen must change together, so it is one Stage. Branch: `feature/single-publish-confirmation`. It is merged into `main` with `--no-ff` after the tests below pass, and the annotated tag `adr-0007` goes on that merge.

## Ticket 4 Stage 6

### 1. Server

- **`ReplyService.publishText(reviewId, text, request)`** does steps 1–5 of ADR 0007 §2 in one transaction, then runs the first attempt.
  - Results: `CONFLICT` when a publication is in flight; `INVALID` for an empty text or one over 4096 bytes; `REFUSED` from the publish policy.
- **`ReplyStore`:**
  - a statement that marks the review's open `DRAFT`/`APPROVED` rows `SUPERSEDED`;
  - an insert of an `APPROVED` draft.
- **Removed:**
  - from `ReplyService`: `saveDraft`, `approve`, `discard` and the draft-based `publish`;
  - their endpoints in `RepliesController`;
  - the open draft in the Replies view, and the `DRAFTS` filter.
- **`RepliesController`:** `POST /api/replies/reviews/{reviewId}/publish` with `{ "text": … }`.

### 2. Screen (`RepliesCard.tsx`, `UserApp.tsx`)

- **Editor:** text box, byte counter and **Publish…**. Save draft, Approve, Discard, the draft pill and the Drafts filter are removed.
- **Publish…** opens a modal with the exact text, the target and the "public, replaces any current reply" notice. Confirm sends the text.
- **After publishing:** the box empties on success or queue, and keeps the text on failure. The publication status and Google's error stay as today.
- **Leave warnings:**
  - `beforeunload` while any box holds unsent text;
  - a confirmation before switching to the Connections tab in that case.
- **Footer wording** follows ADR 0007 §2: one confirmation after seeing the exact text.

### 3. Docs

- `docs/architecture.md`: the reply flow and the endpoints.
- ADR 0006: an amendment line pointing to ADR 0007.
- README: the Replies feature line.
- ADR 0007 and this plan: set to `Accepted` and done.

### Stage tests

- `-Dtest=ReplyServiceTest,RepliesControllerTest`, updated:
  - the old draft and approve tests are rewritten for `publishText`, not kept;
  - covered: the confirmed text lands in the draft and the publication; empty and 4097 bytes are refused; in-flight → `CONFLICT`; a failed draft is superseded by the next publish; the removed endpoints return 404 or 405.
- A frontend build.
- There is no frontend test framework (Vitest is not approved), so the screen is checked by hand in the dev demo on `mandujoa.local`:
  - typing, then reloading, shows the browser's leave warning;
  - the Connections tab asks first;
  - Publish… opens the dialog with the exact text.

  Pressing Publish itself is left to the owner.

### At the merge

- ADR 0007's three architecture tests.
- ADR 0006's reply-flow tests, because this ADR touches that flow: `ReplyServiceTest`, `RepliesControllerTest`, `GoogleReplyFlowTest`, `PublishDisabledTest`, `ReplyRetrySchedulerTest` and `DevFakeGoogleTest`. They are updated where they used the removed draft endpoints.

Then the tag `adr-0007` goes on the merge.

## Not in this plan

Everything in ADR 0007 §5: autosave, a browser backup, edit locks, a cancel window after Publish, banned-word rules, and deleting replies not published here.
