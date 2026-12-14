import createClient, { type Client, type Middleware } from 'openapi-fetch';
import type { paths } from './schema';
import { asApiError, toApiError } from './problem';

export interface ApiClientOptions {
  /** Root URL of the API. Empty (the default) means the origin the app is served from. */
  baseUrl?: string;
  /** The `fetch` to use. Tests replace it; the app uses the global one. */
  fetch?: ClientOptionsFetch;
}

type ClientOptionsFetch = NonNullable<Parameters<typeof createClient>[0]>['fetch'];

/** The access token of the signed-in session. It lives in memory only and is gone when the tab closes. */
export interface Session {
  getAccessToken(): string | null;
  setAccessToken(token: string): void;
  clear(): void;
  /** Registers a listener that is called when the refresh cookie was rejected. Returns the unsubscribe. */
  onExpired(listener: () => void): () => void;
}

export interface ApiClient {
  /** Typed client for the endpoints that need no access token: register, sign in, refresh and sign out. */
  readonly auth: Client<paths>;
  /** Typed client for the endpoints that need an access token. It renews the token when one expires. */
  readonly api: Client<paths>;
  readonly session: Session;
  /**
   * Exchanges the refresh cookie for a new access token. Resolves to `false` when there is no
   * valid session; rejects when the server could not be reached.
   */
  refresh(): Promise<boolean>;
}

/** The lock that makes the tabs of this origin take turns when they refresh. */
const REFRESH_LOCK = 'cloudvault.refresh';

/**
 * Runs a refresh while holding a lock shared by every tab of the origin. The tabs share the refresh
 * cookie, and the API revokes the whole session when a refresh token is presented twice, so two
 * tabs must not refresh at the same moment. Browsers without the Web Locks API refresh directly;
 * one tab is still safe because its own refreshes are merged.
 */
async function withRefreshLock(operation: () => Promise<boolean>): Promise<boolean> {
  const locks = typeof navigator === 'undefined' ? undefined : navigator.locks;
  // `request` is typed as resolving to what the callback returns, and that is a promise here.
  return locks ? locks.request(REFRESH_LOCK, operation) : operation();
}

export interface ApiResult<T> {
  data?: T;
  error?: unknown;
  response: Response;
}

/** Runs an API call and returns its result, or throws a network `ApiError` when it never reached the server. */
export async function call<T>(operation: () => Promise<ApiResult<T>>): Promise<ApiResult<T>> {
  try {
    return await operation();
  } catch (error) {
    throw asApiError(error);
  }
}

/**
 * Runs an API call that answers with a body and returns it, or throws the `ApiError` for the
 * failure. Any 2xx status is a success, whatever status the OpenAPI document names.
 */
export async function request<T>(operation: () => Promise<ApiResult<T>>): Promise<T> {
  const result = await call(operation);
  if (!result.response.ok || result.data === undefined) {
    throw toApiError(result.response, result.error);
  }
  return result.data;
}

export function createApiClient(options: ApiClientOptions = {}): ApiClient {
  const { baseUrl = '', fetch: fetchImpl = globalThis.fetch } = options;
  const expiredListeners = new Set<() => void>();
  let accessToken: string | null = null;
  let refreshInFlight: Promise<boolean> | null = null;

  const session: Session = {
    getAccessToken: () => accessToken,
    setAccessToken(token) {
      accessToken = token;
    },
    clear() {
      accessToken = null;
    },
    onExpired(listener) {
      expiredListeners.add(listener);
      return () => {
        expiredListeners.delete(listener);
      };
    },
  };

  const clientOptions = { baseUrl, fetch: fetchImpl, credentials: 'include' as const };
  const auth = createClient<paths>(clientOptions);
  const api = createClient<paths>(clientOptions);

  function refresh(): Promise<boolean> {
    // A burst of requests that all see the expired token must rotate the refresh cookie only once.
    refreshInFlight ??= withRefreshLock(async () => {
      const { data, response } = await auth.POST('/api/v1/auth/refresh');
      if (response.ok && data) {
        session.setAccessToken(data.accessToken);
        return true;
      }
      session.clear();
      return false;
    }).finally(() => {
      refreshInFlight = null;
    });
    return refreshInFlight;
  }

  // The first attempt consumes the request body, so a retry needs a copy taken beforehand.
  const retryable = new WeakMap<Request, Request>();

  const renew: Middleware = {
    onRequest({ request: outgoing }) {
      const token = session.getAccessToken();
      if (token) {
        outgoing.headers.set('Authorization', `Bearer ${token}`);
      }
      retryable.set(outgoing, outgoing.clone());
      return outgoing;
    },
    async onResponse({ request: sent, response }) {
      const retry = retryable.get(sent);
      retryable.delete(sent);
      // Without a token there was no session to expire, so the 401 is the answer to the request.
      if (response.status !== 401 || !retry || !session.getAccessToken()) {
        return response;
      }
      let renewed: boolean;
      try {
        renewed = await refresh();
      } catch {
        // The server could not be reached; the caller sees the original 401.
        return response;
      }
      if (!renewed) {
        for (const listener of expiredListeners) {
          listener();
        }
        return response;
      }
      const token = session.getAccessToken();
      if (token) {
        retry.headers.set('Authorization', `Bearer ${token}`);
      }
      return fetchImpl(retry);
    },
  };
  api.use(renew);

  return { auth, api, session, refresh };
}
