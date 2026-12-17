import { Card, Text } from '@mantine/core';
import { PageHeader } from '../shell/PageHeader';

// Overview (ADR 0010 §3; built in Stage 5): counts that open the Inbox with a filter, and warnings
// that open Connections. No work is done here.
export function OverviewPage() {
  return (
    <>
      <PageHeader title="Overview" description="What needs you today, across every connected platform." />
      <Card withBorder padding="lg">
        <Text c="dimmed">The summary arrives with the Inbox: replies needed, new reactions and failed publishes, each one click away.</Text>
      </Card>
    </>
  );
}
