import { useInfiniteQuery, useMutation, useQueryClient } from '@tanstack/react-query';
import { useAuth } from '../auth/authContext';
import { FOLDER_QUERY_KEY } from '../drive/queries';
import { listVersions, restoreVersion } from './versionsApi';

export const VERSIONS_QUERY_KEY = 'versions';
export const VERSIONS_PAGE_SIZE = 50;

export function versionsKey(fileId: string) {
  return [VERSIONS_QUERY_KEY, fileId] as const;
}

export function useVersions(fileId: string) {
  const { client } = useAuth();
  return useInfiniteQuery({
    queryKey: versionsKey(fileId),
    queryFn: ({ pageParam }) => listVersions(client, fileId, { limit: VERSIONS_PAGE_SIZE, cursor: pageParam }),
    initialPageParam: null as string | null,
    getNextPageParam: (lastPage) => lastPage.nextCursor,
  });
}

export function useRestoreVersion(fileId: string) {
  const { client } = useAuth();
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (versionId: string) => restoreVersion(client, fileId, versionId),
    // Which version is current, and what the folder shows, are read again from the server.
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: versionsKey(fileId) });
      void queryClient.invalidateQueries({ queryKey: [FOLDER_QUERY_KEY] });
    },
  });
}
