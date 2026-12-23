import { Alert, Button, Group, Loader, Switch } from '@mantine/core';
import { useCallback, useEffect, useState } from 'react';
import { apiFetch, errorMessage } from '../api';
import { ConnectionsCard } from '../ConnectionsCard';
import { PageHeader } from '../shell/PageHeader';
import type { Connections } from '../types';

const REFRESH_MS = 15_000;

// Connections (ADR 0010 §3): Ticket 4's Connections card, now a page. Stage 4 rebuilds it.
export function ConnectionsPage() {
  const [connections, setConnections] = useState<Connections | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [refreshing, setRefreshing] = useState(false);
  const [autoRefresh, setAutoRefresh] = useState(true);

  const load = useCallback(async () => {
    setRefreshing(true);
    try {
      const res = await apiFetch('/api/sync/connections');
      if (!res.ok) throw new Error(await errorMessage(res));
      setConnections((await res.json()) as Connections);
      setError(null);
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
    } finally {
      setRefreshing(false);
    }
  }, []);

  useEffect(() => { void load(); }, [load]);
  useEffect(() => {
    if (!autoRefresh) return;
    const id = window.setInterval(() => void load(), REFRESH_MS);
    return () => window.clearInterval(id);
  }, [autoRefresh, load]);

  return (
    <>
      <PageHeader
        title="Connections"
        description="Connected accounts, what is synced and when."
        actions={(
          <Group gap="sm">
            <Switch label="Auto-refresh" checked={autoRefresh} onChange={(e) => setAutoRefresh(e.currentTarget.checked)} />
            <Button variant="outline" onClick={() => void load()} loading={refreshing}>Refresh</Button>
          </Group>
        )}
      />
      {error && <Alert color="red" mb="md" title="Could not load the connections.">{error}</Alert>}
      <div className="legacy">
        {connections ? <ConnectionsCard connections={connections} onChange={load} /> : !error && <Loader aria-label="Loading" />}
      </div>
    </>
  );
}
