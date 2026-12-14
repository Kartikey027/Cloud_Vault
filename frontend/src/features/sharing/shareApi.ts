import type { ApiClient } from '../../api/client';
import { request, requestNoContent } from '../../api/client';
import type { components } from '../../api/schema';
import type { DownloadInfo, FolderPage, ListingParams } from '../drive/driveApi';

export type ShareDto = components['schemas']['ShareDto'];
export type CreatedShare = components['schemas']['CreateShareResponse'];
export type SharedResource = components['schemas']['SharedResourceDto'];

/** What a share points at. The API takes these two values and no others. */
export type ShareResourceType = 'FILE' | 'FOLDER';
/** What a share lets the recipient do. Both levels are read-only; there is no level that allows a change. */
export type SharePermission = 'VIEW' | 'DOWNLOAD';

export function isSharePermission(value: unknown): value is SharePermission {
  return value === 'VIEW' || value === 'DOWNLOAD';
}

export interface NewShare {
  resourceType: ShareResourceType;
  resourceId: string;
  /** The recipient's address, or `null` for a link that anybody can use. */
  recipientEmail: string | null;
  permission: SharePermission;
  /** When the share ends, or `null` to leave it to the server's default for the kind of share. */
  expiresAt: string | null;
}

/** The address of the page that opens a link share. The token is the only thing that opens it. */
export function shareLinkPath(token: string): string {
  return `/s/${token}`;
}

export function shareLinkUrl(token: string): string {
  const origin = globalThis.location?.origin ?? '';
  return `${origin}${shareLinkPath(token)}`;
}

export function createShare(client: ApiClient, input: NewShare): Promise<CreatedShare> {
  return request(() =>
    client.api.POST('/api/v1/shares', {
      body: {
        resourceType: input.resourceType,
        resourceId: input.resourceId,
        permission: input.permission,
        ...(input.recipientEmail === null ? {} : { recipientEmail: input.recipientEmail }),
        ...(input.expiresAt === null ? {} : { expiresAt: input.expiresAt }),
      },
    }),
  );
}

/** Every share the caller created for one item, newest first: active, expired and revoked ones. */
export function listOwnShares(
  client: ApiClient,
  resourceType: ShareResourceType,
  resourceId: string,
): Promise<ShareDto[]> {
  return request(() => client.api.GET('/api/v1/shares', { params: { query: { resourceType, resourceId } } }));
}

/** Ends a share. Revoking one that has already ended is not an error. */
export function revokeShare(client: ApiClient, shareId: string): Promise<void> {
  return requestNoContent(() => client.api.DELETE('/api/v1/shares/{shareId}', { params: { path: { shareId } } }));
}

/**
 * The endpoints of a link share need no account: they are called with `client.auth`, the client
 * that never attaches an access token, so a link token is never sent as a credential.
 */
export function resolveLink(client: ApiClient, token: string): Promise<SharedResource> {
  return request(() => client.auth.GET('/api/v1/shares/{token}', { params: { path: { token } } }));
}

/** Lists the folder a link points at. Only a folder link has children. */
export function listLinkChildren(client: ApiClient, token: string, params: ListingParams): Promise<FolderPage> {
  const query = { limit: params.limit, cursor: params.cursor ?? undefined, sort: params.sort, order: params.order };
  return request(() => client.auth.GET('/api/v1/shares/{token}/children', { params: { path: { token }, query } }));
}

/**
 * Asks for a short-lived URL for a file reached through a link: the linked file itself
 * (`fileId` is `null`) or a file inside the linked folder.
 */
export function getLinkDownload(client: ApiClient, token: string, fileId: string | null): Promise<DownloadInfo> {
  return fileId === null
    ? request(() => client.auth.GET('/api/v1/shares/{token}/download', { params: { path: { token } } }))
    : request(() =>
        client.auth.GET('/api/v1/shares/{token}/files/{fileId}/download', {
          params: { path: { token, fileId } },
        }),
      );
}
