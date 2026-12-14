import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import type { ReactNode } from 'react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createApiClient } from '../../api/client';
import { formatDate } from '../../app/format';
import { AuthProvider } from '../auth/AuthProvider';
import { useAuth } from '../auth/authContext';
import type { DriveEntry } from '../drive/entries';
import { createFakeApi, type FakeApi } from '../../test/fakeApi';
import { renderApp } from '../../test/render';
import { BASE_URL, makeFile, makeFolder, makeShare, revokeShare, type TestUser } from '../../test/seed';
import { ShareDialog } from './ShareDialog';

const ADA: TestUser = { email: 'ada@example.com', password: 'correct horse battery', displayName: 'Ada Lovelace' };
const BOB: TestUser = { email: 'bob@example.com', password: 'another long password', displayName: 'Bob Stone' };
const DAY_MS = 24 * 60 * 60 * 1000;
const LINK_NOT_FOUND = 'The link is invalid, expired or revoked, or the shared item no longer exists.';

async function signedInApi(): Promise<FakeApi> {
  const api = createFakeApi([ADA, BOB], { usedBytes: 0 });
  await api.signIn(ADA.email, ADA.password);
  return api;
}

/** Opens the share dialog of an item of My Drive and waits for its list of shares. */
async function openShare(api: FakeApi, name: string) {
  const view = renderApp({ initialEntries: ['/drive'], api });
  await screen.findByRole('list', { name: 'Folder contents' });
  await view.user.click(screen.getByRole('button', { name: `Share ${name}` }));
  await screen.findByRole('dialog');
  await waitFor(() => expect(screen.queryByText('Loading shares')).not.toBeInTheDocument());
  return view;
}

function shareRows(): HTMLElement[] {
  return within(screen.getByRole('dialog')).getAllByRole('listitem');
}

/** Shows its children once the session is established, as the app's own guard does. */
function Authenticated({ children }: { children: ReactNode }) {
  const { status } = useAuth();
  return status === 'authenticated' ? children : null;
}

/** The share at a position of the list, newest first. */
function shareRow(index: number): HTMLElement {
  const row = shareRows()[index];
  if (!row) {
    throw new Error(`There is no share at position ${index}.`);
  }
  return row;
}

/** The token of a link shown in the field, which must be one the server could have issued. */
function tokenOf(field: HTMLInputElement): string {
  const token = field.value.split('/s/')[1] ?? '';
  expect(token).toMatch(/^[A-Za-z0-9_-]{43}$/);
  return token;
}

beforeEach(() => {
  localStorage.clear();
  sessionStorage.clear();
});

afterEach(() => {
  localStorage.clear();
  sessionStorage.clear();
  Reflect.deleteProperty(navigator, 'clipboard');
});

describe('the share dialog', () => {
  it('shows who has access, what they may do and when the share ends', async () => {
    const api = await signedInApi();
    const fileId = await makeFile(api, ADA, 'notes.txt', 'hello');
    const inAWeek = new Date(Date.now() + 7 * DAY_MS).toISOString();
    const yesterday = new Date(Date.now() - DAY_MS).toISOString();
    await makeShare(api, ADA, {
      resourceType: 'FILE',
      resourceId: fileId,
      recipientEmail: BOB.email,
      permission: 'DOWNLOAD',
      expiresAt: inAWeek,
    });
    // A share that has already ended is one the API would not create now.
    api.seedShare(ADA.email, {
      resourceType: 'FILE',
      resourceId: fileId,
      recipientEmail: 'carol@example.com',
      permission: 'VIEW',
      expiresAt: yesterday,
    });
    const { shareId } = await makeShare(api, ADA, {
      resourceType: 'FILE',
      resourceId: fileId,
      recipientEmail: null,
      permission: 'VIEW',
    });
    await revokeShare(api, ADA, shareId);

    await openShare(api, 'notes.txt');

    expect(shareRows().map((row) => row.querySelector('.share-row__who')?.textContent)).toEqual([
      'Anyone with the link',
      'carol@example.com',
      'bob@example.com',
    ]);
    const link = shareRow(0);
    const carol = shareRow(1);
    const bob = shareRow(2);
    expect(link).toHaveTextContent('Revoked');
    expect(within(link).queryByRole('button')).not.toBeInTheDocument();
    expect(carol).toHaveTextContent(`Can view · Expires ${formatDate(yesterday)} · Expired`);
    expect(within(carol).getByRole('button', { name: 'Revoke access for carol@example.com' })).toBeInTheDocument();
    expect(bob).toHaveTextContent(`Can download · Expires ${formatDate(inAWeek)} · Active`);
  });

  it('shares a file with a person, with the permission and the expiry that were chosen', async () => {
    const api = await signedInApi();
    await makeFile(api, ADA, 'notes.txt', 'hello');
    const { user } = await openShare(api, 'notes.txt');

    expect(screen.getByText('Not shared with anyone yet.')).toBeInTheDocument();
    await user.type(screen.getByLabelText('Recipient email'), '  Bob@Example.com ');
    await user.selectOptions(screen.getByLabelText('Permission'), 'DOWNLOAD');
    await user.selectOptions(screen.getByLabelText('Expires'), '7');
    await user.click(screen.getByRole('button', { name: 'Share' }));

    expect(await screen.findByText('bob@example.com can now access this file.')).toBeInTheDocument();
    const inAWeek = formatDate(new Date(Date.now() + 7 * DAY_MS).toISOString());
    expect(shareRow(0)).toHaveTextContent('bob@example.com');
    expect(shareRow(0)).toHaveTextContent(`Can download · Expires ${inAWeek} · Active`);
    expect(screen.getByLabelText('Recipient email')).toHaveValue('');
  });

  it('refuses an address that is not an email before it asks the server', async () => {
    const api = await signedInApi();
    await makeFile(api, ADA, 'notes.txt', 'hello');
    const { user } = await openShare(api, 'notes.txt');

    await user.click(screen.getByRole('button', { name: 'Share' }));
    expect(await screen.findByText('Enter your email address.')).toBeInTheDocument();

    await user.type(screen.getByLabelText('Recipient email'), 'not-an-address');
    await user.click(screen.getByRole('button', { name: 'Share' }));

    expect(await screen.findByText('Enter a valid email address.')).toBeInTheDocument();
    expect(api.requests.some((request) => request.method === 'POST' && request.path === '/api/v1/shares')).toBe(false);
    expect(screen.getByText('Not shared with anyone yet.')).toBeInTheDocument();
  });

  it('shows what the server says when it refuses the share', async () => {
    const api = await signedInApi();
    await makeFile(api, ADA, 'notes.txt', 'hello');
    const { user } = await openShare(api, 'notes.txt');
    const email = screen.getByLabelText('Recipient email');

    await user.type(email, ADA.email);
    await user.click(screen.getByRole('button', { name: 'Share' }));
    expect(await screen.findByText('An item cannot be shared with yourself.')).toBeInTheDocument();

    await user.clear(email);
    await user.type(email, BOB.email);
    await user.click(screen.getByRole('button', { name: 'Share' }));
    expect(await screen.findByText('bob@example.com can now access this file.')).toBeInTheDocument();

    await user.type(email, BOB.email);
    await user.click(screen.getByRole('button', { name: 'Share' }));

    expect(await screen.findByText('This item is already shared with that user.')).toBeInTheDocument();
    expect(screen.getByText('Could not share')).toBeInTheDocument();
    expect(shareRows()).toHaveLength(1);
  });

  it('shows a link once, copies it, and never shows it again', async () => {
    const api = await signedInApi();
    await makeFile(api, ADA, 'notes.txt', 'hello');
    const { user } = await openShare(api, 'notes.txt');
    // `userEvent` installs a clipboard of its own; this is the browser's, which the test watches.
    const writeText = vi.fn<(text: string) => Promise<void>>().mockResolvedValue(undefined);
    Object.defineProperty(navigator, 'clipboard', { value: { writeText }, configurable: true });

    await user.click(screen.getByLabelText('Anyone with the link'));
    await user.selectOptions(screen.getByLabelText('Permission'), 'DOWNLOAD');
    await user.click(screen.getByRole('button', { name: 'Share' }));

    const field = await screen.findByLabelText<HTMLInputElement>('Share link');
    const token = tokenOf(field);
    expect(field).toHaveValue(`${window.location.origin}/s/${token}`);
    expect(screen.getByText('This link is shown only now. Copy it before you close this dialog.')).toBeInTheDocument();
    expect(screen.getByText('Anyone with the link can now access this file.')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Copy link' }));

    expect(writeText).toHaveBeenCalledWith(`${window.location.origin}/s/${token}`);
    expect(await screen.findByText('Link copied.')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Close' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    await user.click(screen.getByRole('button', { name: 'Share notes.txt' }));
    await screen.findByRole('dialog');
    await waitFor(() => expect(shareRows()).toHaveLength(1));
    expect(shareRow(0)).toHaveTextContent('Anyone with the link');

    expect(screen.queryByLabelText('Share link')).not.toBeInTheDocument();
    expect(screen.getByRole('dialog').textContent).not.toContain(token);
  });

  it('selects the link for the keyboard when the clipboard is not available', async () => {
    const api = await signedInApi();
    await makeFile(api, ADA, 'notes.txt', 'hello');
    const { user } = await openShare(api, 'notes.txt');
    // No clipboard at all, as outside a secure context. `userEvent` provides one unless it is replaced.
    Object.defineProperty(navigator, 'clipboard', { value: undefined, configurable: true });

    await user.click(screen.getByLabelText('Anyone with the link'));
    await user.click(screen.getByRole('button', { name: 'Share' }));
    const field = await screen.findByLabelText<HTMLInputElement>('Share link');

    await user.click(screen.getByRole('button', { name: 'Copy link' }));

    expect(await screen.findByText('The link is selected. Copy it with your keyboard.')).toBeInTheDocument();
    expect(field).toHaveSelection(field.value);
  });

  it('revokes a share, takes its link away and leaves the other shares alone', async () => {
    const api = await signedInApi();
    const fileId = await makeFile(api, ADA, 'notes.txt', 'hello');
    await makeShare(api, ADA, {
      resourceType: 'FILE',
      resourceId: fileId,
      recipientEmail: BOB.email,
      permission: 'VIEW',
    });
    const { user } = await openShare(api, 'notes.txt');

    await user.click(screen.getByLabelText('Anyone with the link'));
    await user.click(screen.getByRole('button', { name: 'Share' }));
    const token = tokenOf(await screen.findByLabelText('Share link'));

    await user.click(screen.getByRole('button', { name: 'Revoke access for Anyone with the link' }));

    await waitFor(() => expect(screen.queryByLabelText('Share link')).not.toBeInTheDocument());
    const link = shareRow(0);
    const bob = shareRow(1);
    expect(link).toHaveTextContent('Revoked');
    expect(within(link).queryByRole('button')).not.toBeInTheDocument();
    expect(bob).toHaveTextContent('Active');
    // The link is dead from the moment it is revoked.
    const response = await api.fetch(new Request(`${BASE_URL}/api/v1/shares/${token}`));
    expect(response.status).toBe(404);
    await expect(response.json()).resolves.toMatchObject({ code: 'share.not_found', detail: LINK_NOT_FOUND });
  });

  it('says when a share could not be revoked and keeps it in the list', async () => {
    const api = await signedInApi();
    const fileId = await makeFile(api, ADA, 'notes.txt', 'hello');
    await makeShare(api, ADA, {
      resourceType: 'FILE',
      resourceId: fileId,
      recipientEmail: BOB.email,
      permission: 'VIEW',
    });
    const { user } = await openShare(api, 'notes.txt');
    api.setOffline(true);

    await user.click(screen.getByRole('button', { name: 'Revoke access for bob@example.com' }));

    expect(await screen.findByText('Could not revoke the share')).toBeInTheDocument();
    expect(screen.getByText('CloudVault could not be reached. Check your connection and try again.')).toBeInTheDocument();
    expect(shareRow(0)).toHaveTextContent('Active');
  });

  it('explains that a share on a folder covers everything in it', async () => {
    const api = await signedInApi();
    await makeFolder(api, ADA, 'Reports');
    const { user } = await openShare(api, 'Reports');

    expect(
      screen.getByText('A share on a folder covers everything in it, now and after it is moved.'),
    ).toBeInTheDocument();
    await user.click(screen.getByLabelText('Anyone with the link'));
    expect(
      screen.getByText('A link always ends. The default is the limit the server sets for links.'),
    ).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Share' }));

    expect(await screen.findByText('Anyone with the link can now access this folder.')).toBeInTheDocument();
    expect(shareRow(0)).toHaveTextContent('Can view');
  });

  it('reports that only the owner may see or add the shares of an item', async () => {
    const api = createFakeApi([ADA, BOB], { usedBytes: 0 });
    await api.signIn(ADA.email, ADA.password);
    const fileId = await makeFile(api, ADA, 'notes.txt', 'hello');
    await makeShare(api, ADA, {
      resourceType: 'FILE',
      resourceId: fileId,
      recipientEmail: BOB.email,
      permission: 'DOWNLOAD',
    });
    // Bob was shared the file; the dialog is opened for it anyway.
    await api.signIn(BOB.email, BOB.password);
    const client = createApiClient({ baseUrl: BASE_URL, fetch: api.fetch, createXhr: api.createXhr });
    const entry: DriveEntry = {
      kind: 'file',
      id: fileId,
      name: 'notes.txt',
      folderId: null,
      createdAt: '2026-01-01T00:00:00Z',
      updatedAt: '2026-01-01T00:00:00Z',
    };
    render(
      <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
        <AuthProvider client={client}>
          <Authenticated>
            <ShareDialog entry={entry} onClose={() => undefined} />
          </Authenticated>
        </AuthProvider>
      </QueryClientProvider>,
    );

    expect(await screen.findByText('Could not load the shares')).toBeInTheDocument();
    expect(screen.getByText('File not found.')).toBeInTheDocument();

    const user = userEvent.setup();
    await user.click(screen.getByLabelText('Anyone with the link'));
    await user.click(screen.getByRole('button', { name: 'Share' }));

    expect(await screen.findByText('Could not share')).toBeInTheDocument();
    expect(screen.getAllByText('File not found.').length).toBeGreaterThan(1);
  });
});
