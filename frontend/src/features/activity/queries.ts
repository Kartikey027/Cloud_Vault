import { useInfiniteQuery } from '@tanstack/react-query';
import { useAuth } from '../auth/authContext';
import { listActivity } from './activityApi';

export const ACTIVITY_QUERY_KEY = 'activity';
export const ACTIVITY_PAGE_SIZE = 50;

export function useActivity() {
  const { client } = useAuth();
  return useInfiniteQuery({
    queryKey: [ACTIVITY_QUERY_KEY],
    queryFn: ({ pageParam }) => listActivity(client, { limit: ACTIVITY_PAGE_SIZE, cursor: pageParam }),
    initialPageParam: null as string | null,
    getNextPageParam: (lastPage) => lastPage.nextCursor,
  });
}
