# Plan 0007. Reply draft autosave and a single publish confirmation

- **Status:** Proposed
- **Date:** 2026-12-08
- **ADR:** [0007](../decisions/0007-reply-draft-autosave.md)
- **Ticket:** 4 — Stages 6 and 7 (follow-up to Stages 1–5 of ADR 0006)

Each Stage goes on its own branch and is merged into `main` with `--no-ff` after its tests pass; `main` keeps working between the two Stages. The annotated tag `adr-0007` goes on the Stage 7 merge.

## Ticket 4 Stage 6: server (branch `feature/draft-autosave-server`)

The old screen keeps working after this merge: its Approve → Publish path is still accepted.

1. **V10:** `response_drafts.last_editor_session varchar(64)` (nullable).
2. **`ReplyStore`:** `Draft` exposes `version` and `lastEditorSession`; `updateDraftBody` and `discardDraft` take `expectedVersion` and match on `version` (`updateDraftBody` also takes `editorSession`); a combined "approve for publishing" update that also checks `version`.
3. **`ReplyService.saveDraft(reviewId, text, expectedVersion, editorSession)`:** empty text allowed; cap 16 KiB; stale version or lost create → `CONFLICT` with the current draft and a `reply.draft_save_refused` event; `reply.draft_saved` only on create or on a new editor session (`overwrote` when the client says it chose "Keep mine").
4. **`ReplyService.discard(draftId, expectedVersion)`:** a stale version → `CONFLICT`, nothing discarded. `expectedVersion` is optional in this Stage, so the old screen still works.
5. **`ReplyService.publish(draftId, confirmedText, expectedVersion)`:** accepts `DRAFT` or `APPROVED`; checks version, text and 1–4096 bytes; approves and queues in one transaction; `reply.approved` with `via: publish_confirmation`. `expectedVersion` is optional in this Stage, so the old screen still works.
6. **`RepliesController`:** the new request fields. `approve` stays until Stage 7.

**Stage tests** (`-Dtest=ReplyServiceTest,RepliesControllerTest`, PostgreSQL):

- a save with the current version updates; one with a stale version returns `CONFLICT` and leaves the body unchanged; two concurrent creates leave one draft;
- an empty text saves; 16 KiB + 1 byte is refused; 4097 bytes saves but cannot be published;
- audit: create → 1 event; further saves in the same session → none; a save from another session → 1; a refusal → `reply.draft_save_refused`;
- discard keeps the body as `DISCARDED`, a stale version is refused, and the next save starts a new draft;
- publish from `DRAFT` with a matching text and version → approved and queued, `reply.approved` recorded; a stale version or different text → `CONFLICT`, nothing approved or queued.

## Ticket 4 Stage 7: screen, cleanup and docs (branch `feature/draft-autosave-screen`)

1. **Editor** (`RepliesCard.tsx`, with the autosave logic in a small hook):
   - 2-second debounce, one save in flight, best-effort save on `pagehide` / hidden page;
   - status line; conflict panel with **Use saved text** / **Keep mine**; "Edited in another window" warning;
   - the `<textarea>` value is never set from a save response.
2. **Buttons:** Save draft and Approve removed. Discard acts at once (no dialog, no Undo) and sends the version. **Publish…** flushes the pending save, then opens a modal with the server-saved text, then sends the text and version.
3. **Server cleanup:** remove `POST /drafts/{draftId}/approve` and `ReplyService.approve`; `expectedVersion` becomes required for publishing and discarding.
4. **Wording:** the Replies footer ("Nothing is published without two explicit actions…") follows ADR 0007 §4.
5. **Docs:**
   - `docs/architecture.md` (reply flow, V10, endpoints);
   - the ADR 0006 amendment line;
   - the README flow line and ADR range;
   - ADR 0007 and this plan set to `Accepted` and done.

**Stage tests:**

- `-Dtest=RepliesControllerTest` for the removed endpoint and the required version;
- a frontend build.

There is no frontend test framework (Vitest is not approved), so the editor is checked by hand in the dev demo on `mandujoa.local`:

- type, wait, reload, and the text is back;
- clear the text, reload, and the draft is empty, not discarded;
- a second window shows the warning, and its stale save shows the conflict panel;
- Discard empties the editor at once, and typing again starts a new draft;
- Publish… opens the dialog with the saved text.

Pressing Publish itself is left to the owner.

**At the merge:**

- ADR 0007's four architecture tests;
- ADR 0006's reply-flow tests, because this ADR touches that flow: `ReplyServiceTest`, `RepliesControllerTest`, `GoogleReplyFlowTest`, `PublishDisabledTest`, `ReplyRetrySchedulerTest` and `DevFakeGoogleTest`.

Then the tag `adr-0007` goes on that merge.

## Not in this plan

Everything in ADR 0007 §8: an edit lock, a browser backup, recovery after leaving, a cancel window after Publish, banned-word rules, and deleting replies not published here.
