import { useCallback, useEffect, useRef, useState } from 'react';
import { useBlocker } from 'react-router';
import { RepliesCard } from '../RepliesCard';
import { PageHeader } from '../shell/PageHeader';

const REFRESH_MS = 15_000;
const noChange = async () => {};

// Inbox (ADR 0010 §3). Until Stage 3 builds the Inbox, Ticket 4's Replies card lives here so
// replying keeps working. Leaving with a reply that isn't published asks first. New reviews and the
// outcome of a retry show up by themselves; text being typed survives that.
export function InboxPage() {
  const unsent = useRef(false);
  const onUnsentChange = useCallback((value: boolean) => { unsent.current = value; }, []);
  const [refreshes, setRefreshes] = useState(0);
  useEffect(() => {
    const id = window.setInterval(() => setRefreshes((n) => n + 1), REFRESH_MS);
    return () => window.clearInterval(id);
  }, []);
  useBlocker(() => unsent.current && !window.confirm("You have a reply that isn't published. Leave and discard it?"));
  return (
    <>
      <PageHeader title="Inbox" description="Reviews and interactions, with your replies." />
      <div className="legacy">
        <RepliesCard refreshKey={refreshes} onChange={noChange} onUnsentChange={onUnsentChange} />
      </div>
    </>
  );
}
