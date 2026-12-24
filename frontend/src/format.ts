const dateTime = new Intl.DateTimeFormat(undefined, { dateStyle: 'medium', timeStyle: 'medium' });
const integer = new Intl.NumberFormat();

export function formatDate(iso: string | null | undefined): string {
  return iso ? dateTime.format(new Date(iso)) : '—';
}

export function formatNumber(n: number | null | undefined): string {
  return n == null ? '—' : integer.format(n);
}

export function formatBytes(bytes: number | null | undefined): string {
  if (bytes == null) return '—';
  const units = ['B', 'KB', 'MB', 'GB', 'TB'];
  let value = bytes;
  let unit = 0;
  while (value >= 1024 && unit < units.length - 1) {
    value /= 1024;
    unit++;
  }
  return `${value.toFixed(unit === 0 ? 0 : 1)} ${units[unit]}`;
}

/** "3 min ago" / "in 5 h" relative to now. */
export function formatRelative(iso: string | null | undefined, now = Date.now()): string {
  if (!iso) return '—';
  const diffSec = Math.round((new Date(iso).getTime() - now) / 1000);
  const abs = Math.abs(diffSec);
  // Server and browser clocks differ slightly; "in 0 s" for something that just happened reads oddly.
  if (abs < 5) return 'just now';
  const [value, unit] =
    abs < 60 ? [abs, 's'] :
    abs < 3600 ? [Math.round(abs / 60), 'min'] :
    abs < 86400 ? [Math.round(abs / 3600), 'h'] :
    [Math.round(abs / 86400), 'd'];
  return diffSec >= 0 ? `in ${value} ${unit}` : `${value} ${unit} ago`;
}

/** "now", "12m", "3h", "4d": the time in a list row. */
export function formatShort(iso: string | null | undefined, now = Date.now()): string {
  if (!iso) return '';
  const min = Math.max(0, Math.round((now - new Date(iso).getTime()) / 60_000));
  return min < 1 ? 'now' : min < 60 ? `${min}m` : min < 1440 ? `${Math.round(min / 60)}h` : `${Math.round(min / 1440)}d`;
}

/** The clock time today, with the day in front for older times. */
export function formatClock(iso: string): string {
  const at = new Date(iso);
  const time = at.toLocaleTimeString(undefined, { hour: '2-digit', minute: '2-digit', hour12: false });
  return at.toDateString() === new Date().toDateString() ? time
    : `${at.toLocaleDateString(undefined, { day: 'numeric', month: 'short' })} ${time}`;
}

/** "Every 15 min", "Every hour", "Once a day". */
export function formatInterval(seconds: number): string {
  const min = Math.max(1, Math.round(seconds / 60));
  if (min === 1440) return 'Once a day';
  if (min === 60) return 'Every hour';
  return min % 60 === 0 ? `Every ${min / 60} h` : `Every ${min} min`;
}

/** Pill tone for a run or migration state: failed → bad, success → ok, anything else → warn. */
export function stateTone(state: string): 'ok' | 'warn' | 'bad' {
  const s = state.toLowerCase();
  if (s.includes('fail')) return 'bad';
  if (s === 'success' || s === 'baseline') return 'ok';
  return 'warn';
}
