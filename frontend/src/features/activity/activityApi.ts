import type { ApiClient, PageParams } from '../../api/client';
import { request } from '../../api/client';
import type { components } from '../../api/schema';

export type ActivityEvent = components['schemas']['ActivityDto'];
export type ActivityPageDto = components['schemas']['ActivityPage'];

/** What has happened in the caller's own account, newest first. */
export function listActivity(client: ApiClient, params: PageParams): Promise<ActivityPageDto> {
  return request(() =>
    client.api.GET('/api/v1/activity', {
      params: { query: { limit: params.limit, cursor: params.cursor ?? undefined } },
    }),
  );
}
