import { Alert, Button, Card, PasswordInput, Stack, Text, Title } from '@mantine/core';
import { useState, type FormEvent } from 'react';
import { apiFetch, errorMessage } from '../api';
import { roleName } from '../labels';
import { useMe } from '../shell/me';
import { PageHeader } from '../shell/PageHeader';

// Settings (ADR 0010 §3). Today: your account and password (ADR 0009 §2). Users and roles come
// with roadmap J; font size and colour-blind mode after Ticket 5.
export function SettingsPage() {
  const me = useMe();
  const [current, setCurrent] = useState('');
  const [next, setNext] = useState('');
  const [repeat, setRepeat] = useState('');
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
    <>
      <PageHeader title="Settings" description="Your account. Team members and display options come later." />
      <Stack maw={480} gap="lg">
        <Card withBorder padding="lg">
          <Title order={2} size="h4" mb="xs">Account</Title>
          <Text>{me.displayName ?? me.email}</Text>
          <Text c="dimmed" size="sm">{me.email} · {roleName(me.role)} · {me.organizationName}</Text>
        </Card>
        <Card withBorder padding="lg" component="form" onSubmit={changePassword}>
          <Title order={2} size="h4" mb="md">Change password</Title>
          <Stack gap="sm">
            <PasswordInput label="Current password" autoComplete="current-password" required value={current}
                           onChange={(e) => setCurrent(e.currentTarget.value)} />
            <PasswordInput label="New password" description="At least 12 characters" autoComplete="new-password" required
                           minLength={12} value={next} onChange={(e) => setNext(e.currentTarget.value)} />
            <PasswordInput label="New password again" autoComplete="new-password" required minLength={12} value={repeat}
                           onChange={(e) => setRepeat(e.currentTarget.value)} />
            {message && <Alert color={message.ok ? 'green' : 'red'} role="status">{message.text}</Alert>}
            <Button type="submit" loading={busy}>Change password</Button>
          </Stack>
        </Card>
      </Stack>
    </>
  );
}
