import { useMantineTheme } from '@mantine/core';
import { useMediaQuery } from '@mantine/hooks';

/**
 * True from the `sm` breakpoint (768 px) up, where the sidebar replaces the bottom tabs (ADR 0010 §4).
 * Known on the first render, so a phone never shows the desktop layout for a moment.
 */
export function useDesktop(): boolean {
  const theme = useMantineTheme();
  return useMediaQuery(`(min-width: ${theme.breakpoints.sm})`, undefined, { getInitialValueInEffect: false });
}
