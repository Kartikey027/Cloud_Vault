import type { components } from './schema';

/** The RFC 9457 problem document that is the body of every error response. */
export type Problem = components['schemas']['Problem'];

/** One field of a request that the server rejected. */
export type FieldError = NonNullable<Problem['errors']>[number];

export interface ApiErrorInit {
  /** The HTTP status, or 0 when the server could not be reached. */
  status: number;
  /** The stable code from the problem document, or a client-side code for a response without one. */
  code: string;
  message: string;
  requestId?: string | null;
  fieldErrors?: readonly FieldError[];
}

/** A failed API call, with what the problem document said about it. */
export class ApiError extends Error {
  readonly status: number;
  readonly code: string;
  readonly requestId: string | null;
  readonly fieldErrors: readonly FieldError[];

  constructor(init: ApiErrorInit) {
    super(init.message);
    this.name = 'ApiError';
    this.status = init.status;
    this.code = init.code;
    this.requestId = init.requestId ?? null;
    this.fieldErrors = init.fieldErrors ?? [];
  }

  /** The server's message for a form field, when it rejected that field. */
  messageFor(field: string): string | undefined {
    return this.fieldErrors.find((error) => error.field === field)?.message;
  }
}

/** Messages that replace the server's generic `detail` for a code. */
const MESSAGES: Readonly<Record<string, string>> = {
  validation_error: 'Check the highlighted fields and try again.',
  network_error: 'CloudVault could not be reached. Check your connection and try again.',
  server_unavailable: 'CloudVault is temporarily unavailable. Try again in a moment.',
};

/** Turns the result of a failed call into an `ApiError`. */
export function toApiError(response: Response, body: unknown): ApiError {
  if (isProblem(body)) {
    const code = text(body.code) ?? 'unexpected_error';
    return new ApiError({
      status: response.status,
      code,
      message:
        MESSAGES[code] ??
        text(body.detail) ??
        text(body.title) ??
        `The request failed (HTTP ${response.status}).`,
      requestId: text(body.requestId) ?? response.headers.get('X-Request-Id'),
      fieldErrors: fieldErrorsOf(body.errors),
    });
  }
  const { code, message } = fallback(response.status);
  return new ApiError({ status: response.status, code, message, requestId: response.headers.get('X-Request-Id') });
}

/** The error for a request that never reached the server. */
export function networkError(): ApiError {
  return new ApiError({ status: 0, code: 'network_error', message: MESSAGES.network_error ?? '' });
}

/**
 * Normalises what a failed call threw. A `TypeError` is what `fetch` rejects with when the request
 * never reached the server; anything else is a defect and is passed on as the error it is.
 */
export function asApiError(error: unknown): Error {
  if (error instanceof TypeError) {
    return networkError();
  }
  return error instanceof Error ? error : new Error('The request failed for an unknown reason.');
}

function isProblem(body: unknown): body is Record<string, unknown> {
  return (
    isRecord(body) &&
    (typeof body.code === 'string' || typeof body.detail === 'string' || typeof body.title === 'string')
  );
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null;
}

function text(value: unknown): string | undefined {
  return typeof value === 'string' && value.length > 0 ? value : undefined;
}

function fieldErrorsOf(value: unknown): FieldError[] {
  if (!Array.isArray(value)) {
    return [];
  }
  return value.flatMap((entry) =>
    typeof entry === 'object' && entry !== null && typeof entry.field === 'string' && typeof entry.message === 'string'
      ? [{ field: entry.field, message: entry.message }]
      : [],
  );
}

/** What to tell the user when a response is not a problem document, for example from a proxy. */
function fallback(status: number): { code: string; message: string } {
  if (status === 401) {
    return { code: 'unauthorized', message: 'Your session is no longer valid. Sign in again.' };
  }
  if (status === 403) {
    return { code: 'forbidden', message: 'You do not have permission to do that.' };
  }
  if (status === 404) {
    return { code: 'not_found', message: 'The requested resource does not exist.' };
  }
  if (status === 429) {
    return { code: 'rate_limited', message: 'Too many requests. Wait a moment and try again.' };
  }
  if (status >= 500) {
    return { code: 'server_unavailable', message: MESSAGES.server_unavailable ?? '' };
  }
  return { code: 'unexpected_error', message: `The request failed (HTTP ${status}).` };
}
