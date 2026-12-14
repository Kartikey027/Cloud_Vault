import { screen, waitFor, within } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { formatBytes } from '../../app/format';
import { createFakeApi, type FakeApi } from '../../test/fakeApi';
import { renderApp } from '../../test/render';
import { addVersion, deleteFile, makeFile, type TestUser } from '../../test/seed';
import { startDownload } from '../drive/download';

vi.mock('../drive/download', () => ({ startDownload: vi.fn<(url: string, fileName: string) => void>() }));

const ADA: TestUser = { email: 'ada@example.com', password: 'correct horse battery', displayName: 'Ada Lovelace' };
const FIRST = 'first draft';
const SECOND = 'second draft';

async function signedInApi(): Promise<FakeApi> {
  const api = createFakeApi([ADA], { chunkSize: 4, usedBytes: 0 });
  await api.signIn(ADA.email, ADA.password);
  return api;
}

/** Opens the version history of a file of My Drive and waits for its list. */
async function openVersions(api: FakeApi, name: string) {
  const view = renderApp({ initialEntries: ['/drive'], api });
  await screen.findByRole('list', { name: 'Folder contents' });
  await view.user.click(screen.getByRole('button', { name: `Versions of ${name}` }));
  const dialog = await screen.findByRole('dialog');
  await waitFor(() => expect(within(dialog).queryByText('Loading versions')).not.toBeInTheDocument());
  return { ...view, dialog };
}

/** The version at a position of the list, newest first. */
function versionRow(dialog: HTMLElement, index: number): HTMLElement {
  const row = within(dialog).getAllByRole('listitem')[index];
  if (!row) {
    throw new Error(`There is no version at position ${index}.`);
  }
  return row;
}

function versionNumbers(dialog: HTMLElement): (string | null)[] {
  return within(dialog)
    .getAllByRole('listitem')
    .map((row) => row.querySelector('.version__number')?.textContent ?? null);
}

function fileInput(dialog: HTMLElement): HTMLInputElement {
  const input = dialog.querySelector<HTMLInputElement>('input[type="file"]');
  if (!input) {
    throw new Error('The dialog has no file input.');
  }
  return input;
}

/** The bytes of a string, in the realm the stand-in API stores its content in. */
function bytes(content: string): Uint8Array {
  return new Uint8Array(new TextEncoder().encode(content));
}

/** How many upload sessions the stand-in API has been asked to start. */
function uploadSessions(api: FakeApi): number {
  return api.requests.filter((request) => request.method === 'POST' && request.path === '/api/v1/uploads').length;
}

beforeEach(() => {
  localStorage.clear();
  sessionStorage.clear();
});

afterEach(() => {
  localStorage.clear();
  sessionStorage.clear();
});

describe('the version history', () => {
  it('lists the versions newest first and marks the one a download returns', async () => {
    const api = await signedInApi();
    const fileId = await makeFile(api, ADA, 'notes.txt', FIRST);
    await addVersion(api, ADA, fileId, SECOND);

    const { dialog } = await openVersions(api, 'notes.txt');

    expect(within(dialog).getByRole('heading', { name: 'Versions of “notes.txt”' })).toBeInTheDocument();
    expect(versionNumbers(dialog)).toEqual(['Version 2 · Current', 'Version 1']);
    expect(versionRow(dialog, 0)).toHaveTextContent(`${formatBytes(SECOND.length)} · application/octet-stream`);
    expect(versionRow(dialog, 0)).toHaveTextContent('SHA-256 ');
    expect(within(versionRow(dialog, 0)).queryByRole('button')).not.toBeInTheDocument();
    expect(within(versionRow(dialog, 1)).getByRole('button', { name: 'Restore version 1' })).toBeInTheDocument();
    expect(within(dialog).getByRole('button', { name: 'Upload new version' })).toBeInTheDocument();
  });

  it('restores an earlier version, and the file returns that version again', async () => {
    const api = await signedInApi();
    const fileId = await makeFile(api, ADA, 'notes.txt', FIRST);
    await addVersion(api, ADA, fileId, SECOND);
    const versionsBefore = api.versionIdsOf(fileId);
    const { dialog, user } = await openVersions(api, 'notes.txt');

    await user.click(within(dialog).getByRole('button', { name: 'Restore version 1' }));

    expect(await within(dialog).findByText('Version 1 is the current version again.')).toBeInTheDocument();
    await waitFor(() => expect(versionRow(dialog, 1)).toHaveTextContent('Version 1 · Current'));
    expect(versionRow(dialog, 0)).not.toHaveTextContent('Current');
    expect(within(versionRow(dialog, 0)).getByRole('button', { name: 'Restore version 2' })).toBeInTheDocument();
    expect(api.contentOf(fileId)).toEqual(bytes(FIRST));
    // Nothing was copied and nothing was removed: the same two versions are still there.
    expect(api.versionIdsOf(fileId)).toEqual(versionsBefore);

    await user.click(within(dialog).getByRole('button', { name: 'Close' }));
    await user.click(screen.getByRole('button', { name: 'Download notes.txt' }));

    const [url] = vi.mocked(startDownload).mock.calls[0] ?? [];
    const response = await api.fetch(new Request(url ?? ''));
    await expect(response.text()).resolves.toBe(FIRST);
  });

  it('says what the server answered when it refuses the restore', async () => {
    const api = await signedInApi();
    const fileId = await makeFile(api, ADA, 'notes.txt', FIRST);
    await addVersion(api, ADA, fileId, SECOND);
    const { dialog, user } = await openVersions(api, 'notes.txt');
    // The file is deleted while its history is open.
    await deleteFile(api, ADA, fileId);

    await user.click(within(dialog).getByRole('button', { name: 'Restore version 1' }));

    expect(await within(dialog).findByText('Could not restore the version')).toBeInTheDocument();
    expect(within(dialog).getByText('File not found.')).toBeInTheDocument();
    expect(versionNumbers(dialog)).toEqual(['Version 2 · Current', 'Version 1']);
  });

  it('uploads a new version, which becomes the one a download returns', async () => {
    const api = await signedInApi();
    const fileId = await makeFile(api, ADA, 'notes.txt', FIRST);
    const { dialog, user } = await openVersions(api, 'notes.txt');

    await user.upload(fileInput(dialog), new File([SECOND], 'notes-v2.txt', { type: 'text/plain' }));

    // The dialog hands over to the upload panel, which says what the upload is for.
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    expect(await screen.findByText('New version of notes.txt')).toBeInTheDocument();
    expect(await screen.findByText('Uploaded')).toBeInTheDocument();
    expect(api.contentOf(fileId)).toEqual(bytes(SECOND));

    await user.click(screen.getByRole('button', { name: 'Versions of notes.txt' }));
    const reopened = await screen.findByRole('dialog');

    await waitFor(() => expect(versionNumbers(reopened)).toEqual(['Version 2 · Current', 'Version 1']));
    // The file kept its name: the version was uploaded under another name.
    expect(within(screen.getByRole('list', { name: 'Folder contents' })).getByText('notes.txt')).toBeInTheDocument();
  });

  it('refuses an empty file, for which the API stores nothing', async () => {
    const api = await signedInApi();
    const fileId = await makeFile(api, ADA, 'notes.txt', FIRST);
    const { dialog, user } = await openVersions(api, 'notes.txt');
    const sessionsBefore = uploadSessions(api);

    await user.upload(fileInput(dialog), new File([], 'empty.txt', { type: 'text/plain' }));

    expect(await within(dialog).findByText('Could not upload a new version')).toBeInTheDocument();
    expect(within(dialog).getByText('Empty files cannot be uploaded.')).toBeInTheDocument();
    expect(uploadSessions(api)).toBe(sessionsBefore);
    expect(api.versionIdsOf(fileId)).toHaveLength(1);
  });

  it('fails the upload when the file is deleted while the new version is being sent', async () => {
    const api = await signedInApi();
    const fileId = await makeFile(api, ADA, 'notes.txt', FIRST);
    const { dialog, user } = await openVersions(api, 'notes.txt');
    const release = api.holdParts();

    await user.upload(fileInput(dialog), new File(['a second draft, a little longer'], 'notes.txt', { type: 'text/plain' }));
    await screen.findByText('New version of notes.txt');
    await deleteFile(api, ADA, fileId);
    release();

    expect(await screen.findByText('The file this version belongs to no longer exists.')).toBeInTheDocument();
    expect(api.versionIdsOf(fileId)).toHaveLength(1);
  });

  it('loads the next page when there are more versions than one page holds', async () => {
    const api = await signedInApi();
    const fileId = await makeFile(api, ADA, 'notes.txt', FIRST);
    // The versions go one after another, as the app uploads them.
    /* oxlint-disable no-await-in-loop */
    for (let version = 2; version <= 51; version += 1) {
      await addVersion(api, ADA, fileId, `draft ${version}`);
    }
    /* oxlint-enable no-await-in-loop */
    const { dialog, user } = await openVersions(api, 'notes.txt');

    expect(versionNumbers(dialog)).toHaveLength(50);
    expect(versionNumbers(dialog)[0]).toBe('Version 51 · Current');

    await user.click(within(dialog).getByRole('button', { name: 'Load more' }));

    await waitFor(() => expect(versionNumbers(dialog)).toHaveLength(51));
    expect(versionNumbers(dialog)[50]).toBe('Version 1');
    expect(within(dialog).queryByRole('button', { name: 'Load more' })).not.toBeInTheDocument();
  });

  it('says when the versions cannot be loaded and offers to try again', async () => {
    const api = await signedInApi();
    const fileId = await makeFile(api, ADA, 'notes.txt', FIRST);
    await addVersion(api, ADA, fileId, SECOND);
    const view = renderApp({ initialEntries: ['/drive'], api });
    await screen.findByRole('list', { name: 'Folder contents' });
    api.setOffline(true);

    await view.user.click(screen.getByRole('button', { name: 'Versions of notes.txt' }));
    const dialog = await screen.findByRole('dialog');

    expect(await within(dialog).findByText('Could not load the versions')).toBeInTheDocument();
    expect(
      within(dialog).getByText('CloudVault could not be reached. Check your connection and try again.'),
    ).toBeInTheDocument();

    api.setOffline(false);
    await view.user.click(within(dialog).getByRole('button', { name: 'Try again' }));

    await waitFor(() => expect(versionNumbers(dialog)).toEqual(['Version 2 · Current', 'Version 1']));
  });
});
