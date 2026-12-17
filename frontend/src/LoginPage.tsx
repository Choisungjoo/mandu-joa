import { useEffect, useState, type FormEvent } from 'react';
import { apiFetch, errorMessage, safeNext } from './api';

// The sign-in page (ADR 0009 §1). There is no sign-up: the first owner comes from the installer's
// environment, and owners add people later (roadmap J).

export function LoginPage() {
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const next = safeNext(new URLSearchParams(window.location.search).get('next'));

  useEffect(() => {
    // Already signed in: go on. The answer also gives the browser its CSRF cookie.
    void apiFetch('/api/auth/me', {}, { redirectOn401: false }).then((res) => {
      if (res.ok) window.location.replace(next);
    });
  }, [next]);

  async function submit(e: FormEvent) {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      const res = await apiFetch('/api/auth/login', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ email, password }),
      }, { redirectOn401: false });
      if (res.ok) {
        window.location.replace(next);
        return;
      }
      setError(await errorMessage(res));
      setPassword('');
    } catch (err) {
      setError(`Could not reach the app: ${err instanceof Error ? err.message : String(err)}`);
    } finally {
      setBusy(false);
    }
  }

  return (
    <main className="login-page">
      <form className="card login-card" onSubmit={submit} aria-labelledby="login-title">
        <div className="brand-mark">Mandujoa</div>
        <h1 id="login-title">Sign in</h1>
        <label className="field">
          <span>Email</span>
          <input type="email" autoComplete="username" required autoFocus value={email} onChange={(e) => setEmail(e.target.value)} />
        </label>
        <label className="field">
          <span>Password</span>
          <input type="password" autoComplete="current-password" required value={password} onChange={(e) => setPassword(e.target.value)} />
        </label>
        {error && <p className="error-text" role="alert">{error}</p>}
        <button type="submit" className="primary" disabled={busy}>{busy ? 'Signing in…' : 'Sign in'}</button>
      </form>
    </main>
  );
}
