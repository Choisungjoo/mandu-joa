import { useEffect, useState } from 'react';

// The bar at the top of every React page: Mandujoa (the home page) and the screens this
// environment serves, from GET /api/screens (the same switches the server uses). A screen that is
// switched off is not listed, so every link opens.

export type ScreenId = 'app' | 'status';

type Screen = { id: ScreenId; path: string; label: string; description: string };

const SCREENS_URL = '/api/screens';

export function TopBar({ current }: { current: ScreenId }) {
  const [screens, setScreens] = useState<Screen[]>([]);

  useEffect(() => {
    let cancelled = false;
    fetch(SCREENS_URL, { headers: { Accept: 'application/json' }, cache: 'no-store' })
      .then((res) => (res.ok ? (res.json() as Promise<{ screens: Screen[] }>) : { screens: [] }))
      .then((body) => {
        if (!cancelled) setScreens(body.screens);
      })
      .catch(() => {
        /* No menu: the brand link home still works. */
      });
    return () => {
      cancelled = true;
    };
  }, []);

  return (
    <nav className="topbar" aria-label="Mandujoa">
      <a className="brand" href="/">Mandujoa</a>
      <div className="topbar-links">
        {screens.map((s) => (
          <a
            key={s.id}
            href={s.path}
            title={s.description}
            className={`topbar-link${s.id === current ? ' topbar-link-active' : ''}`}
            aria-current={s.id === current ? 'page' : undefined}
          >
            {s.label}
          </a>
        ))}
      </div>
    </nav>
  );
}
