import { screen, waitFor } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { createFakeApi, type FakeApi } from '../test/fakeApi';
import { renderApp } from '../test/render';

const ADA = { email: 'ada@example.com', password: 'correct horse battery', displayName: 'Ada Lovelace' };

async function signedInApi(): Promise<FakeApi> {
  const api = createFakeApi([ADA]);
  await api.signIn(ADA.email, ADA.password);
  return api;
}

async function fillSignIn(user: ReturnType<typeof renderApp>['user'], email: string, password: string) {
  await user.type(await screen.findByLabelText('Email'), email);
  await user.type(screen.getByLabelText('Password'), password);
  await user.click(screen.getByRole('button', { name: 'Sign in' }));
}

describe('routing', () => {
  it('sends a visitor without a session to the sign-in page', async () => {
    const { router } = renderApp({ initialEntries: ['/'] });

    expect(await screen.findByRole('heading', { name: 'Sign in' })).toBeInTheDocument();
    expect(router.state.location.pathname).toBe('/sign-in');
    // The title is set in an effect, which runs after the page is committed.
    await waitFor(() => expect(document.title).toBe('Sign in · CloudVault'));
  });

  it('remembers the protected page a visitor asked for', async () => {
    const { router } = renderApp({ initialEntries: ['/drive'] });

    await screen.findByRole('heading', { name: 'Sign in' });
    expect(router.state.location.pathname).toBe('/sign-in');
    expect(router.state.location.search).toBe('?redirect=%2Fdrive');
  });

  it('shows the not-found page for an unknown path', async () => {
    renderApp({ initialEntries: ['/nope'] });

    expect(await screen.findByRole('heading', { name: 'Page not found' })).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Go to My Drive' })).toHaveAttribute('href', '/drive');
  });

  it('restores the session from the refresh cookie and shows My Drive', async () => {
    renderApp({ initialEntries: ['/drive'], api: await signedInApi() });

    expect(await screen.findByRole('heading', { name: 'My Drive' })).toBeInTheDocument();
    expect(screen.getByText('Ada Lovelace')).toBeInTheDocument();
    expect(screen.getByRole('meter', { name: 'Storage used' })).toHaveAttribute('aria-valuetext', '1.2 GB of 10 GB used');
  });

  it('sends a signed-in user from the sign-in page to My Drive', async () => {
    const { router } = renderApp({ initialEntries: ['/sign-in'], api: await signedInApi() });

    await screen.findByRole('heading', { name: 'My Drive' });
    expect(router.state.location.pathname).toBe('/drive');
  });

  it('lets the keyboard reach the main content first', async () => {
    const { user } = renderApp({ initialEntries: ['/drive'], api: await signedInApi() });
    await screen.findByRole('heading', { name: 'My Drive' });

    await user.tab();

    expect(screen.getByRole('link', { name: 'Skip to main content' })).toHaveFocus();
  });
});

describe('signing in', () => {
  it('signs the user in and shows their account', async () => {
    const { user, router } = renderApp({ initialEntries: ['/sign-in'], api: createFakeApi([ADA]) });

    await fillSignIn(user, ADA.email, ADA.password);

    expect(await screen.findByRole('heading', { name: 'My Drive' })).toBeInTheDocument();
    expect(screen.getByText('Ada Lovelace')).toBeInTheDocument();
    expect(router.state.location.pathname).toBe('/drive');
  });

  it('returns the user to the page they asked for', async () => {
    const { user, router } = renderApp({ initialEntries: ['/drive'], api: createFakeApi([ADA]) });

    await fillSignIn(user, ADA.email, ADA.password);

    await waitFor(() => expect(router.state.location.pathname).toBe('/drive'));
    expect(await screen.findByRole('heading', { name: 'My Drive' })).toBeInTheDocument();
  });

  it('keeps the user on the sign-in page when the credentials are wrong', async () => {
    const { user } = renderApp({ initialEntries: ['/sign-in'], api: createFakeApi([ADA]) });

    await fillSignIn(user, ADA.email, 'not the password');

    expect(await screen.findByRole('alert')).toHaveTextContent('Invalid email or password.');
    expect(screen.getByRole('heading', { name: 'Sign in' })).toBeInTheDocument();
    expect(screen.getByLabelText('Password')).toHaveValue('not the password');
  });

  it('reports an empty form without calling the API', async () => {
    const api = createFakeApi([ADA]);
    const { user } = renderApp({ initialEntries: ['/sign-in'], api });
    await screen.findByRole('heading', { name: 'Sign in' });

    await user.click(screen.getByRole('button', { name: 'Sign in' }));

    expect(screen.getByLabelText('Email')).toHaveAttribute('aria-invalid', 'true');
    expect(screen.getByLabelText('Password')).toHaveAccessibleDescription('Enter your password.');
    expect(api.requests.filter((request) => request.path === '/api/v1/auth/login')).toHaveLength(0);
  });
});

describe('registering', () => {
  it('creates the account and signs the new user in', async () => {
    const { user } = renderApp({ initialEntries: ['/register'], api: createFakeApi() });

    await user.type(await screen.findByLabelText('Email'), 'grace@example.com');
    await user.type(screen.getByLabelText('Name'), 'Grace Hopper');
    await user.type(screen.getByLabelText('Password'), 'compiler pioneer 1952');
    await user.click(screen.getByRole('button', { name: 'Create account' }));

    expect(await screen.findByRole('heading', { name: 'My Drive' })).toBeInTheDocument();
    expect(screen.getByText('Grace Hopper')).toBeInTheDocument();
  });

  it('rejects a short password without calling the API', async () => {
    const api = createFakeApi();
    const { user } = renderApp({ initialEntries: ['/register'], api });

    await user.type(await screen.findByLabelText('Email'), 'grace@example.com');
    await user.type(screen.getByLabelText('Password'), 'short');
    await user.click(screen.getByRole('button', { name: 'Create account' }));

    expect(screen.getByLabelText('Password')).toHaveAttribute('aria-invalid', 'true');
    expect(screen.getByLabelText('Password')).toHaveAccessibleDescription(
      'At least 12 characters. Use at least 12 characters.',
    );
    expect(api.requests.filter((request) => request.path === '/api/v1/auth/register')).toHaveLength(0);
  });

  it("shows the server's message when the email is taken", async () => {
    const { user } = renderApp({ initialEntries: ['/register'], api: createFakeApi([ADA]) });

    await user.type(await screen.findByLabelText('Email'), ADA.email);
    await user.type(screen.getByLabelText('Password'), 'another good password');
    await user.click(screen.getByRole('button', { name: 'Create account' }));

    expect(await screen.findByRole('alert')).toHaveTextContent('An account with this email already exists.');
    expect(screen.getByRole('heading', { name: 'Create an account' })).toBeInTheDocument();
  });
});

describe('signing out', () => {
  it('ends the session and returns to the sign-in page', async () => {
    const api = await signedInApi();
    const { user } = renderApp({ initialEntries: ['/drive'], api });
    await screen.findByRole('heading', { name: 'My Drive' });

    await user.click(screen.getByRole('button', { name: 'Sign out' }));

    expect(await screen.findByRole('heading', { name: 'Sign in' })).toBeInTheDocument();
    expect(api.requests.some((request) => request.method === 'POST' && request.path === '/api/v1/auth/logout')).toBe(
      true,
    );
  });

  it('does not restore a session whose refresh cookie was cleared by signing out', async () => {
    const api = await signedInApi();
    const first = renderApp({ initialEntries: ['/drive'], api });
    await screen.findByRole('heading', { name: 'My Drive' });
    await first.user.click(screen.getByRole('button', { name: 'Sign out' }));
    await screen.findByRole('heading', { name: 'Sign in' });
    first.unmount();

    // A reload after the sign-out finds no refresh cookie.
    renderApp({ initialEntries: ['/drive'], api });

    expect(await screen.findByRole('heading', { name: 'Sign in' })).toBeInTheDocument();
  });

  it('keeps the session when the server could not be told', async () => {
    const api = await signedInApi();
    const { user } = renderApp({ initialEntries: ['/drive'], api });
    await screen.findByRole('heading', { name: 'My Drive' });
    api.setOffline(true);

    await user.click(screen.getByRole('button', { name: 'Sign out' }));

    expect(await screen.findByRole('alert')).toHaveTextContent('CloudVault could not be reached.');
    expect(screen.getByRole('heading', { name: 'My Drive' })).toBeInTheDocument();
  });
});
