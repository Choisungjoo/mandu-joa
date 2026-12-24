import { Button } from '@mantine/core';
import { IconAlertTriangle, IconArrowRight, IconPlugConnected } from '@tabler/icons-react';
import { useMemo } from 'react';
import { Link } from 'react-router';
import { health, type Health } from '../data/health';
import { useLoaded } from '../data/useLoaded';
import { useReviews } from '../data/useReviews';
import { providerName } from '../labels';
import type { Connections, ReviewReplyView } from '../types';
import { Empty, Go, LoadError, Page, PlatformIcon, ReviewRow, Waiting } from '../ui/bits';
import { StoreTabs, useStore } from '../ui/StoreTabs';

// Overview (ADR 0010, amendments 2026-12-23 and 2026-12-24): what to answer first, the latest
// reviews, and one line on the connections. Every row opens where the work is done. The small trend
// chart comes with the statistics; until then there is no chart rather than an invented one.

const ROWS = 3;
const NO_LOCATIONS: never[] = [];

/** Replies that failed first, then low ratings, then the rest. */
const urgency = (v: ReviewReplyView) => (v.state !== 'WAITING' ? 0 : (v.review.starRating ?? 5) <= 2 ? 1 : 2);

export function OverviewPage() {
  const { reviews, error } = useReviews();
  const connections = useLoaded<Connections>('/api/sync/connections');
  const locations = reviews?.locations ?? NO_LOCATIONS;
  const [store, setStore] = useStore(locations);

  const { waiting, first, latest, problems } = useMemo(() => {
    const known = new Set(locations.map((l) => l.locationId));
    const all = (reviews?.items ?? []).filter((v) => known.has(v.review.locationId));
    const mine = all.filter((v) => !store || v.review.locationId === store);
    const needs = mine.filter((v) => v.needsReply);
    const top = [...needs].sort((a, b) => urgency(a) - urgency(b)).slice(0, ROWS);
    return {
      waiting: new Set(all.filter((v) => v.needsReply).map((v) => v.review.locationId)),
      first: top,
      latest: mine.filter((v) => !top.includes(v)).slice(0, ROWS),
      problems: needs.filter((v) => v.state !== 'WAITING').length,
    };
  }, [reviews, locations, store]);

  const line = connections.data ? health(connections.data[0]) : null;
  const query = store ? `?store=${store}` : '';
  const to = (v: ReviewReplyView) => `/app/inbox/${v.review.reviewId}${query}`;
  const chosen = locations.find((l) => l.locationId === store);

  if (!reviews) return <Page title="Overview"><Waiting error={error} /></Page>;

  if (locations.length === 0) {
    return (
      <Page title="Overview">
        <LoadError error={error ?? connections.error} />
        {line && line.providers.length > 0 ? (
          <Empty title="No stores yet">
            <p>The stores of your account appear here after the first check.</p>
            <HealthLine line={line} />
          </Empty>
        ) : (
          <Empty title="Connect your first platform">
            <p>Your stores, their ratings and their reviews appear here.</p>
            <Button component={Link} to="/app/connections">Open connections</Button>
          </Empty>
        )}
      </Page>
    );
  }

  return (
    <Page title="Overview" className="home" firstTab={!store || locations[0].locationId === store && locations.length === 1}
          top={<StoreTabs title="Overview" locations={locations} short={reviews.short} store={store} onStore={setStore} waiting={waiting} />}>
      <section className="hb first">
        <header><h2>Answer these first</h2></header>
        <LoadError error={error ?? connections.error} />
        {problems > 0 && (
          <Link className="trouble" to={`/app/inbox?show=problems${store ? `&store=${store}` : ''}`}>
            <IconAlertTriangle size={18} aria-hidden="true" />
            <span><b>{problems}</b> {problems === 1 ? 'reply needs' : 'replies need'} another try</span>
            <IconArrowRight size={18} aria-hidden="true" />
          </Link>
        )}
        {line?.problem && <HealthLine line={line} />}
        {first.length > 0
          ? <ul className="rows">{first.map((v) => <li key={v.review.reviewId}><ReviewRow view={v} store={reviews.short.get(v.review.locationId)} to={to(v)} /></li>)}</ul>
          : chosen && !chosen.hasVoiceOfMerchant
            ? <Empty title="No reviews yet"><p>{providerName(chosen.providerCode)} has not verified this store, so its reviews cannot be read.</p></Empty>
            : <Empty title="Nothing waits for a reply" />}
        <footer><Go to={`/app/inbox${query}`}>Open the inbox</Go></footer>
      </section>
      <div className="hside">
        <section className="hb">
          <header><h2>Latest</h2></header>
          {latest.length > 0
            ? <ul className="rows">{latest.map((v) => <li key={v.review.reviewId}><ReviewRow view={v} store={reviews.short.get(v.review.locationId)} to={to(v)} /></li>)}</ul>
            : <p className="quiet">No other reviews.</p>}
        </section>
        {line && !line.problem && <HealthLine line={line} />}
      </div>
    </Page>
  );
}

function HealthLine({ line }: { line: Health }) {
  const to = `/app/connections${line.accountId ? `/${line.accountId}` : ''}`;
  if (line.problem) {
    return (
      <Link className="trouble soft-warn" to={to}>
        <IconPlugConnected size={18} aria-hidden="true" />
        <span>{line.strong && <b>{line.strong}</b>}{line.text}</span>
        <IconArrowRight size={18} aria-hidden="true" />
      </Link>
    );
  }
  return (
    <Link className="linked" to={to}>
      {line.providers.length > 0 && (
        <span className="lk" role="img" aria-label={line.providers.map(providerName).join(', ')}>
          {line.providers.map((p) => <PlatformIcon key={p} code={p} size={16} />)}
        </span>
      )}
      <span>{line.text}</span>
    </Link>
  );
}
