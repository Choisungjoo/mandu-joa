import {
  IconActivity, IconBuildingStore, IconChartBar, IconHome, IconInbox, IconPlugConnected, IconSettings,
  type Icon,
} from '@tabler/icons-react';

// The seven pages of the dashboard (ADR 0010 §3). `later` pages show what they will hold until
// their roadmap piece lands; they are in the menu so the shape of the app is visible from Stage 2.

export type PageKey = 'overview' | 'inbox' | 'analytics' | 'locations' | 'connections' | 'activity' | 'settings';

export interface PageDef {
  key: PageKey;
  path: string;
  label: string;
  icon: Icon;
  later?: string;
  /** Starts the second group of the menu. */
  startsGroup?: boolean;
}

export const PAGES: PageDef[] = [
  { key: 'overview', path: '/app/', label: 'Overview', icon: IconHome },
  { key: 'inbox', path: '/app/inbox', label: 'Inbox', icon: IconInbox },
  { key: 'analytics', path: '/app/analytics', label: 'Analytics', icon: IconChartBar,
    later: 'Charts of reviews and interactions over time, per location and platform.' },
  { key: 'locations', path: '/app/locations', label: 'Locations', icon: IconBuildingStore,
    later: 'Each location with its rating and review count from the provider, and whether it is managed here.' },
  { key: 'connections', path: '/app/connections', label: 'Connections', icon: IconPlugConnected, startsGroup: true },
  { key: 'activity', path: '/app/activity', label: 'Activity log', icon: IconActivity,
    later: 'Who did what and when, in plain words, with filters.' },
  { key: 'settings', path: '/app/settings', label: 'Settings', icon: IconSettings },
];

/** The phone's bottom tabs (ADR 0010 §4); everything else is under More. */
export const TAB_KEYS: PageKey[] = ['overview', 'inbox', 'analytics'];

export function pageAt(pathname: string): PageDef | undefined {
  const path = pathname.replace(/\/+$/, '') || '/';
  if (path === '/app') return PAGES[0];
  return PAGES.find((p) => p.key !== 'overview' && (path === p.path || path.startsWith(`${p.path}/`)));
}
