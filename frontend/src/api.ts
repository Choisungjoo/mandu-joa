import type { Role } from './labels';
// Every call to the app's API goes through apiFetch (ADR 0009): it sends the session cookie, adds the
// CSRF token to every change, and sends a signed-out user to the login page. Nothing about the
// session is kept in the browser's storage; the cookies are the app's.

export const LOGIN_PATH = '/app/login';
const CSRF_COOKIE = 'XSRF-TOKEN';
const CSRF_HEADER = 'X-XSRF-TOKEN';
const SAFE = new Set(['GET', 'HEAD', 'OPTIONS']);

function csrfToken(): string | null {
  const match = document.cookie.split('; ').find((c) => c.startsWith(`${CSRF_COOKIE}=`));
  return match ? decodeURIComponent(match.slice(CSRF_COOKIE.length + 1)) : null;
}

/** Every response carries the token cookie; a GET fetches one when the browser has none yet. */
async function ensureCsrfToken(): Promise<string | null> {
  const token = csrfToken();
  if (token) return token;
  await fetch('/api/auth/me', { headers: { Accept: 'application/json' }, cache: 'no-store', credentials: 'same-origin' });
  return csrfToken();
}

/** Where the login page sends the user back to: only this app's own pages. */
export function safeNext(next: string | null): string {
  return next && next.startsWith('/app/') && !next.startsWith('//') && next !== LOGIN_PATH ? next : '/app/';
}

export function goToLogin() {
  const here = window.location.pathname + window.location.search;
  window.location.assign(`${LOGIN_PATH}?next=${encodeURIComponent(safeNext(here))}`);
}

/**
 * fetch for the API. A 401 means the session ended: the browser goes to the login page, and the
 * returned promise never settles, so the screen does not show an error meanwhile.
 */
export async function apiFetch(url: string, init: RequestInit = {}, options: { redirectOn401?: boolean } = {}): Promise<Response> {
  const method = (init.method ?? 'GET').toUpperCase();
  const headers = new Headers(init.headers);
  if (!headers.has('Accept')) headers.set('Accept', 'application/json');
  if (!SAFE.has(method)) {
    const token = await ensureCsrfToken();
    if (token) headers.set(CSRF_HEADER, token);
  }
  const res = await fetch(url, { ...init, method, headers, credentials: 'same-origin', cache: init.cache ?? 'no-store' });
  if (res.status === 401 && options.redirectOn401 !== false) {
    goToLogin();
    return new Promise<Response>(() => {});
  }
  return res;
}

/** A change sent as JSON: the status and the answer's body, or a plain message when the app can't be reached. */
export async function send(method: string, url: string, body?: unknown): Promise<{ status: number; ok: boolean; body: Record<string, unknown>; error?: string }> {
  try {
    const res = await apiFetch(url, {
      method,
      headers: body === undefined ? undefined : { 'Content-Type': 'application/json' },
      body: body === undefined ? undefined : JSON.stringify(body),
    });
    const answer = res.headers.get('content-type')?.includes('json') ? await res.json() : {};
    return { status: res.status, ok: res.ok, body: answer ?? {} };
  } catch (e) {
    return { status: 0, ok: false, body: {}, error: `Could not reach the app: ${e instanceof Error ? e.message : String(e)}` };
  }
}

export type Me = {
  userId: string;
  email: string;
  displayName: string | null;
  organizationId: string;
  organizationName: string;
  role: Role;
  canPublish: boolean;
};

/** The message in an error answer ({"message": ...}), or a plain description of the status. */
export async function errorMessage(res: Response): Promise<string> {
  try {
    const body = await res.json();
    if (body && typeof body.message === 'string') return body.message;
  } catch {
    /* not JSON */
  }
  return `The app answered HTTP ${res.status}`;
}
