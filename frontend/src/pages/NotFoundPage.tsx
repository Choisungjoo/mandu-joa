import { Anchor, Card, Text } from '@mantine/core';
import { Link } from 'react-router';
import { PageHeader } from '../shell/PageHeader';

export function NotFoundPage() {
  return (
    <>
      <PageHeader title="Page not found" />
      <Card withBorder padding="lg">
        <Text c="dimmed">There is no page at this address.</Text>
        <Anchor component={Link} to="/app/" mt="sm" display="inline-block">Go to the Overview</Anchor>
      </Card>
    </>
  );
}
