import { AppShell, Badge, Box, Drawer, Group, NavLink, Stack, Text, Title, UnstyledButton, useComputedColorScheme, useMantineColorScheme, useMantineTheme } from '@mantine/core';
import { useDisclosure } from '@mantine/hooks';
import { IconDots, IconLogout, IconMoon, IconSun } from '@tabler/icons-react';
import { useEffect } from 'react';
import { Link, Outlet, useLocation } from 'react-router';
import { apiFetch, errorMessage, LOGIN_PATH } from '../api';
import { roleName } from '../labels';
import { useMe } from './me';
import { toneLabel, useNavStatus, type PageStatus } from './navStatus';
import { PAGES, TAB_KEYS, pageAt, type PageDef } from './pages';
import { useDesktop } from './useDesktop';

// The shell of every signed-in page (ADR 0010 §4, amended 2026-12-17):
// - desktop (768 px and wider): a sidebar with every page;
// - phone: a top bar with the page title, bottom tabs (Overview, Inbox, Analytics, More), and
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

function statusSection(status: PageStatus | undefined, toneColor: Record<string, string>) {
  if (!status?.tone) return undefined;
  return <Badge color={toneColor[status.tone]} variant="filled" size="sm" aria-label={`${status.count} ${toneLabel(status.tone)}`}>{status.count}</Badge>;
}

function PageLinks({ pages, current, status, onNavigate, inSidebar }: {
  pages: PageDef[]; current?: PageDef; status: ReturnType<typeof useNavStatus>; onNavigate?: () => void; inSidebar?: boolean;
}) {
  const { toneColor } = useMantineTheme().other;
  return (
    <Stack gap={4}>
      {pages.map((p) => {
        const Icon = p.icon;
        const s = status[p.key];
        return (
          <NavLink
            key={p.key}
            component={Link}
            to={p.path}
            label={p.label}
            description={p.later ? 'Coming later' : undefined}
            leftSection={<Icon size={20} stroke={1.6} />}
            rightSection={statusSection(s, toneColor)}
            active={current?.key === p.key}
            onClick={onNavigate}
            className={inSidebar ? 'side-link' : 'drawer-link'}
            data-tone={s?.tone ?? undefined}
            aria-current={current?.key === p.key ? 'page' : undefined}
          />
        );
      })}
    </Stack>
  );
}

/** The small light/dark switch above the account; Mantine keeps the choice in this browser. */
function SchemeToggle() {
  const { setColorScheme } = useMantineColorScheme();
  const scheme = useComputedColorScheme('light');
  const next = scheme === 'dark' ? 'light' : 'dark';
  return (
    <UnstyledButton className="scheme-toggle" onClick={() => setColorScheme(next)} aria-label={`Switch to ${next} mode`}>
      {next === 'dark' ? <IconMoon size={14} /> : <IconSun size={14} />}
      {next === 'dark' ? 'Dark mode' : 'Light mode'}
    </UnstyledButton>
  );
}

function Account({ inSidebar }: { inSidebar?: boolean }) {
  const me = useMe();
  return (
    <Group justify="space-between" wrap="nowrap" className={inSidebar ? 'side-account' : undefined}>
      <Box miw={0}>
        <Text size="sm" fw={600} truncate>{me.displayName ?? me.email}</Text>
        <Text size="xs" c={inSidebar ? undefined : 'dimmed'} className={inSidebar ? 'account-sub' : undefined} truncate>{roleName(me.role)} · {me.organizationName}</Text>
      </Box>
      <UnstyledButton className="icon-button" onClick={() => void signOut()} aria-label="Sign out" title="Sign out">
        <IconLogout size={20} />
      </UnstyledButton>
    </Group>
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
  // More shows the strongest tint of the pages under it.
  const moreTone = rest.map((p) => status[p.key]?.tone).find((t) => t === 'FAILED') ?? rest.map((p) => status[p.key]?.tone).find(Boolean);

  return (
    <AppShell
      header={{ height: theme.other.headerHeight, collapsed: !phone }}
      navbar={{ width: theme.other.sidebarWidth, breakpoint: 'sm', collapsed: { mobile: true } }}
      footer={{ height: theme.other.tabBarHeight, collapsed: !phone }}
      padding={{ base: 'sm', sm: 'lg' }}
    >
      <AppShell.Header className="phone-header">
        <Group h="100%" px="md" justify="space-between" wrap="nowrap">
          <Title order={1} size="h4" lineClamp={1}>{current?.label ?? 'Mandujoa'}</Title>
        </Group>
      </AppShell.Header>

      <AppShell.Navbar className="sidebar" p="md">
        <AppShell.Section>
          <Text className="brand" fw={800} size="lg" mb="lg">Mandujoa</Text>
        </AppShell.Section>
        <AppShell.Section grow>
          <PageLinks pages={PAGES} current={current} status={status} inSidebar />
        </AppShell.Section>
        <AppShell.Section pt="md">
          <Group justify="flex-end" mb="sm"><SchemeToggle /></Group>
          <Account inSidebar />
        </AppShell.Section>
      </AppShell.Navbar>

      <AppShell.Main>
        <Outlet />
      </AppShell.Main>

      <AppShell.Footer className="tab-bar">
        <nav aria-label="Pages" className="tab-row">
          {tabs.map((p) => {
            const Icon = p.icon;
            const tone = status[p.key]?.tone;
            return (
              <Link key={p.key} to={p.path} className="tab-item" data-active={current?.key === p.key || undefined}
                    data-tone={tone ?? undefined} aria-current={current?.key === p.key ? 'page' : undefined}>
                <Icon size={22} stroke={1.6} />
                <span>{p.label}</span>
              </Link>
            );
          })}
          <button type="button" className="tab-item" data-active={moreActive || undefined} data-tone={moreTone ?? undefined}
                  onClick={more.open} aria-haspopup="dialog" aria-expanded={moreOpen}>
            <IconDots size={22} stroke={1.6} />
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
        // Only as tall as its links, like a bottom sheet (ADR 0010).
        styles={{ content: { height: "auto", borderTopLeftRadius: "var(--mantine-radius-lg)", borderTopRightRadius: "var(--mantine-radius-lg)" } }}
      >
        <PageLinks pages={rest} current={current} status={status} onNavigate={more.close} />
        <Group justify="flex-end" mt="lg" className="drawer-scheme"><SchemeToggle /></Group>
        <Box mt="sm" pt="md" className="drawer-account"><Account /></Box>
      </Drawer>
    </AppShell>
  );
}
