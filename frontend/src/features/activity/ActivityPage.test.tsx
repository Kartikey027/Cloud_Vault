import { screen, waitFor, within } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { createFakeApi, type FakeApi } from '../../test/fakeApi';
import { renderApp } from '../../test/render';
import { addVersion, directClient, makeFile, makeFolder, makeShare, revokeShare, type TestUser } from '../../test/seed';

const ADA: TestUser = { email: 'ada@example.com', password: 'correct horse battery', displayName: 'Ada Lovelace' };
const BOB: TestUser = { email: 'bob@example.com', password: 'another long password', displayName: 'Bob Stone' };

async function signedInApi(): Promise<FakeApi> {
  const api = createFakeApi([ADA, BOB], { usedBytes: 0 });
  await api.signIn(ADA.email, ADA.password);
  return api;
}

/** The sentences of the activity list, newest first. */
function titles(): (string | null)[] {
  return within(screen.getByRole('list', { name: 'Activity' }))
    .getAllByRole('listitem')
    .map((item) => item.querySelector('.activity__title')?.textContent ?? null);
}

beforeEach(() => {
  localStorage.clear();
  sessionStorage.clear();
});

afterEach(() => {
  localStorage.clear();
  sessionStorage.clear();
});

describe('the activity view', () => {
  it('lists what the user did, newest first', async () => {
    const api = await signedInApi();
    await makeFolder(api, ADA, 'Reports');
    const fileId = await makeFile(api, ADA, 'notes.txt', 'first');
    await addVersion(api, ADA, fileId, 'second');
    const { shareId } = await makeShare(api, ADA, {
      resourceType: 'FILE',
      resourceId: fileId,
      recipientEmail: BOB.email,
      permission: 'DOWNLOAD',
    });
    await revokeShare(api, ADA, shareId);
    const [firstVersion] = api.versionIdsOf(fileId);
    if (!firstVersion) {
      throw new Error('The file has no version to restore.');
    }
    await directClient(api, ADA).api.POST('/api/v1/files/{fileId}/versions/{versionId}/restore', {
      params: { path: { fileId, versionId: firstVersion } },
    });

    renderApp({ initialEntries: ['/activity'], api });

    expect(await screen.findByRole('heading', { name: 'Activity' })).toBeInTheDocument();
    await waitFor(() =>
      expect(titles()).toEqual([
        // Opening the page renews the session, which the API records too.
        'Session renewed',
        'Version 1 restored',
        'Share on a file revoked',
        'File shared with bob@example.com',
        'Version 2 of “notes.txt” uploaded',
        'Upload of “notes.txt” started',
        'File “notes.txt” uploaded',
        'Upload of “notes.txt” started',
        'Folder “Reports” created',
        'Signed in',
      ]),
    );
    // The size of an upload is shown next to it.
    const uploaded = screen.getByText('File “notes.txt” uploaded').closest('li');
    expect(uploaded).toHaveTextContent('5 B');
    expect(screen.getByText('Everything that has happened in your account, newest first.')).toBeInTheDocument();
  });

  it('shows only what the signed-in user did', async () => {
    const api = await signedInApi();
    await makeFolder(api, ADA, 'Ada private');
    await api.signIn(BOB.email, BOB.password);
    await makeFolder(api, BOB, 'Bob private');

    renderApp({ initialEntries: ['/activity'], api });

    await waitFor(() => expect(titles()).toEqual(['Session renewed', 'Folder “Bob private” created', 'Signed in']));
    expect(screen.queryByText('Folder “Ada private” created')).not.toBeInTheDocument();
  });

  it('shows an action it does not know as the server sent it', async () => {
    const api = await signedInApi();
    api.seedActivity(ADA.email, { action: 'SOMETHING_NEW', resourceType: 'FILE', metadata: { name: 'notes.txt' } });

    renderApp({ initialEntries: ['/activity'], api });

    await waitFor(() => expect(titles()).toEqual(['Session renewed', 'SOMETHING_NEW', 'Signed in']));
  });

  it('shows an event whose details are missing or of the wrong kind', async () => {
    const api = await signedInApi();
    api.seedActivity(ADA.email, { action: 'FOLDER_DELETED', resourceType: 'FOLDER', metadata: {} });
    api.seedActivity(ADA.email, {
      action: 'FILE_UPLOADED',
      resourceType: 'FILE',
      metadata: { name: 42, size: 'large' },
    });

    renderApp({ initialEntries: ['/activity'], api });

    await waitFor(() => expect(titles()).toEqual(['Session renewed', 'File uploaded', 'Folder deleted', 'Signed in']));
  });

  it('loads the next page when there is more activity than one page holds', async () => {
    const api = await signedInApi();
    for (let index = 1; index <= 51; index += 1) {
      api.seedActivity(ADA.email, { action: 'FOLDER_CREATED', resourceType: 'FOLDER', metadata: { name: `Folder ${index}` } });
    }
    const { user } = renderApp({ initialEntries: ['/activity'], api });

    await waitFor(() => expect(titles()).toHaveLength(50));
    expect(titles().slice(0, 2)).toEqual(['Session renewed', 'Folder “Folder 51” created']);

    await user.click(screen.getByRole('button', { name: 'Load more' }));

    await waitFor(() => expect(titles()).toHaveLength(53));
    expect(titles()[51]).toBe('Folder “Folder 1” created');
    expect(titles()[52]).toBe('Signed in');
    expect(screen.queryByRole('button', { name: 'Load more' })).not.toBeInTheDocument();
  });

  it('says when the activity cannot be loaded and offers to try again', async () => {
    const api = await signedInApi();
    const { user } = renderApp({ initialEntries: ['/drive'], api });
    await screen.findByRole('heading', { name: 'My Drive' });
    api.setOffline(true);

    await user.click(screen.getByRole('link', { name: 'Activity' }));

    expect(await screen.findByText('Could not load your activity')).toBeInTheDocument();
    expect(screen.getByText('CloudVault could not be reached. Check your connection and try again.')).toBeInTheDocument();

    api.setOffline(false);
    await user.click(screen.getByRole('button', { name: 'Try again' }));

    await waitFor(() => expect(titles()).toEqual(['Session renewed', 'Signed in']));
  });

  it('is reached from the navigation and sets the title of the page', async () => {
    const api = await signedInApi();
    const { user, router } = renderApp({ initialEntries: ['/drive'], api });
    await screen.findByRole('heading', { name: 'My Drive' });

    await user.click(screen.getByRole('link', { name: 'Activity' }));

    expect(await screen.findByRole('heading', { name: 'Activity' })).toBeInTheDocument();
    expect(router.state.location.pathname).toBe('/activity');
    await waitFor(() => expect(document.title).toBe('Activity · CloudVault'));
  });
});
