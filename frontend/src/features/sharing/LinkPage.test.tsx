import { screen, waitFor, within } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { formatBytes, formatDate } from '../../app/format';
import { createFakeApi, type FakeApi } from '../../test/fakeApi';
import { renderApp } from '../../test/render';
import { BASE_URL, deleteFile, makeFile, makeFolder, makeShare, revokeShare, type TestUser } from '../../test/seed';
import { startDownload } from '../drive/download';

vi.mock('../drive/download', () => ({ startDownload: vi.fn<(url: string, fileName: string) => void>() }));

const ADA: TestUser = { email: 'ada@example.com', password: 'correct horse battery', displayName: 'Ada Lovelace' };
const DAY_MS = 24 * 60 * 60 * 1000;
const LINK_NOT_FOUND = 'The link is invalid, expired or revoked, or the shared item no longer exists.';
const REPORT = 'quarterly numbers';

/** An API with Ada's file in it, and no session: the visitor of a link is not signed in. */
async function apiWithReport(): Promise<{ api: FakeApi; fileId: string }> {
  const api = createFakeApi([ADA], { usedBytes: 0 });
  await api.signIn(ADA.email, ADA.password);
  const fileId = await makeFile(api, ADA, 'report.txt', REPORT);
  api.dropRefreshCookie();
  return { api, fileId };
}

beforeEach(() => {
  localStorage.clear();
  sessionStorage.clear();
});

afterEach(() => {
  localStorage.clear();
  sessionStorage.clear();
});

describe('a share link', () => {
  it('opens a file for a visitor without an account and downloads it', async () => {
    const { api, fileId } = await apiWithReport();
    const expiresAt = new Date(Date.now() + 7 * DAY_MS).toISOString();
    const { token } = await makeShare(api, ADA, {
      resourceType: 'FILE',
      resourceId: fileId,
      recipientEmail: null,
      permission: 'DOWNLOAD',
      expiresAt,
    });

    const { user } = renderApp({ initialEntries: [`/s/${token}`], api });

    expect(await screen.findByRole('heading', { name: 'report.txt' })).toBeInTheDocument();
    expect(
      screen.getByText(
        `Shared by Ada Lovelace · ${formatBytes(REPORT.length)} · application/octet-stream · Expires ${formatDate(expiresAt)}`,
      ),
    ).toBeInTheDocument();
    expect(screen.getByText('This link allows downloads.')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Sign in' })).toHaveAttribute('href', '/sign-in');

    await user.click(screen.getByRole('button', { name: 'Download' }));

    expect(startDownload).toHaveBeenCalledWith(expect.stringMatching(/\/api\/v1\/_objects\//), 'report.txt');
    // The link's requests carry no account: the token in the address is all that opens the item.
    const linkRequests = api.requests.filter((request) => request.path.startsWith('/api/v1/shares/'));
    expect(linkRequests.length).toBeGreaterThan(0);
    expect(linkRequests.every((request) => request.authorization === null)).toBe(true);
  });

  it('offers no download when the link only allows viewing', async () => {
    const { api, fileId } = await apiWithReport();
    const { token } = await makeShare(api, ADA, {
      resourceType: 'FILE',
      resourceId: fileId,
      recipientEmail: null,
      permission: 'VIEW',
    });

    renderApp({ initialEntries: [`/s/${token}`], api });

    expect(await screen.findByRole('heading', { name: 'report.txt' })).toBeInTheDocument();
    expect(screen.getByText('This link allows viewing only.')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Download' })).not.toBeInTheDocument();
    // The server refuses a download on a view-only link whatever the page offers.
    const response = await api.fetch(new Request(`${BASE_URL}/api/v1/shares/${token}/download`));
    expect(response.status).toBe(403);
    await expect(response.json()).resolves.toMatchObject({ code: 'share.download_not_allowed' });
  });

  it('lists a folder, downloads a file in it and does not open the folders in it', async () => {
    const api = createFakeApi([ADA], { usedBytes: 0 });
    await api.signIn(ADA.email, ADA.password);
    const folderId = await makeFolder(api, ADA, 'Reports');
    await makeFolder(api, ADA, 'Quarterly', folderId);
    await makeFile(api, ADA, 'summary.txt', 'the summary', folderId);
    const { token } = await makeShare(api, ADA, {
      resourceType: 'FOLDER',
      resourceId: folderId,
      recipientEmail: null,
      permission: 'DOWNLOAD',
    });
    api.dropRefreshCookie();

    const { user } = renderApp({ initialEntries: [`/s/${token}`], api });

    expect(await screen.findByRole('heading', { name: 'Reports' })).toBeInTheDocument();
    const list = await screen.findByRole('list', { name: 'Shared folder contents' });
    expect(within(list).getByText('Quarterly')).toBeInTheDocument();
    expect(within(list).queryByRole('link', { name: 'Quarterly' })).not.toBeInTheDocument();
    expect(screen.getByText('Folders inside a shared folder cannot be opened through a link.')).toBeInTheDocument();

    await user.click(within(list).getByRole('button', { name: 'Download summary.txt' }));

    expect(startDownload).toHaveBeenCalledWith(expect.stringMatching(/\/api\/v1\/_objects\//), 'summary.txt');
    expect(screen.queryByRole('button', { name: 'Download Quarterly' })).not.toBeInTheDocument();
  });

  it('lists a folder without downloads when the link only allows viewing', async () => {
    const api = createFakeApi([ADA], { usedBytes: 0 });
    await api.signIn(ADA.email, ADA.password);
    const folderId = await makeFolder(api, ADA, 'Reports');
    await makeFile(api, ADA, 'summary.txt', 'the summary', folderId);
    const { token } = await makeShare(api, ADA, {
      resourceType: 'FOLDER',
      resourceId: folderId,
      recipientEmail: null,
      permission: 'VIEW',
    });
    api.dropRefreshCookie();

    renderApp({ initialEntries: [`/s/${token}`], api });

    const list = await screen.findByRole('list', { name: 'Shared folder contents' });
    expect(within(list).getByText('summary.txt')).toBeInTheDocument();
    expect(within(list).queryByRole('button')).not.toBeInTheDocument();
  });

  it('does not open a link that was revoked', async () => {
    const { api, fileId } = await apiWithReport();
    const { shareId, token } = await makeShare(api, ADA, {
      resourceType: 'FILE',
      resourceId: fileId,
      recipientEmail: null,
      permission: 'DOWNLOAD',
    });
    await revokeShare(api, ADA, shareId);

    renderApp({ initialEntries: [`/s/${token}`], api });

    expect(await screen.findByRole('heading', { name: 'This link is not available' })).toBeInTheDocument();
    expect(screen.getByText(LINK_NOT_FOUND)).toBeInTheDocument();
    // A dead link is a final answer, so there is nothing to try again.
    expect(screen.queryByRole('button', { name: 'Try again' })).not.toBeInTheDocument();
    await waitFor(() => expect(document.title).toBe('Shared link · CloudVault'));
  });

  it('does not open a link that has expired', async () => {
    const { api, fileId } = await apiWithReport();
    const { token } = api.seedShare(ADA.email, {
      resourceType: 'FILE',
      resourceId: fileId,
      permission: 'DOWNLOAD',
      expiresAt: new Date(Date.now() - DAY_MS).toISOString(),
    });

    renderApp({ initialEntries: [`/s/${token}`], api });

    expect(await screen.findByRole('heading', { name: 'This link is not available' })).toBeInTheDocument();
    expect(screen.getByText(LINK_NOT_FOUND)).toBeInTheDocument();
  });

  it('does not open a link it has never seen, whatever the token looks like', async () => {
    const { api } = await apiWithReport();

    const { unmount } = renderApp({ initialEntries: ['/s/AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA'], api });
    expect(await screen.findByRole('heading', { name: 'This link is not available' })).toBeInTheDocument();
    expect(screen.getByText(LINK_NOT_FOUND)).toBeInTheDocument();
    unmount();

    renderApp({ initialEntries: ['/s/not-a-token'], api });
    expect(await screen.findByRole('heading', { name: 'This link is not available' })).toBeInTheDocument();
    expect(screen.getByText(LINK_NOT_FOUND)).toBeInTheDocument();
  });

  it('does not open a link to an item that was deleted', async () => {
    const { api, fileId } = await apiWithReport();
    const { token } = await makeShare(api, ADA, {
      resourceType: 'FILE',
      resourceId: fileId,
      recipientEmail: null,
      permission: 'DOWNLOAD',
    });
    await deleteFile(api, ADA, fileId);

    renderApp({ initialEntries: [`/s/${token}`], api });

    expect(await screen.findByRole('heading', { name: 'This link is not available' })).toBeInTheDocument();
    expect(screen.getByText(LINK_NOT_FOUND)).toBeInTheDocument();
  });

  it('stops working when it is revoked while the page is open', async () => {
    const { api, fileId } = await apiWithReport();
    const { shareId, token } = await makeShare(api, ADA, {
      resourceType: 'FILE',
      resourceId: fileId,
      recipientEmail: null,
      permission: 'DOWNLOAD',
    });
    const { user } = renderApp({ initialEntries: [`/s/${token}`], api });
    await user.click(await screen.findByRole('button', { name: 'Download' }));
    expect(startDownload).toHaveBeenCalledTimes(1);

    await revokeShare(api, ADA, shareId);
    await user.click(screen.getByRole('button', { name: 'Download' }));

    expect(await screen.findByText('Could not download the file')).toBeInTheDocument();
    expect(screen.getByText(LINK_NOT_FOUND)).toBeInTheDocument();
    expect(startDownload).toHaveBeenCalledTimes(1);
  });

  it('stops listing a folder when the link is revoked while the page is open', async () => {
    const api = createFakeApi([ADA], { usedBytes: 0 });
    await api.signIn(ADA.email, ADA.password);
    const folderId = await makeFolder(api, ADA, 'Reports');
    await makeFile(api, ADA, 'summary.txt', 'the summary', folderId);
    const { shareId, token } = await makeShare(api, ADA, {
      resourceType: 'FOLDER',
      resourceId: folderId,
      recipientEmail: null,
      permission: 'DOWNLOAD',
    });
    api.dropRefreshCookie();
    const { user } = renderApp({ initialEntries: [`/s/${token}`], api });
    await screen.findByRole('list', { name: 'Shared folder contents' });

    await revokeShare(api, ADA, shareId);
    // The next listing — here, the one for another order — is refused.
    await user.selectOptions(screen.getByLabelText('Sort'), 'createdAt:desc');

    expect(await screen.findByText('Could not list the shared folder')).toBeInTheDocument();
    expect(screen.getByText(LINK_NOT_FOUND)).toBeInTheDocument();
    expect(screen.queryByRole('list', { name: 'Shared folder contents' })).not.toBeInTheDocument();
  });

  it('offers to try again when it could not be opened', async () => {
    const { api, fileId } = await apiWithReport();
    const { token } = await makeShare(api, ADA, {
      resourceType: 'FILE',
      resourceId: fileId,
      recipientEmail: null,
      permission: 'DOWNLOAD',
    });
    api.setOffline(true);
    const { user } = renderApp({ initialEntries: [`/s/${token}`], api });

    expect(await screen.findByRole('heading', { name: 'Could not open this link' })).toBeInTheDocument();
    expect(screen.getByText('CloudVault could not be reached. Check your connection and try again.')).toBeInTheDocument();

    api.setOffline(false);
    await user.click(screen.getByRole('button', { name: 'Try again' }));

    expect(await screen.findByRole('heading', { name: 'report.txt' })).toBeInTheDocument();
  });

  it('leads a signed-in user back to their drive', async () => {
    const api = createFakeApi([ADA], { usedBytes: 0 });
    await api.signIn(ADA.email, ADA.password);
    const fileId = await makeFile(api, ADA, 'report.txt', REPORT);
    const { token } = await makeShare(api, ADA, {
      resourceType: 'FILE',
      resourceId: fileId,
      recipientEmail: null,
      permission: 'VIEW',
    });

    renderApp({ initialEntries: [`/s/${token}`], api });

    expect(await screen.findByRole('heading', { name: 'report.txt' })).toBeInTheDocument();
    await waitFor(() => expect(screen.getByRole('link', { name: 'Go to My Drive' })).toHaveAttribute('href', '/drive'));
  });
});
