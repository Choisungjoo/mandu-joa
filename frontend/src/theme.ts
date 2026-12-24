import { createTheme, type CSSVariablesResolver } from '@mantine/core';

// Every colour, font size, spacing and radius of the user screens (ADR 0010 §5): the Calm look the
// owner chose on 2026-12-23. Components use these values only, never fixed ones, so the later Settings
// options (font size, colour-blind palette) change this theme and apply everywhere, phones included.
// Each colour has one meaning (the colour roles of Material Design, chosen 2026-12-24): blue is something
// to do or press, red a problem or a low rating, amber needs attention, yellow only the stars. Surfaces
// are steps of one blue-grey. No pure white in light, deep navy in dark. The person switches with the
// button above the account; Mantine remembers the choice in this browser.

const FONT = '"Pretendard Variable", Pretendard, Inter, system-ui, -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif';

export const theme = createTheme({
  primaryColor: 'brand',
  primaryShade: { light: 7, dark: 4 },
  white: '#f9fbff',
  black: '#141b2b',
  colors: {
    // [7] the accent in light; [4] the accent in dark.
    brand: ['#f0f3fe', '#e6ebfd', '#cdd6fb', '#c1c9fe', '#b4bdfe', '#7788f7', '#5466e6', '#3049d3', '#2a40c0', '#2a39ad'],
    // Dark scheme: [0] text, [2] third text, [5] lines, [6] fields, [7] the sheet, [8] and [9] the ground.
    dark: ['#e4e8f1', '#bbc1cf', '#a0a6b4', '#64759e', '#4a5160', '#3a404c', '#212838', '#141b2b', '#0b111c', '#040b18'],
  },
  fontFamily: FONT,
  headings: { fontFamily: FONT, fontWeight: '720' },
  defaultRadius: 'md',
  // xl is the sheet, md buttons and fields.
  radius: { xs: '0.375rem', sm: '0.5rem', md: '0.75rem', lg: '1.125rem', xl: '1.625rem' },
  // Phone below 768 px (sm), wide desktop from 1200 px (lg): ADR 0010 §4.
  breakpoints: { xs: '30em', sm: '48em', md: '62em', lg: '75em', xl: '88em' },
  fontSizes: { xs: '0.8125rem', sm: '0.9375rem', md: '1rem', lg: '1.125rem', xl: '1.25rem' },
  spacing: { xs: '0.5rem', sm: '0.75rem', md: '1rem', lg: '1.5rem', xl: '2rem' },
  other: {
    /** Minimum touch target, in px (ADR 0010 §4). */
    touchTarget: 44,
    /** The menu from 1200 px up, and the narrow one with icons above the names from 768 px. */
    sidebarWidth: 220,
    railWidth: 96,
    headerHeight: 60,
    tabBarHeight: 68,
    /** Space around the sheet and the phone's floating tabs. */
    gutter: 14,
  },
  components: {
    Button: { defaultProps: { size: 'md' }, styles: { root: { minHeight: 'var(--app-touch-target)' }, label: { fontSize: 'var(--mantine-font-size-sm)' } } },
    TextInput: { defaultProps: { size: 'md' } },
    PasswordInput: { defaultProps: { size: 'md' } },
  },
});

/** The app's own surface colours for each scheme, as CSS variables (`--app-*`); app.css uses only these and Mantine's. */
export const cssVariablesResolver: CSSVariablesResolver = (t) => ({
  variables: {
    '--app-touch-target': `${t.other.touchTarget}px`,
    '--app-header': `${t.other.headerHeight}px`,
    '--app-gutter': `${t.other.gutter}px`,
    '--app-tab-bar': `${t.other.tabBarHeight}px`,
  },
  light: {
    '--mantine-color-body': '#e2e8f7',
    '--mantine-color-error': '#c61025',
    '--app-on-accent': '#fbfcff',
    '--mantine-color-text': '#141b2b',
    '--mantine-color-dimmed': '#595e6b',
    '--mantine-color-placeholder': '#595e6b',
    '--mantine-color-default-border': '#d7ddec',
    '--app-ground-end': '#dce3f1',
    '--app-on-ground': '#484e5a',
    '--app-on-ground-strong': '#141b2b',
    '--app-ground-hover': '#edf1fa',
    '--app-chip': '#edf1fa',
    '--app-nav-on': '#f9fbff',
    '--app-nav-on-text': '#3049d3',
    '--app-bar': '#f9fbff',
    '--app-bar-on': '#dfe5fa',
    '--app-surface': '#f9fbff',
    '--app-field': '#edf1fa',
    '--app-border': '#d7ddec',
    '--app-text-2': '#484e5a',
    '--app-accent-text': '#3049d3',
    '--app-accent-soft': '#dee5fe',
    '--app-ok': '#2c814a',
    '--app-warn': '#d97716',
    '--app-warn-text': '#8b4700',
    '--app-bad': '#c61025',
    '--app-bad-soft': '#fde2e4',
    '--app-warn-soft': '#fae8d7',
    '--app-star': '#fbb616',
    '--app-star-off': '#d7ddec',
    '--app-star-off-ground': '#c0c7d5',
    '--app-hover': '#edf1fa',
    '--app-select': '#dfe5fa',
    // Ratings: 4 and up, 3 to 3.9, below 3, as a tile and as a figure. Only a low one has a colour.
    '--app-hi': '#141b2b',
    '--app-hi-bg': '#e6eaf3',
    '--app-mid': '#141b2b',
    '--app-mid-bg': '#e6eaf3',
    '--app-lo': '#c61025',
    '--app-lo-on': '#930016',
    '--app-lo-bg': '#fde2e4',
    '--app-shadow': '0 1px 2px rgba(24, 36, 66, .05), 0 14px 34px -16px rgba(24, 36, 66, .2)',
  },
  dark: {
    '--mantine-color-body': t.colors.dark[8],
    '--mantine-color-error': '#ffa498',
    // Dark text on the light accent.
    '--app-on-accent': '#142252',
    '--mantine-color-text': t.colors.dark[0],
    '--mantine-color-dimmed': t.colors.dark[2],
    '--mantine-color-placeholder': t.colors.dark[2],
    '--mantine-color-default-border': t.colors.dark[5],
    '--app-ground-end': t.colors.dark[9],
    '--app-on-ground': '#bbc1cf',
    '--app-on-ground-strong': t.colors.dark[0],
    '--app-ground-hover': '#212838',
    '--app-chip': '#212838',
    '--app-nav-on': '#2d375e',
    '--app-nav-on-text': '#d5dcf7',
    '--app-bar': '#212838',
    '--app-bar-on': '#2d375e',
    '--app-surface': t.colors.dark[7],
    '--app-field': t.colors.dark[6],
    '--app-border': t.colors.dark[5],
    '--app-text-2': t.colors.dark[1],
    '--app-accent-text': '#b4bdfe',
    '--app-accent-soft': '#343c70',
    '--app-ok': '#6fc285',
    '--app-warn': '#ffa860',
    '--app-warn-text': '#ffb780',
    '--app-bad': '#ffa498',
    '--app-bad-soft': '#4e262d',
    '--app-warn-soft': '#3e3022',
    '--app-star': '#fbb616',
    '--app-star-off': '#3a404c',
    '--app-star-off-ground': '#404659',
    '--app-hover': '#212838',
    '--app-select': '#2d375e',
    '--app-hi': '#e4e8f1',
    '--app-hi-bg': '#2c3244',
    '--app-mid': '#e4e8f1',
    '--app-mid-bg': '#2c3244',
    '--app-lo': '#ffa498',
    '--app-lo-on': '#fedad5',
    '--app-lo-bg': '#4e262d',
    '--app-shadow': '0 16px 36px -18px rgba(0, 0, 0, .7)',
  },
});
