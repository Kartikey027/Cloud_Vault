import { request, requestNoContent, type ApiClient } from '../../api/client';
import { toApiError } from '../../api/problem';
import type { components } from '../../api/schema';
import type { FileDto } from '../drive/driveApi';

export type UploadSession = components['schemas']['UploadSessionDto'];
export type UploadPart = components['schemas']['UploadPartDto'];

/**
 * What an upload is for: a new file in a folder (`null` is the drive root), or a new version of a
 * file that already exists. A version neither renames nor moves the file it extends.
 */
export type NewUpload =
  | { fileName: string; folderId: string | null; size: number; contentType: string | null }
  | { targetFileId: string; size: number; contentType: string | null };

/** Starts an upload session. The session's `chunkSize` and `partCount` decide how the file is cut. */
export function createUpload(client: ApiClient, input: NewUpload): Promise<UploadSession> {
  const contentType = input.contentType === null ? {} : { contentType: input.contentType };
  const body: components['schemas']['CreateUploadRequest'] =
    'targetFileId' in input
      ? { fileId: input.targetFileId, size: input.size, ...contentType }
      : {
          fileName: input.fileName,
          size: input.size,
          ...(input.folderId === null ? {} : { folderId: input.folderId }),
          ...contentType,
        };
  return request(() => client.api.POST('/api/v1/uploads', { body }));
}

/** The session and the parts the server holds, which is where a paused upload continues from. */
export function getUpload(client: ApiClient, uploadId: string): Promise<UploadSession> {
  return request(() => client.api.GET('/api/v1/uploads/{uploadId}', { params: { path: { uploadId } } }));
}

/**
 * Sends one part. The body is a slice of the file, so no more than one part is ever in memory.
 * The promise rejects with an `AbortError` when `signal` is aborted.
 */
export async function uploadPart(
  client: ApiClient,
  uploadId: string,
  partNumber: number,
  body: Blob,
  signal: AbortSignal,
  onProgress: (loaded: number) => void,
): Promise<UploadPart> {
  const response = await client.sendAuthorized({
    url: `/api/v1/uploads/${encodeURIComponent(uploadId)}/parts/${partNumber}`,
    method: 'PUT',
    headers: { 'Content-Type': 'application/octet-stream' },
    body,
    signal,
    onProgress,
  });
  if (!response.ok) {
    throw toApiError(response, await problemBody(response));
  }
  const part: unknown = await response.json();
  if (!isUploadPart(part)) {
    throw new Error('The server answered a part upload with an unexpected body.');
  }
  return part;
}

/** Assembles the file from the stored parts. Calling it again on a finished session is safe. */
export function completeUpload(client: ApiClient, uploadId: string): Promise<FileDto> {
  return request(() =>
    client.api.POST('/api/v1/uploads/{uploadId}/complete', { params: { path: { uploadId } } }),
  );
}

/** Ends the session and gives the reserved quota back. */
export function abortUpload(client: ApiClient, uploadId: string): Promise<void> {
  return requestNoContent(() => client.api.POST('/api/v1/uploads/{uploadId}/abort', { params: { path: { uploadId } } }));
}

async function problemBody(response: Response): Promise<unknown> {
  try {
    return await response.json();
  } catch {
    return null;
  }
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null;
}

function isUploadPart(value: unknown): value is UploadPart {
  return isRecord(value) && typeof value.partNumber === 'number' && typeof value.size === 'number';
}
