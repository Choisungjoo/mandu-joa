# Plan 0007. Replies without drafts: publish in one click

- **Status:** Accepted; implemented in Ticket 4 Stage 6 (tag `adr-0007`)
- **Date:** 2026-12-08
- **ADR:** [0007](../decisions/0007-one-click-publish.md)
- **Ticket:** 4 — Stage 6 (follow-up to Stages 1–5 of ADR 0006)

The change is small, and the server and the screen must change together, so it is one Stage. It is built on the branch `feature/one-click-publish`. After the tests below pass, the branch is merged into `main` with `--no-ff`, and the annotated tag `adr-0007` goes on that merge.

## Ticket 4 Stage 6

### 1. Server

- **`ReplyService.publishText(reviewId, text, request)`** runs ADR 0007 §2 step 3 in one transaction, then runs the first attempt. Its refusals are:
  - `CONFLICT` when a publication is in flight;
  - `INVALID` for an empty text or one over 4096 bytes;
  - `REFUSED` from the publish policy.
- **`ReplyStore`:**
  - a statement that marks the review's open `DRAFT`/`APPROVED` rows `SUPERSEDED`;
  - an insert of an `APPROVED` draft.
- **Removed:**
  - `saveDraft`, `approve`, `discard` and the draft-based `publish`, with their endpoints;
  - the open draft in the Replies view;
  - the `DRAFTS` filter.
- **`RepliesController`:** `POST /api/replies/reviews/{reviewId}/publish` with `{ "text": … }`.

### 2. Screen (`RepliesCard.tsx`, `UserApp.tsx`)

- **Editor:** a text box, a byte counter and **Publish**.
  - Save draft, Approve, Discard, the draft pill and the Drafts filter are removed.
  - The publish confirmation dialog is removed.
- **Publish:**
  - It shows an inline error for an empty text or one over 4096 bytes, and sends nothing.
  - Otherwise it sends the text. The button and the box are locked until the answer arrives.
  - On success or queue, the box empties. On failure, the text stays.
  - The publication status and Google's error stay as today.
- **Leave warnings:**
  - `beforeunload` while any box holds unsent text;
  - a question before switching to the Connections tab in that case.
- **Delete reply** keeps its confirmation.
- **Footer wording** follows ADR 0007 §2: one press of Publish, next to the exact text, is the approval.

### 3. Docs

- `docs/architecture.md`: the reply flow and the endpoints.
- ADR 0006: an amendment line pointing to ADR 0007.
- README: the Replies feature line.
- ADR 0007 and this plan: set to `Accepted` and done.

### Stage tests

- **`-Dtest=ReplyServiceTest,RepliesControllerTest`, updated.** The old draft and approve tests are rewritten for `publishText`, not kept. They cover:
  - the sent text lands in the draft and in the publication;
  - an empty text and a 4097-byte text are refused;
  - a publish while one is in flight returns `CONFLICT`;
  - a failed draft is superseded by the next publish;
  - the removed endpoints return 404 or 405.
- **A frontend build.**
- **A manual check** in the dev demo on `mandujoa.local`, because there is no frontend test framework (Vitest is not approved):
  - typing, then reloading, shows the browser's leave warning;
  - the Connections tab asks first;
  - an empty or over-long text shows the inline error.

  Pressing Publish itself is left to the owner.

### At the merge

- **ADR 0007's three architecture tests.**
- **ADR 0006's reply-flow tests**, because this ADR touches that flow:
  - `ReplyServiceTest` and `RepliesControllerTest`;
  - `GoogleReplyFlowTest` and `PublishDisabledTest`;
  - `ReplyRetrySchedulerTest` and `DevFakeGoogleTest`.

  They are updated where they used the removed draft endpoints.

Then the tag `adr-0007` goes on the merge.

## Not in this plan

Everything in ADR 0007 §5: autosave, a browser backup, edit locks, an undo-send window, banned-word rules, and deleting replies not published here.
