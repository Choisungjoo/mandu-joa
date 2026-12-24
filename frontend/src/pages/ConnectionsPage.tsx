import { Alert, Button } from '@mantine/core';
import { IconArrowLeft } from '@tabler/icons-react';
import { useState } from 'react';
import { Link, useParams } from 'react-router';
import { send } from '../api';
import { useLoaded } from '../data/useLoaded';
import { formatClock, formatDate, formatInterval, formatRelative } from '../format';
import { problemWords, providerName } from '../labels';
import { useDesktop } from '../shell/useDesktop';
import type { AccountView, ConfigurationRow, Connections, RunRow } from '../types';
import { Dialog, Empty, Go, LoadError, Page, PlatformIcon, Tag, Waiting } from '../ui/bits';

// Connections (ADR 0010, amendment 2026-12-24): the accounts, how each is doing, this week's problems
// and the recent checks. Connecting and reconnecting open the platform's own sign-in page. Every
// action is recorded in the audit log by the server.

const GOOGLE_START_URL = '/api/oauth/google/start';
const CHECKS = 5;

/** The result the OAuth callback put in the address (`?oauth=connected|failed`), shown once. */
function oauthResult(): 'connected' | 'failed' | null {
  const params = new URLSearchParams(window.location.search);
  const result = params.get('oauth');
  if (!result) return null;
  params.delete('oauth');
  const query = params.toString();
  // The router keeps its place in the history in this state, so it stays.
  window.history.replaceState(window.history.state, '', window.location.pathname + (query ? `?${query}` : '') + window.location.hash);
  return result === 'connected' ? 'connected' : 'failed';
}

/** What needs the person comes first. */
const ORDER: Record<AccountView['state'], number> = { RECONNECT: 0, FAILING: 0, FIRST_CHECK: 1, CONNECTED: 1, DISCONNECTED: 2 };

function StateMark({ state }: { state: AccountView['state'] }) {
  switch (state) {
    case 'CONNECTED': return <Tag tone="ok">Connected</Tag>;
    case 'FIRST_CHECK': return <Tag tone="ok">First check</Tag>;
    case 'RECONNECT': return <Tag tone="warn">Reconnect</Tag>;
    case 'FAILING': return <Tag tone="bad">Not working</Tag>;
    case 'DISCONNECTED': return <Tag tone="off">Disconnected</Tag>;
  }
}

const accountName = (a: AccountView) => a.account.displayName ?? a.account.externalAccountId;

export function ConnectionsPage() {
  const { id } = useParams();
  const desktop = useDesktop();
  const { data, error, reload } = useLoaded<Connections>('/api/sync/connections');
  const [result] = useState(oauthResult);
  if (!data) return <Page title="Connections"><Waiting error={error} /></Page>;

  const c = data[0];
  const accounts = [...c.accounts].sort((a, b) => ORDER[a.state] - ORDER[b.state]);
  const current = id ? accounts.find((a) => a.account.id === id) : desktop ? accounts[0] : undefined;
  const attempt = c.oauthAttempts[0];
  // The latest sign-in failed: said here until a later one works, not only right after it.
  const failed = attempt?.status === 'FAILED' ? attempt : undefined;
  const connect = c.googleConnectAvailable
    ? <Button component="a" href={GOOGLE_START_URL} variant={accounts.length ? 'outline' : 'filled'}>Connect an account</Button>
    : <p className="note">Connecting accounts is off here: no platform is set up for it.</p>;

  return (
    <Page title="Connections" className="desk" open={!!id}>
      <section className="list" aria-label="Accounts">
        <header className="sh"><h1>Connections</h1></header>
        <LoadError error={error} />
        {result === 'connected' && !failed && <Alert color="green" role="status">Connected. The first check starts shortly.</Alert>}
        {result === 'failed' && !failed && <Alert color="red" role="status">The account was not connected.</Alert>}
        {failed && (
          <Alert color="red" title={`Connecting ${providerName(failed.providerCode)} did not work`}>
            {failed.errorMessage ?? 'The sign-in was not finished.'} ({formatRelative(failed.completedAt ?? failed.createdAt)})
          </Alert>
        )}
        {accounts.length === 0
          ? <Empty title="No accounts yet"><p>Connect the account that manages your stores.</p>{connect}</Empty>
          : (
            <>
              <ul className="rows">
                {accounts.map((a) => (
                  <li key={a.account.id}>
                    <Link to={`/app/connections/${a.account.id}`} className="row" aria-current={(desktop && a === current) || undefined}>
                      <span className="tile none"><PlatformIcon code={a.account.providerCode} size={23} /></span>
                      <span className="rt">
                        <span className="l1"><b>{providerName(a.account.providerCode)}</b></span>
                        <span className="l3"><span>{accountName(a)}</span><StateMark state={a.state} /></span>
                      </span>
                    </Link>
                  </li>
                ))}
              </ul>
              <footer>{connect}</footer>
            </>
          )}
      </section>
      <section className="detail" aria-label="Account">
        {current
          ? <Account key={current.account.id} view={current} data={c} onChanged={reload} />
          : id ? <Empty title="This account is not here"><Go to="/app/connections">Back to the accounts</Go></Empty> : null}
      </section>
    </Page>
  );
}

/** Only these run: the others are off, or belong to a store that is no longer active. */
const runs = (c: ConfigurationRow) => c.enabled && (!c.locationStatus || c.locationStatus === 'ACTIVE');

const WHAT: Record<string, [string, string]> = { LOCATIONS: ['store', 'stores'], REVIEWS: ['review', 'reviews'], INTERACTIONS: ['reply or comment', 'replies and comments'] };

function runText(r: RunRow): string {
  const [one, many] = WHAT[r.resourceType] ?? ['item', 'items'];
  const what = r.status === 'RUNNING' ? 'checking now'
    : r.status === 'FAILED' ? 'could not be checked'
      : r.status === 'PARTIAL' ? 'only partly checked'
        : r.created > 0 ? `${r.created} new ${r.created === 1 ? one : many}` : `no new ${many}`;
  return `${r.locationName ?? 'Account'}, ${what}`;
}

function Account({ view, data, onChanged }: { view: AccountView; data: Connections; onChanged: () => Promise<void> }) {
  const [busy, setBusy] = useState<'check' | 'test' | 'disconnect' | null>(null);
  const [message, setMessage] = useState<{ ok: boolean; text: string } | null>(null);
  const [asking, setAsking] = useState(false);
  const [checks, setChecks] = useState(0);
  const [details, setDetails] = useState<string | null>(null);

  const a = view.account;
  const name = providerName(a.providerCode);
  const active = view.configurations.filter(runs);
  const reviews = active.filter((c) => c.resourceType === 'REVIEWS');
  const nextRun = active.map((c) => c.nextRunAt).sort()[0];
  const everys = [...new Set((reviews.length ? reviews : active).map((c) => c.intervalSeconds))].sort((x, y) => x - y);
  const stores = [...new Set(active.map((c) => c.locationName).filter((n): n is string => !!n))];
  const history = data.recentRuns.filter((r) => r.accountId === a.id);
  const problems = data.recentProblems.filter((p) => p.accountId === a.id);
  const off = view.state === 'DISCONNECTED';
  const sharing = data.accounts.filter((o) => o.state !== 'DISCONNECTED' && o.account.providerCode === a.providerCode).length > 1;

  async function act(kind: 'check' | 'test' | 'disconnect', work: () => Promise<{ ok: boolean; text: string }>) {
    setBusy(kind);
    setMessage(null);
    setMessage(await work());
    await onChanged();
    setBusy(null);
  }

  // One press checks everything this account syncs; each check is its own run on the server.
  const checkNow = () => act('check', async () => {
    let started = 0;
    let refused = 0;
    for (const c of active) {
      const res = await send('POST', `/api/sync/configurations/${c.id}`);
      if (res.status === 202) started++;
      // 409: that one is being checked already.
      else if (res.status !== 409) refused++;
      if (res.error) return { ok: false, text: res.error };
    }
    if (refused > 0) return { ok: false, text: `${refused} of ${active.length} checks could not start. Try again in a moment.` };
    return { ok: true, text: started > 0 ? 'Checking now. New reviews appear in the inbox.' : 'It is being checked already.' };
  });
  const test = () => act('test', async () => {
    const res = await send('POST', `/api/sync/accounts/${a.id}/check`);
    if (!res.ok) return { ok: false, text: res.error ?? 'The connection could not be tested.' };
    if (res.body.state === 'ACTIVE') return { ok: true, text: `${name} answers, the sign-in works.` };
    return { ok: false, text: typeof res.body.message === 'string' ? res.body.message : `${name} did not accept the sign-in.` };
  });
  const disconnect = () => { setAsking(false); void act('disconnect', async () => {
    const res = await send('POST', `/api/oauth/accounts/${a.id}/disconnect`);
    const said = typeof res.body.message === 'string' ? res.body.message : undefined;
    return res.ok ? { ok: true, text: said ?? 'Disconnected.' } : { ok: false, text: res.error ?? said ?? 'The account could not be disconnected.' };
  }); };

  const ago = view.lastSuccessAt ? formatRelative(view.lastSuccessAt) : null;
  const lead = {
    CONNECTED: 'Everything is up to date.',
    FIRST_CHECK: 'The first check is running.',
    RECONNECT: `${name} ended the sign-in. Reconnect to get new reviews again.`,
    FAILING: `${name} could not be checked. The app keeps trying.`,
    DISCONNECTED: 'This account is disconnected and no longer checked.',
  }[view.state];

  return (
    <article className="thread">
      <p className="src">
        <Link className="back" to="/app/connections" aria-label="Back to the list"><IconArrowLeft size={25} /></Link>
        <PlatformIcon code={a.providerCode} /><span><b>{name}</b>, {accountName(view)}</span><StateMark state={view.state} />
      </p>
      <div className="scroll">
        <p className="lead">{lead}</p>
        <div className="acts">
          {view.canReconnect && <Button component="a" href={GOOGLE_START_URL}>Reconnect</Button>}
          {!off && view.state !== 'RECONNECT' && active.length > 0 && <Button variant="outline" loading={busy === 'check'} disabled={busy !== null} onClick={() => void checkNow()}>Check now</Button>}
          {!off && <Button variant="outline" loading={busy === 'test'} disabled={busy !== null} onClick={() => void test()}>Test the sign-in</Button>}
        </div>
        {message && <p className={message.ok ? 'said' : 'said bad'} role="status">{message.text}</p>}
        {!off && (
          <>
            <div className="facts">
              <div className="fact"><b>Last checked</b><span title={formatDate(view.lastSuccessAt)}>{ago ?? 'Not yet'}</span></div>
              <div className="fact"><b>Next check</b><span title={formatDate(nextRun)}>
                {view.state === 'RECONNECT' ? 'After you reconnect' : !nextRun ? 'None' : new Date(nextRun).getTime() <= Date.now() ? 'Now' : formatRelative(nextRun)}
              </span></div>
              {everys.length > 0 && <div className="fact"><b>How often</b><span>{everys.map(formatInterval).join(', ')}</span></div>}
              <div className="fact"><b>Stores</b><span>{stores.join(', ') || 'None yet'}</span></div>
            </div>
            <Go to="/app/locations">See the stores</Go>
          </>
        )}
        <h2 className="sub">Problems this week</h2>
        {problems.length === 0 ? <p className="past">None.</p> : (
          <ul className="runs">
            {problems.map((p) => (
              <li key={p.id}>
                <time title={formatDate(p.occurredAt)}>{formatClock(p.occurredAt)}</time>
                <div>
                  {name} {problemWords(p.errorCode)}{p.locationName ? ` (${p.locationName})` : ''}
                  <button type="button" className="mini" aria-expanded={details === p.id} onClick={() => setDetails(details === p.id ? null : p.id)}>{details === p.id ? 'Hide the details' : 'Show the details'}</button>
                  {details === p.id && <code>{[p.errorCode, p.message].filter(Boolean).join(': ')}</code>}
                </div>
              </li>
            ))}
          </ul>
        )}
        <h2 className="sub">Recent checks</h2>
        {history.length === 0 ? <p className="past">None yet.</p> : (
          <>
            {checks > 0 && (
              <ul className="runs">
                {history.slice(0, checks).map((r) => (
                  <li key={r.id} className={r.status === 'FAILED' ? 'bad' : undefined}><time title={formatDate(r.startedAt)}>{formatClock(r.startedAt)}</time><div>{runText(r)}</div></li>
                ))}
              </ul>
            )}
            <div className="acts">
              {checks === 0
                ? <button type="button" className="mini" aria-expanded="false" onClick={() => setChecks(CHECKS)}>Show recent checks</button>
                : (
                  <>
                    {checks < history.length && <button type="button" className="mini" onClick={() => setChecks(checks + CHECKS)}>Show more</button>}
                    <button type="button" className="mini" onClick={() => setChecks(0)}>Hide</button>
                  </>
                )}
            </div>
          </>
        )}
        {view.canDisconnect && <div className="leave"><Button className="danger" variant="outline" loading={busy === 'disconnect'} disabled={busy !== null} onClick={() => setAsking(true)}>Disconnect</Button></div>}
      </div>
      <Dialog opened={asking} onClose={() => setAsking(false)} title={`Disconnect ${name}?`}>
        <p>
          New reviews stop coming in. The app gives up its access at {name}, deletes the stored sign-in, and stops checking
          every account that came from the same sign-in{sharing ? ', possibly several of the ones listed here' : ''}. What was
          stored from them is removed later. You can connect again at any time.
        </p>
        <div className="acts">
          <Button variant="outline" onClick={() => setAsking(false)}>Keep it</Button>
          <Button className="danger" variant="outline" onClick={disconnect}>Disconnect</Button>
        </div>
      </Dialog>
    </article>
  );
}
