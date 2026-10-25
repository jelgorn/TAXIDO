import type { Page } from '@playwright/test';

// Synthetic backend contract fixture. This is not a real backend E2E.
export const customer = { accountId: '10000000-0000-4000-8000-000000000001', email: 'customer@example.test', roles: ['CUSTOMER'] };
export const driver = { accountId: '20000000-0000-4000-8000-000000000002', email: 'driver@example.test', roles: ['DRIVER'] };
export type FixtureIdentity = typeof customer;

export async function authFixture(page: Page, initial: FixtureIdentity | null = null) {
  const state = { account: initial, nextAccount: customer, refreshAccount: initial, expired: false, loginStatus: 204,
    refreshStatus: 204, logoutStatus: 204, refreshes: 0, logins: 0, csrf: 0, logoutCalls: 0, csrfHeaders: [] as string[], offline: false };
  await page.route('**/api/v1/**', async route => {
    const path = new URL(route.request().url()).pathname.replace('/api/v1', '');
    const json = (body: unknown, status = 200) => route.fulfill({ status, json: body });
    const error = (status: number, code = 'UNAUTHENTICATED') => json({ status, code, message: 'Synthetic response' }, status);
    if (state.offline) return route.abort('failed');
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
    throw new Error(`Unexpected business request in auth fixture: ${path}`);
  });
  return state;
}
