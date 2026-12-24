import { errorMessage, apiFetch, LOGIN_PATH } from '../api';

export async function signOut() {
  try {
    const res = await apiFetch('/api/auth/logout', { method: 'POST' }, { redirectOn401: false });
    // 401: the session was already over.
    if (!res.ok && res.status !== 401) throw new Error(await errorMessage(res));
  } catch (e) {
    window.alert(`You are still signed in. ${e instanceof Error ? e.message : String(e)}`);
    return;
  }
  window.location.assign(LOGIN_PATH);
}
