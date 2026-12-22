import { providerName } from './labels';
import { apiFetch } from './api';
import { useCallback, useEffect, useRef, useState } from 'react';
import { Card } from './Card';
import { formatDate, formatRelative } from './format';
import type { LocationRating, Publication, ReplyFilter, Replies, ReplyRow, ReviewReplyView } from './types';

// The Replies card (ADR 0006, sections 5 and 7; ADR 0007): write a reply and press Publish; that one
// press, next to the exact text, is the approval. Delete reply asks for a confirmation first. Unsent
// text is not stored anywhere, so leaving the page with some asks first.

const REPLIES_URL = '/api/replies';

const FILTERS: [ReplyFilter, string][] = [
  ['ALL', 'All'],
  ['UNANSWERED', 'Unanswered'],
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

/**
 * One location's average rating and review count, exactly as its provider reports them for the
 * whole location (ADR 0008); never worked out from the reviews listed below.
 */
function LocationRatingLine({ location: l }: { location: LocationRating }) {
  const provider = providerName(l.providerCode);
  const name = l.name ?? 'Unnamed location';
  if (!l.hasVoiceOfMerchant) {
    return (
      <li>
        <strong>{name}</strong>{' '}
        <span className="muted">Not verified at {provider}{l.voiceOfMerchantReason ? ` (${l.voiceOfMerchantReason})` : ''}: no rating</span>
      </li>
    );
  }
  if (l.fetchedAt == null || (l.averageRating == null && l.totalReviewCount == null)) {
    return (
      <li>
        <strong>{name}</strong> <span className="muted">No rating from {provider} yet</span>
      </li>
    );
  }
  const count = l.totalReviewCount;
  return (
    <li>
      <strong>{name}</strong>{' '}
      <span className="rating-figure">★ {l.averageRating == null ? '—' : l.averageRating.toFixed(1)}</span>{' '}
      <span className="rating-figure">{count == null ? '—' : count.toLocaleString()} {count === 1 ? 'review' : 'reviews'}</span>{' '}
      <span className="muted small" title={formatDate(l.fetchedAt)}>on {provider} · updated {formatRelative(l.fetchedAt)}</span>
    </li>
  );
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
  if (body.status === 'SUCCEEDED' || body.status === 'CANCELLED') {
    return success;
  }
  if (body.status === 'RETRYING') {
    return `Temporary failure: ${body.message ?? 'error'}. Retrying ${formatRelative(body.publication?.nextAttemptAt)} with the same request.`;
  }
  if (body.status === 'FAILED') return `Failed: ${body.message ?? 'error'}`;
  return body.message ?? `Request failed (HTTP ${code}).`;
}

/** True when [text] would be lost: something typed that is not the review's current reply. */
function isUnsent(text: string | undefined, currentReply: string | null | undefined): boolean {
  const typed = text?.trim() ?? '';
  return typed !== '' && typed !== (currentReply ?? '').trim();
}

export function RepliesCard({ refreshKey, onChange, onUnsentChange }: {
  refreshKey: number;
  onChange: () => Promise<void>;
  /** Told whenever unsent text appears or disappears, so the screen can ask before switching tabs. */
  onUnsentChange?: (unsent: boolean) => void;
}) {
  const [filter, setFilter] = useState<ReplyFilter>('ALL');
  const [replies, setReplies] = useState<Replies | null>(null);
  const [loadError, setLoadError] = useState<string | null>(null);
  // Text being edited, per review; it survives the page's auto-refresh.
  const [editing, setEditing] = useState<Record<string, string>>({});
  const [busy, setBusy] = useState<string | null>(null);
  const [messages, setMessages] = useState<Record<string, string>>({});

  // Only the newest request fills the list: after a quick change of filter, an older answer may arrive last.
  const newest = useRef(0);
  const reload = useCallback(async () => {
    const request = ++newest.current;
    try {
      const res = await apiFetch(`${REPLIES_URL}?filter=${filter}`);
      if (!res.ok && res.status !== 404) throw new Error(`HTTP ${res.status}`);
      const answer = res.ok ? ((await res.json()) as Replies) : null;
      if (request !== newest.current) return;
      setReplies(answer);
      setLoadError(null);
    } catch (e) {
      if (request === newest.current) setLoadError(e instanceof Error ? e.message : String(e));
    }
  }, [filter]);

  useEffect(() => {
    void reload();
  }, [reload, refreshKey]);

  const liveReplies = new Map((replies?.reviews ?? []).map((v) => [v.review.reviewId, v.review.reply?.removedAt ? null : v.review.reply?.body]));
  const unsent = Object.entries(editing).some(([reviewId, text]) => isUnsent(text, liveReplies.get(reviewId)));

  // ADR 0007: the browser asks before the page is closed or reloaded while a reply is unsent.
  useEffect(() => {
    onUnsentChange?.(unsent);
    if (!unsent) return;
    const warn = (e: BeforeUnloadEvent) => {
      e.preventDefault();
      e.returnValue = '';
    };
    window.addEventListener('beforeunload', warn);
    return () => window.removeEventListener('beforeunload', warn);
  }, [unsent, onUnsentChange]);
  useEffect(() => () => onUnsentChange?.(false), [onUnsentChange]);

  async function send(key: string, reviewId: string, method: string, url: string, body: unknown, success: string, keepEditor = false) {
    setBusy(key);
    setMessages((m) => ({ ...m, [reviewId]: '' }));
    let message: string;
    try {
      const res = await apiFetch(url, {
        method,
        headers: { 'Content-Type': 'application/json' },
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
      {replies.locations.length > 0 && (
        <ul className="location-ratings" aria-label="Rating and review count per location">
          {replies.locations.map((l) => <LocationRatingLine key={l.locationId} location={l} />)}
        </ul>
      )}
      <div className="replies-head">
        <div className="connection-actions">
          <span className={`pill pill-${replies.publishMode === 'fake-only' ? 'warn' : 'bad'}`}>publishing: {replies.publishMode}</span>
          <span className="muted small">
            {c.unanswered} unanswered · {c.inFlight} in progress ·{' '}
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
        A reply is published when you press Publish next to its text; that press is the approval, and the text sent is
        exactly the text in the box. Delete reply asks first. Every action is recorded in the audit log (as “anonymous (no login)” until login exists). No login yet: these screens
        are off in production.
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
  const [error, setError] = useState<string | null>(null);
  const r: ReplyRow = view.review;
  const publication = r.latestPublication;
  const inFlight = publication != null && (publication.status === 'QUEUED' || publication.status === 'IN_PROGRESS');
  const liveReply = r.reply != null && r.reply.removedAt == null && r.replyStatus === 'ANSWERED' ? r.reply : null;
  // An unanswered review always shows its box; an answered one opens it on request.
  const editorOpen = text !== undefined || liveReply == null;
  const current = text ?? '';
  const bytes = byteLength(current);
  const tooLong = bytes > maxBytes;
  const disabled = busy !== null;
  const publishing = busy === `publish-${r.reviewId}`;
  const where = `${r.providerName}${r.locationName ? ` (${r.locationName})` : ''}`;

  // One press publishes (ADR 0007). Only the button publishes; Enter in the box is a new line.
  const publish = () => {
    if (current.trim() === '') {
      setError('Write a reply first.');
      return;
    }
    if (tooLong) {
      setError(`The reply is ${bytes} bytes of UTF-8; at most ${maxBytes} are allowed. Shorten it first.`);
      return;
    }
    return send(`publish-${r.reviewId}`, r.reviewId, 'POST', `${REPLIES_URL}/reviews/${r.reviewId}/publish`, { text: current },
      `Published to ${where}.`);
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

      {editorOpen && (
        <div className="draft">
          {liveReply && <div className="small"><strong>New reply</strong> <span className="muted">· replaces the current one</span></div>}
          <textarea
            value={current}
            rows={3}
            disabled={inFlight || publishing}
            aria-label="Reply text"
            placeholder="Write your reply"
            onChange={(e) => {
              setError(null);
              onEdit(e.target.value);
            }}
          />
          <div className="draft-actions">
            <span className={`small ${tooLong ? 'error-text' : 'muted'}`}>{bytes} / {maxBytes} bytes</span>
            <button type="button" disabled={disabled || inFlight || view.publishBlockedReason != null}
              title={view.publishBlockedReason ?? (inFlight ? 'Another reply action for this review is in progress' : undefined)}
              onClick={() => void publish()}>
              {publishing ? 'Publishing…' : 'Publish'}
            </button>
            {liveReply && (
              <button type="button" className="button-secondary" disabled={disabled} onClick={() => {
                setError(null);
                onCancelEdit();
              }}>Cancel</button>
            )}
          </div>
          {error && <p className="small error-text" role="alert">{error}</p>}
        </div>
      )}
      {(liveReply && !editorOpen) || view.canDeleteReply ? (
        <div className="draft-actions">
          {liveReply && !editorOpen && (
            <button type="button" className="button-secondary" disabled={disabled || inFlight}
              onClick={() => onEdit(liveReply.body ?? '')}>
              Write a new reply
            </button>
          )}
          {view.canDeleteReply && (
            <button type="button" className="button-danger" disabled={disabled || inFlight || view.publishBlockedReason != null}
              title={view.publishBlockedReason ?? undefined} onClick={() => void deleteReply()}>
              {busy === `delete-${r.reviewId}` ? 'Deleting…' : 'Delete reply…'}
            </button>
          )}
        </div>
      ) : null}

      {view.publishBlockedReason && (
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
