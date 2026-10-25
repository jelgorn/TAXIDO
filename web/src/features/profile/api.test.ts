import { beforeEach, expect, it, vi } from 'vitest';
import { AuthSession, type Identity } from '../auth/session';
import { emptyProfile, getProfile, needsProfileReview, profileBody, saveProfile, validateProfile, type CustomerProfile } from './api';

const account: Identity = { accountId: '10000000-0000-4000-8000-000000000001', email: 'profile@example.test', roles: ['CUSTOMER'] };
const profile: CustomerProfile = { customerId: '30000000-0000-4000-8000-000000000003', accountId: account.accountId,
  firstName: 'Test', lastName: 'Customer', phoneNumber: '+421905123456', preferredLanguage: 'sk',
  createdAt: '2026-10-26T10:00:00Z', updatedAt: '2026-10-26T10:00:00Z' };
const signal = () => new AbortController().signal;
const json = (value: unknown, status = 200) => new Response(JSON.stringify(value), { status });
const failure = (status: number, code: string) => json({ status, code, message: 'Synthetic error' }, status);

async function fixture() {
  const state = { identity: account, readStatus: 200, writeStatus: 201, code: 'CUSTOMER_NOT_FOUND', offline: false,
    csrf: 0, writes: 0, refreshes: 0, value: profile as unknown };
  const fetchMock = vi.fn<typeof fetch>(async (url, options) => {
    const path = String(url).replace('/api/v1', '');
    if (path === '/web/auth/csrf') {
      document.cookie = `TEST_CSRF=fixture_${++state.csrf}; path=/`;
      return json({ headerName: 'X-Test-CSRF', cookieName: 'TEST_CSRF' });
    }
    if (path === '/web/auth/me') return json(state.identity);
    if (path === '/web/auth/refresh') { state.refreshes++; return new Response(null, { status: 204 }); }
    if (path === '/web/auth/logout') return new Response(null, { status: 204 });
    if (path !== '/customers/me') throw new Error(`Unexpected request ${path}`);
    expect(options?.credentials).toBe('same-origin');
    expect(new Headers(options?.headers).has('Authorization')).toBe(false);
    if (options?.method !== 'GET') {
      state.writes++;
      expect(new Headers(options?.headers).get('X-Test-CSRF')).toBe(`fixture_${state.csrf}`);
    }
    if (state.offline) throw new TypeError('Synthetic response loss');
    const status = options?.method === 'GET' ? state.readStatus : state.writeStatus;
    return status < 300 ? json(state.value, status) : failure(status, state.code);
  });
  vi.stubGlobal('fetch', fetchMock);
  const session = new AuthSession(); await session.bootstrap();
  return { session, state, fetchMock };
}

beforeEach(() => { document.cookie = 'TEST_CSRF=; max-age=0; path=/'; });

it('reads an existing server profile with the verified owner', async () => {
  const { session } = await fixture();
  expect(await getProfile(session, account.accountId, signal())).toEqual(profile);
  expect(localStorage.length + sessionStorage.length).toBe(0);
});

it('shares only in-flight reads during a guard remount and does not cache server results', async () => {
  const { session, fetchMock } = await fixture();
  const first = getProfile(session, account.accountId, signal());
  const remounted = getProfile(session, account.accountId, signal());
  expect(await Promise.all([first, remounted])).toEqual([profile, profile]);
  const count = () => fetchMock.mock.calls.filter(([url]) => url === '/api/v1/customers/me').length;
  expect(count()).toBe(1);
  await getProfile(session, account.accountId, signal()); expect(count()).toBe(2);
});

it('treats only 404 CUSTOMER_NOT_FOUND as onboarding', async () => {
  const { session, state } = await fixture(); state.readStatus = 404;
  expect(await getProfile(session, account.accountId, signal())).toBeNull();
  expect(session.getSnapshot().status).toBe('authenticated');
  state.code = 'HTTP_ERROR';
  await expect(getProfile(session, account.accountId, signal())).rejects.toMatchObject({ status: 404 });
});

it.each([403, 409, 503])('preserves read %i as an error rather than onboarding', async status => {
  const { session, state } = await fixture(); state.readStatus = status;
  await expect(getProfile(session, account.accountId, signal())).rejects.toMatchObject({ status });
});

it.each([201, 200])('POST %i displays the returned profile, including an existing profile from another tab', async status => {
  const { session, state, fetchMock } = await fixture(); state.writeStatus = status;
  const result = await saveProfile(session, account.accountId, { ...profile, firstName: 'New draft' }, null, signal());
  expect(result).toEqual(profile);
  const request = fetchMock.mock.calls.find(([url]) => url === '/api/v1/customers/me')![1]!;
  expect(request.method).toBe('POST');
  expect(JSON.parse(String(request.body))).toEqual({ firstName: 'New draft', lastName: 'Customer', phoneNumber: '+421905123456', preferredLanguage: 'sk' });
  expect(state.writes).toBe(1); expect(needsProfileReview(session)).toBe(false);
});

it('PATCH sends only edited, trimmed fields without IDs, email, role or null', async () => {
  const { session, state, fetchMock } = await fixture(); state.writeStatus = 200;
  await saveProfile(session, account.accountId, { ...profile, lastName: ' Changed ' }, profile, signal());
  const request = fetchMock.mock.calls.find(([url]) => url === '/api/v1/customers/me')![1]!;
  expect(request.method).toBe('PATCH'); expect(JSON.parse(String(request.body))).toEqual({ lastName: 'Changed' });
  expect(profileBody({ ...profile, firstName: ' Test ' }, profile)).toEqual({});
  expect(state.csrf).toBe(2);
});

it.each(['0905123456', '+0421905123456', '+421 905123456', '+123456', '+1234567890123456', ''])('rejects invalid E.164 syntax %s', phoneNumber => {
  expect(validateProfile({ ...profile, phoneNumber })).toHaveProperty('phoneNumber');
});
it.each(['+1234567', '+123456789012345'])('accepts backend E.164 boundary %s', phoneNumber => {
  expect(validateProfile({ ...profile, phoneNumber })).toEqual({});
});
it('requires bounded names and an explicit supported language', () => {
  expect(validateProfile(emptyProfile)).toHaveProperty('firstName');
  expect(validateProfile({ ...profile, firstName: 'a'.repeat(101), lastName: '\tHidden', preferredLanguage: 'cs' })).toEqual({
    firstName: expect.any(String), lastName: expect.any(String), preferredLanguage: expect.any(String),
  });
  expect(validateProfile({ ...profile, firstName: 'Štefan', lastName: 'a'.repeat(100), preferredLanguage: 'en' })).toEqual({});
});

it.each(['POST', 'PATCH'] as const)('does not retry %s after 401, 403, conflict, 503 or response loss; tracks reconciliation', async method => {
  for (const status of [401, 403, 409, 503, 0]) {
    const { session, state } = await fixture(); state.writeStatus = status; state.offline = status === 0;
    await expect(saveProfile(session, account.accountId, profile, method === 'PATCH' ? profile : null, signal())).rejects.toBeDefined();
    expect(state.writes).toBe(1); expect(needsProfileReview(session)).toBe(true);
  }
});

it('rejects invalid language before any mutation', async () => {
  const { session, state } = await fixture();
  await expect(saveProfile(session, account.accountId, { ...profile, preferredLanguage: 'de' }, null, signal())).rejects.toMatchObject({ kind: 'request' });
  expect(state.writes).toBe(0);
});

it('rejects foreign or malformed DTOs and clears review scope when the account changes', async () => {
  const { session, state } = await fixture();
  state.value = { ...profile, accountId: '20000000-0000-4000-8000-000000000002' };
  await expect(getProfile(session, account.accountId, signal())).rejects.toMatchObject({ kind: 'protocol' });
  state.value = { ...profile, preferredLanguage: 'de' };
  await expect(getProfile(session, account.accountId, signal())).rejects.toMatchObject({ kind: 'protocol' });
  state.offline = true;
  await expect(saveProfile(session, account.accountId, profile, null, signal())).rejects.toBeDefined();
  state.offline = false; state.identity = { ...account, accountId: '20000000-0000-4000-8000-000000000002' };
  await session.bootstrap(); expect(needsProfileReview(session)).toBe(false);
});

it.each(['POST', 'PATCH'] as const)('times out %s without retry or losing the reconciliation marker', async method => {
  const { session, state, fetchMock } = await fixture();
  const deadline = new AbortController();
  const timeout = vi.spyOn(AbortSignal, 'timeout').mockReturnValue(deadline.signal);
  const original = fetchMock.getMockImplementation()!;
  fetchMock.mockImplementation((url, options) => {
    if (String(url) !== '/api/v1/customers/me') return original(url, options);
    state.writes++;
    return new Promise((_, reject) => { options!.signal!.addEventListener('abort', () => reject(new DOMException('Timed out', 'AbortError')), { once: true }); });
  });
  const result = expect(saveProfile(session, account.accountId, profile, method === 'PATCH' ? profile : null, signal())).rejects.toMatchObject({ kind: 'aborted' });
  await vi.waitFor(() => expect(state.writes).toBe(1));
  expect(timeout).toHaveBeenCalledWith(15_000); deadline.abort(); await result;
  expect(state.writes).toBe(1); expect(needsProfileReview(session)).toBe(true);
});
