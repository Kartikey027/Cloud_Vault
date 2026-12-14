import { describe, expect, it, vi } from 'vitest';
import { createApiClient, type ApiClient } from '../../api/client';
import { createFakeApi, type FakeApi, type FakeApiOptions } from '../../test/fakeApi';
import { UploadManager, type KeyValueStorage, type UploadHost, type UploadItem } from './uploadManager';

const ADA = { email: 'ada@example.com', password: 'correct horse battery' };
const BASE_URL = 'http://api.test';
/** Small enough for a file of a few bytes to have several parts. */
const CHUNK_SIZE = 4;

interface MemoryStorage extends KeyValueStorage {
  data: Map<string, string>;
}

function memoryStorage(): MemoryStorage {
  const data = new Map<string, string>();
  return {
    data,
    getItem: (key) => data.get(key) ?? null,
    setItem: (key, value) => {
      data.set(key, value);
    },
    removeItem: (key) => {
      data.delete(key);
    },
  };
}

function makeFile(name: string, size: number, type = 'text/plain'): File {
  const bytes = new Uint8Array(size);
  for (let index = 0; index < size; index += 1) {
    bytes[index] = index % 251;
  }
  return new File([bytes], name, { type, lastModified: 1_700_000_000_000 });
}

async function setup(options: FakeApiOptions = {}) {
  const api = createFakeApi([ADA], { chunkSize: CHUNK_SIZE, usedBytes: 0, ...options });
  await api.signIn(ADA.email, ADA.password);
  const client = createApiClient({ baseUrl: BASE_URL, fetch: api.fetch, createXhr: api.createXhr });
  client.session.setAccessToken(api.accessTokenOf(ADA.email));
  const storage = memoryStorage();
  const stored: (string | null)[] = [];
  const host: UploadHost = {
    client,
    userId: 'user-1',
    onFileStored: (fileId) => {
      stored.push(fileId);
    },
  };
  const manager = new UploadManager({ storage });
  manager.attach(host);
  return { api, client, storage, stored, host, manager };
}

function item(manager: UploadManager, index = 0): UploadItem {
  const found = manager.getSnapshot()[index];
  if (!found) {
    throw new Error(`There is no upload at position ${index}.`);
  }
  return found;
}

/** Waits until the upload has a session on the server and returns its id. */
async function sessionOf(manager: UploadManager): Promise<string> {
  let sessionId: string | null = null;
  await vi.waitFor(() => {
    sessionId = item(manager).sessionId;
    expect(sessionId).not.toBeNull();
  });
  return sessionId ?? '';
}

function partRequests(api: FakeApi): string[] {
  return api.requests.filter((request) => request.method === 'PUT').map((request) => request.path);
}

function paths(api: FakeApi, method: string, path: string): number {
  return api.requests.filter((request) => request.method === method && request.path === path).length;
}

describe('UploadManager', () => {
  it('uploads a file part by part and leaves the server holding exactly what was sent', async () => {
    const { manager, api, stored, storage } = await setup();
    const file = makeFile('report.txt', 10);

    manager.addFiles([file], null);

    await vi.waitFor(() => expect(item(manager).status).toBe('completed'));
    expect(partRequests(api)).toEqual([
      expect.stringMatching(/\/parts\/1$/),
      expect.stringMatching(/\/parts\/2$/),
      expect.stringMatching(/\/parts\/3$/),
    ]);
    const fileId = stored[0];
    expect(fileId).not.toBeNull();
    expect(api.contentOf(fileId ?? '')).toEqual(new Uint8Array(await file.arrayBuffer()));
    expect(item(manager).uploadedBytes).toBe(10);
    // A finished upload is nothing to remember.
    expect(storage.data.get('cloudvault.uploads.user-1')).toBe('[]');
  });

  it('sends the folder the upload was started in', async () => {
    const { manager, api, client, stored } = await setup();
    const created = await client.api.POST('/api/v1/folders', { body: { name: 'Reports' } });
    const folderId = created.data?.id ?? '';
    const release = api.holdParts();

    manager.addFiles([makeFile('report.txt', 10)], folderId);
    await vi.waitFor(() => expect(item(manager).status).toBe('uploading'));
    release();
    await vi.waitFor(() => expect(item(manager).status).toBe('completed'));

    const listed = await client.api.GET('/api/v1/folders/{folderId}/children', { params: { path: { folderId } } });
    expect(listed.data?.items.map((entry) => entry.file?.id)).toEqual([stored[0]]);
  });

  it('uploads one file at a time, in the order they were added', async () => {
    const { manager, api } = await setup();
    const release = api.holdParts();

    manager.addFiles([makeFile('first.txt', 5), makeFile('second.txt', 5)], null);

    await vi.waitFor(() => expect(item(manager).status).toBe('uploading'));
    expect(item(manager, 1).status).toBe('queued');
    expect(paths(api, 'POST', '/api/v1/uploads')).toBe(1);
    release();
    await vi.waitFor(() => expect(item(manager, 1).status).toBe('completed'));
    expect(item(manager).status).toBe('completed');
  });

  it('shows the bytes of the part being sent', async () => {
    const { manager, api } = await setup();
    const release = api.holdParts();

    manager.addFiles([makeFile('report.txt', 10)], null);

    // Part 1 is being sent: its four bytes count, the six that follow do not.
    await vi.waitFor(() => expect(item(manager).status).toBe('uploading'));
    await vi.waitFor(() => expect(item(manager).uploadedBytes).toBe(CHUNK_SIZE));
    expect(item(manager).currentPart).toBe(1);
    expect(item(manager).partCount).toBe(3);
    release();
    await vi.waitFor(() => expect(item(manager).status).toBe('completed'));
  });

  it('stops on pause and sends every missing part on resume', async () => {
    const { manager, api } = await setup();
    const release = api.holdParts();
    manager.addFiles([makeFile('report.txt', 10)], null);
    await sessionOf(manager);
    await vi.waitFor(() => expect(partRequests(api)).toHaveLength(1));
    const id = item(manager).id;

    manager.pause(id);
    release();

    expect(item(manager).status).toBe('paused');
    expect(item(manager).hasFile).toBe(true);
    const sentBeforeResume = partRequests(api).length;

    manager.resume(id);

    await vi.waitFor(() => expect(item(manager).status).toBe('completed'));
    // The part that was abandoned never reached the server, so it is sent again.
    expect(partRequests(api).slice(sentBeforeResume)).toEqual([
      expect.stringMatching(/\/parts\/1$/),
      expect.stringMatching(/\/parts\/2$/),
      expect.stringMatching(/\/parts\/3$/),
    ]);
  });

  it('keeps an unfinished upload across a reload and continues it when the file is chosen again', async () => {
    const { manager, api, storage, host, stored } = await setup();
    const file = makeFile('report.txt', 10);
    // Part 1 is stored, part 2 is in flight when the tab goes away.
    const release = api.holdParts(1);
    manager.addFiles([file], null);
    await vi.waitFor(() => expect(item(manager).uploadedBytes).toBe(CHUNK_SIZE * 2));
    manager.detach();
    release();
    await vi.waitFor(() => expect(partRequests(api)).toHaveLength(2));
    const sentBeforeReload = partRequests(api).length;

    // A reload: a new manager, the same storage. The file's bytes are gone.
    const reloaded = new UploadManager({ storage });
    reloaded.attach(host);

    expect(item(reloaded).status).toBe('paused');
    expect(item(reloaded).hasFile).toBe(false);
    expect(item(reloaded).fileName).toBe('report.txt');
    // What the server holds is read again: one part, not the two that were counted as sent.
    await vi.waitFor(() => expect(item(reloaded).uploadedBytes).toBe(CHUNK_SIZE));
    expect(item(reloaded).partCount).toBe(3);

    expect(reloaded.provideFile(item(reloaded).id, file)).toBe(true);

    await vi.waitFor(() => expect(item(reloaded).status).toBe('completed'));
    expect(partRequests(api).slice(sentBeforeReload)).toEqual([
      expect.stringMatching(/\/parts\/2$/),
      expect.stringMatching(/\/parts\/3$/),
    ]);
    expect(paths(api, 'POST', '/api/v1/uploads')).toBe(1);
    expect(api.contentOf(stored[0] ?? '')).toEqual(new Uint8Array(await file.arrayBuffer()));
    expect(storage.data.get('cloudvault.uploads.user-1')).toBe('[]');
  });

  it('keeps a file that was added before the manager knew its user', async () => {
    const api = createFakeApi([ADA], { chunkSize: CHUNK_SIZE, usedBytes: 0 });
    await api.signIn(ADA.email, ADA.password);
    const client = createApiClient({ baseUrl: BASE_URL, fetch: api.fetch, createXhr: api.createXhr });
    client.session.setAccessToken(api.accessTokenOf(ADA.email));
    const storage = memoryStorage();
    const stored: (string | null)[] = [];
    const manager = new UploadManager({ storage });

    // The page took the file before the provider told the manager who the user is.
    manager.addFiles([makeFile('report.txt', 10)], null);

    expect(item(manager).status).toBe('queued');
    expect(paths(api, 'POST', '/api/v1/uploads')).toBe(0);

    manager.attach({ client, userId: 'user-1', onFileStored: (fileId) => stored.push(fileId) });

    await vi.waitFor(() => expect(item(manager).status).toBe('completed'));
    expect(api.contentOf(stored[0] ?? '')).toHaveLength(10);
    expect(storage.data.get('cloudvault.uploads.user-1')).toBe('[]');
  });

  it('refuses a file that is not the one the upload was started with', async () => {
    const { manager, api, storage, host } = await setup();
    const release = api.holdParts();
    manager.addFiles([makeFile('report.txt', 10)], null);
    await vi.waitFor(() => expect(item(manager).status).toBe('uploading'));
    manager.detach();
    release();
    const reloaded = new UploadManager({ storage });
    reloaded.attach(host);
    const id = item(reloaded).id;

    expect(reloaded.provideFile(id, makeFile('other.txt', 10))).toBe(false);
    expect(reloaded.provideFile(id, makeFile('report.txt', 11))).toBe(false);

    expect(item(reloaded).status).toBe('paused');
    expect(item(reloaded).error).toBe('Choose “report.txt” with the same size to continue this upload.');
    expect(paths(api, 'PUT', '/api/v1/uploads')).toBe(0);
  });

  it('ends the session on the server when an upload is cancelled', async () => {
    const { manager, api, storage } = await setup();
    const release = api.holdParts();
    manager.addFiles([makeFile('report.txt', 10)], null);
    const sessionId = await sessionOf(manager);

    manager.cancel(item(manager).id);
    release();

    expect(manager.getSnapshot()).toHaveLength(0);
    expect(storage.data.get('cloudvault.uploads.user-1')).toBe('[]');
    await vi.waitFor(() => expect(api.uploadState(sessionId)).toBe('ABORTED'));
  });

  it('ends a session that was created after the upload was already cancelled', async () => {
    const { manager, api } = await setup();

    manager.addFiles([makeFile('report.txt', 10)], null);
    // The request that creates the session is on its way; nothing else has happened yet.
    manager.cancel(item(manager).id);

    await vi.waitFor(() => expect(api.uploadState(api.latestUploadId() ?? '')).toBe('ABORTED'));
    expect(manager.getSnapshot()).toHaveLength(0);
    expect(partRequests(api)).toHaveLength(0);
  });

  it('keeps a file the server finished assembling after the upload was cancelled', async () => {
    const { manager, api, stored } = await setup();
    const release = api.holdCompletions();
    manager.addFiles([makeFile('report.txt', 10)], null);
    const sessionId = await sessionOf(manager);
    await vi.waitFor(() => expect(api.uploadState(sessionId)).toBe('FINALIZING'));

    manager.cancel(item(manager).id);
    release();

    // The abort is refused, and the file that exists is reported so that the folder lists it.
    await vi.waitFor(() => expect(api.uploadState(sessionId)).toBe('COMPLETED'));
    expect(stored).toHaveLength(1);
    expect(api.contentOf(stored[0] ?? '')).toHaveLength(10);
  });

  it('fails with the message of the server and tries again on retry', async () => {
    const { manager, api, stored } = await setup();
    api.failParts(1);
    manager.addFiles([makeFile('report.txt', 10)], null);

    await vi.waitFor(() => expect(item(manager).status).toBe('failed'));
    expect(item(manager).error).toBe('The upload could not be stored.');
    expect(item(manager).requestId).toBe('req-fake');
    expect(paths(api, 'POST', '/api/v1/uploads')).toBe(1);

    manager.resume(item(manager).id);

    await vi.waitFor(() => expect(item(manager).status).toBe('completed'));
    expect(paths(api, 'POST', '/api/v1/uploads')).toBe(1);
    expect(api.contentOf(stored[0] ?? '')).toHaveLength(10);
  });

  it('starts over when the server no longer has the session', async () => {
    const { manager, api, stored } = await setup();
    const release = api.holdParts(1);
    manager.addFiles([makeFile('report.txt', 10)], null);
    await vi.waitFor(() => expect(item(manager).uploadedBytes).toBe(CHUNK_SIZE * 2));
    const sessionId = await sessionOf(manager);
    api.expireUpload(sessionId);
    release();

    // The part that was being sent is refused: the session has ended.
    await vi.waitFor(() => expect(item(manager).status).toBe('failed'));
    expect(item(manager).error).toBe('This upload is no longer available on the server. It has to be started again.');
    expect(item(manager).sessionId).toBeNull();

    manager.resume(item(manager).id);

    await vi.waitFor(() => expect(item(manager).status).toBe('completed'));
    expect(paths(api, 'POST', '/api/v1/uploads')).toBe(2);
    expect(api.uploadState(sessionId)).toBe('EXPIRED');
    expect(api.contentOf(stored[0] ?? '')).toHaveLength(10);
  });

  it('renews an expired access token and sends the part again', async () => {
    const { manager, api, stored } = await setup();
    const release = api.holdParts();
    manager.addFiles([makeFile('report.txt', 10)], null);
    await vi.waitFor(() => expect(item(manager).status).toBe('uploading'));
    api.expireAccessTokens();
    release();

    await vi.waitFor(() => expect(item(manager).status).toBe('completed'));
    expect(paths(api, 'POST', '/api/v1/auth/refresh')).toBe(1);
    // Part 2 was refused once and sent again with the new token.
    expect(partRequests(api)).toHaveLength(4);
    expect(api.contentOf(stored[0] ?? '')).toHaveLength(10);
  });

  it('stops when the session has ended', async () => {
    const { manager, api, client } = await setup();
    const release = api.holdParts();
    manager.addFiles([makeFile('report.txt', 10)], null);
    await vi.waitFor(() => expect(item(manager).status).toBe('uploading'));
    api.expireAccessTokens();
    api.dropRefreshCookie();
    release();

    await vi.waitFor(() => expect(item(manager).status).toBe('failed'));
    expect(item(manager).error).toBe('Authentication is required to access this resource.');
    expect(client.session.getAccessToken()).toBeNull();
    expect(api.uploadState(item(manager).sessionId ?? '')).toBe('ACTIVE');
  });

  it('finishes an upload the server was still assembling when the page went away', async () => {
    const { manager, api, storage, host, stored } = await setup();
    const release = api.holdCompletions();
    manager.addFiles([makeFile('report.txt', 10)], null);
    const sessionId = await sessionOf(manager);
    await vi.waitFor(() => expect(api.uploadState(sessionId)).toBe('FINALIZING'));
    manager.detach();

    const reloaded = new UploadManager({ storage });
    reloaded.attach(host);
    // The new page asks the server to finish the job, which waits for the same gate.
    await vi.waitFor(() => expect(paths(api, 'POST', `/api/v1/uploads/${sessionId}/complete`)).toBe(2));
    release();

    // No file is needed: the server has every part.
    await vi.waitFor(() => expect(item(reloaded).status).toBe('completed'));
    expect(api.contentOf(stored[0] ?? '')).toHaveLength(10);
    expect(partRequests(api)).toHaveLength(3);
  });

  it('drops an upload the server finished while the page was closed', async () => {
    const { manager, api, storage, host, stored } = await setup();
    const release = api.holdCompletions();
    manager.addFiles([makeFile('report.txt', 10)], null);
    const sessionId = await sessionOf(manager);
    await vi.waitFor(() => expect(api.uploadState(sessionId)).toBe('FINALIZING'));
    manager.detach();
    release();
    await vi.waitFor(() => expect(api.uploadState(sessionId)).toBe('COMPLETED'));

    const reloaded = new UploadManager({ storage });
    reloaded.attach(host);

    await vi.waitFor(() => expect(reloaded.getSnapshot()).toHaveLength(0));
    expect(stored).toHaveLength(1);
    expect(storage.data.get('cloudvault.uploads.user-1')).toBe('[]');
  });

  it('reports a session that expired while the page was closed', async () => {
    const { manager, api, storage, host } = await setup();
    const release = api.holdParts();
    manager.addFiles([makeFile('report.txt', 10)], null);
    const sessionId = await sessionOf(manager);
    manager.detach();
    api.expireUpload(sessionId);
    release();

    const reloaded = new UploadManager({ storage });
    reloaded.attach(host);

    await vi.waitFor(() => expect(item(reloaded).status).toBe('failed'));
    expect(item(reloaded).error).toBe('This upload is no longer available on the server. It has to be started again.');
    expect(item(reloaded).sessionId).toBeNull();
    expect(partRequests(api)).toHaveLength(1);
  });

  it('stops every transfer when the user signs out and keeps the uploads for the next sign-in', async () => {
    const { manager, api, storage } = await setup();
    const release = api.holdParts();
    manager.addFiles([makeFile('report.txt', 10)], null);
    const sessionId = await sessionOf(manager);
    await vi.waitFor(() => expect(partRequests(api)).toHaveLength(1));

    manager.pauseAll();
    release();

    expect(item(manager).status).toBe('paused');
    // The session stays on the server; it is not the sign-out that ends it.
    expect(api.uploadState(sessionId)).toBe('ACTIVE');
    expect(JSON.parse(storage.data.get('cloudvault.uploads.user-1') ?? '[]')).toHaveLength(1);
  });

  it('leaves empty files out, because the API stores nothing for them', async () => {
    const { manager, api } = await setup();

    const rejected = manager.addFiles([makeFile('empty.txt', 0), makeFile('report.txt', 10)], null);

    expect(rejected).toEqual(['empty.txt']);
    expect(manager.getSnapshot().map((upload) => upload.fileName)).toEqual(['report.txt']);
    await vi.waitFor(() => expect(paths(api, 'POST', '/api/v1/uploads')).toBe(1));
  });

  it('fails with the message of the server when the quota is too small', async () => {
    const { manager, api } = await setup({ quotaBytes: 5 });

    manager.addFiles([makeFile('report.txt', 10)], null);

    await vi.waitFor(() => expect(item(manager).status).toBe('failed'));
    expect(item(manager).error).toBe('The upload does not fit in the remaining storage quota.');
    expect(item(manager).sessionId).toBeNull();
    expect(partRequests(api)).toHaveLength(0);
  });

  it('ignores what storage holds when it is not a list of uploads', async () => {
    const api = createFakeApi([ADA]);
    const client: ApiClient = createApiClient({ baseUrl: BASE_URL, fetch: api.fetch, createXhr: api.createXhr });
    const storage = memoryStorage();
    storage.setItem('cloudvault.uploads.user-1', '{"not":"a list"}');
    const manager = new UploadManager({ storage });
    manager.attach({ client, userId: 'user-1', onFileStored: () => undefined });
    expect(manager.getSnapshot()).toHaveLength(0);

    storage.setItem('cloudvault.uploads.user-1', '[{"id":"1"},{"id":"2","sessionId":null,"fileName":"a.txt","size":1,' +
      '"lastModified":0,"contentType":null,"folderId":null,"status":"uploading","uploadedBytes":0,"partCount":null,' +
      '"chunkSize":null,"error":null,"requestId":null}]');
    const other = new UploadManager({ storage });
    other.attach({ client, userId: 'user-1', onFileStored: () => undefined });

    // The complete entry is kept and paused; the incomplete one is dropped.
    expect(other.getSnapshot().map((upload) => upload.id)).toEqual(['2']);
    expect(item(other).status).toBe('paused');
  });

  it('adds a version to a file that exists, and leaves the file where it is', async () => {
    const { manager, api, stored } = await setup();
    manager.addFiles([makeFile('report.txt', 10)], null);
    await vi.waitFor(() => expect(item(manager).status).toBe('completed'));
    const fileId = stored[0] ?? '';
    const firstVersion = api.currentVersionOf(fileId);
    const version = makeFile('report-v2.txt', 6);

    expect(manager.addVersion(version, { id: fileId, name: 'report.txt' })).toBe(true);

    expect(item(manager, 1).targetFileId).toBe(fileId);
    expect(item(manager, 1).targetFileName).toBe('report.txt');
    await vi.waitFor(() => expect(item(manager, 1).status).toBe('completed'));
    // No second file: the same file, with one more version, which a download now returns.
    expect(stored).toEqual([fileId, fileId]);
    expect(api.contentOf(fileId)).toEqual(new Uint8Array(await version.arrayBuffer()));
    const versions = api.versionIdsOf(fileId);
    expect(versions).toHaveLength(2);
    expect(versions[0]).toBe(firstVersion);
    expect(api.currentVersionOf(fileId)).toBe(versions[1]);
  });

  it('does not start a version for an empty file', async () => {
    const { manager, api } = await setup();

    expect(manager.addVersion(makeFile('empty.txt', 0), { id: 'file-1', name: 'report.txt' })).toBe(false);

    expect(manager.getSnapshot()).toHaveLength(0);
    expect(paths(api, 'POST', '/api/v1/uploads')).toBe(0);
  });

  it('stops before sending anything when the file a version belongs to does not exist', async () => {
    const { manager, api } = await setup();

    manager.addVersion(makeFile('report-v2.txt', 6), {
      id: '00000000-0000-4000-8000-000000000000',
      name: 'report.txt',
    });

    // The API refuses the session with 404; the upload fails without a part being sent.
    await vi.waitFor(() => expect(item(manager).status).toBe('failed'));
    expect(item(manager).sessionId).toBeNull();
    expect(paths(api, 'POST', '/api/v1/uploads')).toBe(1);
    expect(partRequests(api)).toHaveLength(0);
  });

  it('keeps an unfinished version across a reload and continues it when the file is chosen again', async () => {
    const { manager, api, storage, host, stored } = await setup();
    manager.addFiles([makeFile('report.txt', 10)], null);
    await vi.waitFor(() => expect(item(manager).status).toBe('completed'));
    const fileId = stored[0] ?? '';
    const release = api.holdParts(1);
    const version = makeFile('report-v2.txt', 10);
    manager.addVersion(version, { id: fileId, name: 'report.txt' });
    // Part 1 is stored, part 2 is in flight when the tab goes away.
    await vi.waitFor(() => expect(item(manager, 1).uploadedBytes).toBe(CHUNK_SIZE * 2));
    manager.detach();
    release();
    await vi.waitFor(() => expect(partRequests(api)).toHaveLength(5));

    const reloaded = new UploadManager({ storage });
    reloaded.attach(host);

    // The finished upload is gone; the version is remembered with the file it belongs to.
    expect(item(reloaded).status).toBe('paused');
    // What the server holds is read again: one part, not the two that were counted as sent.
    await vi.waitFor(() => expect(item(reloaded).uploadedBytes).toBe(CHUNK_SIZE));
    expect(reloaded.getSnapshot()).toHaveLength(1);
    expect(item(reloaded).fileName).toBe('report-v2.txt');
    expect(item(reloaded).targetFileId).toBe(fileId);
    expect(item(reloaded).targetFileName).toBe('report.txt');

    expect(reloaded.provideFile(item(reloaded).id, version)).toBe(true);

    await vi.waitFor(() => expect(item(reloaded).status).toBe('completed'));
    expect(api.contentOf(fileId)).toEqual(new Uint8Array(await version.arrayBuffer()));
    expect(api.versionIdsOf(fileId)).toHaveLength(2);
    expect(paths(api, 'POST', '/api/v1/uploads')).toBe(2);
  });

  it('works without storage', async () => {
    const api = createFakeApi([ADA], { chunkSize: CHUNK_SIZE, usedBytes: 0 });
    await api.signIn(ADA.email, ADA.password);
    const client = createApiClient({ baseUrl: BASE_URL, fetch: api.fetch, createXhr: api.createXhr });
    client.session.setAccessToken(api.accessTokenOf(ADA.email));
    const manager = new UploadManager({ storage: null });
    manager.attach({ client, userId: 'user-1', onFileStored: () => undefined });

    manager.addFiles([makeFile('report.txt', 10)], null);

    await vi.waitFor(() => expect(item(manager).status).toBe('completed'));
  });
});
