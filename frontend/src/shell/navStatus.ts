import { useEffect, useState } from 'react';
import { apiFetch } from '../api';
import type { PageKey } from './pages';

// Which pages need the user (ADR 0010 §4): decided on the server (/api/app/nav), shown as a dot.

export type Tone = 'ANSWER' | 'ATTENTION' | 'FAILED';
export type PageStatus = { tone: Tone | null; count?: number };
export type NavStatus = Partial<Record<PageKey, PageStatus>>;

const REFRESH_MS = 60_000;

export function useNavStatus(): NavStatus {
  const [status, setStatus] = useState<NavStatus>({});
  useEffect(() => {
    let live = true;
    const load = () => apiFetch('/api/app/nav')
      .then(async (res) => { if (res.ok && live) setStatus((await res.json()) as NavStatus); })
      .catch(() => { /* the menu just stays untinted */ });
    void load();
    const id = window.setInterval(load, REFRESH_MS);
    return () => { live = false; window.clearInterval(id); };
  }, []);
  return status;
}

export function toneLabel(tone: Tone | null | undefined): string | undefined {
  return tone === 'FAILED' ? 'failed' : tone === 'ATTENTION' ? 'needs attention' : tone === 'ANSWER' ? 'something needs a reply' : undefined;
}
