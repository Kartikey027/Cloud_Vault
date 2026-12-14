import type { ApiClient } from '../../api/client';
import { request, requestNoContent } from '../../api/client';
import type { components } from '../../api/schema';

export type FolderDto = components['schemas']['FolderDto'];
export type FileDto = components['schemas']['FileDto'];
export type DriveItem = components['schemas']['DriveItemDto'];
export type FolderPage = components['schemas']['FolderChildrenResponse'];
export type DownloadInfo = components['schemas']['DownloadDto'];

export type SortField = 'name' | 'createdAt';
export type SortOrder = 'asc' | 'desc';

export const SORT_FIELDS: readonly SortField[] = ['name', 'createdAt'];
export const SORT_ORDERS: readonly SortOrder[] = ['asc', 'desc'];

export function isSortField(value: string | null): value is SortField {
  return value !== null && (SORT_FIELDS as readonly string[]).includes(value);
}

export function isSortOrder(value: string | null): value is SortOrder {
  return value !== null && (SORT_ORDERS as readonly string[]).includes(value);
}

export interface ListingParams {
  limit: number;
  cursor?: string | null;
  sort: SortField;
  order: SortOrder;
}

/** One page of a folder's children: the folder itself, its items and the cursor of the next page. */
export function listFolder(client: ApiClient, folderId: string | null, params: ListingParams): Promise<FolderPage> {
  const query = { limit: params.limit, cursor: params.cursor ?? undefined, sort: params.sort, order: params.order };
  return folderId === null
    ? request(() => client.api.GET('/api/v1/folders/root/children', { params: { query } }))
    : request(() => client.api.GET('/api/v1/folders/{folderId}/children', { params: { path: { folderId }, query } }));
}

export function createFolder(client: ApiClient, name: string, parentId: string | null): Promise<FolderDto> {
  return request(() =>
    client.api.POST('/api/v1/folders', { body: parentId === null ? { name } : { name, parentId } }),
  );
}

export interface FolderPatch {
  name?: string;
  /** `null` moves the folder to the drive root; an omitted field leaves it where it is. */
  parentId?: string | null;
}

export function updateFolder(client: ApiClient, folderId: string, patch: FolderPatch): Promise<FolderDto> {
  return request(() => client.api.PATCH('/api/v1/folders/{folderId}', { params: { path: { folderId } }, body: patch }));
}

export function deleteFolder(client: ApiClient, folderId: string): Promise<void> {
  return requestNoContent(() => client.api.DELETE('/api/v1/folders/{folderId}', { params: { path: { folderId } } }));
}

export interface FilePatch {
  displayName?: string;
  /** `null` moves the file to the drive root; an omitted field leaves it where it is. */
  folderId?: string | null;
}

export function updateFile(client: ApiClient, fileId: string, patch: FilePatch): Promise<FileDto> {
  return request(() => client.api.PATCH('/api/v1/files/{fileId}', { params: { path: { fileId } }, body: patch }));
}

export function deleteFile(client: ApiClient, fileId: string): Promise<void> {
  return requestNoContent(() => client.api.DELETE('/api/v1/files/{fileId}', { params: { path: { fileId } } }));
}

/** Asks the API to authorise the download and to issue a short-lived URL for the file's content. */
export function getDownload(client: ApiClient, fileId: string): Promise<DownloadInfo> {
  return request(() => client.api.GET('/api/v1/files/{fileId}/download', { params: { path: { fileId } } }));
}
