import type { Page } from '@playwright/test';

// Synthetic backend contract fixture. This is not a real backend E2E.
export const customer = { accountId: '10000000-0000-4000-8000-000000000001', email: 'customer@example.test', roles: ['CUSTOMER'] };
export const driver = { accountId: '20000000-0000-4000-8000-000000000002', email: 'driver@example.test', roles: ['DRIVER'] };
export type FixtureIdentity = typeof customer;

export async function authFixture(page: Page, initial: FixtureIdentity | null = null) {
  const state = { account: initial, nextAccount: customer, refreshAccount: initial, expired: false, loginStatus: 204,
    refreshStatus: 204, logoutStatus: 204, refreshes: 0, logins: 0, csrf: 0, logoutCalls: 0, csrfHeaders: [] as string[], offline: false,
    googleEnabled: false, googleLinked: false, password: true, googleIntent: 'login', googleResult: 'success', googleStarts: 0, unlinks: 0 };
  await page.route('**/api/v1/**', async route => {
    const path = new URL(route.request().url()).pathname.replace('/api/v1', '');
    const json = (body: unknown, status = 200) => route.fulfill({ status, json: body });
    const error = (status: number, code = 'UNAUTHENTICATED') => json({ status, code, message: 'Synthetic response' }, status);
    if (state.offline) return route.abort('failed');
    if (path === '/web/auth/google') return json({ enabled: state.googleEnabled });
    if (path === '/web/auth/methods') return state.account ? json({ password: state.password, google: state.googleLinked }) : error(401);
    if (path === '/web/auth/google/authorize') {
      if (state.googleResult === 'success') {
        if (state.googleIntent === 'login') { state.account = state.nextAccount; state.refreshAccount = state.nextAccount; }
        state.googleLinked = true;
      }
      return route.fulfill({ status: 303, headers: { location: `${state.googleIntent === 'link' ? '/ucet' : '/prihlasenie'}?google=${state.googleResult === 'success' && state.googleIntent === 'link' ? 'linked' : state.googleResult}` } });
    }
    if (path === '/web/auth/csrf') {
      state.csrf++;
      await page.context().addCookies([{ name: 'TEST_CSRF', value: `synthetic_${state.csrf}`, url: 'http://127.0.0.1:4173', sameSite: 'Lax' }]);
      return json({ headerName: 'X-Test-CSRF', cookieName: 'TEST_CSRF' });
    }
    if (route.request().method() === 'POST') {
      const header = route.request().headers()['x-test-csrf'];
      state.csrfHeaders.push(header);
      if (header !== `synthetic_${state.csrf}`) return error(403, 'CSRF_INVALID');
    }
    if (path === '/web/auth/google/login' || path === '/web/auth/google/link') {
      if (!state.googleEnabled) return error(503, 'GOOGLE_UNAVAILABLE');
      if (path.endsWith('/link') && route.request().postDataJSON()?.password !== 'synthetic-test-password') return error(401, 'REAUTH_REQUIRED');
      state.googleIntent = path.endsWith('/link') ? 'link' : 'login'; state.googleStarts++;
      return json({ authorizationUrl: '/api/v1/web/auth/google/authorize?ticket=' + 'synthetic'.padEnd(43, '_') });
    }
    if (path === '/web/auth/google/unlink') {
      if (!state.password) return error(409, 'LAST_LOGIN_METHOD');
      if (route.request().postDataJSON()?.password !== 'synthetic-test-password') return error(401, 'REAUTH_REQUIRED');
      state.googleLinked = false; state.unlinks++; return route.fulfill({ status: 204 });
    }
    if (path === '/web/auth/me') return state.account && !state.expired ? json(state.account) : error(401);
    if (path === '/web/auth/refresh') {
      state.refreshes++;
      if (!state.refreshAccount || state.refreshStatus !== 204) return error(state.refreshStatus === 204 ? 401 : state.refreshStatus, 'INVALID_REFRESH');
      state.account = state.refreshAccount; state.expired = false;
      return route.fulfill({ status: 204 });
    }
    if (path === '/web/auth/login') {
      state.logins++;
      if (state.loginStatus !== 204) return error(state.loginStatus, 'INVALID_CREDENTIALS');
      state.account = state.nextAccount; state.refreshAccount = state.nextAccount; state.expired = false;
      return route.fulfill({ status: 204 });
    }
    if (path === '/web/auth/logout') {
      state.logoutCalls++;
      if (state.logoutStatus !== 204) return error(state.logoutStatus);
      state.account = null; state.refreshAccount = null;
      return route.fulfill({ status: 204 });
    }
    if (path === '/admin/dispatch/queue') return state.account?.roles.includes('ADMIN') ? json({ items: [], nextCursor: null }) : error(403, 'FORBIDDEN');
    if (path.startsWith('/drivers/me')) {
      if (!state.account?.roles.includes('DRIVER')) return error(403, 'FORBIDDEN');
      if (path === '/drivers/me/offers') return json({ items: [], page: Number(new URL(route.request().url()).searchParams.get('page') ?? 0), size: 20, hasNext: false });
      if (path === '/drivers/me/active-booking') return error(404, 'ACTIVE_BOOKING_NOT_FOUND');
      if (['/drivers/me', '/drivers/me/vehicles', '/drivers/me/active-vehicle'].includes(path)) return error(404, 'DRIVER_NOT_FOUND');
    }
    throw new Error(`Unexpected business request in auth fixture: ${path}`);
  });
  return state;
}
