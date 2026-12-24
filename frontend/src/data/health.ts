import { formatRelative } from '../format';
import { providerName } from '../labels';
import type { AccountView, Connections } from '../types';

/** What the Overview says about the connections (ADR 0010, amendment 2026-12-24). */
export type Health = { problem: boolean; text: string; strong?: string; accountId?: string; providers: string[] };

export function health(connections: Connections): Health {
  const all = connections.accounts.filter((a) => a.state !== 'DISCONNECTED');
  const providers = [...new Set(all.map((a) => a.account.providerCode))];
  if (all.length === 0) return { problem: false, text: 'Connect your first platform', providers };

  const last = (a: AccountView) => (a.lastSuccessAt ? ` Last checked ${formatRelative(a.lastSuccessAt)}` : '');
  const count = (list: AccountView[]) => {
    const platforms = new Set(list.map((a) => a.account.providerCode)).size;
    // Two accounts of one platform are not two platforms.
    const noun = platforms === list.length ? 'platform' : 'account';
    return `${list.length} ${noun}${list.length === 1 ? '' : 's'}`;
  };

  const bad = all.filter((a) => a.state === 'RECONNECT' || a.state === 'FAILING');
  if (bad.length > 1) return { problem: true, text: `${count(bad)} need attention`, providers };
  if (bad.length === 1) {
    const [a] = bad;
    const name = providerName(a.account.providerCode);
    return {
      problem: true, providers, accountId: a.account.id, text: last(a),
      strong: a.state === 'RECONNECT' ? `Reconnect ${name}.` : `${name} could not be checked.`,
    };
  }
  // The oldest last check counts, so one silent platform cannot hide behind the others.
  const times = all.map((a) => a.lastSuccessAt).filter((t): t is string => t != null).sort();
  if (times.length === 0) return { problem: false, text: 'First check is running', providers };
  return { problem: false, text: `${count(all)} connected. Last checked ${formatRelative(times[0])}`, providers };
}
