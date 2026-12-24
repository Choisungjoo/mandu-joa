import { useCallback, useEffect, useRef, useState } from 'react';
import { apiFetch, errorMessage } from '../api';

const REFRESH_MS = 15_000;

/**
 * One or more GETs, loaded together and again every 15 seconds while the page is visible. Only the
 * newest request fills the page, so a slow older answer never replaces a newer one. A failed refresh
 * keeps what is on the page and reports the error.
 */
export function useLoaded<T>(urls: string): { data: T[] | null; error: string | null; reload: () => Promise<void> } {
  const [data, setData] = useState<T[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const newest = useRef(0);

  const reload = useCallback(async () => {
    const request = ++newest.current;
    try {
      const answers = await Promise.all(urls.split(' ').map(async (url) => {
        const res = await apiFetch(url);
        if (!res.ok) throw new Error(await errorMessage(res));
        return (await res.json()) as T;
      }));
      if (request !== newest.current) return;
      setData(answers);
      setError(null);
    } catch (e) {
      if (request === newest.current) setError(e instanceof Error ? e.message : String(e));
    }
  }, [urls]);

  useEffect(() => {
    void reload();
    const id = window.setInterval(() => { if (!document.hidden) void reload(); }, REFRESH_MS);
    return () => { newest.current++; window.clearInterval(id); };
  }, [reload]);

  return { data, error, reload };
}
