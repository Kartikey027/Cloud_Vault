import createClient, { type Client, type Middleware } from 'openapi-fetch';
import type { paths } from './schema';
import { asApiError, toApiError } from './problem';

export interface ApiClientOptions {
  /** Root URL of the API. Empty (the default) means the origin the app is served from. */
  baseUrl?: string;
  /** The `fetch` to use. Tests replace it; the app uses the global one. */
  fetch?: ClientOptionsFetch;
  /** The `XMLHttpRequest` constructor to use for `send`. Tests replace it; the app uses the browser's. */
  createXhr?: () => XhrLike;
}

type XhrEvent = 'load' | 'error' | 'abort';

/** What `send` needs from an `XMLHttpRequest`. */
export interface XhrLike {
  readonly upload: {
    addEventListener(type: 'progress', listener: (event: ProgressEvent) => void): void;
    removeEventListener(type: 'progress', listener: (event: ProgressEvent) => void): void;
  };
  readonly status: number;
  readonly statusText: string;
  readonly responseText: string;
  open(method: string, url: string): void;
  setRequestHeader(name: string, value: string): void;
  getAllResponseHeaders(): string;
  addEventListener(type: XhrEvent, listener: () => void): void;
  removeEventListener(type: XhrEvent, listener: () => void): void;
  send(body: Blob): void;
  abort(): void;
}

export interface ProgressRequest {
  /** An absolute URL, or a path that is resolved against the client's `baseUrl`. */
  url: string;
  method?: string;
  headers?: Readonly<Record<string, string>>;
  body: Blob;
  signal?: AbortSignal;
  /** Called with the number of bytes of the body that have been sent. */
  onProgress?: (loaded: number) => void;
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
  /**
   * Sends a body with `XMLHttpRequest` and reports how much of it has been sent, which `fetch`
   * cannot do. It carries no credentials: the caller adds the access token where one is needed.
   * It resolves with the response, whatever its status, and rejects the way `fetch` does when the
   * request never reached the server or was aborted.
   */
  send(request: ProgressRequest): Promise<Response>;
  /**
   * `send` for an endpoint that needs the access token: the token is added, and when the server
   * answers 401 it is renewed once and the body is sent again.
   */
  sendAuthorized(request: ProgressRequest): Promise<Response>;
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

/** One page of a keyset-paginated listing: how many rows, and where the page continues. */
export interface PageParams {
  limit: number;
  cursor?: string | null;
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

/** Runs an API call that answers with no content: resolves when it succeeded, throws the `ApiError` otherwise. */
export async function requestNoContent(operation: () => Promise<ApiResult<unknown>>): Promise<void> {
  const result = await call(operation);
  if (!result.response.ok) {
    throw toApiError(result.response, result.error);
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
  const { baseUrl = '', fetch: fetchImpl = globalThis.fetch, createXhr = () => new XMLHttpRequest() } = options;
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
        notifyExpired();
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

  function notifyExpired() {
    for (const listener of expiredListeners) {
      listener();
    }
  }

  function send(input: ProgressRequest): Promise<Response> {
    return new Promise((resolve, reject) => {
      const { signal } = input;
      if (signal?.aborted) {
        reject(abortError());
        return;
      }
      const xhr = createXhr();
      const abort = () => xhr.abort();

      function onLoad() {
        settle(() => resolve(toResponse(xhr)));
      }

      // The same `TypeError` `fetch` rejects with, so a failed call is turned into a network error.
      function onError() {
        settle(() => reject(new TypeError('Failed to fetch')));
      }

      function onAbort() {
        settle(() => reject(abortError()));
      }

      function onProgress(event: ProgressEvent) {
        if (event.lengthComputable) {
          input.onProgress?.(event.loaded);
        }
      }

      function settle(finish: () => void) {
        signal?.removeEventListener('abort', abort);
        xhr.removeEventListener('load', onLoad);
        xhr.removeEventListener('error', onError);
        xhr.removeEventListener('abort', onAbort);
        xhr.upload.removeEventListener('progress', onProgress);
        finish();
      }

      xhr.addEventListener('load', onLoad);
      xhr.addEventListener('error', onError);
      xhr.addEventListener('abort', onAbort);
      xhr.upload.addEventListener('progress', onProgress);
      xhr.open(input.method ?? 'PUT', absoluteUrl(baseUrl, input.url));
      for (const [name, value] of Object.entries(input.headers ?? {})) {
        xhr.setRequestHeader(name, value);
      }
      signal?.addEventListener('abort', abort, { once: true });
      xhr.send(input.body);
    });
  }

  async function sendAuthorized(input: ProgressRequest): Promise<Response> {
    const attempt = () => {
      const token = session.getAccessToken();
      const headers = { ...input.headers, ...(token ? { Authorization: `Bearer ${token}` } : {}) };
      return send({ ...input, headers });
    };
    const response = await attempt();
    // Without a token there was no session to expire, so the 401 is the answer to the request.
    if (response.status !== 401 || !session.getAccessToken()) {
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
      notifyExpired();
      return response;
    }
    return attempt();
  }

  return { auth, api, session, refresh, send, sendAuthorized };
}

/** The error `fetch` rejects with when a request is aborted. */
export function abortError(): DOMException {
  return new DOMException('The operation was aborted.', 'AbortError');
}

function absoluteUrl(baseUrl: string, url: string): string {
  return baseUrl && !/^[a-z][a-z0-9+.-]*:/i.test(url) ? new URL(url, baseUrl).toString() : url;
}

/** Statuses that must not carry a body; a response with one of them is built without one. */
const NULL_BODY_STATUS = new Set([101, 103, 204, 205, 304]);

function toResponse(xhr: XhrLike): Response {
  const headers = new Headers();
  for (const line of xhr.getAllResponseHeaders().trim().split(/[\r\n]+/)) {
    const separator = line.indexOf(':');
    if (separator > 0) {
      headers.append(line.slice(0, separator).trim(), line.slice(separator + 1).trim());
    }
  }
  const status = xhr.status;
  return new Response(NULL_BODY_STATUS.has(status) ? null : xhr.responseText, {
    status,
    statusText: xhr.statusText,
    headers,
  });
}
