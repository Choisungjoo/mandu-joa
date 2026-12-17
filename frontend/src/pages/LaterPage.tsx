import { Card, Text } from '@mantine/core';
import { PageHeader } from '../shell/PageHeader';
import type { PageDef } from '../shell/pages';

/** A page whose roadmap piece has not landed yet: says what it will hold. */
export function LaterPage({ page }: { page: PageDef }) {
  return (
    <>
      <PageHeader title={page.label} />
      <Card withBorder padding="lg">
        <Text fw={600} mb={4}>Coming later in Ticket 5</Text>
        <Text c="dimmed">{page.later}</Text>
      </Card>
    </>
  );
}
