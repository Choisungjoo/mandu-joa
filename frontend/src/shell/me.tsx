import { Center, Loader } from '@mantine/core';
import { createContext, useContext, useEffect, useState, type ReactNode } from 'react';
import { apiFetch, errorMessage, type Me } from '../api';

// Who is signed in, for every page behind the login (ADR 0009). A 401 sends the browser to the
// login page from apiFetch, so the pages below only ever render with a user.

const MeContext = createContext<Me | null>(null);

export function useMe(): Me {
  const me = useContext(MeContext);
  if (!me) throw new Error('useMe outside the signed-in pages');
  return me;
}

export function SignedIn({ children }: { children: ReactNode }) {
  const [me, setMe] = useState<Me | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    void apiFetch('/api/auth/me').then(async (res) => {
      if (res.ok) setMe((await res.json()) as Me);
      else setError(await errorMessage(res));
    }).catch((e: unknown) => setError(e instanceof Error ? e.message : String(e)));
  }, []);

  if (error) return <Center h="100vh" p="md">Could not reach the app: {error}</Center>;
  if (!me) return <Center h="100vh"><Loader aria-label="Loading" /></Center>;
  return <MeContext.Provider value={me}>{children}</MeContext.Provider>;
}
