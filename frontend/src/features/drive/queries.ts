import { useCallback } from 'react';
import { useInfiniteQuery, useMutation, useQueryClient } from '@tanstack/react-query';
import { useAuth } from '../auth/authContext';
import {
  createFolder,
  deleteFile,
  deleteFolder,
  getDownload,
  listFolder,
  updateFile,
  updateFolder,
  type SortField,
  type SortOrder,
} from './driveApi';
import { startDownload } from './download';
import type { DriveEntry, FileEntry } from './entries';

/** Every listing of a folder's children, of the main view and of the tree, starts with this key. */
export const FOLDER_QUERY_KEY = 'folder';
export const LISTING_PAGE_SIZE = 50;

export function folderKey(folderId: string | null, sort: SortField, order: SortOrder) {
  return [FOLDER_QUERY_KEY, folderId ?? 'root', sort, order] as const;
}

/** The pages of a folder's children that have been loaded, oldest first, and the cursor of the next. */
export function useFolderPages(folderId: string | null, sort: SortField, order: SortOrder, enabled = true) {
  const { client } = useAuth();
  return useInfiniteQuery({
    queryKey: folderKey(folderId, sort, order),
    queryFn: ({ pageParam }) =>
      listFolder(client, folderId, { limit: LISTING_PAGE_SIZE, cursor: pageParam, sort, order }),
    initialPageParam: null as string | null,
    getNextPageParam: (lastPage) => lastPage.nextCursor,
    enabled,
  });
}

/** After anything changes on the server, the listings are read again instead of being patched. */
function useFolderInvalidation(): () => Promise<void> {
  const queryClient = useQueryClient();
  return useCallback(
    () => queryClient.invalidateQueries({ queryKey: [FOLDER_QUERY_KEY] }),
    [queryClient],
  );
}

export function useCreateFolder() {
  const { client } = useAuth();
  const invalidate = useFolderInvalidation();
  return useMutation({
    mutationFn: (input: { name: string; parentId: string | null }) =>
      createFolder(client, input.name, input.parentId),
    onSuccess: () => invalidate(),
  });
}

export interface ItemPatch {
  name?: string;
  /** The folder the item goes to: `null` is the drive root. */
  parentId?: string | null;
}

export function useUpdateItem() {
  const { client } = useAuth();
  const invalidate = useFolderInvalidation();
  return useMutation({
    mutationFn: async ({ entry, patch }: { entry: DriveEntry; patch: ItemPatch }) => {
      if (entry.kind === 'folder') {
        await updateFolder(client, entry.id, { name: patch.name, parentId: patch.parentId });
      } else {
        await updateFile(client, entry.id, { displayName: patch.name, folderId: patch.parentId });
      }
    },
    onSuccess: () => invalidate(),
  });
}

export function useDeleteItem() {
  const { client } = useAuth();
  const invalidate = useFolderInvalidation();
  return useMutation({
    mutationFn: async (entry: DriveEntry) => {
      if (entry.kind === 'folder') {
        await deleteFolder(client, entry.id);
      } else {
        await deleteFile(client, entry.id);
      }
    },
    onSuccess: () => invalidate(),
  });
}

export function useDownloadFile() {
  const { client } = useAuth();
  return useMutation({
    mutationFn: async (entry: FileEntry) => {
      const download = await getDownload(client, entry.id);
      startDownload(download.url, download.fileName);
      return download;
    },
  });
}
