import { Group, Stack, Text, Title } from '@mantine/core';
import type { ReactNode } from 'react';
import { useDesktop } from './useDesktop';

/** A page's title and one line on what it is for. On a phone the top bar already shows the title. */
export function PageHeader({ title, description, actions }: { title: string; description?: string; actions?: ReactNode }) {
  const desktop = useDesktop();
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
