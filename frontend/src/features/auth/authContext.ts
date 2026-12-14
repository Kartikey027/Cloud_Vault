import { createContext, useContext } from 'react';
import type { ApiClient } from '../../api/client';
import type { Credentials, Profile, Registration } from './authApi';

export type AuthStatus =
  /** The session is being established from the refresh cookie. */
  | 'loading'
  | 'authenticated'
  /** There is no session: either there never was one, or it was signed out. */
  | 'anonymous'
  /** The server could not be reached, so whether there is a session is unknown. */
  | 'unavailable';

export interface AuthContextValue {
  /** The API client that owns the session. */
  client: ApiClient;
  status: AuthStatus;
  /** The signed-in user. Set only while `status` is `authenticated`. */
  user: Profile | null;
  /** The last session ended because the refresh cookie was rejected, not because the user signed out. */
  expired: boolean;
  /** What kept the session from being established, while `status` is `unavailable`. */
  error: Error | null;
  /** Signs in. Rejects with an `ApiError` when the credentials are not accepted. */
  signIn(credentials: Credentials): Promise<void>;
  /** Creates the account and signs in. Rejects with an `ApiError` when the input is not accepted. */
  register(input: Registration): Promise<void>;
  /** Ends the session. Rejects with an `ApiError` when the server could not be told. */
  signOut(): Promise<void>;
  /** Tries to establish the session again. */
  retry(): void;
  /** Loads the profile and its quota again, for example after an upload changed them. */
  refreshProfile(): Promise<void>;
}

export const AuthContext = createContext<AuthContextValue | null>(null);

export function useAuth(): AuthContextValue {
  const value = useContext(AuthContext);
  if (!value) {
    throw new Error('useAuth must be used inside <AuthProvider>');
  }
  return value;
}
