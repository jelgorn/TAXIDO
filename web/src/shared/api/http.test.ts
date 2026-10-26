import { beforeEach, describe, expect, it, vi } from 'vitest';
import { apiRequest, publicAuthRequest, ApiError, TransportError } from './http';

// Synthetic fixtures only; never imported by product UI.
const csrf = { headerName: 'X-XSRF-TOKEN', token: 'synthetic-csrf-value' };
const fetchMock = vi.fn<typeof fetch>();
beforeEach(() => { fetchMock.mockReset(); vi.stubGlobal('fetch', fetchMock); });
const respond = (value: unknown, status = 200) => fetchMock.mockResolvedValue(new Response(JSON.stringify(value), { status }));

describe('HTTP boundary', () => {
  it('exposes the successful wire status without changing the returned DTO', async () => {
    respond({ created: true }, 201); const onStatus = vi.fn();
    expect(await apiRequest('/admin/dispatch/offers', { method: 'POST', csrf, onStatus })).toEqual({ created: true });
    expect(onStatus).toHaveBeenCalledExactlyOnceWith(201);
    respond({ status: 403, code: 'FORBIDDEN', message: 'Forbidden' }, 403); onStatus.mockClear();
    await expect(apiRequest('/admin/dispatch/queue', { onStatus })).rejects.toBeInstanceOf(ApiError); expect(onStatus).not.toHaveBeenCalled();
  });
  it('prefixes reads, includes same-origin cookies, passes signal and omits empty content type', async () => {
    respond({ synthetic: true });
    const signal = new AbortController().signal;
    expect(await apiRequest('/customers/me', { signal })).toEqual({ synthetic: true });
    const [url, init] = fetchMock.mock.calls[0];
    expect(url).toBe('/api/v1/customers/me');
    expect(init).toMatchObject({ credentials: 'same-origin', method: 'GET', signal, redirect: 'error', cache: 'no-store' });
    expect(new Headers(init?.headers).get('Accept')).toBe('application/json');
    expect(new Headers(init?.headers).has('Content-Type')).toBe(false);
    expect(new Headers(init?.headers).has('Authorization')).toBe(false);
  });

  it.each(['https://example.com/api', '//example.com', '/../auth', '/quotes/../auth', '/%2e%2e/auth', '/quotes%2f..', '/quotes\\..', '/quotes#fragment', 'quotes', '/api/v1/../auth'])('rejects unsafe path %s before fetch', async path => {
    await expect(apiRequest(path)).rejects.toMatchObject({ kind: 'request' });
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it('preserves bounded relative query paths', async () => {
    respond({}); await apiRequest('/drivers/me/offers?page=0&size=20');
    expect(fetchMock.mock.calls[0][0]).toBe('/api/v1/drivers/me/offers?page=0&size=20');
  });

  it.each(['POST', 'PUT', 'PATCH', 'DELETE'] as const)('blocks %s without CSRF', async method => {
    await expect(apiRequest('/quotes', { method })).rejects.toMatchObject({ kind: 'csrf' });
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it('uses supplied CSRF metadata and JSON only with a body', async () => {
    respond({});
    await apiRequest('/quotes', { method: 'POST', csrf, body: { synthetic: true } });
    const init = fetchMock.mock.calls[0][1];
    expect(new Headers(init?.headers).get(csrf.headerName)).toBe(csrf.token);
    expect(new Headers(init?.headers).get('Content-Type')).toBe('application/json');
    expect(init?.body).toBe('{"synthetic":true}');
  });

  it.each([{ headerName: 'Authorization', token: 'synthetic' }, { headerName: 'X-XSRF-TOKEN', token: ' ' }])('rejects invalid CSRF %j', async invalid => {
    await expect(apiRequest('/quotes', { method: 'POST', csrf: invalid })).rejects.toBeInstanceOf(TransportError);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it.each(['/auth/register', '/auth/verify-email', '/auth/verification/resend'] as const)('omits cookies for %s', async path => {
    fetchMock.mockResolvedValue(new Response(null, { status: 204 }));
    await publicAuthRequest(path, { body: { synthetic: true } });
    expect(fetchMock.mock.calls[0][1]).toMatchObject({ credentials: 'omit', method: 'POST' });
    expect(new Headers(fetchMock.mock.calls[0][1]?.headers).has(csrf.headerName)).toBe(false);
  });

  it.each(['/auth/login', '/auth/refresh', '/auth/register', '/auth/verify-email?extra=true'])('blocks mobile auth in cookie helper %s', async path => {
    await expect(apiRequest(path, { method: 'POST', csrf })).rejects.toMatchObject({ kind: 'request' });
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it('cannot repurpose public-auth helper for bearer login', async () => {
    await expect(publicAuthRequest('/auth/login' as '/auth/register')).rejects.toMatchObject({ kind: 'request' });
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it.each(['Authorization', 'Cookie', 'Proxy-Authorization', 'X-XSRF-TOKEN'])('rejects caller %s credentials', async name => {
    await expect(apiRequest('/customers/me', { headers: { [name]: 'synthetic' } })).rejects.toMatchObject({ kind: 'request' });
    await expect(publicAuthRequest('/auth/register', { headers: { [name]: 'synthetic' } })).rejects.toMatchObject({ kind: 'request' });
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it('supports empty cookie mutations and 204 without JSON parsing', async () => {
    fetchMock.mockResolvedValue(new Response(null, { status: 204 }));
    expect(await apiRequest('/web/auth/logout', { method: 'POST', csrf })).toBeUndefined();
    expect(new Headers(fetchMock.mock.calls[0][1]?.headers).has('Content-Type')).toBe(false);
  });

  it.each([400, 401, 403, 404, 409, 422, 429, 503])('maps HTTP %i without retry', async status => {
    respond({ status, code: 'SYNTHETIC_ERROR', message: 'Synthetic test error' }, status);
    await expect(apiRequest('/quotes')).rejects.toMatchObject({ status, code: 'SYNTHETIC_ERROR', message: 'Synthetic test error' });
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });

  it('uses HTTP status as authoritative', async () => {
    respond({ status: 200, code: 'SYNTHETIC_ERROR', message: 'Synthetic test error' }, 403);
    await expect(apiRequest('/quotes')).rejects.toMatchObject({ status: 403 });
  });

  it.each(['<html>error</html>', '', '{invalid', '{"status":400,"code":null,"message":"unsafe"}'])('maps malformed errors safely', async body => {
    fetchMock.mockResolvedValue(new Response(body, { status: 503 }));
    await expect(apiRequest('/quotes')).rejects.toMatchObject({ status: 503, code: 'HTTP_ERROR' });
  });

  it.each(['', 'not-json', '<html>success?</html>'])('rejects invalid success JSON', async body => {
    fetchMock.mockResolvedValue(new Response(body));
    await expect(apiRequest('/quotes')).rejects.toMatchObject({ kind: 'protocol' });
  });

  it('reports network failures without replaying a mutation', async () => {
    fetchMock.mockRejectedValue(new TypeError('synthetic network failure'));
    await expect(apiRequest('/bookings', { method: 'POST', csrf, body: {} })).rejects.toMatchObject({ kind: 'network' });
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });

  it('distinguishes caller cancellation (including a caller timeout)', async () => {
    const controller = new AbortController();
    fetchMock.mockImplementation((_url, init) => new Promise((_resolve, reject) => {
      init?.signal?.addEventListener('abort', () => reject(new DOMException('Synthetic abort', 'AbortError')));
    }));
    const result = apiRequest('/quotes', { signal: controller.signal });
    controller.abort(new DOMException('Synthetic timeout', 'TimeoutError'));
    await expect(result).rejects.toMatchObject({ kind: 'aborted' });
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });

  it('returns typed API errors', async () => {
    respond({}, 500);
    await expect(apiRequest('/quotes')).rejects.toBeInstanceOf(ApiError);
  });
});
