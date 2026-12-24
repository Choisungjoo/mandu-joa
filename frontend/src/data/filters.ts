import type { ReviewReplyView } from '../types';
import { reviewTime } from './useReviews';

// The Inbox filters (ADR 0010, amendment 2026-12-24). They work on the reviews already loaded; the
// server filters with paging come with Ticket 5 Stage 3.

export type Show = 'todo' | 'problems' | 'all';
export const SHOWS: [Show, string][] = [['todo', 'Needs reply'], ['problems', 'Problems'], ['all', 'All']];

export type DateChoice = '' | '1' | '7' | '30' | 'pick';
export const DATES: [DateChoice, string][] = [['', 'Any time'], ['1', 'Today'], ['7', 'Last 7 days'], ['30', 'Last 30 days'], ['pick', 'Choose dates']];
export type ReplyChoice = '' | 'no' | 'yes';
export const REPLIES: [ReplyChoice, string][] = [['', 'Any'], ['no', 'Not answered'], ['yes', 'Answered']];

export interface Filters { stars: number[]; date: DateChoice; from: string; to: string; reply: ReplyChoice }

/** A day as the date fields write it, in the person's own time zone. */
const day = (d: Date) => `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
export const daysAgo = (n: number) => { const d = new Date(); d.setDate(d.getDate() - n); return day(d); };
export const noFilters = (): Filters => ({ stars: [], date: '', from: daysAgo(30), to: daysAgo(0), reply: '' });
export const isFiltered = (f: Filters) => f.stars.length > 0 || f.date !== '' || f.reply !== '';

export function shown(v: ReviewReplyView, show: Show): boolean {
  if (show === 'all') return true;
  return show === 'todo' ? v.needsReply : v.state === 'NOT_SENT' || v.state === 'NOT_ACCEPTED';
}

export function passes(v: ReviewReplyView, f: Filters): boolean {
  if (f.stars.length > 0 && (v.review.starRating == null || !f.stars.includes(v.review.starRating))) return false;
  if (f.reply && (f.reply === 'yes') === v.needsReply) return false;
  if (!f.date) return true;
  const at = reviewTime(v);
  if (!at) return false;
  const written = day(new Date(at));
  // "Today" is one day, "Last 7 days" is today and the six before it.
  return f.date === 'pick' ? written >= f.from && written <= f.to : written >= daysAgo(Number(f.date) - 1);
}

/** The filters in use, in words, for the chips above the list. */
export function filterWords(f: Filters): { key: 'stars' | 'date' | 'reply'; text: string }[] {
  const words: { key: 'stars' | 'date' | 'reply'; text: string }[] = [];
  const stars = [...f.stars].sort();
  if (stars.length > 0) words.push({ key: 'stars', text: `${stars.join(', ')} ${stars.length === 1 && stars[0] === 1 ? 'star' : 'stars'}` });
  if (f.date) words.push({ key: 'date', text: f.date === 'pick' ? `${f.from} to ${f.to}` : DATES.find(([v]) => v === f.date)![1] });
  if (f.reply) words.push({ key: 'reply', text: REPLIES.find(([v]) => v === f.reply)![1] });
  return words;
}
