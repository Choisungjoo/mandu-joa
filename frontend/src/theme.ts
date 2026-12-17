import { createTheme } from '@mantine/core';

// Every colour, font size, spacing and radius of the user screens (ADR 0010 §5, amended 2026-12-17).
// Components use these values only, never fixed ones, so the later Settings options (font size,
// colour-blind palette) change this theme and apply everywhere, phones included.
// Visual reference: design-sparx's Mantine analytics dashboard (dark sidebar, blue accent, cards).

export const theme = createTheme({
  primaryColor: 'blue',
  primaryShade: { light: 7, dark: 5 },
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
    Button: { defaultProps: { size: 'md' } },
    TextInput: { defaultProps: { size: 'md' } },
    PasswordInput: { defaultProps: { size: 'md' } },
  },
});
