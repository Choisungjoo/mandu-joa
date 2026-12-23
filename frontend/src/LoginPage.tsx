import { Alert, Button, Center, Paper, PasswordInput, Stack, TextInput, Title } from '@mantine/core';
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
    document.title = 'Sign in · Mandujoa';
    // Already signed in: go on. The answer also gives the browser its CSRF cookie.
    void apiFetch('/api/auth/me', {}, { redirectOn401: false }).then((res) => {
      if (res.ok) window.location.replace(next);
    }).catch(() => { /* the app can't be reached: signing in says so */ });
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
    <Center mih="100vh" p="md">
      <Paper component="form" onSubmit={submit} className="login-card" p="xl" w="100%" maw={400} aria-labelledby="login-title">
        <Stack gap="md">
          <div className="brand"><i aria-hidden="true">M</i><span>Mandujoa</span></div>
          <Title id="login-title" order={1} size="h2">Sign in</Title>
          <TextInput label="Email" type="email" autoComplete="username" required autoFocus value={email}
                     onChange={(e) => setEmail(e.currentTarget.value)} />
          <PasswordInput label="Password" autoComplete="current-password" required value={password}
                         onChange={(e) => setPassword(e.currentTarget.value)} />
          {error && <Alert color="red" role="alert">{error}</Alert>}
          <Button type="submit" loading={busy} fullWidth>Sign in</Button>
        </Stack>
      </Paper>
    </Center>
  );
}
