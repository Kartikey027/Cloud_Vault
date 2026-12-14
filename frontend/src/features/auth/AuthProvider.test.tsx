import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { useState } from 'react';
import { describe, expect, it } from 'vitest';
import { createApiClient, type ApiClient } from '../../api/client';
import { asApiError } from '../../api/problem';
import { createFakeApi, type FakeApi } from '../../test/fakeApi';
import { AuthProvider } from './AuthProvider';
import { useAuth } from './authContext';
import { fetchProfile } from './authApi';

const ADA = { email: 'ada@example.com', password: 'correct horse battery', displayName: 'Ada Lovelace' };

function Probe({ client }: { client: ApiClient }) {
  const { status, user, expired, error, retry, signOut } = useAuth();
  const [outcome, setOutcome] = useState('none');

  async function reload() {
    try {
      setOutcome((await fetchProfile(client)).email);
    } catch (failure) {
      setOutcome(asApiError(failure).message);
    }
  }

  async function leave() {
    try {
      await signOut();
      setOutcome('signed out');
    } catch (failure) {
      setOutcome(asApiError(failure).message);
    }
  }

  return (
    <div>
      <p data-testid="status">{status}</p>
      <p data-testid="user">{user?.email ?? 'none'}</p>
      <p data-testid="expired">{String(expired)}</p>
      <p data-testid="error">{error?.message ?? 'none'}</p>
      <p data-testid="outcome">{outcome}</p>
      <button type="button" onClick={reload}>
        Reload profile
      </button>
      <button type="button" onClick={leave}>
        Sign out
      </button>
      <button type="button" onClick={retry}>
        Retry
      </button>
    </div>
  );
}

async function renderProvider(api: FakeApi) {
  const client = createApiClient({ baseUrl: 'http://api.test', fetch: api.fetch });
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const user = userEvent.setup();
  render(
    <QueryClientProvider client={queryClient}>
      <AuthProvider client={client}>
        <Probe client={client} />
      </AuthProvider>
    </QueryClientProvider>,
  );
  return { user, client };
}

function refreshCount(api: FakeApi): number {
  return api.requests.filter((request) => request.path === '/api/v1/auth/refresh').length;
}

async function signedInApi(): Promise<FakeApi> {
  const api = createFakeApi([ADA]);
  await api.signIn(ADA.email, ADA.password);
  return api;
}

describe('AuthProvider', () => {
  it('starts anonymous when there is no refresh cookie', async () => {
    await renderProvider(createFakeApi([ADA]));

    await expect.poll(() => screen.getByTestId('status')).toHaveTextContent('anonymous');
    expect(screen.getByTestId('user')).toHaveTextContent('none');
    expect(screen.getByTestId('expired')).toHaveTextContent('false');
  });

  it('restores the session and keeps the access token in memory', async () => {
    const { client } = await renderProvider(await signedInApi());

    await expect.poll(() => screen.getByTestId('status')).toHaveTextContent('authenticated');
    expect(screen.getByTestId('user')).toHaveTextContent(ADA.email);
    expect(client.session.getAccessToken()).toMatch(/^access-/);
    // Nothing is written to storage: the refresh cookie is HttpOnly and the token is a variable.
    expect(localStorage.length + sessionStorage.length).toBe(0);
  });

  it('renews an expired access token and completes the call', async () => {
    const api = await signedInApi();
    const { user, client } = await renderProvider(api);
    await expect.poll(() => screen.getByTestId('status')).toHaveTextContent('authenticated');
    const expiredToken = client.session.getAccessToken();
    const refreshesBefore = refreshCount(api);
    api.expireAccessTokens();

    await user.click(screen.getByRole('button', { name: 'Reload profile' }));

    await expect.poll(() => screen.getByTestId('outcome')).toHaveTextContent(ADA.email);
    expect(client.session.getAccessToken()).not.toBe(expiredToken);
    expect(refreshCount(api)).toBe(refreshesBefore + 1);
    expect(screen.getByTestId('status')).toHaveTextContent('authenticated');
    expect(screen.getByTestId('expired')).toHaveTextContent('false');
  });

  it('ends the session when the refresh cookie is rejected', async () => {
    const api = await signedInApi();
    const { user, client } = await renderProvider(api);
    await expect.poll(() => screen.getByTestId('status')).toHaveTextContent('authenticated');
    api.expireAccessTokens();
    api.dropRefreshCookie();

    await user.click(screen.getByRole('button', { name: 'Reload profile' }));

    await expect.poll(() => screen.getByTestId('status')).toHaveTextContent('anonymous');
    expect(screen.getByTestId('expired')).toHaveTextContent('true');
    expect(screen.getByTestId('user')).toHaveTextContent('none');
    expect(client.session.getAccessToken()).toBeNull();
    expect(screen.getByTestId('outcome')).toHaveTextContent('Authentication is required to access this resource.');
  });

  it('reports that the service is unavailable when the server cannot be reached', async () => {
    const api = createFakeApi([ADA]);
    api.setOffline(true);
    const { user } = await renderProvider(api);

    await expect.poll(() => screen.getByTestId('status')).toHaveTextContent('unavailable');
    expect(screen.getByTestId('error')).toHaveTextContent('CloudVault could not be reached.');

    api.setOffline(false);
    await user.click(screen.getByRole('button', { name: 'Retry' }));

    await expect.poll(() => screen.getByTestId('status')).toHaveTextContent('anonymous');
    expect(screen.getByTestId('error')).toHaveTextContent('none');
  });

  it('signs out without marking the session as expired', async () => {
    const { user, client } = await renderProvider(await signedInApi());
    await expect.poll(() => screen.getByTestId('status')).toHaveTextContent('authenticated');

    await user.click(screen.getByRole('button', { name: 'Sign out' }));

    await expect.poll(() => screen.getByTestId('status')).toHaveTextContent('anonymous');
    expect(screen.getByTestId('expired')).toHaveTextContent('false');
    expect(client.session.getAccessToken()).toBeNull();
  });
});
