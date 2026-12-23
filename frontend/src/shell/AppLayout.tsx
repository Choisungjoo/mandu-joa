import { AppShell, Drawer, Group, Stack, Title, UnstyledButton, useComputedColorScheme, useMantineColorScheme, useMantineTheme } from '@mantine/core';
import { useDisclosure } from '@mantine/hooks';
import { IconDots, IconLogout, IconMoon } from '@tabler/icons-react';
import { useEffect, useRef } from 'react';
import { Link, Outlet, useLocation } from 'react-router';
import { apiFetch, errorMessage, LOGIN_PATH } from '../api';
import { useMe } from './me';
import { toneLabel, useNavStatus, type Tone } from './navStatus';
import { PAGES, TAB_KEYS, pageAt, type PageDef } from './pages';
import { useDesktop } from './useDesktop';

// The shell of every signed-in page (ADR 0010 §4, the Calm look of 2026-12-23): one light sheet on a
// soft ground, and a dot on a page that needs the person.
// - desktop (768 px and wider): a menu with every page, narrow below 1200 px;
// - phone: the page title on top, floating tabs (Overview, Inbox, Analytics, More), and
//   More opening a drawer with the other pages and the account.

async function signOut() {
  try {
    const res = await apiFetch('/api/auth/logout', { method: 'POST' }, { redirectOn401: false });
    // 401: the session was already over.
    if (!res.ok && res.status !== 401) throw new Error(await errorMessage(res));
  } catch (e) {
    window.alert(`You are still signed in. ${e instanceof Error ? e.message : String(e)}`);
    return;
  }
  window.location.assign(LOGIN_PATH);
}

function Dot({ tone }: { tone: Tone | null | undefined }) {
  return tone ? <span className="dot" data-tone={tone} role="img" aria-label={toneLabel(tone)} /> : null;
}

function PageLinks({ pages, current, status, onNavigate }: {
  pages: PageDef[]; current?: PageDef; status: ReturnType<typeof useNavStatus>; onNavigate?: () => void;
}) {
  return (
    <Stack gap={4}>
      {pages.map((p) => {
        const Icon = p.icon;
        const active = current?.key === p.key;
        return (
          <Link key={p.key} to={p.path} onClick={onNavigate} className="page-link" data-active={active || undefined}
                data-group={p.startsGroup || undefined} aria-current={active ? 'page' : undefined}>
            <Icon size={22} stroke={1.7} />
            <span>{p.label}{p.later && <small>Coming later</small>}</span>
            <Dot tone={status[p.key]?.tone} />
          </Link>
        );
      })}
    </Stack>
  );
}

/** The light/dark switch above the account; Mantine keeps the choice in this browser. */
function SchemeSwitch() {
  const { setColorScheme } = useMantineColorScheme();
  const dark = useComputedColorScheme('light') === 'dark';
  return (
    <UnstyledButton className="scheme-switch" role="switch" aria-checked={dark} onClick={() => setColorScheme(dark ? 'light' : 'dark')}>
      <IconMoon size={22} stroke={1.7} />
      <span>Dark mode</span>
      <i aria-hidden="true" />
    </UnstyledButton>
  );
}

function Account() {
  const me = useMe();
  const name = me.displayName ?? me.email;
  return (
    <div className="account">
      <span className="avatar" aria-hidden="true">{name.charAt(0).toUpperCase()}</span>
      <div className="who"><b>{name}</b><small>{me.organizationName}</small></div>
      <UnstyledButton className="icon-button" onClick={() => void signOut()} aria-label="Sign out" title="Sign out">
        <IconLogout size={20} stroke={1.7} />
      </UnstyledButton>
    </div>
  );
}

export function AppLayout() {
  const theme = useMantineTheme();
  const phone = !useDesktop();
  const [moreOpen, more] = useDisclosure(false);
  const location = useLocation();
  const current = pageAt(location.pathname);
  const status = useNavStatus();

  useEffect(() => {
    document.title = current ? `${current.label} · Mandujoa` : 'Mandujoa';
  }, [current]);

  const tabs = PAGES.filter((p) => TAB_KEYS.includes(p.key));
  const rest = PAGES.filter((p) => !TAB_KEYS.includes(p.key));
  const moreActive = !!current && !TAB_KEYS.includes(current.key);
  // More shows the strongest dot of the pages under it.
  const moreTone = rest.map((p) => status[p.key]?.tone).find((t) => t === 'FAILED') ?? rest.map((p) => status[p.key]?.tone).find(Boolean);

  // The sheet scrolls by itself on a desktop, the window on a phone: a new page starts at the top.
  const sheet = useRef<HTMLDivElement>(null);
  useEffect(() => {
    sheet.current?.scrollTo(0, 0);
    window.scrollTo(0, 0);
  }, [location.pathname]);

  const { headerHeight, tabBarHeight, sidebarWidth, railWidth } = theme.other;
  return (
    <AppShell
      header={{ height: headerHeight, collapsed: !phone }}
      navbar={{ width: { base: railWidth, lg: sidebarWidth }, breakpoint: 'sm', collapsed: { mobile: true } }}
      footer={{ height: tabBarHeight + 24, collapsed: !phone, offset: false }}
      padding={0}
    >
      <AppShell.Header className="phone-header">
        <Group h="100%" px={18}>
          <Title order={1} size="h2" lineClamp={1}>{current?.label ?? 'Mandujoa'}</Title>
        </Group>
      </AppShell.Header>

      <AppShell.Navbar className="sidebar">
        <AppShell.Section>
          <div className="brand"><i aria-hidden="true">M</i><span>Mandujoa</span></div>
        </AppShell.Section>
        <AppShell.Section grow style={{ overflowY: 'auto' }}>
          <PageLinks pages={PAGES} current={current} status={status} />
        </AppShell.Section>
        <AppShell.Section pt="sm">
          <Stack gap={6}><SchemeSwitch /><Account /></Stack>
        </AppShell.Section>
      </AppShell.Navbar>

      <AppShell.Main>
        <div className="sheet-frame"><div className="sheet" ref={sheet}><Outlet /></div></div>
      </AppShell.Main>

      <AppShell.Footer className="tab-bar">
        <nav aria-label="Pages" className="tab-row">
          {tabs.map((p) => {
            const Icon = p.icon;
            const active = current?.key === p.key;
            return (
              <Link key={p.key} to={p.path} className="tab-item" data-active={active || undefined} aria-current={active ? 'page' : undefined}>
                <span className="pip"><Icon size={22} stroke={1.7} /><Dot tone={status[p.key]?.tone} /></span>
                <span>{p.label}</span>
              </Link>
            );
          })}
          <button type="button" className="tab-item" data-active={moreActive || undefined}
                  onClick={more.open} aria-haspopup="dialog" aria-expanded={moreOpen}>
            <span className="pip"><IconDots size={22} stroke={1.7} /><Dot tone={moreTone} /></span>
            <span>More</span>
          </button>
        </nav>
      </AppShell.Footer>

      <Drawer
        opened={moreOpen}
        onClose={more.close}
        position="bottom"
        title="More"
        padding="md"
        closeButtonProps={{ 'aria-label': 'Close', size: theme.other.touchTarget }}
        // Only as tall as its links, like a bottom sheet (ADR 0010).
        styles={{
          content: { height: 'auto', background: 'var(--app-surface)', borderRadius: 'var(--mantine-radius-xl) var(--mantine-radius-xl) 0 0' },
          header: { background: 'inherit' },
          title: { fontSize: 'var(--mantine-font-size-xl)', fontWeight: 720 },
        }}
      >
        <div className="drawer-links"><PageLinks pages={rest} current={current} status={status} onNavigate={more.close} /></div>
        <div className="drawer-foot"><SchemeSwitch /><Account /></div>
      </Drawer>
    </AppShell>
  );
}
