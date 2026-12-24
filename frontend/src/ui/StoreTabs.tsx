import type { ReactNode } from 'react';
import { useSearchParams } from 'react-router';
import { formatNumber } from '../format';
import { providerName } from '../labels';
import type { LocationRating } from '../types';
import { group, Stars, Tile } from './bits';

// The stores' star ratings are the tabs of the Overview and the Inbox: everything under them follows
// the chosen store. Each figure is the platform's own, per location (ADR 0008); nothing is added up.

export const storeName = (l: LocationRating) => l.name ?? 'Unnamed store';

/** The chosen store, kept in the address so links and reloads keep it. Unknown stores count as none. */
export function useStore(locations: LocationRating[]): [string, (id: string) => void] {
  const [params, setParams] = useSearchParams();
  const asked = params.get('store') ?? '';
  const store = locations.some((l) => l.locationId === asked) ? asked : '';
  return [store, (id) => setParams((p) => { if (id) p.set('store', id); else p.delete('store'); return p; }, { replace: true })];
}

/** What a location has instead of a rating. */
export const noRating = (l: LocationRating) => (l.hasVoiceOfMerchant ? 'No rating yet' : 'Not verified yet');

const rated = (l: LocationRating) => (l.hasVoiceOfMerchant && l.fetchedAt ? l.averageRating : null);
const DOT = <span className="dot" data-tone="ANSWER" role="img" aria-label="Needs a reply" />;

export function StoreTabs({ title, locations, short, store, onStore, waiting, scope }: {
  title: string;
  locations: LocationRating[];
  short: Map<string, string>;
  store: string;
  onStore: (id: string) => void;
  /** Stores with something to answer: only a dot, reviews are not counted (ADR 0012 §5). */
  waiting: Set<string>;
  scope?: ReactNode;
}) {
  const several = locations.length > 1;
  return (
    <div className="top">
      <h1 className="ptitle">{title}</h1>
      {locations.length > 0 && (
        <div className="tabs" role="group" aria-label="Store" data-many={locations.length > 5 || undefined}>
          {several && (
            <button type="button" className="tab every" aria-pressed={!store} onClick={() => onStore('')}>
              <span className="tn"><span>All stores</span>{waiting.size > 0 && DOT}</span>
              <span className="tile none">All</span>
              <span className="set" aria-hidden="true">{locations.slice(0, 5).map((l) => <Tile key={l.locationId} stars={rated(l)} average />)}</span>
              <small>{locations.length} stores</small>
            </button>
          )}
          {locations.map((l) => {
            const rating = rated(l);
            return (
              <button key={l.locationId} type="button" className="tab" title={storeName(l)} aria-pressed={!several || store === l.locationId}
                      onClick={() => onStore(l.locationId === store ? '' : l.locationId)}>
                <span className="tn"><span>{short.get(l.locationId)}</span>{waiting.has(l.locationId) && DOT}</span>
                <Tile stars={rating} average />
                <span className="tr"><b className={`rn ${group(rating)}`}>{rating == null ? '–' : rating.toFixed(1)}</b>{rating != null && <Stars value={rating} />}</span>
                <small>{rating == null ? noRating(l) : `${formatNumber(l.totalReviewCount)} on ${providerName(l.providerCode)}`}</small>
              </button>
            );
          })}
        </div>
      )}
      {scope && <div className="scope">{scope}</div>}
    </div>
  );
}
