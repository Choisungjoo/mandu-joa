import { createTheme, type CSSVariablesResolver } from '@mantine/core';

// Every colour, font size, spacing and radius of the user screens (ADR 0010 §5, amended 2026-12-17).
// Components use these values only, never fixed ones, so the later Settings options (font size,
// colour-blind palette) change this theme and apply everywhere, phones included.
// Visual reference: design-sparx's Mantine analytics dashboard (sidebar, blue accent, cards).
// Two colour schemes (owner, 2026-12-17): light uses soft blue-greys, no pure white; dark uses deep navy.
// The person switches with the button above the account; Mantine remembers the choice in this browser.

export const theme = createTheme({
  primaryColor: 'blue',
  primaryShade: { light: 7, dark: 5 },
  // Dark scheme: navy-tinted instead of Mantine's neutral greys. [7] page, [6] cards and inputs, [9] sidebar.
  colors: {
    dark: ['#d5dde8', '#b3c0d1', '#8d9cb2', '#66768e', '#3b4a60', '#2a374b', '#1c2738', '#141e2d', '#0f1724', '#0b1220'],
  },
  fontFamily: 'Inter, system-ui, -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif',
  headings: { fontFamily: 'Inter, system-ui, -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif', fontWeight: '700' },
  defaultRadius: 'md',
  // Phone below 768 px (sm), wide desktop from 1200 px (lg): ADR 0010 §4.
  breakpoints: { xs: '30em', sm: '48em', md: '62em', lg: '75em', xl: '88em' },
  fontSizes: { xs: '0.75rem', sm: '0.875rem', md: '1rem', lg: '1.125rem', xl: '1.25rem' },
  spacing: { xs: '0.5rem', sm: '0.75rem', md: '1rem', lg: '1.5rem', xl: '2rem' },
  other: {
    /** Minimum touch target, in px (ADR 0010 §4). */
    touchTarget: 44,
    sidebarWidth: 260,
    headerHeight: 56,
    tabBarHeight: 64,
    /** Menu tints: yellow needs attention, red failed (ADR 0010 §4). */
    toneColor: { ATTENTION: 'yellow', FAILED: 'red' } as Record<string, string>,
  },
  components: {
    Button: { defaultProps: { size: 'sm' } },
    TextInput: { defaultProps: { size: 'md' } },
    PasswordInput: { defaultProps: { size: 'md' } },
  },
});

/** The app's own surface colours for each scheme, as CSS variables (`--app-*`); app.css uses only these and Mantine's. */
export const cssVariablesResolver: CSSVariablesResolver = (t) => ({
  variables: {
    '--app-touch-target': `${t.other.touchTarget}px`,
  },
  light: {
    '--mantine-color-body': '#eaeef4',
    '--app-surface': '#f8f9fb',
    '--app-border': '#d8dee6',
    '--app-sidebar': '#dde4ee',
    '--app-sidebar-hover': '#cfd8e5',
    '--app-sidebar-text': '#33445a',
    '--app-sidebar-strong': '#1a2433',
    '--app-sidebar-dimmed': '#6f7d8f',
    '--app-sidebar-line': '#c4cedb',
  },
  dark: {
    '--mantine-color-body': t.colors.dark[7],
    '--app-surface': t.colors.dark[6],
    '--app-border': t.colors.dark[5],
    '--app-sidebar': t.colors.dark[9],
    '--app-sidebar-hover': t.colors.dark[6],
    '--app-sidebar-text': t.colors.dark[0],
    '--app-sidebar-strong': '#f1f4f8',
    '--app-sidebar-dimmed': t.colors.dark[2],
    '--app-sidebar-line': t.colors.dark[5],
  },
});
