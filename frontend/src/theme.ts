import { createTheme, type CSSVariablesResolver } from '@mantine/core';

// Every colour, font size, spacing and radius of the user screens (ADR 0010 §5): the Calm look the
// owner chose on 2026-12-23. Components use these values only, never fixed ones, so the later Settings
// options (font size, colour-blind palette) change this theme and apply everywhere, phones included.
// No pure white in light, deep navy in dark. The person switches with the button above the account;
// Mantine remembers the choice in this browser.

const FONT = '"Pretendard Variable", Pretendard, Inter, system-ui, -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif';

export const theme = createTheme({
  primaryColor: 'brand',
  primaryShade: { light: 7, dark: 4 },
  white: '#fafbfe',
  black: '#141a29',
  colors: {
    // [7] the accent and [8] its text in light; [4] the accent in dark.
    brand: ['#f0f3fe', '#e6ebfd', '#cdd6fb', '#aab6ff', '#8a9aff', '#7788f7', '#5466e6', '#3b4fdb', '#3346cd', '#2a39ad'],
    // Dark scheme: [0] text, [2] third text, [5] lines, [6] fields, [7] the sheet, [8] and [9] the ground.
    dark: ['#eef2fb', '#aeb9ce', '#95a2ba', '#64759e', '#38435a', '#29344a', '#202a3e', '#161e2f', '#0f1526', '#080c17'],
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
    '--mantine-color-body': '#e5ebf6',
    '--mantine-color-error': '#cf1f2b',
    '--app-on-accent': '#fafbfe',
    '--mantine-color-text': '#141a29',
    '--mantine-color-dimmed': '#576278',
    '--mantine-color-placeholder': '#576278',
    '--mantine-color-default-border': '#dfe5ef',
    '--app-ground-end': '#d5deec',
    '--app-on-ground': '#475369',
    '--app-on-ground-strong': '#141a29',
    '--app-ground-hover': '#eaeff8',
    '--app-chip': '#edf2f9',
    '--app-nav-on': '#fafbfe',
    '--app-nav-on-text': '#3b4fdb',
    '--app-bar': 'rgba(250, 251, 254, .9)',
    '--app-bar-on': '#e3e8fd',
    '--app-surface': '#fafbfe',
    '--app-field': '#edf1f8',
    '--app-border': '#dfe5ef',
    '--app-text-2': '#4a566d',
    '--app-accent-text': '#3346cd',
    '--app-accent-soft': '#e6ebfd',
    '--app-ok': '#2f9e44',
    '--app-warn': '#e67700',
    '--app-warn-text': '#a04a00',
    '--app-bad': '#cf1f2b',
    '--app-star': '#fbb616',
    '--app-star-off': '#d4dae5',
    '--app-star-off-ground': '#bcc8db',
    '--app-hover': '#f0f3fa',
    '--app-select': '#e5eafd',
    // Ratings: 4 and up, 3 to 3.9, below 3, as a tile and as a figure.
    '--app-hi': '#3346cd',
    '--app-hi-bg': '#dfe5fd',
    '--app-mid': '#17713b',
    '--app-mid-bg': '#d3f0dc',
    '--app-lo': '#cf1f2b',
    '--app-lo-on': '#fafbfe',
    '--app-lo-bg': '#d4232d',
    '--app-shadow': '0 1px 2px rgba(24, 36, 66, .05), 0 14px 34px -16px rgba(24, 36, 66, .2)',
  },
  dark: {
    '--mantine-color-body': t.colors.dark[8],
    '--mantine-color-error': '#ff8088',
    // Dark text on the light accent.
    '--app-on-accent': '#0a0f1c',
    '--mantine-color-text': t.colors.dark[0],
    '--mantine-color-dimmed': t.colors.dark[2],
    '--mantine-color-placeholder': t.colors.dark[2],
    '--mantine-color-default-border': t.colors.dark[5],
    '--app-ground-end': t.colors.dark[9],
    '--app-on-ground': '#a5b1c8',
    '--app-on-ground-strong': t.colors.dark[0],
    '--app-ground-hover': '#172036',
    '--app-chip': '#1a2336',
    '--app-nav-on': '#1f2a45',
    '--app-nav-on-text': '#b4bfff',
    '--app-bar': 'rgba(28, 37, 58, .92)',
    '--app-bar-on': '#2d3a68',
    '--app-surface': t.colors.dark[7],
    '--app-field': t.colors.dark[6],
    '--app-border': t.colors.dark[5],
    '--app-text-2': t.colors.dark[1],
    '--app-accent-text': '#aab6ff',
    '--app-accent-soft': '#232e52',
    '--app-ok': '#4cc273',
    '--app-warn': '#ffa02e',
    '--app-warn-text': '#ffb566',
    '--app-bad': '#ff8088',
    '--app-star': '#fbb616',
    '--app-star-off': '#38435a',
    '--app-star-off-ground': '#323d54',
    '--app-hover': '#1c2538',
    '--app-select': '#243058',
    '--app-hi': '#aab6ff',
    '--app-hi-bg': '#28356a',
    '--app-mid': '#6fd99a',
    '--app-mid-bg': '#173c24',
    '--app-lo': '#ff8088',
    '--app-lo-on': '#fafbfe',
    '--app-lo-bg': '#c92a34',
    '--app-shadow': '0 16px 36px -18px rgba(0, 0, 0, .7)',
  },
});
