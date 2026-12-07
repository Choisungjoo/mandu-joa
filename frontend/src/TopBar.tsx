// The bar at the top of both React pages: Mandujoa (the home page), the user screens and the
// operator status screen. Fixed links, for moving around in dev without the address bar.

export type ScreenId = 'app' | 'status';

const SCREENS: { id: ScreenId; path: string; label: string; description: string }[] = [
  { id: 'app', path: '/app/', label: 'User screens', description: 'Connections and Replies' },
  { id: 'status', path: '/status/', label: 'Status', description: 'Database, jobs and recent activity, for operators' },
];

export function TopBar({ current }: { current: ScreenId }) {
  return (
    <nav className="topbar" aria-label="Mandujoa">
      <a className="brand" href="/">Mandujoa</a>
      <div className="topbar-links">
        {SCREENS.map((s) => (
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
