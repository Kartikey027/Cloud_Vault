import { useInfiniteQuery, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useAuth } from '../auth/authContext';
import type { SortField, SortOrder } from '../drive/driveApi';
import { startDownload } from '../drive/download';
import { LISTING_PAGE_SIZE } from '../drive/queries';
import {
  createShare,
  getLinkDownload,
  listLinkChildren,
  listOwnShares,
  resolveLink,
  revokeShare,
  type NewShare,
  type ShareResourceType,
} from './shareApi';

export const SHARE_QUERY_KEY = 'shares';

export function ownSharesKey(resourceType: ShareResourceType, resourceId: string) {
  return [SHARE_QUERY_KEY, 'own', resourceType, resourceId] as const;
}

/** The shares the signed-in user created for one item. */
export function useOwnShares(resourceType: ShareResourceType, resourceId: string) {
  const { client } = useAuth();
  return useQuery({
    queryKey: ownSharesKey(resourceType, resourceId),
    queryFn: () => listOwnShares(client, resourceType, resourceId),
  });
}

export function useCreateShare(resourceType: ShareResourceType, resourceId: string) {
  const { client } = useAuth();
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (input: Omit<NewShare, 'resourceType' | 'resourceId'>) =>
      createShare(client, { ...input, resourceType, resourceId }),
    // The list is read again instead of being patched: the server decides what a share looks like.
    onSuccess: () => queryClient.invalidateQueries({ queryKey: ownSharesKey(resourceType, resourceId) }),
  });
}

export function useRevokeShare(resourceType: ShareResourceType, resourceId: string) {
  const { client } = useAuth();
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (shareId: string) => revokeShare(client, shareId),
    onSuccess: () => queryClient.invalidateQueries({ queryKey: ownSharesKey(resourceType, resourceId) }),
  });
}

/** The query key of everything the app knows about one link. */
export function linkKey(token: string) {
  return ['link', token] as const;
}

/**
 * What a link points at. A link that is dead — unknown, revoked, expired, or to an item that was
 * deleted — is a final answer, not something to ask again, so a failed request is not retried.
 */
export function useLinkResource(token: string) {
  const { client } = useAuth();
  return useQuery({
    queryKey: linkKey(token),
    queryFn: () => resolveLink(client, token),
    retry: false,
  });
}

export function useLinkChildren(token: string, sort: SortField, order: SortOrder) {
  const { client } = useAuth();
  return useInfiniteQuery({
    queryKey: [...linkKey(token), 'children', sort, order],
    queryFn: ({ pageParam }) =>
      listLinkChildren(client, token, { limit: LISTING_PAGE_SIZE, cursor: pageParam, sort, order }),
    initialPageParam: null as string | null,
    getNextPageParam: (lastPage) => lastPage.nextCursor,
    retry: false,
  });
}

/** Downloads a file reached through a link: the linked file itself (`null`) or one inside it. */
export function useLinkDownload(token: string) {
  const { client } = useAuth();
  return useMutation({
    mutationFn: async (fileId: string | null) => {
      const download = await getLinkDownload(client, token, fileId);
      startDownload(download.url, download.fileName);
      return download;
    },
  });
}
