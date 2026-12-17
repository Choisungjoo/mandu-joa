import { useState, type FormEvent } from 'react';
import { apiFetch, errorMessage, LOGIN_PATH, type Me } from './api';

// Who is signed in, Sign out, and Change password (ADR 0009 §2). A temporary place until the
// Settings page (roadmap J).

const ROLE_LABEL: Record<Me['role'], string> = { OWNER: 'Owner', ADMIN: 'Admin', MANAGER: 'Manager', VIEWER: 'Viewer' };

export function AccountPanel({ me }: { me: Me }) {
  const [open, setOpen] = useState(false);
  const [current, setCurrent] = useState('');
  const [next, setNext] = useState('');
  const [repeat, setRepeat] = useState('');
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState<{ ok: boolean; text: string } | null>(null);

  async function signOut() {
    await apiFetch('/api/auth/logout', { method: 'POST' }, { redirectOn401: false });
    window.location.assign(LOGIN_PATH);
  }

  async function changePassword(e: FormEvent) {
    e.preventDefault();
    if (next !== repeat) {
      setMessage({ ok: false, text: "The new passwords don't match" });
      return;
    }
    setBusy(true);
    setMessage(null);
    const res = await apiFetch('/api/auth/password', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ currentPassword: current, newPassword: next }),
    });
    setBusy(false);
    if (res.ok) {
      setCurrent('');
      setNext('');
      setRepeat('');
      setMessage({ ok: true, text: 'Password changed. You were signed out everywhere else.' });
    } else {
      setMessage({ ok: false, text: await errorMessage(res) });
    }
  }

  return (
    <div className="account">
      <div className="account-row">
        <span className="account-who">
          <strong>{me.displayName ?? me.email}</strong>
          <span className="muted"> · {ROLE_LABEL[me.role]}, {me.organizationName}</span>
        </span>
        <button type="button" onClick={() => setOpen((o) => !o)} aria-expanded={open}>Change password</button>
        <button type="button" onClick={() => void signOut()}>Sign out</button>
      </div>
      {open && (
        <form className="card account-form" onSubmit={changePassword}>
          <label className="field">
            <span>Current password</span>
            <input type="password" autoComplete="current-password" required value={current} onChange={(e) => setCurrent(e.target.value)} />
          </label>
          <label className="field">
            <span>New password (at least 12 characters)</span>
            <input type="password" autoComplete="new-password" required minLength={12} value={next} onChange={(e) => setNext(e.target.value)} />
          </label>
          <label className="field">
            <span>New password again</span>
            <input type="password" autoComplete="new-password" required minLength={12} value={repeat} onChange={(e) => setRepeat(e.target.value)} />
          </label>
          {message && <p className={message.ok ? 'ok-text' : 'error-text'} role="status">{message.text}</p>}
          <button type="submit" className="primary" disabled={busy}>{busy ? 'Saving…' : 'Change password'}</button>
        </form>
      )}
    </div>
  );
}
