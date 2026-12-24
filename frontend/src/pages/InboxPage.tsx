import { Button } from '@mantine/core';
import { IconChevronDown, IconFilter, IconX } from '@tabler/icons-react';
import { useCallback, useEffect, useMemo, useState } from 'react';
import { useBlocker, useNavigate, useParams, useSearchParams } from 'react-router';
import { filterWords, isFiltered, noFilters, passes, shown, SHOWS, type Filters, type Show } from '../data/filters';
import { useReviews } from '../data/useReviews';
import { providerName } from '../labels';
import { useDesktop } from '../shell/useDesktop';
import { Empty, Go, LoadError, Page, ReviewRow, Waiting } from '../ui/bits';
import { StoreTabs, useStore } from '../ui/StoreTabs';
import { FilterDialog } from './inbox/FilterDialog';
import { isUnsent, Thread } from './inbox/Thread';

// Inbox (ADR 0010, amendments 2026-12-23 and 2026-12-24): the store tabs, the list and the
// conversation. Text that is not published lives on this page only, so leaving with some asks first;
// it survives refreshes and moving between conversations.

const NO_LOCATIONS: never[] = [];

export function InboxPage() {
  const { id } = useParams();
  const navigate = useNavigate();
  const desktop = useDesktop();
  const [params, setParams] = useSearchParams();
  const { reviews, error, reload } = useReviews();
  const locations = reviews?.locations ?? NO_LOCATIONS;
  const [store, setStore] = useStore(locations);
  const [platform, setPlatform] = useState('');
  const [filters, setFilters] = useState<Filters>(noFilters);
  const [filtering, setFiltering] = useState(false);
  const [texts, setTexts] = useState<Record<string, string>>({});

  const asked = params.get('show');
  const show: Show = asked === 'all' || asked === 'problems' ? asked : 'todo';
  const search = params.size > 0 ? `?${params}` : '';

  const setText = useCallback((reviewId: string, text: string | undefined) => setTexts((all) => {
    const next = { ...all };
    if (text === undefined) delete next[reviewId]; else next[reviewId] = text;
    return next;
  }), []);

  const items = useMemo(() => reviews?.items ?? [], [reviews]);
  const scoped = useMemo(() => items.filter((v) => (!store || v.review.locationId === store) && (!platform || v.review.providerCode === platform)), [items, store, platform]);
  const rows = scoped.filter((v) => shown(v, show) && passes(v, filters));
  const waiting = useMemo(() => {
    const known = new Set(locations.map((l) => l.locationId));
    return new Set(items.filter((v) => v.needsReply && known.has(v.review.locationId)).map((v) => v.review.locationId));
  }, [items, locations]);

  // A desktop always shows a conversation beside the list; a phone shows one or the other.
  const current = id ? items.find((v) => v.review.reviewId === id) : desktop ? rows[0] : undefined;
  const todo = scoped.filter((v) => v.needsReply);
  // After the last one, on to the first that still waits.
  const next = todo[current ? todo.indexOf(current) + 1 : 0] ?? todo[0];

  const unsent = items.some((v) => isUnsent(texts[v.review.reviewId], v));
  useEffect(() => {
    if (!unsent) return;
    const warn = (e: BeforeUnloadEvent) => { e.preventDefault(); e.returnValue = ''; };
    window.addEventListener('beforeunload', warn);
    return () => window.removeEventListener('beforeunload', warn);
  }, [unsent]);
  useBlocker(({ nextLocation }) => unsent && !/^\/app\/inbox(\/|$)/.test(nextLocation.pathname)
    && !window.confirm("You have a reply that isn't published. Leave and discard it?"));

  const setShow = (value: Show) => {
    const p = new URLSearchParams(params);
    if (value === 'todo') p.delete('show'); else p.set('show', value);
    if (id) navigate({ pathname: '/app/inbox', search: p.toString() }, { replace: true });
    else setParams(p, { replace: true });
  };
  const chooseStore = (value: string) => {
    if (!id) { setStore(value); return; }
    const p = new URLSearchParams(params);
    if (value) p.set('store', value); else p.delete('store');
    navigate({ pathname: '/app/inbox', search: p.toString() }, { replace: true });
  };
  const clear = () => { setFilters(noFilters()); setPlatform(''); };

  if (!reviews) return <Page title="Inbox"><Waiting error={error} /></Page>;

  const narrowed = isFiltered(filters) || platform !== '';
  const platforms = [...new Set([...locations.map((l) => l.providerCode), ...items.map((v) => v.review.providerCode)])];
  const scope = (
    <>
      {platforms.length > 1 && (
        <label className="pick">
          <span>{platform ? providerName(platform) : 'All platforms'}</span><IconChevronDown size={17} aria-hidden="true" />
          <select aria-label="Platform" value={platform} onChange={(e) => setPlatform(e.currentTarget.value)}>
            <option value="">All platforms</option>
            {platforms.map((p) => <option key={p} value={p}>{providerName(p)}</option>)}
          </select>
        </label>
      )}
      <button type="button" className="pick" aria-haspopup="dialog" onClick={() => setFiltering(true)}>
        <span>Filter</span>{isFiltered(filters) && <i className="fon" role="img" aria-label="on" />}<IconFilter size={17} aria-hidden="true" />
      </button>
    </>
  );

  return (
    <Page title="Inbox" className="desk" open={!!id} firstTab={!store}
          top={<StoreTabs title="Inbox" locations={locations} short={reviews.short} store={store} onStore={chooseStore} waiting={waiting} scope={scope} />}>
      <section className="list" aria-label="Reviews">
        <div className="segs" role="group" aria-label="Show">
          {SHOWS.map(([value, text]) => <button key={value} type="button" aria-pressed={show === value} onClick={() => setShow(value)}>{text}</button>)}
        </div>
        <LoadError error={error} />
        {isFiltered(filters) && (
          <p className="only">
            {filterWords(filters).map(({ key, text }) => (
              <button key={key} type="button" aria-label={`Remove ${text}`} onClick={() => setFilters((f) => ({ ...f, [key]: noFilters()[key] }))}>
                {text}<IconX size={16} aria-hidden="true" />
              </button>
            ))}
          </p>
        )}
        <ul className="rows">
          {rows.map((v) => (
            <li key={v.review.reviewId}>
              <ReviewRow view={v} store={reviews.short.get(v.review.locationId)} to={`/app/inbox/${v.review.reviewId}${search}`} current={desktop && v === current} />
            </li>
          ))}
          {rows.length === 0 && (
            <li>
              {narrowed
                ? <Empty title="No reviews match">{reviews.older && <p>Only the newest reviews are searched.</p>}<Button variant="outline" onClick={clear}>Clear filters</Button></Empty>
                : <Empty title={show === 'all' ? 'No reviews yet' : show === 'problems' ? 'No problems' : 'Nothing waits for a reply'}>
                    {reviews.older && store && <p>Only the newest reviews of all stores are loaded.</p>}
                  </Empty>}
            </li>
          )}
          {rows.length > 0 && reviews.older && <li className="more-rows">Only the newest reviews are shown here.</li>}
        </ul>
      </section>
      <section className="detail" aria-label="Conversation">
        {current ? (
          <Thread
            key={current.review.reviewId}
            view={current}
            location={locations.find((l) => l.locationId === current.review.locationId)}
            short={reviews.short.get(current.review.locationId)}
            maxBytes={reviews.maxReplyBytes}
            testMode={reviews.testMode}
            text={texts[current.review.reviewId]}
            onText={(text) => {
              setText(current.review.reviewId, text);
              // From here on the conversation stays open, also when it leaves the list.
              if (!id) navigate(`/app/inbox/${current.review.reviewId}${search}`, { replace: true });
            }}
            back={`/app/inbox${search}`}
            next={next && next !== current ? { view: next, to: `/app/inbox/${next.review.reviewId}${search}` } : undefined}
            waits={todo.length > 0}
            onChanged={reload}
          />
        ) : id ? (
          <Empty title="This review is not loaded"><p>It may be older than the reviews shown here.</p><Go to={`/app/inbox${search}`}>Back to the inbox</Go></Empty>
        ) : <Empty title="Nothing to show" />}
      </section>
      <FilterDialog opened={filtering} onClose={() => setFiltering(false)} filters={filters} onChange={setFilters} />
    </Page>
  );
}
