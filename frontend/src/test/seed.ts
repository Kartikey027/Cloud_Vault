/**
 * Helpers that put things into the stand-in API the way the app does — through its endpoints — so
 * that a test can start from a folder, a file with content, or a share without going through the
 * UI for every one of them. States the API refuses to create on demand, such as a share that has
 * already expired, are seeded directly with the stand-in's own `seed…` methods.
 */
import { createApiClient, type ApiClient } from '../api/client';
import type { components } from '../api/schema';
import type { FakeApi, SeedUser, SharePermission, ShareResourceType } from './fakeApi';

export const BASE_URL = 'http://api.test';

export interface TestUser extends SeedUser {
  displayName: string;
}

/** A client that talks to the stand-in as one user, outside the app. */
export function directClient(api: FakeApi, user: SeedUser): ApiClient {
  const client = createApiClient({ baseUrl: BASE_URL, fetch: api.fetch, createXhr: api.createXhr });
  client.session.setAccessToken(api.accessTokenOf(user.email));
  return client;
}

export async function makeFolder(api: FakeApi, user: SeedUser, name: string, parentId: string | null = null): Promise<string> {
  const { data } = await directClient(api, user).api.POST('/api/v1/folders', {
    body: parentId === null ? { name } : { name, parentId },
  });
  if (!data?.id) {
    throw new Error(`The folder ${name} was not created.`);
  }
  return data.id;
}

/** Stores a file the way the app does, so that it has content and can be downloaded. */
export async function makeFile(
  api: FakeApi,
  user: SeedUser,
  name: string,
  content: string,
  folderId: string | null = null,
): Promise<string> {
  return upload(api, user, { fileName: name, content, folderId });
}

/** Uploads a new version of a file. The file keeps its name and its place. */
export async function addVersion(api: FakeApi, user: SeedUser, fileId: string, content: string): Promise<string> {
  return upload(api, user, { fileId, content });
}

export interface NewShare {
  resourceType: ShareResourceType;
  resourceId: string;
  /** The recipient, or `null` for a link that anybody can use. */
  recipientEmail: string | null;
  permission: SharePermission;
  /** When the share ends; the server's default for the kind of share when left out. */
  expiresAt?: string;
}

/** Creates a share through the API and returns its id and, for a link, the token shown only now. */
export async function makeShare(
  api: FakeApi,
  user: SeedUser,
  share: NewShare,
): Promise<{ shareId: string; token: string | null }> {
  const { data } = await directClient(api, user).api.POST('/api/v1/shares', {
    body: {
      resourceType: share.resourceType,
      resourceId: share.resourceId,
      permission: share.permission,
      ...(share.recipientEmail === null ? {} : { recipientEmail: share.recipientEmail }),
      ...(share.expiresAt === undefined ? {} : { expiresAt: share.expiresAt }),
    },
  });
  if (!data) {
    throw new Error('The share was not created.');
  }
  return { shareId: data.share.id, token: data.token };
}

export async function revokeShare(api: FakeApi, user: SeedUser, shareId: string): Promise<void> {
  const { response } = await directClient(api, user).api.DELETE('/api/v1/shares/{shareId}', {
    params: { path: { shareId } },
  });
  if (!response.ok) {
    throw new Error(`The share was not revoked (${response.status}).`);
  }
}

export async function deleteFile(api: FakeApi, user: SeedUser, fileId: string): Promise<void> {
  const { response } = await directClient(api, user).api.DELETE('/api/v1/files/{fileId}', {
    params: { path: { fileId } },
  });
  if (!response.ok) {
    throw new Error(`The file was not deleted (${response.status}).`);
  }
}

async function upload(
  api: FakeApi,
  user: SeedUser,
  input: { fileName?: string; fileId?: string; content: string; folderId?: string | null },
): Promise<string> {
  const client = directClient(api, user);
  const bytes = new TextEncoder().encode(input.content);
  const body: components['schemas']['CreateUploadRequest'] =
    input.fileId === undefined
      ? { fileName: input.fileName, size: bytes.length, ...(input.folderId ? { folderId: input.folderId } : {}) }
      : { fileId: input.fileId, size: bytes.length };
  const { data: session } = await client.api.POST('/api/v1/uploads', { body });
  if (!session) {
    throw new Error('The upload was not started.');
  }
  // The parts go one after another, as the app sends them.
  /* oxlint-disable no-await-in-loop */
  for (let part = 1; part <= session.partCount; part += 1) {
    const slice = bytes.slice((part - 1) * session.chunkSize, part * session.chunkSize);
    const response = await api.fetch(
      new Request(`${BASE_URL}/api/v1/uploads/${session.id}/parts/${part}`, {
        method: 'PUT',
        headers: { Authorization: `Bearer ${api.accessTokenOf(user.email)}` },
        body: slice,
      }),
    );
    if (!response.ok) {
      throw new Error(`Part ${part} was refused.`);
    }
  }
  /* oxlint-enable no-await-in-loop */
  const { data: file } = await client.api.POST('/api/v1/uploads/{uploadId}/complete', {
    params: { path: { uploadId: session.id } },
  });
  if (!file) {
    throw new Error('The upload was not completed.');
  }
  return file.id;
}
