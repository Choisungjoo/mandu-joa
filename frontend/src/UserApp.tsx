import { createBrowserRouter, Navigate, RouterProvider } from 'react-router';
import { LoginPage } from './LoginPage';
import { ConnectionsPage } from './pages/ConnectionsPage';
import { InboxPage } from './pages/InboxPage';
import { LaterPage } from './pages/LaterPage';
import { LocationsPage } from './pages/LocationsPage';
import { NotFoundPage } from './pages/NotFoundPage';
import { OverviewPage } from './pages/OverviewPage';
import { SettingsPage } from './pages/SettingsPage';
import { AppLayout } from './shell/AppLayout';
import { SignedIn } from './shell/me';
import { PAGES } from './shell/pages';

// The user screens under /app/ (ADR 0010 §3): one route per page. The server forwards every page
// address here, so deep links and reloads work. Every page but the login needs a signed-in user.

const later = (key: string) => <LaterPage page={PAGES.find((p) => p.key === key)!} />;

const router = createBrowserRouter([
  { path: '/app/login', element: <LoginPage /> },
  {
    path: '/app',
    element: <SignedIn><AppLayout /></SignedIn>,
    children: [
      { index: true, element: <OverviewPage /> },
      // One element for the list and a conversation, so text being typed survives moving between them.
      { path: 'inbox/:id?', element: <InboxPage /> },
      { path: 'analytics', element: later('analytics') },
      { path: 'locations', element: <LocationsPage /> },
      { path: 'connections/:id?', element: <ConnectionsPage /> },
      { path: 'activity', element: later('activity') },
      { path: 'settings', element: <SettingsPage /> },
      // Ticket 4's Replies screen is now the Inbox.
      { path: 'replies', element: <Navigate to="/app/inbox" replace /> },
      { path: '*', element: <NotFoundPage /> },
    ],
  },
]);

export function UserApp() {
  return <RouterProvider router={router} />;
}
