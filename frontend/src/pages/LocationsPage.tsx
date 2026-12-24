import { Button } from '@mantine/core';
import { Link } from 'react-router';
import { formatDate, formatNumber, formatRelative } from '../format';
import { providerName } from '../labels';
import { useLoaded } from '../data/useLoaded';
import type { Replies } from '../types';
import { Empty, group, LoadError, Page, PlatformIcon, Stars, Waiting } from '../ui/bits';
import { noRating, storeName } from '../ui/StoreTabs';

// Locations (ADR 0010, amendment 2026-12-23): each store's rating as its platform sends it. The same
// shop at two platforms is two rows until linking is decided; the managed switch comes with Stage 4.
export function LocationsPage() {
  const { data, error } = useLoaded<Replies>('/api/replies');
  if (!data) return <Page title="Locations"><Waiting error={error} /></Page>;
  const locations = data[0].locations;
  return (
    <Page title="Locations" className="places">
      <LoadError error={error} />
      {locations.length === 0 ? (
        <Empty title="No stores yet">
          <p>Your stores appear here after an account is connected and checked.</p>
          <Button component={Link} to="/app/connections" variant="outline">Open connections</Button>
        </Empty>
      ) : (
        <>
          <ul className="shops">
            {locations.map((l) => {
              const rating = l.hasVoiceOfMerchant && l.fetchedAt ? l.averageRating : null;
              return (
                <li key={l.locationId}>
                  <div className="pn1">
                    <h2>{storeName(l)}</h2>
                    <p title={formatDate(l.fetchedAt)}>
                      {!l.hasVoiceOfMerchant ? `Waiting for ${providerName(l.providerCode)} to verify it` : l.fetchedAt ? `Updated ${formatRelative(l.fetchedAt)}` : 'Not checked yet'}
                    </p>
                  </div>
                  <div className="rc">
                    <span className="rp"><PlatformIcon code={l.providerCode} size={15} />{providerName(l.providerCode)}</span>
                    <b className={`rn ${group(rating)}`}>{rating == null ? '–' : rating.toFixed(1)}</b>
                    {rating == null ? <small>{noRating(l)}</small> : <span><Stars value={rating} /><small>{formatNumber(l.totalReviewCount)} {l.totalReviewCount === 1 ? 'review' : 'reviews'}</small></span>}
                  </div>
                </li>
              );
            })}
          </ul>
          <p className="note">Ratings and review counts are the platforms’ own figures.</p>
        </>
      )}
    </Page>
  );
}
