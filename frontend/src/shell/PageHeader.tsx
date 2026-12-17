import { Group, Stack, Text, Title, useMantineTheme } from '@mantine/core';
import { useMediaQuery } from '@mantine/hooks';
import type { ReactNode } from 'react';

/** A page's title and one line on what it is for. On a phone the top bar already shows the title. */
export function PageHeader({ title, description, actions }: { title: string; description?: string; actions?: ReactNode }) {
  const theme = useMantineTheme();
  const desktop = useMediaQuery(`(min-width: ${theme.breakpoints.sm})`, true);
  return (
    <Group justify="space-between" align="flex-end" mb="lg" gap="sm">
      <Stack gap={2}>
        {desktop && <Title order={1} size="h2">{title}</Title>}
        {description && <Text c="dimmed" size="sm">{description}</Text>}
      </Stack>
      {actions}
    </Group>
  );
}
