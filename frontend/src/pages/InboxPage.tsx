import { useCallback, useRef } from 'react';
import { useBlocker } from 'react-router';
import { RepliesCard } from '../RepliesCard';
import { PageHeader } from '../shell/PageHeader';

const noChange = async () => {};

// Inbox (ADR 0010 §3). Until Stage 3 builds the Inbox, Ticket 4's Replies card lives here so
// replying keeps working. Leaving with a reply that isn't published asks first.
export function InboxPage() {
  const unsent = useRef(false);
  const onUnsentChange = useCallback((value: boolean) => { unsent.current = value; }, []);
  useBlocker(() => unsent.current && !window.confirm("You have a reply that isn't published. Leave and discard it?"));
  return (
    <>
      <PageHeader title="Inbox" description="Reviews and interactions, with your replies." />
      <div className="legacy">
        <RepliesCard refreshKey={0} onChange={noChange} onUnsentChange={onUnsentChange} />
      </div>
    </>
  );
}
