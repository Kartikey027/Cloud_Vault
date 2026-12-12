/**
 * An in-memory stand-in for the authentication endpoints of the API. Tests run the real client,
 * the real session handling and the real pages against it, so only the network is replaced.
 */

export interface SeedUser {
  email: string;
  password: string;
  displayName?: string;
}

export interface RecordedRequest {
  method: string;
  path: string;
  authorization: string | null;
}

export interface FakeApi {
  fetch: (input: Request) => Promise<Response>;
  /** Every request the client made, in order. */
  requests: RecordedRequest[];
  /** Signs in outside the app, which leaves a valid refresh cookie behind. */
  signIn(email: string, password: string): Promise<void>;
  /** Invalidates every access token issued so far, as if they had expired. */
  expireAccessTokens(): void;
  /** Removes the refresh cookie, as a sign-out in another tab would. */
  dropRefreshCookie(): void;
  /** Makes every request fail the way `fetch` fails when the server cannot be reached. */
  setOffline(offline: boolean): void;
}

interface StoredUser {
  id: string;
  email: string;
  password: string;
  displayName: string | null;
  createdAt: string;
}

const BASE_URL = 'http://api.test';
const REQUEST_ID = 'req-fake';
const QUOTA = {
  quotaBytes: 10_000_000_000,
  usedBytes: 1_200_000_000,
  reservedBytes: 0,
  availableBytes: 8_800_000_000,
};
const TITLES: Readonly<Record<number, string>> = {
  400: 'Bad Request',
  401: 'Unauthorized',
  403: 'Forbidden',
  404: 'Not Found',
  409: 'Conflict',
};

function problem(status: number, code: string, detail: string, path: string, errors?: unknown[]): Response {
  return new Response(
    JSON.stringify({
      type: `urn:cloudvault:error:${code}`,
      title: TITLES[status] ?? 'Error',
      status,
      detail,
      instance: path,
      code,
      requestId: REQUEST_ID,
      timestamp: '2026-01-01T00:00:00Z',
      ...(errors ? { errors } : {}),
    }),
    { status, headers: { 'Content-Type': 'application/problem+json', 'X-Request-Id': REQUEST_ID } },
  );
}

function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json', 'X-Request-Id': REQUEST_ID },
  });
}

export function createFakeApi(seed: readonly SeedUser[] = []): FakeApi {
  const users = new Map<string, StoredUser>();
  const tokenOwners = new Map<string, string>();
  const requests: RecordedRequest[] = [];
  let refreshOwner: string | null = null;
  let issued = 0;
  let offline = false;

  for (const user of seed) {
    store({ email: user.email, password: user.password, displayName: user.displayName ?? null });
  }

  function store(input: { email: string; password: string; displayName: string | null }): StoredUser {
    const email = input.email.trim().toLowerCase();
    const user: StoredUser = {
      id: `00000000-0000-4000-8000-${String(users.size + 1).padStart(12, '0')}`,
      email,
      password: input.password,
      displayName: input.displayName,
      createdAt: '2026-01-01T00:00:00Z',
    };
    users.set(email, user);
    return user;
  }

  function issueAccessToken(email: string): string {
    issued += 1;
    const token = `access-${issued}`;
    tokenOwners.set(token, email);
    return token;
  }

  function authResponse(user: StoredUser): Response {
    return json({
      accessToken: issueAccessToken(user.email),
      tokenType: 'Bearer',
      expiresIn: 900,
      user: { id: user.id, email: user.email, displayName: user.displayName },
    });
  }

  function profile(user: StoredUser, status = 200): Response {
    return json({
      id: user.id,
      email: user.email,
      displayName: user.displayName,
      status: 'ACTIVE',
      createdAt: user.createdAt,
      quota: QUOTA,
    }, status);
  }

  function register(body: Record<string, unknown>, path: string): Response {
    const email = typeof body.email === 'string' ? body.email.trim().toLowerCase() : '';
    const password = typeof body.password === 'string' ? body.password : '';
    const displayName = typeof body.displayName === 'string' ? body.displayName.trim() || null : null;
    const errors: { field: string; message: string }[] = [];
    if (!email) {
      errors.push({ field: 'email', message: 'must not be blank' });
    }
    if (password.length < 12) {
      errors.push({ field: 'password', message: 'Password must be at least 12 characters long.' });
    } else if (new TextEncoder().encode(password).length > 72) {
      errors.push({ field: 'password', message: 'Password must not exceed 72 bytes when encoded as UTF-8.' });
    }
    if (errors.length > 0) {
      return problem(400, 'validation_error', 'Request validation failed.', path, errors);
    }
    if (users.has(email)) {
      return problem(409, 'auth.email_taken', 'An account with this email already exists.', path);
    }
    return profile(store({ email, password, displayName }), 201);
  }

  function login(body: Record<string, unknown>, path: string): Response {
    const email = typeof body.email === 'string' ? body.email.trim().toLowerCase() : '';
    const password = typeof body.password === 'string' ? body.password : '';
    const user = users.get(email);
    if (!user || user.password !== password) {
      return problem(401, 'auth.invalid_credentials', 'Invalid email or password.', path);
    }
    refreshOwner = user.email;
    return authResponse(user);
  }

  function refresh(path: string): Response {
    const user = refreshOwner ? users.get(refreshOwner) : undefined;
    if (!user) {
      return problem(401, 'auth.refresh_missing', 'The refresh token is missing.', path);
    }
    return authResponse(user);
  }

  function me(authorization: string | null, path: string): Response {
    const token = authorization?.startsWith('Bearer ') ? authorization.slice('Bearer '.length) : '';
    const email = tokenOwners.get(token);
    const user = email ? users.get(email) : undefined;
    if (!user) {
      return problem(401, 'unauthorized', 'Authentication is required to access this resource.', path);
    }
    return profile(user);
  }

  async function fetch(input: Request): Promise<Response> {
    if (offline) {
      throw new TypeError('Failed to fetch');
    }
    const path = new URL(input.url).pathname;
    const method = input.method.toUpperCase();
    const authorization = input.headers.get('Authorization');
    requests.push({ method, path, authorization });

    if (method === 'POST' && path === '/api/v1/auth/register') {
      return register(await readJson(input), path);
    }
    if (method === 'POST' && path === '/api/v1/auth/login') {
      return login(await readJson(input), path);
    }
    if (method === 'POST' && path === '/api/v1/auth/refresh') {
      return refresh(path);
    }
    if (method === 'POST' && path === '/api/v1/auth/logout') {
      refreshOwner = null;
      return new Response(null, { status: 204, headers: { 'X-Request-Id': REQUEST_ID } });
    }
    if (method === 'GET' && path === '/api/v1/me') {
      return me(authorization, path);
    }
    return problem(404, 'not_found', 'The requested resource does not exist.', path);
  }

  return {
    fetch,
    requests,
    async signIn(email, password) {
      const response = await fetch(
        new Request(`${BASE_URL}/api/v1/auth/login`, {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ email, password }),
        }),
      );
      if (!response.ok) {
        throw new Error(`The fake API rejected the sign-in (${response.status}).`);
      }
    },
    expireAccessTokens() {
      tokenOwners.clear();
    },
    dropRefreshCookie() {
      refreshOwner = null;
    },
    setOffline(value) {
      offline = value;
    },
  };
}

async function readJson(input: Request): Promise<Record<string, unknown>> {
  const text = await input.text();
  if (!text) {
    return {};
  }
  const parsed: unknown = JSON.parse(text);
  return typeof parsed === 'object' && parsed !== null ? { ...parsed } : {};
}
