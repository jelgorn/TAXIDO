import type { Page } from '@playwright/test';
import { authFixture, customer } from './auth';
import type { CustomerProfile } from '../../src/features/profile/api';

// Synthetic contract fixtures only: no real account, database, Google or contact details.
export const customerProfile: CustomerProfile = { customerId: '30000000-0000-4000-8000-000000000003', accountId: customer.accountId,
  firstName: 'Test', lastName: 'Customer', phoneNumber: '+421905123456', preferredLanguage: 'sk',
  createdAt: '2026-10-26T10:00:00Z', updatedAt: '2026-10-26T10:00:00Z' };

export async function profileFixture(page: Page, initial: CustomerProfile | null = customerProfile) {
  const auth = await authFixture(page, customer);
  const state = { profile: initial, reads: 0, writes: [] as { method: string; body: Record<string, unknown>; csrf: string | undefined }[],
    readStatus: 200, readCode: 'CUSTOMERS_UNAVAILABLE', readOffline: false, writeStatus: 200, writeCode: 'INVALID_REQUEST', responseLoss: false,
    holdRead: null as Promise<void> | null, holdWrite: null as Promise<void> | null };
  await page.route('**/api/v1/customers/me', async route => {
    const method = route.request().method();
    const error = (status: number, code: string) => route.fulfill({ status, json: { status, code, message: 'Synthetic error' } });
    if (method === 'GET') {
      state.reads++;
      const profile = state.profile;
      if (state.holdRead) await state.holdRead;
      if (state.readOffline) return route.abort('failed');
      if (state.readStatus !== 200) return error(state.readStatus, state.readCode);
      return profile ? route.fulfill({ json: profile }) : error(404, 'CUSTOMER_NOT_FOUND');
    }
    const body = route.request().postDataJSON();
    const csrf = route.request().headers()['x-test-csrf'];
    state.writes.push({ method, body, csrf });
    if (csrf !== `synthetic_${auth.csrf}`) return error(403, 'CSRF_INVALID');
    const previous = state.profile;
    if (state.holdWrite) await state.holdWrite;
    if (state.writeStatus >= 400) return error(state.writeStatus, state.writeCode);
    const created = !previous;
    const profile = method === 'PATCH' || created ? { ...(previous ?? customerProfile), ...body } : previous;
    if (state.profile === previous) state.profile = profile;
    if (state.responseLoss) return route.abort('failed');
    return route.fulfill({ status: method === 'POST' && created ? 201 : 200, json: profile });
  });
  return { auth, state };
}
