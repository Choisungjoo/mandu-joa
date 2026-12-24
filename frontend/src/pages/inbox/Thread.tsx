import { Button } from '@mantine/core';
import { IconAlertTriangle, IconArrowLeft, IconArrowRight, IconPencil, IconTrash } from '@tabler/icons-react';
import { useState } from 'react';
import { Link } from 'react-router';
import { send } from '../../api';
import { formatDate, formatNumber, formatRelative } from '../../format';
import { words } from '../../labels';
import { useDesktop } from '../../shell/useDesktop';
import type { LocationRating, ReviewReplyView } from '../../types';
import { Dialog, group, PlatformIcon, reviewer, reviewText, Stars, StateTag, Tile } from '../../ui/bits';

// One review with its reply. A reply goes out only after the person confirms the exact text in a
// dialog (ADR 0011); deleting asks as well. Enter in the box is only a new line.

const encoder = new TextEncoder();
const byteLength = (text: string) => encoder.encode(text.trim()).length;

const liveReply = (v: ReviewReplyView) =>
  (v.review.reply && !v.review.reply.removedAt && v.review.replyStatus === 'ANSWERED' ? v.review.reply : null);

/** The text of a reply that was not sent, kept on the server with the failed publication. */
const failedText = (v: ReviewReplyView) =>
  (v.state === 'NOT_SENT' && v.review.latestPublication?.kind === 'PUBLISH' ? v.review.latestPublication.publishedBody ?? '' : '');

/** True when leaving would lose something: typed text that is neither the current reply nor kept on the server. */
export function isUnsent(text: string | undefined, v: ReviewReplyView): boolean {
  const typed = text?.trim() ?? '';
  return typed !== '' && typed !== (liveReply(v)?.body ?? '').trim() && typed !== failedText(v).trim();
}

export function Thread({ view, location, short, maxBytes, testMode, text, onText, back, next, waits, onChanged }: {
  view: ReviewReplyView;
  /** The review's store, unless it is no longer active. */
  location?: LocationRating;
  short?: string;
  maxBytes: number;
  testMode: boolean;
  /** What the person typed; undefined when nothing was. */
  text: string | undefined;
  onText: (text: string | undefined) => void;
  back: string;
  next?: { view: ReviewReplyView; to: string };
  /** Something in this list still needs a reply. */
  waits: boolean;
  onChanged: () => Promise<void>;
}) {
  const desktop = useDesktop();
  const [asking, setAsking] = useState<'publish' | 'delete' | null>(null);
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState<{ ok: boolean; text: string } | null>(null);

  const r = view.review;
  const store = r.locationName ?? 'the store';
  const reply = liveReply(view);
  const last = r.latestPublication;
  const deleting = last?.kind === 'DELETE';
  const publishing = view.state === 'PUBLISHING';
  const blocked = view.publishBlockedReason;
  const kept = failedText(view);
  const written = text ?? kept;
  // A review without a reply shows the box at once; one with a reply opens it on request.
  const writing = !publishing && (!blocked || text !== undefined) && (text !== undefined || !reply || kept !== '');
  const bytes = byteLength(written);
  const tooLong = bytes > maxBytes;
  const cannot = written.trim() === '' || tooLong || !!blocked || busy;

  async function run(url: string, done: string, clear: boolean) {
    setAsking(null);
    setBusy(true);
    setMessage(null);
    const res = await send('POST', url, clear ? { text: written } : undefined);
    const status = res.body.status;
    if (status === 'RETRYING') setMessage({ ok: false, text: `${r.providerName} did not answer. The app tries again by itself.` });
    else if (res.ok) setMessage({ ok: true, text: done });
    else setMessage({ ok: false, text: res.error ?? (typeof res.body.message === 'string' ? res.body.message : `The app answered HTTP ${res.status}`) });
    if (res.ok && clear) onText(undefined);
    await onChanged();
    setBusy(false);
  }
  const publish = () => run(`/api/replies/reviews/${r.reviewId}/publish`, `Published to ${r.providerName}.`, true);
  const remove = () => run(`/api/replies/reviews/${r.reviewId}/delete-reply`, 'Reply deleted.', false);
  const stop = () => last && run(`/api/replies/publications/${last.id}/cancel`, 'The app will not try again.', false);

  const composer = writing && (
    <div className="composer">
      <textarea
        value={written} rows={2} disabled={busy} aria-label={`Reply to ${reviewer(view)}`}
        placeholder={`Reply to ${reviewer(view).split(' ')[0]} as ${store}`}
        onChange={(e) => { setMessage(null); onText(e.currentTarget.value); }}
      />
      <div className="cbar">
        <span className={tooLong ? 'bad' : undefined} role="status">
          {tooLong ? `Too long: ${formatNumber(bytes)} of ${formatNumber(maxBytes)} bytes`
            : isUnsent(text, view) ? 'Not saved until you publish' : kept ? 'Your text is still here' : ''}
        </span>
        {(reply || text !== undefined) && <button type="button" className="mini" disabled={busy} onClick={() => onText(undefined)}>{reply ? 'Cancel' : 'Undo'}</button>}
        <Button loading={busy} disabled={cannot} onClick={() => setAsking('publish')}>{kept && view.state === 'NOT_SENT' ? 'Try again' : 'Publish'}</Button>
      </div>
    </div>
  );
  const attempts = last ? `${last.attemptCount} ${last.attemptCount === 1 ? 'try' : 'tries'}` : '';
  const initial = (short ?? store).charAt(0).toUpperCase();

  return (
    <article className="thread">
      <p className="src">
        <Link className="back" to={back} aria-label="Back to the list"><IconArrowLeft size={25} /></Link>
        <PlatformIcon code={r.providerCode} />
        <span>{r.providerName} review, <b>{store}</b></span>
      </p>
      {location?.averageRating != null && (
        <Link className="glance" to="/app/locations">
          <b className={`rn ${group(location.averageRating)}`}>{location.averageRating.toFixed(1)}</b><Stars value={location.averageRating} />
          <span className="gw">{formatNumber(location.totalReviewCount)} reviews on {r.providerName}</span><IconArrowRight size={17} aria-hidden="true" />
        </Link>
      )}
      <div className="scroll">
        <div className="tree">
          <div className="c rev">
            <div className="rail"><Tile stars={r.starRating} />{(reply || composer || publishing) && <i />}</div>
            <div className="body">
              <h2 className="by"><b>{reviewer(view)}</b><time title={formatDate(r.reviewUpdatedAt ?? r.reviewCreatedAt)}>{formatRelative(r.reviewUpdatedAt ?? r.reviewCreatedAt)}</time></h2>
              <p className={r.comment && !r.contentPurged ? 'say' : 'say none'}>{reviewText(view)}</p>
              {r.reply?.removedAt && <p className="aside">The earlier reply was removed {formatRelative(r.reply.removedAt)}.</p>}
              {view.state === 'NOT_SENT' && (
                <Note title={deleting ? 'The reply was not deleted.' : 'Your reply was not sent.'}>
                  {last?.lastErrorMessage ?? `${r.providerName} did not take it`} ({attempts}).
                </Note>
              )}
              {publishing && last && last.attemptCount > 0 && last.status === 'QUEUED' && (
                <Note title={deleting ? 'Not deleted yet.' : 'Not sent yet.'}>
                  {last.lastErrorMessage ?? `${r.providerName} did not answer`} ({attempts}). Next try {formatRelative(last.nextAttemptAt)}.
                  <button type="button" className="mini" disabled={busy} onClick={() => void stop()}>Stop trying</button>
                </Note>
              )}
            </div>
            {(reply || publishing || (composer && desktop)) && (
              <div className="kids">
                {publishing && !deleting && (
                  <div className="c mine">
                    <div className="rail"><span className="av shop" aria-hidden="true">{initial}</span></div>
                    <div className="body"><p className="by"><b>{store}</b><StateTag view={view} /></p><p className="say">{last?.publishedBody}</p></div>
                  </div>
                )}
                {reply && (
                  <div className="c mine">
                    <div className="rail"><span className="av shop" aria-hidden="true">{initial}</span></div>
                    <div className="body">
                      <p className="by">
                        <b>{store}</b><time title={formatDate(reply.at)}>{formatRelative(reply.at)}</time>
                        {view.state !== 'NOT_SENT' && (!publishing || deleting) && <StateTag view={view} />}
                        {reply.moderationState === 'PENDING' && <span className="tag warn">Being checked by {r.providerName}</span>}
                      </p>
                      <p className={reply.body ? 'say' : 'say none'}>{reply.body ?? 'The text is no longer kept here.'}</p>
                      {view.state === 'NOT_ACCEPTED' && (
                        <Note title={`${r.providerName} did not accept this reply.`}>
                          {reply.policyViolation ? `Reason: ${words(reply.policyViolation)}. ` : ''}Change the text and publish it again.
                        </Note>
                      )}
                      {!publishing && !blocked && (
                        <div className="acts">
                          {!writing && <button type="button" className="mini" disabled={busy} onClick={() => onText(reply.body ?? '')}><IconPencil size={18} aria-hidden="true" />Write a new reply</button>}
                          {view.canDeleteReply && <button type="button" className="mini" disabled={busy} onClick={() => setAsking('delete')}><IconTrash size={18} aria-hidden="true" />Delete</button>}
                        </div>
                      )}
                    </div>
                  </div>
                )}
                {composer && desktop && (
                  <div className="c write">
                    <div className="rail"><span className="av shop" aria-hidden="true">{initial}</span></div>
                    <div className="body">{composer}</div>
                  </div>
                )}
              </div>
            )}
          </div>
          {blocked && <p className="aside">Replies cannot be published here: {blocked}</p>}
          {message && <p className={message.ok ? 'said' : 'said bad'} role="status">{message.text}</p>}
        </div>
      </div>
      {composer && !desktop && <div className="dock">{composer}</div>}
      {(desktop || !composer) && (
        <footer className="pager">
          <span>{view.needsReply ? 'Needs a reply' : waits ? 'Others still need a reply' : 'Nothing else waits for a reply'}</span>
          {next && (
            <Button component={Link} to={next.to} variant={view.needsReply ? 'outline' : 'filled'} rightSection={<IconArrowRight size={19} />}>
              Next: {reviewer(next.view)}
            </Button>
          )}
        </footer>
      )}

      <Dialog opened={asking !== null} onClose={() => setAsking(null)} title={asking === 'delete' ? 'Delete this reply?' : 'Publish this reply?'}>
        <p>{asking === 'delete' ? `${reviewer(view)} will see no answer from ${store}.` : `To ${reviewer(view)} on ${r.providerName}, from ${store}`}</p>
        <div className="quote">{asking === 'delete' ? reply?.body : written.trim()}</div>
        {testMode && <p className="tag warn">Test mode: nothing reaches a real platform</p>}
        <div className="acts">
          <Button variant="outline" onClick={() => setAsking(null)}>{asking === 'delete' ? 'Keep it' : 'Keep editing'}</Button>
          {asking === 'delete'
            ? <Button className="danger" variant="outline" onClick={() => void remove()}>Delete reply</Button>
            : <Button onClick={() => void publish()}>Confirm publish</Button>}
        </div>
      </Dialog>
    </article>
  );
}

function Note({ title, children }: { title: string; children: React.ReactNode }) {
  return <div className="note-box"><IconAlertTriangle size={22} aria-hidden="true" /><div><b>{title}</b>{children}</div></div>;
}
