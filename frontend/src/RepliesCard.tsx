import { useCallback, useEffect, useState } from 'react';
import { Card } from './Card';
import { formatDate, formatRelative } from './format';
import type { Publication, ReplyFilter, Replies, ReplyRow, ReviewReplyView } from './types';

// The Replies card (ADR 0006, sections 5 and 7): draft → approve → publish, and delete.
// Publishing and deleting need an explicit confirmation that shows the exact effect.

const REPLIES_URL = '/api/replies';

const FILTERS: [ReplyFilter, string][] = [
  ['ALL', 'All'],
  ['UNANSWERED', 'Unanswered'],
  ['DRAFTS', 'Drafts'],
  ['REJECTED', 'Rejected replies'],
];

const MODERATION_TONE: Record<string, 'ok' | 'warn' | 'bad'> = { APPROVED: 'ok', PENDING: 'warn', REJECTED: 'bad' };
const PUBLICATION_TONE: Record<Publication['status'], 'ok' | 'warn' | 'bad' | ''> = {
  SUCCEEDED: 'ok', QUEUED: 'warn', IN_PROGRESS: '', FAILED: 'bad', CANCELLED: '',
};

const encoder = new TextEncoder();
const byteLength = (text: string) => encoder.encode(text.trim()).length;

function label(value: string): string {
  return value.toLowerCase().replace(/_/g, ' ');
}

function stars(rating: number | null): string {
  return rating == null ? 'no rating' : '★'.repeat(rating) + '☆'.repeat(5 - rating);
}

type Outcome = { status?: string; message?: string | null; publication?: Publication | null };

/** One line describing a publication: what it did, or why it failed and what happens next. */
function publicationText(p: Publication): string {
  const what = p.kind === 'DELETE' ? 'Delete' : 'Publish';
  switch (p.status) {
    case 'SUCCEEDED':
      return `${p.kind === 'DELETE' ? 'Deleted' : 'Published'} ${formatRelative(p.publishedAt)} (attempt ${p.attemptCount})`;
    case 'QUEUED':
      return `${what} retrying ${formatRelative(p.nextAttemptAt)} (attempt ${p.attemptCount} failed: ${p.lastErrorCode ?? 'error'})`;
    case 'IN_PROGRESS':
      return `${what} in progress (attempt ${p.attemptCount})`;
    case 'FAILED':
      return `${what} failed after ${p.attemptCount} attempt${p.attemptCount === 1 ? '' : 's'}: ${p.lastErrorCode ?? 'error'}`;
    case 'CANCELLED':
      return `${what} cancelled after ${p.attemptCount} attempt${p.attemptCount === 1 ? '' : 's'}`;
  }
}

function outcomeMessage(code: number, body: Outcome, success: string): string {
  if (body.status === 'SUCCEEDED' || body.status === 'SAVED' || body.status === 'APPROVED' || body.status === 'DISCARDED' || body.status === 'CANCELLED') {
    return success;
  }
  if (body.status === 'RETRYING') {
    return `Temporary failure: ${body.message ?? 'error'}. Retrying ${formatRelative(body.publication?.nextAttemptAt)} with the same request.`;
  }
  if (body.status === 'FAILED') return `Failed: ${body.message ?? 'error'}`;
  return body.message ?? `Request failed (HTTP ${code}).`;
}

export function RepliesCard({ refreshKey, onChange }: { refreshKey: number; onChange: () => Promise<void> }) {
  const [filter, setFilter] = useState<ReplyFilter>('ALL');
  const [replies, setReplies] = useState<Replies | null>(null);
  const [loadError, setLoadError] = useState<string | null>(null);
  // Text being edited, per review; it survives the page's auto-refresh.
  const [editing, setEditing] = useState<Record<string, string>>({});
  const [busy, setBusy] = useState<string | null>(null);
  const [messages, setMessages] = useState<Record<string, string>>({});

  const reload = useCallback(async () => {
    try {
      const res = await fetch(`${REPLIES_URL}?filter=${filter}`, { headers: { Accept: 'application/json' }, cache: 'no-store' });
      if (res.status === 404) {
        setReplies(null);
        return;
      }
      if (!res.ok) throw new Error(`HTTP ${res.status}`);
      setReplies((await res.json()) as Replies);
      setLoadError(null);
    } catch (e) {
      setLoadError(e instanceof Error ? e.message : String(e));
    }
  }, [filter]);

  useEffect(() => {
    void reload();
  }, [reload, refreshKey]);

  async function send(key: string, reviewId: string, method: string, url: string, body: unknown, success: string, keepEditor = false) {
    setBusy(key);
    setMessages((m) => ({ ...m, [reviewId]: '' }));
    let message: string;
    try {
      const res = await fetch(url, {
        method,
        headers: { Accept: 'application/json', 'Content-Type': 'application/json' },
        body: body === undefined ? undefined : JSON.stringify(body),
      });
      const outcome: Outcome = res.headers.get('content-type')?.includes('json') ? await res.json() : {};
      message = outcomeMessage(res.status, outcome, success);
      if (res.ok && !keepEditor) {
        setEditing((e) => {
          const next = { ...e };
          delete next[reviewId];
          return next;
        });
      }
    } catch (e) {
      message = `Request failed: ${e instanceof Error ? e.message : String(e)}`;
    }
    setMessages((m) => ({ ...m, [reviewId]: message }));
    setBusy(null);
    await reload();
    await onChange();
  }

  if (!replies) {
    return loadError ? (
      <Card title="Replies" wide>
        <p className="error-text">Could not load replies: {loadError}</p>
      </Card>
    ) : null;
  }

  const c = replies.counts;
  const refusals = Object.entries(replies.publishRefusals);

  return (
    <Card title="Replies" wide>
      <div className="replies-head">
        <div className="connection-actions">
          <span className={`pill pill-${replies.publishMode === 'fake-only' ? 'warn' : 'bad'}`}>publishing: {replies.publishMode}</span>
          <span className="muted small">
            {c.unanswered} unanswered · {c.openDrafts} open drafts ({c.approved} approved) · {c.inFlight} in progress ·{' '}
            <span className={c.failedLast7Days ? 'error-text' : ''}>{c.failedLast7Days} failed (7 days)</span>
          </span>
        </div>
        <div className="filters" role="group" aria-label="Filter reviews">
          {FILTERS.map(([value, text]) => (
            <button key={value} type="button" className={filter === value ? '' : 'button-secondary'} onClick={() => setFilter(value)}>
              {text}
            </button>
          ))}
        </div>
      </div>
      {refusals.length > 0 && (
        <ul className="muted small refusals">
          {refusals.map(([code, reason]) => <li key={code}><span className="mono">{code}</span>: {reason}</li>)}
        </ul>
      )}
      {replies.reviews.length === 0 ? (
        <p className="muted small">No reviews match this filter.</p>
      ) : (
        <ul className="reviews">
          {replies.reviews.map((v) => (
            <ReviewItem
              key={v.review.reviewId}
              view={v}
              maxBytes={replies.maxReplyBytes}
              text={editing[v.review.reviewId]}
              busy={busy}
              message={messages[v.review.reviewId]}
              onEdit={(text) => setEditing((e) => ({ ...e, [v.review.reviewId]: text }))}
              onCancelEdit={() => setEditing((e) => {
                const next = { ...e };
                delete next[v.review.reviewId];
                return next;
              })}
              send={send}
            />
          ))}
        </ul>
      )}
      {replies.recentPublications.length > 0 && (
        <div className="table-wrap">
          <table>
            <thead>
              <tr><th>Recent publications</th><th>Review</th><th>Result</th><th className="num">Attempts</th><th>Error</th></tr>
            </thead>
            <tbody>
              {replies.recentPublications.map(({ publication: p, providerCode, locationName, reviewerName, starRating }) => (
                <tr key={p.id}>
                  <td title={formatDate(p.createdAt)}>
                    {formatRelative(p.createdAt)} <span className="muted">· {p.kind === 'DELETE' ? 'delete' : 'publish'}</span>
                  </td>
                  <td>
                    <span title={stars(starRating)}>{reviewerName ?? 'Anonymous'}</span>
                    <span className="muted"> · {locationName ?? '—'} · {label(providerCode)}</span>
                  </td>
                  <td>
                    <span className={`pill${PUBLICATION_TONE[p.status] ? ` pill-${PUBLICATION_TONE[p.status]}` : ''}`}>{label(p.status)}</span>
                  </td>
                  <td className="num">{p.attemptCount}</td>
                  <td className="small wrap">
                    {p.lastErrorMessage ? <span title={p.lastErrorCode ?? undefined}>{p.lastErrorMessage}</span> : '—'}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      <p className="muted small">
        Nothing is published without two explicit actions: Approve, then Publish with a confirmation of the exact text.
        Every action is recorded in Recent activity (as “anonymous (no login)” until login exists). No login yet: this card is
        only on where the status screen is on.
      </p>
    </Card>
  );
}

type Send = (key: string, reviewId: string, method: string, url: string, body: unknown, success: string, keepEditor?: boolean) => Promise<void>;

function ReviewItem({ view, maxBytes, text, busy, message, onEdit, onCancelEdit, send }: {
  view: ReviewReplyView;
  maxBytes: number;
  text: string | undefined;
  busy: string | null;
  message: string | undefined;
  onEdit: (text: string) => void;
  onCancelEdit: () => void;
  send: Send;
}) {
  const r: ReplyRow = view.review;
  const draft = r.draft;
  const publication = r.latestPublication;
  const inFlight = publication != null && (publication.status === 'QUEUED' || publication.status === 'IN_PROGRESS');
  const editorOpen = text !== undefined || draft != null;
  const current = text ?? draft?.body ?? '';
  const changed = draft == null ? current.trim() !== '' : current.trim() !== draft.body;
  const bytes = byteLength(current);
  const tooLong = bytes > maxBytes;
  const liveReply = r.reply != null && r.reply.removedAt == null && r.replyStatus === 'ANSWERED' ? r.reply : null;
  const disabled = busy !== null;
  const where = `${r.providerName}${r.locationName ? ` (${r.locationName})` : ''}`;

  const save = () => {
    if (draft?.status === 'APPROVED' && !window.confirm('Saving changes withdraws the approval; the new text must be approved again. Save?')) return;
    return send(`save-${r.reviewId}`, r.reviewId, 'PUT', `${REPLIES_URL}/reviews/${r.reviewId}/draft`, { text: current },
      'Draft saved. Approve it when it is ready.', false);
  };

  const approve = () => draft && send(`approve-${draft.id}`, r.reviewId, 'POST', `${REPLIES_URL}/drafts/${draft.id}/approve`,
    { text: draft.body }, 'Draft approved. Publish it when you are ready.');

  const publish = () => {
    if (!draft) return;
    const ok = window.confirm(
      `Publish this reply to ${where}?\n\n${draft.body}\n\n` +
      `It replaces any current reply and is public at the provider. This cannot be undone here except by deleting the reply.`);
    if (!ok) return;
    return send(`publish-${draft.id}`, r.reviewId, 'POST', `${REPLIES_URL}/drafts/${draft.id}/publish`, { text: draft.body },
      `Published to ${where}.`);
  };

  const discard = () => {
    if (!draft || !window.confirm('Discard this draft? Its text is kept in the history but can no longer be published.')) return;
    return send(`discard-${draft.id}`, r.reviewId, 'POST', `${REPLIES_URL}/drafts/${draft.id}/discard`, undefined, 'Draft discarded.');
  };

  const deleteReply = () => {
    if (!liveReply) return;
    const ok = window.confirm(
      `Delete the reply at ${where}?\n\n${liveReply.body ?? ''}\n\nThe review will show no reply from the business.`);
    if (!ok) return;
    return send(`delete-${r.reviewId}`, r.reviewId, 'POST', `${REPLIES_URL}/reviews/${r.reviewId}/delete-reply`, undefined,
      `Reply deleted at ${where}.`);
  };

  const cancelRetry = () => publication && send(`cancel-${publication.id}`, r.reviewId, 'POST',
    `${REPLIES_URL}/publications/${publication.id}/cancel`, undefined, 'Retry cancelled.', true);

  return (
    <li className="review">
      <div className="review-head">
        <div>
          <span className="stars" title={`${r.starRating ?? 'no'} star rating`}>{stars(r.starRating)}</span>{' '}
          <strong>{r.reviewerAnonymous ? 'Anonymous' : (r.reviewerName ?? 'Unknown reviewer')}</strong>{' '}
          <span className="muted small">
            {r.locationName ?? '—'} · {r.providerName} ·{' '}
            <span title={formatDate(r.reviewCreatedAt)}>{formatRelative(r.reviewUpdatedAt ?? r.reviewCreatedAt)}</span>
          </span>
        </div>
        <span className={`pill pill-${r.replyStatus === 'ANSWERED' ? 'ok' : 'warn'}`}>{label(r.replyStatus)}</span>
      </div>
      <p className="review-text">
        {r.contentPurged ? <span className="muted">Content purged by retention.</span> : (r.comment ?? <span className="muted">No comment.</span>)}
      </p>

      {r.reply && (
        <div className={`reply${r.reply.removedAt ? ' reply-removed' : ''}`}>
          <div className="small">
            <strong>Reply</strong>{' '}
            {r.reply.moderationState && (
              <span className={`pill pill-${MODERATION_TONE[r.reply.moderationState] ?? 'warn'}`}
                title="The provider's moderation of the reply">
                {label(r.reply.moderationState)}{r.reply.policyViolation ? `: ${label(r.reply.policyViolation)}` : ''}
              </span>
            )}{' '}
            {r.reply.removedAt
              ? <span className="pill pill-warn" title={formatDate(r.reply.removedAt)}>removed {formatRelative(r.reply.removedAt)}</span>
              : <span className="muted" title={formatDate(r.reply.at)}>{formatRelative(r.reply.at)}</span>}
            {r.replyPublishedHere && !r.reply.removedAt && <span className="muted"> · published from this app</span>}
          </div>
          <div>{r.reply.body ?? <span className="muted">(text purged)</span>}</div>
        </div>
      )}

      {editorOpen ? (
        <div className="draft">
          <div className="small">
            <strong>{draft ? 'Draft' : 'New draft'}</strong>{' '}
            {draft && (
              <span className={`pill pill-${draft.status === 'APPROVED' ? 'ok' : 'warn'}`}
                title={draft.approvedAt ? `Approved ${formatDate(draft.approvedAt)}` : undefined}>
                {label(draft.status)}
              </span>
            )}{' '}
            {draft && <span className="muted" title={formatDate(draft.updatedAt)}>saved {formatRelative(draft.updatedAt)}</span>}
            {changed && <span className="warn-text"> · unsaved changes</span>}
          </div>
          <textarea
            value={current}
            rows={3}
            disabled={inFlight}
            aria-label="Reply text"
            onChange={(e) => onEdit(e.target.value)}
          />
          <div className="draft-actions">
            <span className={`small ${tooLong ? 'error-text' : 'muted'}`}>{bytes} / {maxBytes} bytes</span>
            <button type="button" disabled={disabled || inFlight || !changed || tooLong || current.trim() === ''} onClick={() => void save()}>
              {busy === `save-${r.reviewId}` ? 'Saving…' : 'Save draft'}
            </button>
            {draft && (
              <button type="button" disabled={disabled || changed || draft.status !== 'DRAFT'} onClick={() => void approve()}
                title={changed ? 'Save the draft first' : undefined}>
                {busy === `approve-${draft.id}` ? 'Approving…' : 'Approve'}
              </button>
            )}
            {draft && (
              <button type="button" disabled={disabled || changed || draft.status !== 'APPROVED' || inFlight || view.publishBlockedReason != null}
                onClick={() => void publish()} title={view.publishBlockedReason ?? (draft.status !== 'APPROVED' ? 'Approve the draft first' : undefined)}>
                {busy === `publish-${draft.id}` ? 'Publishing…' : 'Publish…'}
              </button>
            )}
            {draft ? (
              <button type="button" className="button-secondary" disabled={disabled || inFlight} onClick={() => void discard()}>Discard</button>
            ) : (
              <button type="button" className="button-secondary" disabled={disabled} onClick={onCancelEdit}>Cancel</button>
            )}
          </div>
        </div>
      ) : (
        <div className="draft-actions">
          <button type="button" className="button-secondary" disabled={disabled || inFlight}
            onClick={() => onEdit(liveReply?.body ?? '')}>
            {liveReply ? 'Write a new reply' : 'Write reply'}
          </button>
          {view.canDeleteReply && (
            <button type="button" className="button-danger" disabled={disabled || inFlight || view.publishBlockedReason != null}
              title={view.publishBlockedReason ?? undefined} onClick={() => void deleteReply()}>
              {busy === `delete-${r.reviewId}` ? 'Deleting…' : 'Delete reply…'}
            </button>
          )}
        </div>
      )}
      {draft && view.canDeleteReply && (
        <div className="draft-actions">
          <button type="button" className="button-danger" disabled={disabled || inFlight || view.publishBlockedReason != null}
            title={view.publishBlockedReason ?? undefined} onClick={() => void deleteReply()}>
            {busy === `delete-${r.reviewId}` ? 'Deleting…' : 'Delete current reply…'}
          </button>
        </div>
      )}

      {view.publishBlockedReason && (draft || view.canDeleteReply) && (
        <p className="small warn-text">Publishing is not possible here: {view.publishBlockedReason}</p>
      )}
      {publication && (
        <p className="small">
          <span className={`pill${PUBLICATION_TONE[publication.status] ? ` pill-${PUBLICATION_TONE[publication.status]}` : ''}`}>
            {label(publication.status)}
          </span>{' '}
          <span title={formatDate(publication.createdAt)}>{publicationText(publication)}</span>
          {publication.lastErrorMessage && <span className="error-text"> — {publication.lastErrorMessage}</span>}
          {publication.status === 'QUEUED' && (
            <>
              {' '}
              <button type="button" className="button-secondary button-small" disabled={disabled} onClick={() => void cancelRetry()}>
                Cancel retry
              </button>
            </>
          )}
        </p>
      )}
      {message && <p className="small" role="status">{message}</p>}
    </li>
  );
}
