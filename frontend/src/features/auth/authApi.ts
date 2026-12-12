import type { ApiClient } from '../../api/client';
import { request } from '../../api/client';
import { asApiError, toApiError } from '../../api/problem';
import type { components } from '../../api/schema';

export type Credentials = components['schemas']['LoginRequest'];
export type Registration = components['schemas']['RegisterRequest'];
export type Profile = components['schemas']['MeResponse'];

/** Creates the account. The caller is not signed in afterwards. */
export function registerAccount(client: ApiClient, input: Registration): Promise<Profile> {
  return request(() => client.auth.POST('/api/v1/auth/register', { body: input }));
}

/** Signs in and keeps the access token in the client session. */
export async function signInWithPassword(client: ApiClient, credentials: Credentials): Promise<void> {
  const auth = await request(() => client.auth.POST('/api/v1/auth/login', { body: credentials }));
  client.session.setAccessToken(auth.accessToken);
}

export function fetchProfile(client: ApiClient): Promise<Profile> {
  return request(() => client.api.GET('/api/v1/me'));
}

/**
 * Ends the session on the server and in this tab. A 401 means the refresh cookie was already
 * gone, so there is nothing left to end. Any other failure is reported and the session stays.
 */
export async function signOut(client: ApiClient): Promise<void> {
  let result: { error?: unknown; response: Response };
  try {
    result = await client.auth.POST('/api/v1/auth/logout');
  } catch (error) {
    throw asApiError(error);
  }
  if (!result.response.ok && result.response.status !== 401) {
    throw toApiError(result.response, result.error);
  }
  client.session.clear();
}
