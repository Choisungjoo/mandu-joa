import { useCallback, useEffect, useRef, useState, type MouseEvent } from 'react';
import { ConnectionsCard } from './ConnectionsCard';
import { RepliesCard } from './RepliesCard';
import { TopBar } from './TopBar';
import type { Connections } from './types';

// The user screens, served from /app/ with one address per screen. The operator screen
// (/status/) is a separate page and is removed before public release.

type Screen = 'connections' | 'replies';

const SCREENS: { id: Screen; path: string; label: string; intro: string }[] = [
  { id: 'connections', path: '/app/connections', label: 'Connections', intro: 'Connected accounts, what is synced and when.' },
  { id: 'replies', path: '/app/replies', label: 'Replies', intro: 'Write a reply and publish it to the review.' },
];

const CONNECTIONS_URL = '/api/sync/connections';
const REFRESH_MS = 15_000;
const AUTO_REFRESH_KEY = 'mandujoa.app.autoRefresh';

function screenAt(pathname: string): Screen | null {
  const path = pathname.replace(/\/+$/, '');
  return SCREENS.find((s) => s.path === path)?.id ?? null;
}

function readAutoRefresh(): boolean {
  try {
    return localStorage.getItem(AUTO_REFRESH_KEY) !== 'false';
  } catch {
    return true;
  }
}

const noChange = async () => {};

export function UserApp() {
  const [screen, setScreen] = useState<Screen>(() => screenAt(window.location.pathname) ?? 'connections');
  const [connections, setConnections] = useState<Connections | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [refreshing, setRefreshing] = useState(false);
  const [autoRefresh, setAutoRefresh] = useState(readAutoRefresh);
  // Bumped after every load, so the Replies screen refreshes with the Refresh button and the timer.
  const [loads, setLoads] = useState(0);
  // True while the Replies screen holds a reply that is not published (ADR 0007).
  const unsentReply = useRef(false);
  const onUnsentChange = useCallback((unsent: boolean) => {
    unsentReply.current = unsent;
  }, []);

  useEffect(() => {
    // /app/ opens the first screen under its own address; the query (?oauth=...) is kept.
    if (screenAt(window.location.pathname) == null) {
      window.history.replaceState(null, '', SCREENS[0].path + window.location.search + window.location.hash);
    }
    const onPopState = () => setScreen(screenAt(window.location.pathname) ?? 'connections');
    window.addEventListener('popstate', onPopState);
    return () => window.removeEventListener('popstate', onPopState);
  }, []);

  const load = useCallback(async () => {
    setRefreshing(true);
    try {
      if (screen === 'connections') {
        const res = await fetch(CONNECTIONS_URL, { headers: { Accept: 'application/json' }, cache: 'no-store' });
        if (!res.ok) throw new Error(`The app answered HTTP ${res.status}`);
        setConnections((await res.json()) as Connections);
      }
      setError(null);
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
    } finally {
      setRefreshing(false);
      setLoads((n) => n + 1);
    }
  }, [screen]);

  useEffect(() => {
    void load();
  }, [load]);

  useEffect(() => {
    try {
      localStorage.setItem(AUTO_REFRESH_KEY, String(autoRefresh));
    } catch {
      /* storage unavailable: setting just won't persist */
    }
    if (!autoRefresh) return;
    const id = window.setInterval(() => void load(), REFRESH_MS);
    return () => window.clearInterval(id);
  }, [autoRefresh, load]);

  function open(e: MouseEvent<HTMLAnchorElement>, target: (typeof SCREENS)[number]) {
    // Let the browser handle new-tab and new-window clicks.
    if (e.button !== 0 || e.metaKey || e.ctrlKey || e.shiftKey || e.altKey) return;
    e.preventDefault();
    if (target.id === screen) return;
    if (unsentReply.current && !window.confirm("You have a reply that isn't published. Leave and discard it?")) return;
    window.history.pushState(null, '', target.path);
    setScreen(target.id);
  }

  const current = SCREENS.find((s) => s.id === screen)!;

  return (
    <main className="page">
      <TopBar current="app" />
      <header className="header">
        <div>
          <div className="tag">User screens</div>
          <h1>{current.label}</h1>
          <p className="muted">{current.intro}</p>
        </div>
        <div className="controls">
          <label className="toggle">
            <input type="checkbox" checked={autoRefresh} onChange={(e) => setAutoRefresh(e.target.checked)} />
            Auto-refresh every {REFRESH_MS / 1000}s
          </label>
          <button type="button" onClick={() => void load()} disabled={refreshing}>
            {refreshing ? 'Refreshing…' : 'Refresh'}
          </button>
        </div>
      </header>

      <nav className="tabs" aria-label="Screens">
        {SCREENS.map((s) => (
          <a
            key={s.id}
            href={s.path}
            className={`tab${s.id === screen ? ' tab-active' : ''}`}
            aria-current={s.id === screen ? 'page' : undefined}
            onClick={(e) => open(e, s)}
          >
            {s.label}
          </a>
        ))}
      </nav>

      {error && (
        <div className="banner banner-down">
          <strong>Could not load this screen.</strong> {error}. Is the app running?
        </div>
      )}

      <div className="grid">
        {screen === 'connections' && (connections
          ? <ConnectionsCard connections={connections} onChange={load} />
          : !error && <p className="muted">Loading…</p>)}
        {/* The Replies card loads and reloads itself after each action. */}
        {screen === 'replies' && <RepliesCard refreshKey={loads} onChange={noChange} onUnsentChange={onUnsentChange} />}
      </div>
    </main>
  );
}
