import { useCallback, useEffect, useState, type ReactNode } from 'react';
import { Card } from './Card';
import { RepliesCard } from './RepliesCard';
import type { AccountRow, Activity, ConfigurationRow, Connections, DatabaseStatus, Health, Migrations, OAuthAttempt, Retention, Sync, TableStat } from './types';
import { formatBytes, formatDate, formatNumber, formatRelative } from './format';

const API_URL = '/api/status/database';
const CONNECTIONS_URL = '/api/sync/connections';
const REFRESH_MS = 15_000;
const AUTO_REFRESH_KEY = 'dbStatus.autoRefresh';

type LoadState =
  | { kind: 'loading' }
  | { kind: 'error'; message: string }
  | { kind: 'ready'; status: DatabaseStatus };

function readAutoRefresh(): boolean {
  try {
    return localStorage.getItem(AUTO_REFRESH_KEY) !== 'false';
  } catch {
    return true;
  }
}

export function App() {
  const [state, setState] = useState<LoadState>({ kind: 'loading' });
  const [refreshing, setRefreshing] = useState(false);
  const [autoRefresh, setAutoRefresh] = useState(readAutoRefresh);
  const [connections, setConnections] = useState<Connections | null>(null);
  // Bumped after every load, so the Replies card refreshes with the rest of the page.
  const [loads, setLoads] = useState(0);

  const load = useCallback(async () => {
    setRefreshing(true);
    try {
      const [res, conn] = await Promise.all([
        fetch(API_URL, { headers: { Accept: 'application/json' }, cache: 'no-store' }),
        // The sync API is off where the status screen is off; then the card is simply not shown.
        fetch(CONNECTIONS_URL, { headers: { Accept: 'application/json' }, cache: 'no-store' }).catch(() => null),
      ]);
      // 503 still carries a status body describing the outage.
      if (!res.ok && res.status !== 503) throw new Error(`The app answered HTTP ${res.status}`);
      setState({ kind: 'ready', status: (await res.json()) as DatabaseStatus });
      setConnections(conn && conn.ok ? ((await conn.json()) as Connections) : null);
    } catch (e) {
      setState({ kind: 'error', message: e instanceof Error ? e.message : String(e) });
    } finally {
      setRefreshing(false);
      setLoads((n) => n + 1);
    }
  }, []);

  useEffect(() => {
    void load();
  }, [load]);

  useEffect(() => {
    try {
      localStorage.setItem(AUTO_REFRESH_KEY, String(autoRefresh));
    } catch {
      /* storage unavailable: setting just won't persist */
    }
    if (!autoRefresh) return;
    const id = window.setInterval(() => void load(), REFRESH_MS);
    return () => window.clearInterval(id);
  }, [autoRefresh, load]);

  const status = state.kind === 'ready' ? state.status : null;

  return (
    <main className="page">
      <header className="header">
        <div>
          <div className="tag">Spring Boot + PostgreSQL</div>
          <h1>Database status</h1>
          <p className="muted">
            {status ? <>Checked {formatDate(status.checkedAt)}</> : 'Checking…'}
          </p>
        </div>
        <div className="controls">
          {status && <HealthBadge health={status.health} />}
          <label className="toggle">
            <input type="checkbox" checked={autoRefresh} onChange={(e) => setAutoRefresh(e.target.checked)} />
            Auto-refresh every {REFRESH_MS / 1000}s
          </label>
          <button type="button" onClick={() => void load()} disabled={refreshing}>
            {refreshing ? 'Refreshing…' : 'Refresh'}
          </button>
        </div>
      </header>

      {state.kind === 'loading' && <p className="muted">Loading status…</p>}

      {state.kind === 'error' && (
        <div className="banner banner-down">
          <strong>Could not load the status.</strong> {state.message}. Is the app running?
        </div>
      )}

      {status && (
        <>
          {status.warnings.length > 0 && (
            <div className={`banner ${status.health === 'DOWN' ? 'banner-down' : 'banner-warn'}`}>
              <ul>
                {status.warnings.map((w) => <li key={w}>{w}</li>)}
              </ul>
            </div>
          )}

          <div className="grid">
            {connections && <ConnectionsCard connections={connections} onChange={load} />}
            {connections && <RepliesCard refreshKey={loads} onChange={load} />}
            <ConnectionCard status={status} />
            {status.migrations && <MigrationsCard migrations={status.migrations} />}
            <RetentionCard retention={status.retention} />
            {status.sync && <SyncCard sync={status.sync} />}
            <ActivityCard activity={status.recentActivity} />
            {status.tables.length > 0 && <TablesCard tables={status.tables} />}
          </div>
        </>
      )}
    </main>
  );
}

function HealthBadge({ health }: { health: Health }) {
  const label = { OK: 'Healthy', WARNING: 'Needs attention', DOWN: 'Down' }[health];
  return <span className={`badge badge-${health.toLowerCase()}`}>{label}</span>;
}

function Stats({ items }: { items: [label: string, value: ReactNode][] }) {
  return (
    <dl className="stats">
      {items.map(([label, value]) => (
        <div key={label}>
          <dt>{label}</dt>
          <dd>{value}</dd>
        </div>
      ))}
    </dl>
  );
}

function ConnectionCard({ status }: { status: DatabaseStatus }) {
  const c = status.connection;
  if (!c.up) {
    return (
      <Card title="Connection">
        <p className="error-text">{c.error ?? 'Unreachable'}</p>
      </Card>
    );
  }
  const pool = c.pool;
  return (
    <Card title="Connection">
      <Stats
        items={[
          ['Database', c.databaseName],
          ['PostgreSQL', c.serverVersion],
          ['Size', formatBytes(c.databaseSizeBytes)],
          ['Query latency', c.latencyMs == null ? '—' : `${c.latencyMs} ms`],
          ['Server started', <span title={formatDate(c.serverStartedAt)}>{formatRelative(c.serverStartedAt)}</span>],
        ]}
      />
      {pool && (
        <div className="pool">
          <div className="pool-label">
            <span>Connection pool</span>
            <span className="muted">
              {pool.active} active · {pool.idle} idle · {pool.max} max
              {pool.waiting > 0 && <> · <strong>{pool.waiting} waiting</strong></>}
            </span>
          </div>
          <div className="meter" role="meter" aria-valuemin={0} aria-valuemax={pool.max} aria-valuenow={pool.active}>
            <div className="meter-active" style={{ width: `${(pool.active / pool.max) * 100}%` }} />
            <div className="meter-idle" style={{ width: `${(pool.idle / pool.max) * 100}%` }} />
          </div>
        </div>
      )}
    </Card>
  );
}

function MigrationsCard({ migrations: m }: { migrations: Migrations }) {
  return (
    <Card title="Migrations (Flyway)">
      {m.error ? (
        <p className="error-text">{m.error}</p>
      ) : (
        <>
          <Stats
            items={[
              ['Schema version', m.currentVersion ? `v${m.currentVersion}` : 'empty'],
              ['Applied', m.applied],
              ['Pending', <span className={m.pending ? 'warn-text' : ''}>{m.pending}</span>],
              ['Failed', <span className={m.failed ? 'error-text' : ''}>{m.failed}</span>],
            ]}
          />
          <div className="table-wrap">
            <table>
              <thead>
                <tr><th>Version</th><th>Description</th><th>State</th><th>Installed</th></tr>
              </thead>
              <tbody>
                {m.items.map((it) => (
                  <tr key={`${it.version}-${it.description}`}>
                    <td className="mono">{it.version ?? '—'}</td>
                    <td>{it.description}</td>
                    <td><span className={`pill pill-${stateTone(it.state)}`}>{it.state}</span></td>
                    <td title={formatDate(it.installedOn)}>{formatRelative(it.installedOn)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </>
      )}
    </Card>
  );
}

function stateTone(state: string): 'ok' | 'warn' | 'bad' {
  const s = state.toLowerCase();
  if (s.includes('fail')) return 'bad';
  if (s === 'success' || s === 'baseline') return 'ok';
  return 'warn';
}

function RetentionCard({ retention: r }: { retention: Retention }) {
  // From the latest retention.* audit event, so it survives restarts (ADR 0004).
  const lastRun = r.lastRunResult === 'failed'
    ? <span className="error-text" title={formatDate(r.lastRunAt)}>failed {formatRelative(r.lastRunAt)}</span>
    : r.lastRunResult === 'skipped'
      ? <span className="muted" title={formatDate(r.lastRunAt)}>skipped {formatRelative(r.lastRunAt)} (another instance)</span>
      : r.lastRunAt
        ? <span title={formatDate(r.lastRunAt)}>{formatRelative(r.lastRunAt)}</span>
        : <span className="muted">never</span>;
  return (
    <Card title="Retention">
      <Stats
        items={[
          ['Scheduled', r.enabled ? 'On' : <span className="warn-text">Off</span>],
          ['Next run', <span title={`cron: ${r.cron}`}>{formatRelative(r.nextRunAt)}</span>],
          ['Last run', lastRun],
          ['Logs kept', `errors ${r.syncErrorDays}d · runs ${r.syncRunDays}d · audit ${r.auditEventDays}d`],
        ]}
      />
      {r.lastRunCounts && (
        <p className="muted small">
          Last run purged or deleted:{' '}
          {Object.entries(r.lastRunCounts).map(([k, v]) => `${k} ${v}`).join(' · ')}
        </p>
      )}
      <div className="table-wrap">
        <table>
          <thead>
            <tr><th>Provider</th><th>Keep content</th><th className="num">Held</th><th className="num">Purged</th><th className="num">Past limit</th></tr>
          </thead>
          <tbody>
            {r.providers.map((p) => (
              <tr key={p.code}>
                <td>{p.displayName}</td>
                <td>{p.contentRetentionDays ? `${p.contentRetentionDays} days` : 'no limit'}</td>
                <td className="num">{formatNumber(p.liveRecords)}</td>
                <td className="num">{formatNumber(p.purgedRecords)}</td>
                <td className={`num${p.dueForPurge ? ' warn-text' : ''}`}>{formatNumber(p.dueForPurge)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <p className="muted small">“Past limit” rows are cleared on the next retention run.</p>
    </Card>
  );
}

function SyncCard({ sync: s }: { sync: Sync }) {
  const runs = s.runsLast24h;
  return (
    <Card title="Synchronization">
      <Stats
        items={[
          ['Polling configs', `${s.enabledConfigs} enabled of ${s.pollingConfigs}`],
          ['Due now', s.dueNow],
          ['Failing', <span className={s.failingConfigs ? 'error-text' : ''}>{s.failingConfigs}</span>],
          ['Errors (24 h)', <span className={s.errorsLast24h ? 'warn-text' : ''}>{s.errorsLast24h}</span>],
        ]}
      />
      <div className="runs">
        <span className="muted small">Runs in the last 24 h</span>
        <div className="run-pills">
          <span className="pill pill-ok">{runs.SUCCEEDED ?? 0} succeeded</span>
          <span className="pill pill-warn">{runs.PARTIAL ?? 0} partial</span>
          <span className="pill pill-bad">{runs.FAILED ?? 0} failed</span>
          <span className="pill">{runs.RUNNING ?? 0} running</span>
        </div>
      </div>
      {s.recentErrors.length > 0 ? (
        <ul className="errors">
          {s.recentErrors.map((e, i) => (
            <li key={i}>
              <div className="error-meta">
                <span className="mono">{e.errorCode ?? 'error'}{e.httpStatus ? ` · HTTP ${e.httpStatus}` : ''}</span>
                <span className="muted" title={formatDate(e.occurredAt)}>{formatRelative(e.occurredAt)}</span>
              </div>
              <div>{e.message}</div>
            </li>
          ))}
        </ul>
      ) : (
        <p className="muted small">No sync errors recorded.</p>
      )}
    </Card>
  );
}

const RESOURCE_LABEL: Record<ConfigurationRow['resourceType'], string> = {
  LOCATIONS: 'Locations',
  REVIEWS: 'Reviews',
  INTERACTIONS: 'Replies & comments',
};

const ACCOUNT_TONE: Record<string, 'ok' | 'warn' | 'bad'> = {
  ACTIVE: 'ok', REAUTH_REQUIRED: 'bad', ERROR: 'bad', DISCONNECTED: 'warn',
};

function configState(c: ConfigurationRow): { label: string; tone: 'ok' | 'warn' | 'bad' | '' } {
  if (c.running) return { label: 'Syncing…', tone: '' };
  if (!c.enabled) return { label: 'Off', tone: 'warn' };
  if (c.locationStatus && c.locationStatus !== 'ACTIVE') return { label: c.locationStatus.toLowerCase().replace(/_/g, ' '), tone: 'warn' };
  if (c.consecutiveFailures > 0) return { label: `Failing (${c.consecutiveFailures})`, tone: 'bad' };
  if (c.lastRunStatus === 'PARTIAL') return { label: 'Partial', tone: 'warn' };
  if (!c.lastSuccessAt) return { label: 'Not synced yet', tone: '' };
  return { label: 'OK', tone: 'ok' };
}

/** Sync now and Test connection (ADR 0005). Both are recorded in audit_events. */
const GOOGLE = 'GOOGLE_BUSINESS_PROFILE';
const GOOGLE_START_URL = '/api/oauth/google/start';
const ATTEMPT_TONE: Record<OAuthAttempt['status'], 'ok' | 'warn' | 'bad'> = {
  CONNECTED: 'ok', PENDING: 'warn', USED: 'warn', EXPIRED: 'warn', FAILED: 'bad',
};

/** The result the OAuth callback put in the URL (`?oauth=connected|failed`), shown once. */
function oauthResultMessage(): string | null {
  const params = new URLSearchParams(window.location.search);
  const result = params.get('oauth');
  if (!result) return null;
  params.delete('oauth');
  const query = params.toString();
  window.history.replaceState(null, '', window.location.pathname + (query ? `?${query}` : '') + window.location.hash);
  return result === 'connected' ? 'Google account connected. The first sync starts shortly.'
    : 'Connecting the Google account failed; see Connection attempts below.';
}

function ConnectionsCard({ connections, onChange }: { connections: Connections; onChange: () => Promise<void> }) {
  const [busy, setBusy] = useState<string | null>(null);
  const [message, setMessage] = useState<string | null>(() => oauthResultMessage());

  async function post(key: string, url: string, describe: (code: number, body: { status?: string; state?: string }) => string) {
    setBusy(key);
    setMessage(null);
    try {
      const res = await fetch(url, { method: 'POST', headers: { Accept: 'application/json' } });
      const body = res.headers.get('content-type')?.includes('json') ? await res.json() : {};
      setMessage(describe(res.status, body));
    } catch (e) {
      setMessage(`Request failed: ${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setBusy(null);
      await onChange();
    }
  }

  const syncNow = (c: ConfigurationRow) =>
    post(c.id, `/api/sync/configurations/${c.id}`, (code, body) =>
      code === 202 ? `${RESOURCE_LABEL[c.resourceType]} sync started.`
        : code === 409 ? (body.status === 'DISCONNECTED' ? 'The account is disconnected.' : 'Already syncing this connection.')
          : `Could not start the sync (HTTP ${code}).`);

  const testConnection = (accountId: string) =>
    post(accountId, `/api/sync/accounts/${accountId}/check`, (code, body) =>
      code === 200 ? `Connection check: ${(body.state ?? 'unknown').toLowerCase().replace(/_/g, ' ')}.`
        : code === 409 ? 'The account is disconnected.' : `Could not check the connection (HTTP ${code}).`);

  const disconnect = (a: AccountRow) => {
    const sharing = connections.accounts.filter(({ account }) => account.status !== 'DISCONNECTED' && account.providerCode === a.providerCode).length;
    const ok = window.confirm(
      `Disconnect ${a.displayName ?? a.externalAccountId}?

This revokes this app's access at ${a.providerName}, deletes the stored tokens, ` +
      `and stops syncing every account that came from the same sign-in${sharing > 1 ? ' (possibly several accounts listed here)' : ''}. ` +
      `Their synced content is purged by the retention job. You can connect again later.`);
    if (!ok) return;
    return post(`disconnect-${a.id}`, `/api/oauth/accounts/${a.id}/disconnect`, (code, body) =>
      code === 200 ? ((body as { message?: string }).message ?? 'Disconnected.')
        : code === 409 ? 'The account is already disconnected or has no OAuth grant.' : `Could not disconnect (HTTP ${code}).`);
  };

  return (
    <Card title="Connections" wide>
      {connections.googleConnectAvailable && (
        <p>
          <a className="button" href={GOOGLE_START_URL}>Connect Google account</a>{' '}
          <span className="muted small">Opens Google's consent screen; you return here afterwards.</span>
        </p>
      )}
      {message && <p className="small" role="status">{message}</p>}
      {connections.accounts.length === 0 ? (
        <p className="muted small">No connected accounts yet.</p>
      ) : (
        connections.accounts.map(({ account: a, configurations }) => (
          <div key={a.id} className="connection">
            <div className="connection-head">
              <div>
                <strong>{a.displayName ?? a.externalAccountId}</strong>{' '}
                <span className="muted small">{a.providerName} · {a.organizationName}</span>
              </div>
              <div className="connection-actions">
                <span className={`pill pill-${ACCOUNT_TONE[a.status] ?? 'warn'}`}>{a.status.toLowerCase().replace(/_/g, ' ')}</span>
                <span className="muted small" title={formatDate(a.lastCheckedAt)}>
                  checked {a.lastCheckedAt ? formatRelative(a.lastCheckedAt) : 'never'}
                </span>
                <button type="button" disabled={busy !== null} onClick={() => void testConnection(a.id)}>
                  {busy === a.id ? 'Checking…' : 'Test connection'}
                </button>
                {a.providerCode === GOOGLE && a.status !== 'ACTIVE' && connections.googleConnectAvailable && (
                  <a className="button" href={GOOGLE_START_URL}>Reconnect</a>
                )}
                {a.providerCode === GOOGLE && a.status !== 'DISCONNECTED' && (
                  <button type="button" disabled={busy !== null} onClick={() => void disconnect(a)}>
                    {busy === `disconnect-${a.id}` ? 'Disconnecting…' : 'Disconnect'}
                  </button>
                )}
              </div>
            </div>
            <div className="table-wrap">
              <table>
                <thead>
                  <tr><th>What</th><th>State</th><th>Last success</th><th>Next run</th><th>Every</th><th /></tr>
                </thead>
                <tbody>
                  {configurations.map((c) => {
                    const s = configState(c);
                    return (
                      <tr key={c.id}>
                        <td>{RESOURCE_LABEL[c.resourceType]}{c.locationName ? <span className="muted"> · {c.locationName}</span> : null}</td>
                        <td>
                          <span className={`pill${s.tone ? ` pill-${s.tone}` : ''}`} title={c.lastError ?? undefined}>{s.label}</span>
                        </td>
                        <td title={formatDate(c.lastSuccessAt)}>{c.lastSuccessAt ? formatRelative(c.lastSuccessAt) : '—'}</td>
                        <td title={formatDate(c.nextRunAt)}>{formatRelative(c.nextRunAt)}</td>
                        <td>{Math.round(c.intervalSeconds / 60)} min</td>
                        <td className="num">
                          <button type="button" disabled={busy !== null || c.running || a.status === 'DISCONNECTED'} onClick={() => void syncNow(c)}>
                            {busy === c.id ? 'Starting…' : 'Sync now'}
                          </button>
                        </td>
                      </tr>
                    );
                  })}
                </tbody>
              </table>
            </div>
          </div>
        ))
      )}
      {connections.recentRuns.length > 0 && (
        <div className="table-wrap">
          <table>
            <thead>
              <tr><th>Recent runs</th><th>Trigger</th><th>Result</th><th className="num">Fetched</th><th className="num">New</th><th className="num">Updated</th></tr>
            </thead>
            <tbody>
              {connections.recentRuns.map((r) => (
                <tr key={r.id}>
                  <td title={formatDate(r.startedAt)}>
                    {formatRelative(r.startedAt)} <span className="muted">· {r.resourceType.toLowerCase()}{r.locationName ? ` · ${r.locationName}` : ''}</span>
                  </td>
                  <td>{r.trigger.toLowerCase()}</td>
                  <td><span className={`pill pill-${stateTone(r.status === 'SUCCEEDED' ? 'success' : r.status === 'FAILED' ? 'failed' : 'other')}`}>{r.status.toLowerCase()}</span></td>
                  <td className="num">{formatNumber(r.fetched)}</td>
                  <td className="num">{formatNumber(r.created)}</td>
                  <td className="num">{formatNumber(r.updated)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {connections.oauthAttempts.length > 0 && (
        <div className="table-wrap">
          <table>
            <thead>
              <tr><th>Connection attempts</th><th>Result</th><th className="num">Accounts</th><th>Error</th></tr>
            </thead>
            <tbody>
              {connections.oauthAttempts.map((t) => (
                <tr key={t.id}>
                  <td title={formatDate(t.createdAt)}>{formatRelative(t.createdAt)} <span className="muted">· {t.providerCode.toLowerCase().replace(/_/g, ' ')}</span></td>
                  <td><span className={`pill pill-${ATTEMPT_TONE[t.status]}`}>{t.status.toLowerCase()}</span></td>
                  <td className="num">{t.accountsFound ?? '—'}</td>
                  <td className="small">{t.errorMessage ? <span title={t.errorCode ?? undefined}>{t.errorMessage}</span> : '—'}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      <p className="muted small">Connect, Disconnect, Sync now and Test connection are recorded in Recent activity. No login yet: this card is only on where the status screen is on.</p>
    </Card>
  );
}

function ActivityCard({ activity }: { activity: Activity[] }) {
  return (
    <Card title="Recent activity" wide>
      {activity.length === 0 ? (
        <p className="muted small">No activity recorded yet.</p>
      ) : (
        <div className="table-wrap">
          <table>
            <thead>
              <tr><th>When</th><th>Actor</th><th>Action</th><th>Target</th><th>Details</th></tr>
            </thead>
            <tbody>
              {activity.map((a, i) => (
                <tr key={`${a.occurredAt}-${i}`}>
                  <td title={formatDate(a.occurredAt)}>{formatRelative(a.occurredAt)}</td>
                  <td>{a.actorLabel ?? a.actorType.toLowerCase()}</td>
                  <td className="mono">{a.action}</td>
                  <td className="mono">{a.entityType ? `${a.entityType}${a.entityId ? ` ${a.entityId.slice(0, 8)}` : ''}` : '—'}</td>
                  <td className="mono small">{a.details ?? '—'}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      <p className="muted small">From <span className="mono">audit_events</span>, newest first.</p>
    </Card>
  );
}

function TablesCard({ tables }: { tables: TableStat[] }) {
  const totalBytes = tables.reduce((sum, t) => sum + t.totalBytes, 0);
  return (
    <Card title="Tables" wide>
      <div className="table-wrap">
        <table>
          <thead>
            <tr><th>Table</th><th className="num">Rows (est.)</th><th className="num">Size</th><th>Last analyzed</th></tr>
          </thead>
          <tbody>
            {tables.map((t) => (
              <tr key={t.name}>
                <td className="mono">{t.name}</td>
                <td className="num">{formatNumber(t.estimatedRows)}</td>
                <td className="num">{formatBytes(t.totalBytes)}</td>
                <td title={formatDate(t.lastAnalyzedAt)}>{formatRelative(t.lastAnalyzedAt)}</td>
              </tr>
            ))}
          </tbody>
          <tfoot>
            <tr><td>{tables.length} tables</td><td /><td className="num">{formatBytes(totalBytes)}</td><td /></tr>
          </tfoot>
        </table>
      </div>
    </Card>
  );
}
