import { fireEvent, screen, waitFor, within } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createApiClient } from '../../api/client';
import { createFakeApi, type FakeApi, type FakeApiOptions } from '../../test/fakeApi';
import { renderApp } from '../../test/render';
import { startDownload } from './download';

vi.mock('./download', () => ({ startDownload: vi.fn<(url: string, fileName: string) => void>() }));

const ADA = { email: 'ada@example.com', password: 'correct horse battery', displayName: 'Ada Lovelace' };
const BASE_URL = 'http://api.test';

async function signedInApi(options: FakeApiOptions = {}): Promise<FakeApi> {
  const api = createFakeApi([ADA], { chunkSize: 4, usedBytes: 0, ...options });
  await api.signIn(ADA.email, ADA.password);
  return api;
}

function directClient(api: FakeApi) {
  const client = createApiClient({ baseUrl: BASE_URL, fetch: api.fetch, createXhr: api.createXhr });
  client.session.setAccessToken(api.accessTokenOf(ADA.email));
  return client;
}

async function makeFolder(api: FakeApi, name: string, parentId: string | null = null): Promise<string> {
  const { data } = await directClient(api).api.POST('/api/v1/folders', {
    body: parentId === null ? { name } : { name, parentId },
  });
  if (!data?.id) {
    throw new Error(`The folder ${name} was not created.`);
  }
  return data.id;
}

/** Stores a file the way the app does, so that it has content and can be downloaded. */
async function makeFile(api: FakeApi, name: string, content: string, folderId: string | null = null): Promise<string> {
  const client = directClient(api);
  const bytes = new TextEncoder().encode(content);
  const { data: session } = await client.api.POST('/api/v1/uploads', {
    body: { fileName: name, size: bytes.length, ...(folderId === null ? {} : { folderId }) },
  });
  if (!session) {
    throw new Error(`The upload of ${name} was not started.`);
  }
  // The parts go one after another, as the app sends them.
  /* oxlint-disable no-await-in-loop */
  for (let part = 1; part <= session.partCount; part += 1) {
    const slice = bytes.slice((part - 1) * session.chunkSize, part * session.chunkSize);
    const response = await api.fetch(
      new Request(`${BASE_URL}/api/v1/uploads/${session.id}/parts/${part}`, {
        method: 'PUT',
        headers: { Authorization: `Bearer ${api.accessTokenOf(ADA.email)}` },
        body: slice,
      }),
    );
    if (!response.ok) {
      throw new Error(`Part ${part} of ${name} was refused.`);
    }
  }
  /* oxlint-enable no-await-in-loop */
  const { data: file } = await client.api.POST('/api/v1/uploads/{uploadId}/complete', {
    params: { path: { uploadId: session.id } },
  });
  if (!file) {
    throw new Error(`The upload of ${name} was not completed.`);
  }
  return file.id;
}

/** Waits until the folder page is shown and its listing has been read. */
async function folderLoaded(): Promise<void> {
  await screen.findByRole('button', { name: 'New folder' });
  await waitFor(() => expect(screen.queryByText('Loading folder')).not.toBeInTheDocument());
}

/** The list of items of the folder being shown, once it is there. */
function findContents(): Promise<HTMLElement> {
  return screen.findByRole('list', { name: 'Folder contents' });
}

function contents(): HTMLElement {
  return screen.getByRole('list', { name: 'Folder contents' });
}

function itemNames(): (string | null)[] {
  return Array.from(contents().querySelectorAll('.item__name')).map((name) => name.textContent);
}

function fileInput(): HTMLInputElement {
  const input = document.querySelector<HTMLInputElement>('input.drive__file-input');
  if (!input) {
    throw new Error('The folder has no file input.');
  }
  return input;
}

function makeLocalFile(name: string, content: string): File {
  return new File([content], name, { type: 'text/plain', lastModified: 1_700_000_000_000 });
}

beforeEach(() => {
  localStorage.clear();
  sessionStorage.clear();
});

afterEach(() => {
  localStorage.clear();
  sessionStorage.clear();
});

describe('a folder', () => {
  it('lists its folders before its files', async () => {
    const api = await signedInApi();
    await makeFolder(api, 'Zeta');
    await makeFile(api, 'alpha.txt', 'hello');
    renderApp({ initialEntries: ['/drive'], api });

    await screen.findByRole('list', { name: 'Folder contents' });

    expect(itemNames()).toEqual(['Zeta', 'alpha.txt']);
    expect(within(contents()).getByRole('link', { name: 'Zeta' }).getAttribute('href')).toMatch(/^\/drive\//);
    expect(screen.getByRole('heading', { name: 'My Drive' })).toBeInTheDocument();
  });

  it('says so when it is empty', async () => {
    renderApp({ initialEntries: ['/drive'], api: await signedInApi() });

    expect(await screen.findByText('This folder is empty. Drop files here or use Upload to add files.')).toBeInTheDocument();
  });

  it('shows the path to the folder that was opened and goes back along it', async () => {
    const api = await signedInApi();
    const reports = await makeFolder(api, 'Reports');
    await makeFolder(api, 'Quarterly', reports);
    const { user, router } = renderApp({ initialEntries: ['/drive'], api });

    await user.click(await within(await findContents()).findByRole('link', { name: 'Reports' }));

    expect(await screen.findByRole('heading', { name: 'Reports' })).toBeInTheDocument();
    const breadcrumb = screen.getByRole('navigation', { name: 'Breadcrumb' });
    expect(within(breadcrumb).getByRole('link', { name: 'My Drive' })).toBeInTheDocument();
    expect(within(breadcrumb).getByText('Reports')).toHaveAttribute('aria-current', 'page');

    await user.click(await within(await findContents()).findByRole('link', { name: 'Quarterly' }));
    expect(await screen.findByRole('heading', { name: 'Quarterly' })).toBeInTheDocument();
    expect(within(breadcrumb).getByText('Quarterly')).toHaveAttribute('aria-current', 'page');

    await user.click(within(breadcrumb).getByRole('link', { name: 'Reports' }));
    expect(await screen.findByRole('heading', { name: 'Reports' })).toBeInTheDocument();
    expect(router.state.location.pathname).toBe(`/drive/${reports}`);
  });

  it('shows the folder that does not exist or is not the user\'s', async () => {
    renderApp({ initialEntries: ['/drive/20000000-0000-4000-8000-000000000099'], api: await signedInApi() });

    expect(await screen.findByRole('alert')).toHaveTextContent('Folder not found.');
    expect(screen.getByRole('link', { name: 'Go to My Drive' })).toBeInTheDocument();
  });

  it('sorts by name and by date, and keeps the order in the address', async () => {
    const api = await signedInApi();
    await makeFile(api, 'banana.txt', 'b');
    await makeFile(api, 'apple.txt', 'a');
    await makeFile(api, 'cherry.txt', 'c');
    const { user, router } = renderApp({ initialEntries: ['/drive'], api });
    await screen.findByRole('list', { name: 'Folder contents' });
    expect(itemNames()).toEqual(['apple.txt', 'banana.txt', 'cherry.txt']);

    await user.selectOptions(screen.getByRole('combobox', { name: 'Sort' }), 'name:desc');

    await waitFor(() => expect(itemNames()).toEqual(['cherry.txt', 'banana.txt', 'apple.txt']));
    expect(router.state.location.search).toBe('?sort=name&order=desc');

    await user.selectOptions(screen.getByRole('combobox', { name: 'Sort' }), 'createdAt:asc');

    await waitFor(() => expect(itemNames()).toEqual(['banana.txt', 'apple.txt', 'cherry.txt']));
    expect(router.state.location.search).toBe('?sort=createdAt&order=asc');
    expect(api.requests.some((request) => request.path === '/api/v1/folders/root/children')).toBe(true);
  });

  it('ignores an order in the address that the API does not offer', async () => {
    const api = await signedInApi();
    await makeFile(api, 'banana.txt', 'b');
    await makeFile(api, 'apple.txt', 'a');
    renderApp({ initialEntries: ['/drive?sort=size&order=sideways'], api });

    await screen.findByRole('list', { name: 'Folder contents' });

    expect(itemNames()).toEqual(['apple.txt', 'banana.txt']);
    expect(screen.getByRole('combobox', { name: 'Sort' })).toHaveValue('name:asc');
  });

  it('loads the next page when there are more items than one page holds', async () => {
    const api = await signedInApi();
    /* oxlint-disable no-await-in-loop */
    for (let index = 1; index <= 51; index += 1) {
      await makeFolder(api, `Folder ${String(index).padStart(2, '0')}`);
    }
    /* oxlint-enable no-await-in-loop */
    const { user } = renderApp({ initialEntries: ['/drive'], api });
    await screen.findByRole('list', { name: 'Folder contents' });
    expect(itemNames()).toHaveLength(50);

    await user.click(screen.getByRole('button', { name: 'Load more' }));

    await waitFor(() => expect(itemNames()).toHaveLength(51));
    expect(itemNames().at(-1)).toBe('Folder 51');
    expect(screen.queryByRole('button', { name: 'Load more' })).not.toBeInTheDocument();
  });

  it('remembers whether it is shown as a grid or a list', async () => {
    const api = await signedInApi();
    await makeFile(api, 'alpha.txt', 'hello');
    const { user } = renderApp({ initialEntries: ['/drive'], api });
    await screen.findByRole('list', { name: 'Folder contents' });
    expect(contents()).toHaveClass('items--grid');

    await user.click(screen.getByRole('button', { name: 'List' }));

    expect(contents()).toHaveClass('items--list');
    expect(screen.getByRole('button', { name: 'List' })).toHaveAttribute('aria-pressed', 'true');
    expect(localStorage.getItem('cloudvault.drive.view')).toBe('list');
  });
});

describe('the folder tree', () => {
  it('opens a folder from the tree and marks the folder being shown', async () => {
    const api = await signedInApi();
    const reports = await makeFolder(api, 'Reports');
    const quarterly = await makeFolder(api, 'Quarterly', reports);
    const { user, router } = renderApp({ initialEntries: ['/drive'], api });
    const tree = await screen.findByRole('navigation', { name: 'Folders' });
    // The root is open, so its folders are listed; nothing below them is read until they are opened.
    await within(tree).findByRole('link', { name: 'Reports' });
    expect(within(tree).queryByRole('link', { name: 'Quarterly' })).not.toBeInTheDocument();
    expect(api.requests.filter((request) => request.path === `/api/v1/folders/${reports}/children`)).toHaveLength(0);

    await user.click(within(tree).getByRole('button', { name: 'Expand Reports' }));

    await user.click(await within(tree).findByRole('link', { name: 'Quarterly' }));

    expect(await screen.findByRole('heading', { name: 'Quarterly' })).toBeInTheDocument();
    expect(within(tree).getByRole('link', { name: 'Quarterly' })).toHaveAttribute('aria-current', 'page');
    expect(router.state.location.pathname).toBe(`/drive/${quarterly}`);
  });

  it('closes an open folder again', async () => {
    const api = await signedInApi();
    await makeFolder(api, 'Reports');
    const { user } = renderApp({ initialEntries: ['/drive'], api });
    const tree = await screen.findByRole('navigation', { name: 'Folders' });
    await within(tree).findByRole('link', { name: 'Reports' });

    await user.click(within(tree).getByRole('button', { name: 'Collapse My Drive' }));

    expect(within(tree).queryByRole('link', { name: 'Reports' })).not.toBeInTheDocument();
    expect(within(tree).getByRole('button', { name: 'Expand My Drive' })).toHaveAttribute('aria-expanded', 'false');
  });
});

describe('folder and file actions', () => {
  it('creates a folder, after checking the name', async () => {
    const api = await signedInApi();
    const { user } = renderApp({ initialEntries: ['/drive'], api });
    await user.click(await screen.findByRole('button', { name: 'New folder' }));
    const dialog = await screen.findByRole('dialog');

    await user.click(within(dialog).getByRole('button', { name: 'Create' }));
    expect(within(dialog).getByLabelText('Folder name')).toHaveAccessibleDescription('Folder name is required.');
    expect(api.requests.some((request) => request.method === 'POST' && request.path === '/api/v1/folders')).toBe(false);

    await user.type(within(dialog).getByLabelText('Folder name'), '  Reports  ');
    await user.click(within(dialog).getByRole('button', { name: 'Create' }));

    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    expect(await within(contents()).findByRole('link', { name: 'Reports' })).toBeInTheDocument();
    // The name is stored as the API normalises it.
    const created = await directClient(api).api.GET('/api/v1/folders/root/children');
    expect(created.data?.items.map((item) => item.folder?.name)).toEqual(['Reports']);
  });

  it('keeps the dialog open with the message of the server when the name is taken', async () => {
    const api = await signedInApi();
    await makeFolder(api, 'Reports');
    const { user } = renderApp({ initialEntries: ['/drive'], api });
    await user.click(await screen.findByRole('button', { name: 'New folder' }));
    const dialog = await screen.findByRole('dialog');

    await user.type(within(dialog).getByLabelText('Folder name'), 'reports');
    await user.click(within(dialog).getByRole('button', { name: 'Create' }));

    expect(await within(dialog).findByRole('alert')).toHaveTextContent(
      'A folder with this name already exists in the destination folder.',
    );
    // The API names no field for this problem, so the message stays in the alert.
    expect(within(dialog).getByLabelText('Folder name')).toHaveAccessibleDescription('');
    expect(within(dialog).getByText('req-fake')).toBeInTheDocument();
  });

  it('renames a file', async () => {
    const api = await signedInApi();
    await makeFile(api, 'alpha.txt', 'hello');
    const { user } = renderApp({ initialEntries: ['/drive'], api });

    await user.click(await screen.findByRole('button', { name: 'Rename alpha.txt' }));
    const dialog = await screen.findByRole('dialog');
    const field = within(dialog).getByLabelText('File name');
    expect(field).toHaveValue('alpha.txt');
    await user.clear(field);
    await user.type(field, 'beta.txt');
    await user.click(within(dialog).getByRole('button', { name: 'Save' }));

    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    expect(await within(contents()).findByText('beta.txt')).toBeInTheDocument();
    expect(within(contents()).queryByText('alpha.txt')).not.toBeInTheDocument();
  });

  it('moves a file into a folder chosen in the tree', async () => {
    const api = await signedInApi();
    const reports = await makeFolder(api, 'Reports');
    await makeFolder(api, 'Archive');
    await makeFile(api, 'alpha.txt', 'hello');
    const { user } = renderApp({ initialEntries: ['/drive'], api });

    await user.click(await screen.findByRole('button', { name: 'Move alpha.txt' }));
    const dialog = await screen.findByRole('dialog');
    // The file is already in the root, and the folder it is in is never a destination.
    expect(within(dialog).getByRole('button', { name: 'My Drive' })).toBeDisabled();
    expect(within(dialog).getByRole('button', { name: 'Move' })).toBeDisabled();

    await user.click(within(dialog).getByRole('button', { name: 'Reports' }));
    expect(within(dialog).getByText('New location: Reports')).toBeInTheDocument();
    await user.click(within(dialog).getByRole('button', { name: 'Move' }));

    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    await waitFor(() => expect(within(contents()).queryByText('alpha.txt')).not.toBeInTheDocument());
    const moved = await directClient(api).api.GET('/api/v1/folders/{folderId}/children', {
      params: { path: { folderId: reports } },
    });
    expect(moved.data?.items.map((item) => item.file?.displayName)).toEqual(['alpha.txt']);
  });

  it('shows the message of the server when a folder is moved into one of its own subfolders', async () => {
    const api = await signedInApi();
    const reports = await makeFolder(api, 'Reports');
    const quarterly = await makeFolder(api, 'Quarterly', reports);
    await makeFolder(api, 'Monthly', quarterly);
    const { user } = renderApp({ initialEntries: [`/drive/${reports}`], api });

    await user.click(await screen.findByRole('button', { name: 'Move Quarterly' }));
    const dialog = await screen.findByRole('dialog');
    // The folder itself and the folder it is already in cannot be chosen.
    expect(within(dialog).getByRole('button', { name: 'Quarterly' })).toBeDisabled();
    expect(within(dialog).getByRole('button', { name: 'Reports' })).toBeDisabled();

    // A subfolder is listed only when its parent is opened, so the page cannot know it is one.
    await user.click(within(dialog).getByRole('button', { name: 'Expand Quarterly' }));
    await user.click(await within(dialog).findByRole('button', { name: 'Monthly' }));
    expect(within(dialog).getByText('New location: Monthly')).toBeInTheDocument();
    await user.click(within(dialog).getByRole('button', { name: 'Move' }));

    expect(await within(dialog).findByRole('alert')).toHaveTextContent(
      'A folder cannot be moved into itself or one of its descendants.',
    );
    const listed = await directClient(api).api.GET('/api/v1/folders/{folderId}/children', {
      params: { path: { folderId: reports } },
    });
    expect(listed.data?.items.map((item) => item.folder?.name)).toEqual(['Quarterly']);
  });

  it('deletes a folder and what is in it', async () => {
    const api = await signedInApi();
    const reports = await makeFolder(api, 'Reports');
    await makeFile(api, 'alpha.txt', 'hello', reports);
    const { user } = renderApp({ initialEntries: ['/drive'], api });

    await user.click(await screen.findByRole('button', { name: 'Delete Reports' }));
    const dialog = await screen.findByRole('dialog');
    expect(within(dialog).getByText('The folder and everything in it are moved to the recycle bin.')).toBeInTheDocument();
    await user.click(within(dialog).getByRole('button', { name: 'Delete' }));

    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    expect(await screen.findByText('This folder is empty. Drop files here or use Upload to add files.')).toBeInTheDocument();
    const listed = await directClient(api).api.GET('/api/v1/folders/{folderId}/children', {
      params: { path: { folderId: reports } },
    });
    expect(listed.response.status).toBe(404);
  });

  it('closes a dialog without changing anything', async () => {
    const api = await signedInApi();
    await makeFile(api, 'alpha.txt', 'hello');
    const { user } = renderApp({ initialEntries: ['/drive'], api });

    await user.click(await screen.findByRole('button', { name: 'Rename alpha.txt' }));
    const dialog = await screen.findByRole('dialog');
    await user.click(within(dialog).getByRole('button', { name: 'Cancel' }));

    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    expect(within(contents()).getByText('alpha.txt')).toBeInTheDocument();
    expect(api.requests.some((request) => request.method === 'PATCH')).toBe(false);
  });

  it('downloads a file through the short-lived URL the API issues', async () => {
    const api = await signedInApi();
    await makeFile(api, 'alpha.txt', 'hello');
    const { user } = renderApp({ initialEntries: ['/drive'], api });

    await user.click(await screen.findByRole('button', { name: 'Download alpha.txt' }));

    await waitFor(() =>
      expect(startDownload).toHaveBeenCalledWith(
        expect.stringMatching(/^http:\/\/api\.test\/api\/v1\/_objects\/.+\?token=object-1$/),
        'alpha.txt',
      ),
    );
    expect(api.requests.filter((request) => request.path.endsWith('/download'))).toHaveLength(1);
  });

  it('shows the message of the server when a download is refused', async () => {
    const api = await signedInApi();
    await makeFile(api, 'alpha.txt', 'hello');
    const { user } = renderApp({ initialEntries: ['/drive'], api });
    await screen.findByRole('list', { name: 'Folder contents' });
    // The file is deleted in another tab while the page still lists it.
    const fileId = (await directClient(api).api.GET('/api/v1/folders/root/children')).data?.items[0]?.file?.id ?? '';
    await directClient(api).api.DELETE('/api/v1/files/{fileId}', { params: { path: { fileId } } });

    await user.click(screen.getByRole('button', { name: 'Download alpha.txt' }));

    expect(await screen.findByRole('alert')).toHaveTextContent('File not found.');
    expect(screen.getByRole('button', { name: 'Dismiss' })).toBeInTheDocument();
    expect(startDownload).not.toHaveBeenCalled();
  });
});

describe('uploads from a folder', () => {
  it('uploads a chosen file, shows its progress and lists it when the server has it', async () => {
    const api = await signedInApi();
    const { user } = renderApp({ initialEntries: ['/drive'], api });
    await folderLoaded();
    expect(screen.getByRole('meter', { name: 'Storage used' })).toHaveAttribute('aria-valuetext', '0 B of 10 GB used');

    await user.upload(fileInput(), makeLocalFile('notes.txt', 'hello world'));

    const panel = await screen.findByRole('region', { name: 'Uploads' });
    expect(within(panel).getByText('notes.txt')).toBeInTheDocument();
    expect(within(panel).getByRole('progressbar', { name: 'Upload progress for notes.txt' })).toBeInTheDocument();
    await within(panel).findByText('Uploaded');
    expect(await within(contents()).findByText('notes.txt')).toBeInTheDocument();
    await waitFor(() =>
      expect(screen.getByRole('meter', { name: 'Storage used' })).toHaveAttribute('aria-valuetext', '11 B of 10 GB used'),
    );

    await user.click(within(panel).getByRole('button', { name: 'Clear finished' }));
    expect(screen.queryByRole('region', { name: 'Uploads' })).not.toBeInTheDocument();
  });

  it('uploads dropped files', async () => {
    const api = await signedInApi();
    renderApp({ initialEntries: ['/drive'], api });
    await folderLoaded();
    const dropZone = document.querySelector('.drive__items');
    if (!dropZone) {
      throw new Error('The folder has no drop zone.');
    }

    fireEvent.drop(dropZone, {
      dataTransfer: { files: [makeLocalFile('dropped.txt', 'hello')], types: ['Files'] },
    });

    const panel = await screen.findByRole('region', { name: 'Uploads' });
    await within(panel).findByText('Uploaded');
    expect(await within(contents()).findByText('dropped.txt')).toBeInTheDocument();
  });

  it('pauses, resumes and cancels an upload', async () => {
    const api = await signedInApi();
    const release = api.holdParts();
    const { user } = renderApp({ initialEntries: ['/drive'], api });
    await folderLoaded();

    await user.upload(fileInput(), makeLocalFile('notes.txt', 'hello world'));
    const panel = await screen.findByRole('region', { name: 'Uploads' });
    await within(panel).findByText('Uploading part 1 of 3');

    await user.click(within(panel).getByRole('button', { name: 'Pause upload of notes.txt' }));
    expect(within(panel).getByText('Paused')).toBeInTheDocument();
    release();

    await user.click(within(panel).getByRole('button', { name: 'Resume upload of notes.txt' }));
    await within(panel).findByText('Uploaded');
    expect(within(contents()).getByText('notes.txt')).toBeInTheDocument();

    const holdAgain = api.holdParts();
    await user.upload(fileInput(), makeLocalFile('second.txt', 'second file'));
    await within(panel).findByText('Uploading part 1 of 3');
    await user.click(within(panel).getByRole('button', { name: 'Cancel upload of second.txt' }));
    holdAgain();

    await waitFor(() => expect(within(panel).queryByText('second.txt')).not.toBeInTheDocument());
    expect(within(panel).getByText('notes.txt')).toBeInTheDocument();
    expect(api.uploadState(api.latestUploadId() ?? '')).toBe('ABORTED');
  });

  it('shows why an upload failed and tries again on request', async () => {
    const api = await signedInApi();
    api.failParts(1);
    const { user } = renderApp({ initialEntries: ['/drive'], api });
    await folderLoaded();

    await user.upload(fileInput(), makeLocalFile('notes.txt', 'hello world'));

    const panel = await screen.findByRole('region', { name: 'Uploads' });
    await within(panel).findByText('The upload could not be stored.');
    expect(within(panel).getByText('req-fake')).toBeInTheDocument();

    await user.click(within(panel).getByRole('button', { name: 'Retry upload of notes.txt' }));

    await within(panel).findByText('Uploaded');
  });

  it('leaves an empty file out and says why', async () => {
    const api = await signedInApi();
    const { user } = renderApp({ initialEntries: ['/drive'], api });
    await folderLoaded();

    await user.upload(fileInput(), makeLocalFile('empty.txt', ''));

    expect(await screen.findByRole('alert')).toHaveTextContent('Empty files cannot be uploaded: empty.txt');
    expect(screen.queryByRole('region', { name: 'Uploads' })).not.toBeInTheDocument();
    expect(api.requests.some((request) => request.path === '/api/v1/uploads')).toBe(false);
  });

  it('stops an upload when the user signs out and offers it again after signing in', async () => {
    const api = await signedInApi();
    const release = api.holdParts();
    const { user } = renderApp({ initialEntries: ['/drive'], api });
    await folderLoaded();
    await user.upload(fileInput(), makeLocalFile('notes.txt', 'hello world'));
    const panel = await screen.findByRole('region', { name: 'Uploads' });
    await within(panel).findByText('Uploading part 1 of 3');
    const sessionId = api.latestUploadId() ?? '';

    await user.click(screen.getByRole('button', { name: 'Sign out' }));
    release();

    expect(await screen.findByRole('heading', { name: 'Sign in' })).toBeInTheDocument();
    // The session is still on the server; it is the next sign-in that can continue it.
    expect(api.uploadState(sessionId)).toBe('ACTIVE');
    expect(api.requests.filter((request) => request.path === `/api/v1/uploads/${sessionId}/abort`)).toHaveLength(0);

    await user.type(screen.getByLabelText('Email'), ADA.email);
    await user.type(screen.getByLabelText('Password'), ADA.password);
    await user.click(screen.getByRole('button', { name: 'Sign in' }));

    const returned = await screen.findByRole('region', { name: 'Uploads' });
    expect(await within(returned).findByText('Paused. Choose the file again to continue.')).toBeInTheDocument();
    const row = within(returned).getByText('notes.txt').closest('li');
    const input = row?.querySelector<HTMLInputElement>('input[type="file"]');
    if (!input) {
      throw new Error('The upload has no file input.');
    }
    await user.upload(input, makeLocalFile('notes.txt', 'hello world'));

    await within(returned).findByText('Uploaded');
    expect(await within(contents()).findByText('notes.txt')).toBeInTheDocument();
  });
});
