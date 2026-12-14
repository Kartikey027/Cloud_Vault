import { useQueryClient } from '@tanstack/react-query';
import { useCallback, useEffect, useMemo, useState, type ReactNode } from 'react';
import type { ApiClient } from '../../api/client';
import { asApiError } from '../../api/problem';
import { runSignOutHooks } from '../../app/signOutHooks';
import { AuthContext, type AuthContextValue, type AuthStatus } from './authContext';
import { fetchProfile, registerAccount, signInWithPassword, signOut as endServerSession } from './authApi';
import type { Credentials, Profile, Registration } from './authApi';

interface SessionState {
  status: AuthStatus;
  user: Profile | null;
  error: Error | null;
}

const LOADING: SessionState = { status: 'loading', user: null, error: null };

export interface AuthProviderProps {
  client: ApiClient;
  children: ReactNode;
}

/**
 * Owns the session. On mount it turns the refresh cookie into an access token, so a reload keeps
 * the user signed in without the token ever being written to storage. It also listens for the
 * token being rejected later on and drops the session when that happens.
 */
export function AuthProvider({ client, children }: AuthProviderProps) {
  const queryClient = useQueryClient();
  const [session, setSession] = useState<SessionState>(LOADING);
  const [expired, setExpired] = useState(false);
  const [attempt, setAttempt] = useState(0);

  const endSession = useCallback(
    (becauseExpired: boolean) => {
      client.session.clear();
      // Nothing that was loaded for the previous session may be shown to the next one.
      queryClient.clear();
      setSession({ status: 'anonymous', user: null, error: null });
      setExpired(becauseExpired);
    },
    [client, queryClient],
  );

  useEffect(() => client.session.onExpired(() => endSession(true)), [client, endSession]);

  // `attempt` is not read in the effect: changing it is what starts another attempt.
  /* oxlint-disable react/exhaustive-effect-dependencies */
  useEffect(() => {
    let active = true;
    void (async () => {
      try {
        const renewed = await client.refresh();
        const user = renewed ? await fetchProfile(client) : null;
        if (active) {
          setSession({ status: user ? 'authenticated' : 'anonymous', user, error: null });
        }
      } catch (error) {
        if (active) {
          setSession({ status: 'unavailable', user: null, error: asApiError(error) });
        }
      }
    })();
    return () => {
      active = false;
    };
  }, [client, attempt]);
  /* oxlint-enable react/exhaustive-effect-dependencies */

  const signIn = useCallback(
    async (credentials: Credentials) => {
      await signInWithPassword(client, credentials);
      const user = await fetchProfile(client);
      setExpired(false);
      setSession({ status: 'authenticated', user, error: null });
    },
    [client],
  );

  const register = useCallback(
    async (input: Registration) => {
      await registerAccount(client, input);
      await signIn({ email: input.email, password: input.password });
    },
    [client, signIn],
  );

  const signOut = useCallback(async () => {
    await endServerSession(client);
    // Whatever is using the session, such as an upload, stops before the token is cleared.
    await runSignOutHooks();
    endSession(false);
  }, [client, endSession]);

  const refreshProfile = useCallback(async () => {
    try {
      const user = await fetchProfile(client);
      setSession((current) => (current.status === 'authenticated' ? { ...current, user } : current));
    } catch {
      // What is shown stays as it is; the next request reports what is wrong.
    }
  }, [client]);

  const retry = useCallback(() => {
    setSession(LOADING);
    setAttempt((value) => value + 1);
  }, []);

  const value = useMemo<AuthContextValue>(
    () => ({ client, ...session, expired, signIn, register, signOut, retry, refreshProfile }),
    [client, session, expired, signIn, register, signOut, retry, refreshProfile],
  );

  return <AuthContext value={value}>{children}</AuthContext>;
}
