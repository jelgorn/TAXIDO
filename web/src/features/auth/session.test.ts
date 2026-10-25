import { beforeEach, expect, it, vi } from 'vitest';
import { AuthSession, type Identity } from './session';

const customer: Identity = { accountId: '10000000-0000-4000-8000-000000000001', email: 'customer@example.test', roles: ['CUSTOMER'] };
const driver: Identity = { accountId: '20000000-0000-4000-8000-000000000002', email: 'driver@example.test', roles: ['DRIVER'] };
const json = (value: unknown, status = 200) => new Response(JSON.stringify(value), { status });
const denied = (status = 401, code = 'UNAUTHENTICATED') => json({ status, code, message: 'Synthetic error' }, status);

function backend() {
  const server = {
    account: null as Identity | null, nextAccount: customer, expired: false, refreshValid: false,
    loginStatus: 204, refreshStatus: 204, logoutStatus: 204, meOverride: undefined as unknown,
    token: '', rotations: 0, reads: 0, commands: 0,
  };
  const fetchMock = vi.fn<typeof fetch>(async (input, init) => {
    const path = String(input).replace('/api/v1', '');
    const headers = new Headers(init?.headers);
    expect(headers.has('Authorization')).toBe(false);
    expect(init?.credentials).toBe('same-origin');
    if (path === '/web/auth/csrf') {
      if (!server.token) server.token = `csrf_${++server.rotations}`;
      document.cookie = `TEST_CSRF=${server.token}; path=/`;
      return json({ headerName: 'X-Test-CSRF', cookieName: 'TEST_CSRF' });
    }
    if (init?.method === 'POST' && headers.get('X-Test-CSRF') !== server.token) return denied(403, 'CSRF_INVALID');
    if (path === '/web/auth/login') {
      if (server.loginStatus !== 204) return denied(server.loginStatus, 'INVALID_CREDENTIALS');
      server.account = server.nextAccount; server.expired = false; server.refreshValid = true; server.token = '';
      document.cookie = 'TEST_CSRF=; max-age=0; path=/';
      return new Response(null, { status: 204 });
    }
    if (path === '/web/auth/me') return server.account && !server.expired ? json(server.meOverride ?? server.account) : denied();
    if (path === '/web/auth/refresh') {
      if (!server.refreshValid || server.refreshStatus !== 204) return denied(server.refreshStatus === 204 ? 401 : server.refreshStatus, 'INVALID_REFRESH');
      server.expired = false; server.token = ''; document.cookie = 'TEST_CSRF=; max-age=0; path=/';
      return new Response(null, { status: 204 });
    }
    if (path === '/web/auth/logout') {
      if (server.logoutStatus !== 204) return denied(server.logoutStatus);
      server.account = null; server.refreshValid = false; server.token = ''; document.cookie = 'TEST_CSRF=; max-age=0; path=/';
      return new Response(null, { status: 204 });
    }
    if (path === '/probe') {
      if (init?.method === 'POST') server.commands++; else server.reads++;
      return server.expired ? denied() : json({ email: server.account?.email });
    }
    throw new Error(`Unexpected test request ${path}`);
  });
  vi.stubGlobal('fetch', fetchMock);
  return { server, fetchMock, count: (path: string) => fetchMock.mock.calls.filter(([url]) => url === `/api/v1${path}`).length };
}

beforeEach(() => { document.cookie = 'TEST_CSRF=; max-age=0; path=/'; });

it('bootstraps anonymous state without guessing an HttpOnly cookie or identity', async () => {
  const { count } = backend(); const session = new AuthSession();
  await session.bootstrap();
  expect(session.getSnapshot()).toMatchObject({ status: 'anonymous', identity: null, issue: null });
  expect(count('/web/auth/refresh')).toBe(1);
});

it('logs in with metadata-named cookie, requires 204, rotates CSRF and verifies me', async () => {
  const { fetchMock, server } = backend(); const session = new AuthSession();
  await session.login(customer.email, 'synthetic-password');
  expect(fetchMock.mock.calls.map(([url]) => url)).toEqual(['/api/v1/web/auth/csrf', '/api/v1/web/auth/login', '/api/v1/web/auth/csrf', '/api/v1/web/auth/me']);
  expect(session.getSnapshot()).toMatchObject({ status: 'authenticated', identity: customer });
  expect(server.rotations).toBe(2);
  expect(localStorage.length + sessionStorage.length).toBe(0);
});

it.each([400, 401, 403, 429, 503])('login %i leaves no identity and does not try refresh', async status => {
  const { server, count } = backend(); server.loginStatus = status; const session = new AuthSession();
  await expect(session.login(customer.email, 'synthetic')).rejects.toMatchObject({ status });
  expect(session.getSnapshot()).toMatchObject({ status: 'anonymous', identity: null, issue: expect.any(String) });
  expect(count('/web/auth/refresh')).toBe(0);
});

it('rejects malformed CSRF metadata and a missing cookie before login', async () => {
  const { fetchMock } = backend(); const session = new AuthSession();
  fetchMock.mockResolvedValueOnce(json({ headerName: 'Authorization', cookieName: 'TEST_CSRF' }));
  await expect(session.login(customer.email, 'synthetic')).rejects.toMatchObject({ kind: 'protocol' });
  fetchMock.mockResolvedValueOnce(json({ headerName: 'X-Test-CSRF', cookieName: 'MISSING' }));
  await expect(session.login(customer.email, 'synthetic')).rejects.toMatchObject({ kind: 'csrf' });
  expect(fetchMock).toHaveBeenCalledTimes(2);
});

it('rejects a non-204 login and malformed server roles', async () => {
  const { fetchMock, server } = backend(); const session = new AuthSession();
  fetchMock.mockResolvedValueOnce(json({ headerName: 'X-Test-CSRF', cookieName: 'TEST_CSRF' }));
  document.cookie = 'TEST_CSRF=synthetic; path=/';
  fetchMock.mockResolvedValueOnce(json({ token: 'must-not-be-used' }));
  await expect(session.login(customer.email, 'synthetic')).rejects.toMatchObject({ kind: 'protocol' });
  server.meOverride = { ...customer, roles: ['DISPATCHER'] };
  await expect(session.login(customer.email, 'synthetic')).rejects.toMatchObject({ kind: 'protocol' });
  expect(session.getSnapshot().identity).toBeNull();
});

it('restores an existing session and recovers an expired session on page bootstrap', async () => {
  const { server, count } = backend(); server.account = customer; server.refreshValid = true;
  const first = new AuthSession(); await first.bootstrap();
  expect(first.getSnapshot().identity).toEqual(customer);
  expect(count('/web/auth/refresh')).toBe(0);
  server.expired = true;
  const reloaded = new AuthSession(); await Promise.all([reloaded.bootstrap(), reloaded.bootstrap()]);
  expect(reloaded.getSnapshot().identity).toEqual(customer);
  expect(count('/web/auth/refresh')).toBe(1);
});

it('coordinates two simultaneous 401s through one refresh and retries only reads', async () => {
  const { server, count } = backend(); const session = new AuthSession(); await session.login(customer.email, 'synthetic');
  server.expired = true;
  const results = await Promise.all([session.request('/probe'), session.request('/probe')]);
  expect(results).toEqual([{ email: customer.email }, { email: customer.email }]);
  expect(count('/web/auth/refresh')).toBe(1);
  expect(server.reads).toBe(4);
  expect(server.rotations).toBe(3);
});

it.each([401, 403, 429, 503])('refresh %i hides the old identity and never retries a business read', async status => {
  const { server, count } = backend(); const session = new AuthSession(); await session.login(customer.email, 'synthetic');
  server.expired = true; server.refreshStatus = status;
  const results = await Promise.allSettled([session.request('/probe'), session.request('/probe')]);
  expect(results.every(result => result.status === 'rejected')).toBe(true);
  expect(count('/web/auth/refresh')).toBe(1);
  expect(session.getSnapshot().identity).toBeNull();
  expect(server.reads).toBe(2);
});

it('does not repeat a business mutation after refreshing 401', async () => {
  const { server } = backend(); const session = new AuthSession(); await session.login(customer.email, 'synthetic');
  server.expired = true;
  await expect(session.request('/probe', { method: 'POST', body: {} })).rejects.toMatchObject({ status: 401 });
  expect(server.commands).toBe(1);
  expect(session.getSnapshot().status).toBe('authenticated');
});

it('does not refresh or replay a 403 business command', async () => {
  const { fetchMock, count } = backend(); const session = new AuthSession(); await session.login(customer.email, 'synthetic');
  const original = fetchMock.getMockImplementation()!;
  fetchMock.mockImplementation((url, init) => String(url).endsWith('/probe') ? Promise.resolve(denied(403, 'CSRF_INVALID')) : original(url, init));
  await expect(session.request('/probe', { method: 'POST' })).rejects.toMatchObject({ status: 403 });
  expect(count('/probe')).toBe(1); expect(count('/web/auth/refresh')).toBe(0);
});

it('logs out on the server, clears identity immediately, and changes account without retaining state', async () => {
  const { server } = backend(); const session = new AuthSession(); await session.login(customer.email, 'synthetic');
  const generation = session.getSnapshot().generation;
  const logout = session.logout();
  expect(session.getSnapshot()).toMatchObject({ status: 'logging-out', identity: null });
  await logout;
  expect(server.refreshValid).toBe(false); expect(server.account).toBeNull();
  server.nextAccount = driver;
  await session.login(driver.email, 'synthetic');
  expect(session.getSnapshot().identity).toEqual(driver);
  expect(session.getSnapshot().generation).toBeGreaterThan(generation);
});

it('a failed logout keeps sensitive UI cleared and requires an explicit revocation retry', async () => {
  const { server } = backend(); const session = new AuthSession(); await session.login(customer.email, 'synthetic');
  server.logoutStatus = 503; await session.logout();
  expect(session.getSnapshot()).toMatchObject({ status: 'error', identity: null, logoutPending: true });
  await expect(session.login(driver.email, 'synthetic')).rejects.toMatchObject({ kind: 'request' });
  server.logoutStatus = 204; await session.logout();
  expect(session.getSnapshot()).toMatchObject({ status: 'anonymous', logoutPending: false });
});

it('rejects an old in-flight result after logout even if fetch ignores abort', async () => {
  const { fetchMock } = backend(); const session = new AuthSession(); await session.login(customer.email, 'synthetic');
  let finish!: (value: Response) => void;
  fetchMock.mockImplementationOnce(() => new Promise(resolve => { finish = resolve; }));
  const request = session.request('/probe');
  await session.logout(); finish(json({ email: customer.email }));
  await expect(request).rejects.toMatchObject({ kind: 'aborted' });
  expect(session.getSnapshot().identity).toBeNull();
});

it('a refresh completing during logout cannot resurrect the previous account', async () => {
  const { fetchMock, server } = backend(); const session = new AuthSession(); await session.login(customer.email, 'synthetic'); server.expired = true;
  const original = fetchMock.getMockImplementation()!;
  let finish!: () => void;
  fetchMock.mockImplementation(async (url, init) => {
    if (String(url).endsWith('/refresh')) await new Promise<void>(resolve => { finish = resolve; });
    return original(url, init);
  });
  const request = session.request('/probe');
  const checked = expect(request).rejects.toMatchObject({ kind: 'aborted' });
  await vi.waitFor(() => expect(finish).toBeTypeOf('function'));
  const logout = session.logout(); finish(); await logout; await checked;
  expect(session.getSnapshot()).toMatchObject({ status: 'anonymous', identity: null });
  expect(server.refreshValid).toBe(false);
});

it('network failure fails closed without retry loops', async () => {
  const { fetchMock } = backend(); const session = new AuthSession();
  fetchMock.mockRejectedValue(new TypeError('offline'));
  await session.bootstrap();
  expect(session.getSnapshot()).toMatchObject({ status: 'error', identity: null });
  expect(fetchMock).toHaveBeenCalledTimes(1);
});

it('a server role change during refresh invalidates requests and the previous account subtree', async () => {
  const { server } = backend(); const session = new AuthSession();
  server.nextAccount = { ...customer, roles: ['ADMIN'] };
  await session.login(customer.email, 'synthetic');
  const generation = session.getSnapshot().generation;
  server.account = customer; server.expired = true;
  await expect(session.request('/probe')).rejects.toMatchObject({ kind: 'aborted' });
  expect(session.getSnapshot().identity?.roles).toEqual(['CUSTOMER']);
  expect(session.getSnapshot().generation).toBeGreaterThan(generation);
});

it('a second 401 after recovery ends the session without another refresh', async () => {
  const { fetchMock, count } = backend(); const session = new AuthSession(); await session.login(customer.email, 'synthetic');
  const original = fetchMock.getMockImplementation()!;
  fetchMock.mockImplementation((url, init) => String(url).endsWith('/probe') ? Promise.resolve(denied()) : original(url, init));
  await expect(session.request('/probe')).rejects.toMatchObject({ status: 401 });
  expect(count('/probe')).toBe(2);
  expect(count('/web/auth/refresh')).toBe(0); // /me confirmed that another request already recovered the session.
  expect(session.getSnapshot()).toMatchObject({ status: 'anonymous', identity: null });
});

it('a cross-tab account change supersedes a pending bootstrap without leaving loading stuck', async () => {
  class Channel {
    static instance: Channel;
    onmessage?: (event: { data: string }) => void;
    constructor() { Channel.instance = this; }
    postMessage() {}
    close() {}
  }
  vi.stubGlobal('BroadcastChannel', Channel);
  const { fetchMock, server } = backend(); server.account = customer;
  const original = fetchMock.getMockImplementation()!;
  let finish!: (value: Response) => void;
  let delayed = false;
  fetchMock.mockImplementation((url, init) => {
    if (String(url).endsWith('/me') && !delayed) {
      delayed = true;
      return new Promise(resolve => { finish = resolve; });
    }
    return original(url, init);
  });
  const session = new AuthSession(); const disconnect = session.connect();
  try {
    const first = session.bootstrap();
    await vi.waitFor(() => expect(finish).toBeTypeOf('function'));
    Channel.instance.onmessage?.({ data: 'changing' });
    server.account = driver;
    Channel.instance.onmessage?.({ data: 'changed' });
    finish(json(customer)); await first;
    await vi.waitFor(() => expect(session.getSnapshot().identity).toEqual(driver));
  } finally { disconnect(); }
});
