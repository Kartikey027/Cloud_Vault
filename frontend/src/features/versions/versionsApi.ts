import type { ApiClient, PageParams } from '../../api/client';
import { request } from '../../api/client';
import type { components } from '../../api/schema';
import type { FileDto } from '../drive/driveApi';

export type FileVersion = components['schemas']['FileVersionDto'];
export type VersionPage = components['schemas']['VersionPageResponse'];

/** The versions of a file, newest first. The owner and anybody the file is shared with may read them. */
export function listVersions(client: ApiClient, fileId: string, params: PageParams): Promise<VersionPage> {
  return request(() =>
    client.api.GET('/api/v1/files/{fileId}/versions', {
      params: { path: { fileId }, query: { limit: params.limit, cursor: params.cursor ?? undefined } },
    }),
  );
}

/**
 * Makes an earlier version the current one. Only the owner may do this, and nothing is copied:
 * the file points at the earlier version again, so the current version number can move backwards.
 */
export function restoreVersion(client: ApiClient, fileId: string, versionId: string): Promise<FileDto> {
  return request(() =>
    client.api.POST('/api/v1/files/{fileId}/versions/{versionId}/restore', {
      params: { path: { fileId, versionId } },
    }),
  );
}
