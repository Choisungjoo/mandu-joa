import { Alert, Button, PasswordInput, Stack, useMantineColorScheme, type MantineColorScheme } from '@mantine/core';
import { useState, type FormEvent } from 'react';
import { apiFetch, errorMessage } from '../api';
import { roleName } from '../labels';
import { useMe } from '../shell/me';
import { signOut } from '../shell/signOut';
import { Page } from '../ui/bits';

// Settings (ADR 0010 §3). Today: your account and password (ADR 0009 §2), and light or dark. People
// and roles come with roadmap J; font size and colour-blind mode after Ticket 5.

const MODES: [MantineColorScheme, string][] = [['light', 'Light'], ['dark', 'Dark'], ['auto', 'Same as device']];

export function SettingsPage() {
  const me = useMe();
  const [current, setCurrent] = useState('');
  const [next, setNext] = useState('');
  const [repeat, setRepeat] = useState('');
  const { colorScheme, setColorScheme } = useMantineColorScheme();
  const [changing, setChanging] = useState(false);
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState<{ ok: boolean; text: string } | null>(null);

  async function changePassword(e: FormEvent) {
    e.preventDefault();
    if (next !== repeat) {
      setMessage({ ok: false, text: "The new passwords don't match" });
      return;
    }
    setBusy(true);
    setMessage(null);
    try {
      const res = await apiFetch('/api/auth/password', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ currentPassword: current, newPassword: next }),
      });
      if (res.ok) {
        setChanging(false);
        setCurrent(''); setNext(''); setRepeat('');
        setMessage({ ok: true, text: 'Password changed. You were signed out everywhere else.' });
      } else {
        setMessage({ ok: false, text: await errorMessage(res) });
      }
    } catch (err) {
      setMessage({ ok: false, text: `Could not reach the app: ${err instanceof Error ? err.message : String(err)}` });
    } finally {
      setBusy(false);
    }
  }

  return (
    <Page title="Settings" className="places">
      <div className="cfg">
        <section>
          <h2 className="sub">Your account</h2>
          <div className="fact"><b>Name</b><span>{me.displayName ?? '–'}</span></div>
          <div className="fact"><b>Email</b><span>{me.email}</span></div>
          <div className="fact"><b>Business</b><span>{me.organizationName}</span></div>
          <div className="fact"><b>Role</b><span>{roleName(me.role)}</span></div>
          <div className="fact"><b>Password</b><Button variant="outline" aria-expanded={changing} onClick={() => { setChanging(!changing); setMessage(null); }}>{changing ? 'Cancel' : 'Change'}</Button></div>
          {message && <Alert color={message.ok ? 'green' : 'red'} role="status" mb="sm">{message.text}</Alert>}
          {changing && (
            <form onSubmit={changePassword}>
              <Stack gap="sm" pb="md">
                <PasswordInput label="Current password" autoComplete="current-password" required value={current}
                               onChange={(e) => setCurrent(e.currentTarget.value)} />
                <PasswordInput label="New password" description="At least 12 characters" autoComplete="new-password" required
                               minLength={12} value={next} onChange={(e) => setNext(e.currentTarget.value)} />
                <PasswordInput label="New password again" autoComplete="new-password" required minLength={12} value={repeat}
                               onChange={(e) => setRepeat(e.currentTarget.value)} />
                <Button type="submit" loading={busy}>Change password</Button>
              </Stack>
            </form>
          )}
          <div className="fact"><b>This device</b><Button variant="outline" onClick={() => void signOut()}>Sign out</Button></div>
        </section>
        <section>
          <h2 className="sub">Display</h2>
          <div className="segs" role="group" aria-label="Light or dark">
            {MODES.map(([value, text]) => <button key={value} type="button" aria-pressed={colorScheme === value} onClick={() => setColorScheme(value)}>{text}</button>)}
          </div>
        </section>
      </div>
    </Page>
  );
}
