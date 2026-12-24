import { Alert, Drawer, Loader, Modal } from '@mantine/core';
import { IconArrowRight, IconCheck, IconStarFilled } from '@tabler/icons-react';
import type { CSSProperties, ReactNode } from 'react';
import { Link } from 'react-router';
import { formatShort } from '../format';
import { providerIcon } from '../labels';
import { useDesktop } from '../shell/useDesktop';
import type { ReviewReplyView } from '../types';

// The small pieces every page of the Calm look is made of (ADR 0010, amendment 2026-12-23).

/** The colour of a rating: 4 and up, 3 to 3.9, below 3, or none. */
export const group = (stars: number | null | undefined) => (stars == null ? 'none' : stars >= 4 ? 'hi' : stars >= 3 ? 'mid' : 'lo');

/** A review's stars as a coloured tile with the number, never colour alone. */
export function Tile({ stars, average }: { stars: number | null; average?: boolean }) {
  return (
    <span className={`tile ${group(stars)}`} role="img" aria-label={stars == null ? 'No rating' : `${average ? stars.toFixed(1) : stars} of 5 stars`}>
      {stars == null ? '–' : average ? stars.toFixed(1) : <>{stars}<IconStarFilled size={12} /></>}
    </span>
  );
}

/** Five stars filled up to the value; decoration beside a figure. */
export const Stars = ({ value }: { value: number }) => <span className="stars" style={{ '--v': value } as CSSProperties} aria-hidden="true" />;

export function PlatformIcon({ code, size = 19 }: { code: string; size?: number }) {
  const Icon = providerIcon(code);
  return <Icon size={size} stroke={1.8} aria-hidden="true" />;
}

export function Tag({ tone, children }: { tone: 'warn' | 'bad' | 'ok' | 'done' | 'off'; children: ReactNode }) {
  return <span className={`tag ${tone}`}>{tone === 'done' && <IconCheck size={17} stroke={2.2} aria-hidden="true" />}{children}</span>;
}

/** Where a review stands; nothing for one that simply waits, the page says so already. */
export function StateTag({ view }: { view: ReviewReplyView }) {
  switch (view.state) {
    case 'WAITING': return null;
    case 'PUBLISHING': return <Tag tone="warn">{view.review.latestPublication?.kind === 'DELETE' ? 'Deleting' : 'Publishing'}</Tag>;
    case 'NOT_SENT': return <Tag tone="bad">{view.review.latestPublication?.kind === 'DELETE' ? 'Not deleted' : 'Not sent'}</Tag>;
    case 'NOT_ACCEPTED': return <Tag tone="bad">Not accepted</Tag>;
    case 'PUBLISHED': return <Tag tone="done">Published</Tag>;
    case 'ANSWERED': return <Tag tone="done">Answered</Tag>;
  }
}

export const reviewer = (v: ReviewReplyView) => (v.review.reviewerAnonymous ? 'Anonymous' : v.review.reviewerName ?? 'Unknown reviewer');

/** The review's words, or why there are none. */
export const reviewText = (v: ReviewReplyView) =>
  v.review.contentPurged ? 'The text is no longer kept here.' : v.review.comment ?? 'Stars only, no text.';

/** One review in a list; opens its conversation. */
export function ReviewRow({ view, to, store, current }: { view: ReviewReplyView; to: string; store?: string; current?: boolean }) {
  const r = view.review;
  return (
    <Link to={to} className="row" aria-current={current || undefined} data-quiet={!view.needsReply || undefined}>
      <Tile stars={r.starRating} />
      <span className="rt">
        <span className="l1"><b>{reviewer(view)}</b><time>{formatShort(r.reviewUpdatedAt ?? r.reviewCreatedAt)}</time></span>
        <span className="l2">{reviewText(view)}</span>
        <span className="l3"><span>{[store ?? r.locationName, r.providerName].filter(Boolean).join(', ')}</span><StateTag view={view} /></span>
      </span>
    </Link>
  );
}

export const Go = ({ to, children }: { to: string; children: ReactNode }) => (
  <Link to={to} className="go">{children}<IconArrowRight size={18} aria-hidden="true" /></Link>
);

export function Empty({ title, children }: { title: string; children?: ReactNode }) {
  return <div className="empty"><h2>{title}</h2>{children}</div>;
}

/** The light sheet a page sits on, with the store tabs above it on the pages that have them. */
export function Page({ title, top, className = '', firstTab, open, children }: {
  title: string; top?: ReactNode; className?: string;
  /** The first tab is chosen: the sheet's corner under it is square. */
  firstTab?: boolean;
  /** A detail is open: on a phone it takes the list's place. */
  open?: boolean;
  children: ReactNode;
}) {
  return (
    <div className="view" data-open={open || undefined}>
      {top}
      <div className={`sheet ${className}`} data-whole={!top || undefined} data-first={firstTab || undefined}>
        {!top && !className.includes('desk') && <header className="sh"><h1>{title}</h1></header>}
        {children}
      </div>
    </div>
  );
}

/** Nothing loaded yet: the reason, or a loader. */
export function Waiting({ error }: { error: string | null }) {
  return <div className="empty">{error ? <LoadError error={error} /> : <Loader aria-label="Loading" />}</div>;
}

export const LoadError = ({ error }: { error: string | null }) =>
  (error ? <Alert color="red" className="load-error" title="Could not load the newest state">{error}</Alert> : null);

/** A dialog in the middle of a desktop, a sheet from the bottom of a phone. */
export function Dialog({ opened, onClose, title, children }: { opened: boolean; onClose: () => void; title: string; children: ReactNode }) {
  const desktop = useDesktop();
  const shared = { opened, onClose, title, classNames: { content: 'dialog', header: 'dialog-head', title: 'dialog-title', body: 'dialog-body' }, closeButtonProps: { 'aria-label': 'Close', size: 44 } };
  return desktop
    ? <Modal {...shared} centered size={520}>{children}</Modal>
    : <Drawer {...shared} position="bottom" size="auto">{children}</Drawer>;
}
