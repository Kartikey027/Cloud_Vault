import { describe, expect, it, vi } from 'vitest';
import { createApiClient } from './client';

const BASE_URL = 'http://api.test';

type Fetch = (request: Request) => Promise<Response>;

const PROFILE = {
  id: '11111111-1111-4111-8111-111111111111',
  email: 'ada@example.com',
  displayName: 'Ada Lovelace',
  status: 'ACTIVE',
  createdAt: '2026-01-01T00:00:00Z',
  quota: { quotaBytes: 1000, usedBytes: 100, reservedBytes: 0, availableBytes: 900 },
};

function authResponse(accessToken: string): Response {
  return json({
    accessToken,
    tokenType: 'Bearer',
    expiresIn: 900,
    user: { id: PROFILE.id, email: PROFILE.email, displayName: PROFILE.displayName },
  });
}

function json(body: unknown): Response {
  return new Response(JSON.stringify(body), { status: 200, headers: { 'Content-Type': 'application/json' } });
}

function problem(status: number, code: string): Response {
  return new Response(
    JSON.stringify({
      type: `urn:cloudvault:error:${code}`,
      title: 'Unauthorized',
      status,
      detail: 'Authentication is required to access this resource.',
      instance: '/api/v1/me',
      code,
      requestId: 'req-1',
      timestamp: '2026-01-01T00:00:00Z',
    }),
    { status, headers: { 'Content-Type': 'application/problem+json' } },
  );
}

function pathOf(request: Request): string {
  return new URL(request.url).pathname;
}

function firstRequest(mock: ReturnType<typeof vi.fn<Fetch>>): Request {
  const request = mock.mock.calls[0]?.[0];
  if (!request) {
    throw new Error('The client made no request.');
  }
  return request;
}

describe('createApiClient', () => {
  it('sends the access token with API requests', async () => {
    const fetchMock = vi.fn<Fetch>(async (_request: Request) => json(PROFILE));
    const client = createApiClient({ baseUrl: BASE_URL, fetch: fetchMock });
    client.session.setAccessToken('access-1');

    const { data, error } = await client.api.GET('/api/v1/me');

    expect(error).toBeUndefined();
    expect(data).toEqual(PROFILE);
    expect(firstRequest(fetchMock).headers.get('Authorization')).toBe('Bearer access-1');
  });

  it('sends no Authorization header without a session', async () => {
    const fetchMock = vi.fn<Fetch>(async (_request: Request) => problem(401, 'unauthorized'));
    const client = createApiClient({ baseUrl: BASE_URL, fetch: fetchMock });
    const onExpired = vi.fn<() => void>();
    client.session.onExpired(onExpired);

    const { response } = await client.api.GET('/api/v1/me');

    expect(response.status).toBe(401);
    expect(fetchMock).toHaveBeenCalledTimes(1);
    expect(firstRequest(fetchMock).headers.has('Authorization')).toBe(false);
    // There was no session to expire, so the 401 is simply the answer.
    expect(onExpired).not.toHaveBeenCalled();
  });

  it('renews the token once and retries every request that was rejected with it', async () => {
    const fetchMock = vi.fn<Fetch>(async (request: Request) => {
      if (pathOf(request) === '/api/v1/auth/refresh') {
        return authResponse('renewed');
      }
      return request.headers.get('Authorization') === 'Bearer expired'
        ? problem(401, 'unauthorized')
        : json(PROFILE);
    });
    const client = createApiClient({ baseUrl: BASE_URL, fetch: fetchMock });
    client.session.setAccessToken('expired');
    const onExpired = vi.fn<() => void>();
    client.session.onExpired(onExpired);

    const [first, second] = await Promise.all([client.api.GET('/api/v1/me'), client.api.GET('/api/v1/me')]);

    expect(first.data).toEqual(PROFILE);
    expect(second.data).toEqual(PROFILE);
    expect(client.session.getAccessToken()).toBe('renewed');
    expect(fetchMock.mock.calls.filter(([request]) => pathOf(request) === '/api/v1/auth/refresh')).toHaveLength(1);
    expect(onExpired).not.toHaveBeenCalled();
  });

  it('retries with the same body and the new token', async () => {
    const bodies: string[] = [];
    const fetchMock = vi.fn<Fetch>(async (request: Request) => {
      if (pathOf(request) === '/api/v1/auth/refresh') {
        return authResponse('renewed');
      }
      bodies.push(await request.clone().text());
      return request.headers.get('Authorization') === 'Bearer renewed'
        ? json({ id: '22222222-2222-4222-8222-222222222222', parentId: null, name: 'Reports', createdAt: '', updatedAt: '' })
        : problem(401, 'unauthorized');
    });
    const client = createApiClient({ baseUrl: BASE_URL, fetch: fetchMock });
    client.session.setAccessToken('expired');

    const { data, error } = await client.api.POST('/api/v1/folders', { body: { name: 'Reports' } });

    expect(error).toBeUndefined();
    expect(data?.name).toBe('Reports');
    expect(bodies).toEqual(['{"name":"Reports"}', '{"name":"Reports"}']);
  });

  it('reports an expired session when the refresh cookie is rejected', async () => {
    const fetchMock = vi.fn<Fetch>(async (request: Request) =>
      pathOf(request) === '/api/v1/auth/refresh' ? problem(401, 'auth.refresh_invalid') : problem(401, 'unauthorized'),
    );
    const client = createApiClient({ baseUrl: BASE_URL, fetch: fetchMock });
    client.session.setAccessToken('expired');
    const onExpired = vi.fn<() => void>();
    const unsubscribe = client.session.onExpired(onExpired);

    const { response, error } = await client.api.GET('/api/v1/me');

    expect(response.status).toBe(401);
    expect(error).toMatchObject({ code: 'unauthorized' });
    expect(client.session.getAccessToken()).toBeNull();
    expect(onExpired).toHaveBeenCalledTimes(1);

    // A listener that has unsubscribed is not called again.
    unsubscribe();
    client.session.setAccessToken('expired');
    await client.api.GET('/api/v1/me');
    expect(onExpired).toHaveBeenCalledTimes(1);
  });

  it('returns the original 401 when the refresh could not reach the server', async () => {
    const fetchMock = vi.fn<Fetch>(async (request: Request) => {
      if (pathOf(request) === '/api/v1/auth/refresh') {
        throw new TypeError('Failed to fetch');
      }
      return problem(401, 'unauthorized');
    });
    const client = createApiClient({ baseUrl: BASE_URL, fetch: fetchMock });
    client.session.setAccessToken('expired');
    const onExpired = vi.fn<() => void>();
    client.session.onExpired(onExpired);

    const { response } = await client.api.GET('/api/v1/me');

    expect(response.status).toBe(401);
    expect(onExpired).not.toHaveBeenCalled();
    expect(client.session.getAccessToken()).toBe('expired');
  });
});

describe('refresh', () => {
  it('stores the access token the refresh cookie was exchanged for', async () => {
    const fetchMock = vi.fn<Fetch>(async (_request: Request) => authResponse('access-9'));
    const client = createApiClient({ baseUrl: BASE_URL, fetch: fetchMock });

    await expect(client.refresh()).resolves.toBe(true);

    expect(client.session.getAccessToken()).toBe('access-9');
    expect(firstRequest(fetchMock).method).toBe('POST');
    expect(pathOf(firstRequest(fetchMock))).toBe('/api/v1/auth/refresh');
  });

  it('clears the token when there is no valid session', async () => {
    const fetchMock = vi.fn<Fetch>(async (_request: Request) => problem(401, 'auth.refresh_missing'));
    const client = createApiClient({ baseUrl: BASE_URL, fetch: fetchMock });
    client.session.setAccessToken('access-1');

    await expect(client.refresh()).resolves.toBe(false);

    expect(client.session.getAccessToken()).toBeNull();
  });

  it('holds the cross-tab lock while it refreshes', async () => {
    const events: string[] = [];
    const locks = {
      request: vi.fn<(name: string, operation: (lock: null) => Promise<unknown>) => Promise<unknown>>(
        (name, operation) => {
          events.push(`lock ${name}`);
          return operation(null).finally(() => events.push('unlock'));
        },
      ),
    };
    Object.defineProperty(navigator, 'locks', { configurable: true, value: locks });
    const fetchMock = vi.fn<Fetch>(async (_request: Request) => {
      events.push('request');
      return authResponse('access-9');
    });
    const client = createApiClient({ baseUrl: BASE_URL, fetch: fetchMock });

    try {
      await expect(client.refresh()).resolves.toBe(true);
    } finally {
      Reflect.deleteProperty(navigator, 'locks');
    }

    expect(events).toEqual(['lock cloudvault.refresh', 'request', 'unlock']);
  });

  it('rejects when the server could not be reached', async () => {
    const fetchMock = vi.fn<Fetch>(async (_request: Request) => {
      throw new TypeError('Failed to fetch');
    });
    const client = createApiClient({ baseUrl: BASE_URL, fetch: fetchMock });

    await expect(client.refresh()).rejects.toBeInstanceOf(TypeError);
  });
});
