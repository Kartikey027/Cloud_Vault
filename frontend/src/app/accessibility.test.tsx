import { screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { accessibilityProblems } from '../test/a11y';
import { createFakeApi, type FakeApi } from '../test/fakeApi';
import { renderApp } from '../test/render';
import { addVersion, makeFile, makeFolder, makeShare, type TestUser } from '../test/seed';

const ADA: TestUser = { email: 'ada@example.com', password: 'correct horse battery', displayName: 'Ada Lovelace' };
const BOB: TestUser = { email: 'bob@example.com', password: 'another long password', displayName: 'Bob Stone' };

async function signedInApi(): Promise<FakeApi> {
  const api = createFakeApi([ADA, BOB], { usedBytes: 0 });
  await api.signIn(ADA.email, ADA.password);
  return api;
}

beforeEach(() => {
  localStorage.clear();
  sessionStorage.clear();
});

afterEach(() => {
  localStorage.clear();
  sessionStorage.clear();
});

describe('accessibility of the pages', () => {
  it('the sign-in page, empty and with the errors of a rejected attempt', async () => {
    const { user } = renderApp({ initialEntries: ['/sign-in'], api: createFakeApi([ADA]) });
    await screen.findByRole('heading', { name: 'Sign in' });
    expect(await accessibilityProblems()).toEqual([]);

    await user.type(screen.getByLabelText('Email'), ADA.email);
    await user.type(screen.getByLabelText('Password'), 'not the password');
    await user.click(screen.getByRole('button', { name: 'Sign in' }));

    await screen.findByRole('alert');
    expect(await accessibilityProblems()).toEqual([]);
  });

  it('the registration page, with the errors of an empty form', async () => {
    const { user } = renderApp({ initialEntries: ['/register'], api: createFakeApi() });
    await screen.findByRole('heading', { name: 'Create an account' });

    await user.click(screen.getByRole('button', { name: 'Create account' }));

    expect(await accessibilityProblems()).toEqual([]);
  });

  it('My Drive with a folder and a file', async () => {
    const api = await signedInApi();
    await makeFolder(api, ADA, 'Reports');
    await makeFile(api, ADA, 'notes.txt', 'hello');
    renderApp({ initialEntries: ['/drive'], api });

    await screen.findByRole('list', { name: 'Folder contents' });
    expect(await accessibilityProblems()).toEqual([]);
  });

  it('the activity page', async () => {
    const api = await signedInApi();
    await makeFile(api, ADA, 'notes.txt', 'hello');
    renderApp({ initialEntries: ['/activity'], api });

    await screen.findByRole('list', { name: 'Activity' });
    expect(await accessibilityProblems()).toEqual([]);
  });

  it('the page of a link to a file', async () => {
    const api = await signedInApi();
    const fileId = await makeFile(api, ADA, 'notes.txt', 'hello');
    const { token } = await makeShare(api, ADA, {
      resourceType: 'FILE',
      resourceId: fileId,
      recipientEmail: null,
      permission: 'DOWNLOAD',
    });
    renderApp({ initialEntries: [`/s/${token}`], api });

    await screen.findByRole('heading', { name: 'notes.txt' });
    expect(await accessibilityProblems()).toEqual([]);
  });

  it('the page of a link to a folder', async () => {
    const api = await signedInApi();
    const folderId = await makeFolder(api, ADA, 'Reports');
    await makeFile(api, ADA, 'notes.txt', 'hello', folderId);
    const { token } = await makeShare(api, ADA, {
      resourceType: 'FOLDER',
      resourceId: folderId,
      recipientEmail: null,
      permission: 'VIEW',
    });
    renderApp({ initialEntries: [`/s/${token}`], api });

    await screen.findByRole('heading', { name: 'Reports' });
    await screen.findByRole('list', { name: 'Shared folder contents' });
    expect(await accessibilityProblems()).toEqual([]);
  });

  it('the page of a link that is no longer available', async () => {
    renderApp({ initialEntries: ['/s/' + 'a'.repeat(43)], api: createFakeApi() });

    await screen.findByRole('heading', { name: 'This link is not available' });
    expect(await accessibilityProblems()).toEqual([]);
  });

  it('the page of an address that does not exist', async () => {
    renderApp({ initialEntries: ['/nope'], api: createFakeApi() });

    await screen.findByRole('heading', { name: 'Page not found' });
    expect(await accessibilityProblems()).toEqual([]);
  });
});

describe('accessibility of the dialogs', () => {
  it('the new folder dialog', async () => {
    const { user } = renderApp({ initialEntries: ['/drive'], api: await signedInApi() });
    await screen.findByRole('heading', { name: 'My Drive' });

    await user.click(screen.getByRole('button', { name: 'New folder' }));

    await screen.findByRole('dialog');
    expect(await accessibilityProblems()).toEqual([]);
  });

  it('the share dialog, with a share and with a link that was just created', async () => {
    const api = await signedInApi();
    const fileId = await makeFile(api, ADA, 'notes.txt', 'hello');
    await makeShare(api, ADA, {
      resourceType: 'FILE',
      resourceId: fileId,
      recipientEmail: BOB.email,
      permission: 'DOWNLOAD',
    });
    const { user } = renderApp({ initialEntries: ['/drive'], api });
    await screen.findByRole('list', { name: 'Folder contents' });

    await user.click(screen.getByRole('button', { name: 'Share notes.txt' }));
    await screen.findByRole('dialog');
    await waitFor(() => expect(screen.queryByText('Loading shares')).not.toBeInTheDocument());
    expect(await accessibilityProblems()).toEqual([]);

    await user.click(screen.getByRole('radio', { name: 'Anyone with the link' }));
    await user.click(screen.getByRole('button', { name: 'Share' }));

    // The link is shown once, with the field it can be copied from.
    await screen.findByLabelText('Share link');
    expect(await accessibilityProblems()).toEqual([]);
  });

  it('the version history dialog', async () => {
    const api = await signedInApi();
    const fileId = await makeFile(api, ADA, 'notes.txt', 'first draft');
    await addVersion(api, ADA, fileId, 'second draft');
    const { user } = renderApp({ initialEntries: ['/drive'], api });
    await screen.findByRole('list', { name: 'Folder contents' });

    await user.click(screen.getByRole('button', { name: 'Versions of notes.txt' }));
    await screen.findByRole('dialog');
    await waitFor(() => expect(screen.queryByText('Loading versions')).not.toBeInTheDocument());
    expect(await accessibilityProblems()).toEqual([]);
  });

  it('the delete dialog', async () => {
    const api = await signedInApi();
    await makeFile(api, ADA, 'notes.txt', 'hello');
    const { user } = renderApp({ initialEntries: ['/drive'], api });
    await screen.findByRole('list', { name: 'Folder contents' });

    await user.click(screen.getByRole('button', { name: 'Delete notes.txt' }));

    await screen.findByRole('dialog');
    expect(await accessibilityProblems()).toEqual([]);
  });
});
