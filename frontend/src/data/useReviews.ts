import { useMemo } from 'react';
import type { LocationRating, Replies, ReviewReplyView } from '../types';
import { useLoaded } from './useLoaded';

/** The server sends at most this many reviews per list (ReplyService.MAX_REVIEWS). */
const LIST_SIZE = 30;
const LISTS = ['ALL', 'UNANSWERED', 'PROBLEMS'].map((f) => `/api/replies?filter=${f}`).join(' ');

export interface Reviews {
  /** Newest first: the newest of all, the newest that wait for a reply, and those with a problem. */
  items: ReviewReplyView[];
  locations: LocationRating[];
  /** Store names without the words they all start with: "Gangnam" for "Mandu Joa Gangnam". */
  short: Map<string, string>;
  maxReplyBytes: number;
  testMode: boolean;
  /** True when the server may have older reviews than the ones loaded here. */
  older: boolean;
}

export function shortNames(locations: LocationRating[]): Map<string, string> {
  const names = locations.map((l) => (l.name ?? 'Unnamed store').split(' '));
  let same = 0;
  // At least one word of every name stays.
  while (names.length > 1 && names.every((n) => n.length > same + 1 && n[same] === names[0][same])) same++;
  return new Map(locations.map((l, i) => [l.locationId, names[i].slice(same).join(' ')]));
}

export const reviewTime = (v: ReviewReplyView) => v.review.reviewUpdatedAt ?? v.review.reviewCreatedAt;

export function useReviews() {
  const { data, error, reload } = useLoaded<Replies>(LISTS);
  const reviews = useMemo<Reviews | null>(() => {
    if (!data) return null;
    const byId = new Map(data.flatMap((d) => d.reviews).map((v) => [v.review.reviewId, v]));
    const at = (v: ReviewReplyView) => new Date(reviewTime(v) ?? 0).getTime();
    return {
      items: [...byId.values()].sort((a, b) => at(b) - at(a)),
      locations: data[0].locations,
      short: shortNames(data[0].locations),
      maxReplyBytes: data[0].maxReplyBytes,
      testMode: data[0].publishMode === 'fake-only',
      older: data.some((d) => d.reviews.length >= LIST_SIZE),
    };
  }, [data]);
  return { reviews, error, reload };
}
