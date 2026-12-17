import { Anchor, Card, Text } from '@mantine/core';
import { Link, useParams } from 'react-router';
import { PageHeader } from '../shell/PageHeader';

// One Inbox item on its own screen (ADR 0010 §4; built in Stage 3). The address works from Stage 2,
// so links and reloads land here.
export function InboxItemPage() {
  const { id } = useParams();
  return (
    <>
      <PageHeader title="Inbox item" />
      <Card withBorder padding="lg">
        <Text c="dimmed">This item ({id}) opens here once the Inbox is built.</Text>
        <Anchor component={Link} to="/app/inbox" mt="sm" display="inline-block">Back to the Inbox</Anchor>
      </Card>
    </>
  );
}
