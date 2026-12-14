import { describe, expect, it } from 'vitest';
import { call, request } from './client';
import { ApiError, asApiError, networkError, toApiError } from './problem';

const PROBLEM = {
  type: 'urn:cloudvault:error:validation_error',
  title: 'Bad Request',
  status: 400,
  detail: 'Request validation failed.',
  instance: '/api/v1/auth/register',
  code: 'validation_error',
  requestId: 'req-42',
  timestamp: '2026-01-01T00:00:00Z',
  errors: [
    { field: 'email', message: 'must not be blank' },
    { field: 'password', message: 'size must be between 0 and 256' },
  ],
};

function problemResponse(body: unknown, status = 400): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/problem+json', 'X-Request-Id': 'req-42' },
  });
}

describe('toApiError', () => {
  it('reads a problem document', () => {
    const error = toApiError(problemResponse(PROBLEM), PROBLEM);

    expect(error).toBeInstanceOf(ApiError);
    expect(error.status).toBe(400);
    expect(error.code).toBe('validation_error');
    expect(error.message).toBe('Check the highlighted fields and try again.');
    expect(error.requestId).toBe('req-42');
    expect(error.messageFor('password')).toBe('size must be between 0 and 256');
    expect(error.messageFor('displayName')).toBeUndefined();
  });

  it("shows the server's detail for a code it does not replace", () => {
    const body = { ...PROBLEM, code: 'auth.invalid_credentials', detail: 'Invalid email or password.', errors: undefined };
    const error = toApiError(problemResponse(body, 401), body);

    expect(error.message).toBe('Invalid email or password.');
    expect(error.fieldErrors).toEqual([]);
  });

  it('falls back to the status when the body is not a problem document', () => {
    const response = new Response('<html>Bad Gateway</html>', {
      status: 502,
      headers: { 'Content-Type': 'text/html', 'X-Request-Id': 'req-7' },
    });

    const error = toApiError(response, '<html>Bad Gateway</html>');

    expect(error.code).toBe('server_unavailable');
    expect(error.message).toBe('CloudVault is temporarily unavailable. Try again in a moment.');
    expect(error.requestId).toBe('req-7');
  });

  it.each([
    [401, 'unauthorized'],
    [403, 'forbidden'],
    [404, 'not_found'],
    [429, 'rate_limited'],
    [418, 'unexpected_error'],
  ])('names the failure for status %i', (status, code) => {
    expect(toApiError(new Response(null, { status }), undefined).code).toBe(code);
  });
});

describe('asApiError', () => {
  it('turns the TypeError of an unreachable server into a network error', () => {
    const error = asApiError(new TypeError('Failed to fetch'));

    expect(error).toBeInstanceOf(ApiError);
    expect(error).toMatchObject({ status: 0, code: 'network_error' });
    expect(error.message).toMatch(/could not be reached/);
  });

  it('passes any other error on unchanged', () => {
    const defect = new RangeError('bug');
    expect(asApiError(defect)).toBe(defect);
    expect(networkError().code).toBe('network_error');
  });
});

describe('request', () => {
  it('returns the body of a successful call', async () => {
    await expect(request(async () => ({ data: { id: 1 }, response: new Response('{"id":1}') }))).resolves.toEqual({
      id: 1,
    });
  });

  it('returns the body whatever 2xx status the API answers with', async () => {
    const created = new Response('{"id":1}', { status: 201 });
    await expect(request(async () => ({ data: { id: 1 }, response: created }))).resolves.toEqual({ id: 1 });
  });

  it('throws the problem of a failed call', async () => {
    const response = problemResponse(PROBLEM);
    const rejected = request(async () => ({ error: PROBLEM, response }));

    await expect(rejected).rejects.toBeInstanceOf(ApiError);
    await expect(rejected).rejects.toMatchObject({ code: 'validation_error', status: 400 });
  });

  it('throws when a successful call has no body', async () => {
    await expect(request(async () => ({ response: new Response(null, { status: 200 }) }))).rejects.toBeInstanceOf(
      ApiError,
    );
  });

  it('throws a network error when the call never reached the server', async () => {
    const unreachable = request(async () => {
      throw new TypeError('Failed to fetch');
    });

    await expect(unreachable).rejects.toMatchObject({ code: 'network_error' });
  });
});

describe('call', () => {
  it('returns the result of the operation as it is, including a failure', async () => {
    const response = new Response(null, { status: 204 });
    await expect(call(async () => ({ response }))).resolves.toEqual({ response });
  });

  it('throws a network error when the call never reached the server', async () => {
    const unreachable = call(async () => {
      throw new TypeError('Failed to fetch');
    });

    await expect(unreachable).rejects.toMatchObject({ code: 'network_error' });
  });
});
