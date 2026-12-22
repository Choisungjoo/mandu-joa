import { apiFetch } from './api';
import { useState } from 'react';
import { Card } from './Card';
import { formatDate, formatNumber, formatRelative, stateTone } from './format';
import type { AccountRow, ConfigurationRow, Connections, OAuthAttempt } from './types';

// The Connections screen (ADR 0005, ADR 0006 section 4): connected accounts, what is synced and
// when, recent sync runs and Google connection attempts.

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
  // The router keeps its place in the history in this state, so it stays.
  window.history.replaceState(window.history.state, '', window.location.pathname + (query ? `?${query}` : '') + window.location.hash);
  return result === 'connected' ? 'Google account connected. The first sync starts shortly.'
    : 'Connecting the Google account failed; see Connection attempts below.';
}

/** Accounts, syncs and their actions (ADR 0005, 0006); every action is recorded in audit_events. */
export function ConnectionsCard({ connections, onChange }: { connections: Connections; onChange: () => Promise<void> }) {
  const [busy, setBusy] = useState<string | null>(null);
  const [message, setMessage] = useState<string | null>(() => oauthResultMessage());

  async function post(key: string, url: string, describe: (code: number, body: { status?: string; state?: string }) => string) {
    setBusy(key);
    setMessage(null);
    try {
      const res = await apiFetch(url, { method: 'POST' });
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
        connections.accounts.map(({ account: a, configurations, canReconnect, canDisconnect }) => (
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
                <button type="button" className="button-secondary" disabled={busy !== null} onClick={() => void testConnection(a.id)}>
                  {busy === a.id ? 'Checking…' : 'Test connection'}
                </button>
                {canReconnect && (
                  <a className="button" href={GOOGLE_START_URL}>Reconnect</a>
                )}
                {canDisconnect && (
                  <button type="button" className="button-danger" disabled={busy !== null} onClick={() => void disconnect(a)}>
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
                          <button type="button" className="button-secondary" disabled={busy !== null || c.running || a.status === 'DISCONNECTED'} onClick={() => void syncNow(c)}>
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
      <p className="muted small">Connect, Disconnect, Sync now and Test connection are recorded in the audit log. No login yet: these screens are off in production.</p>
    </Card>
  );
}
