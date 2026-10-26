import type { Page } from '@playwright/test';
import { profileFixture } from './profile';
import type { QuoteRequest } from '../../src/features/route/draft';

// Deliberate synthetic quote contract. No real Google route, production tariff or price.
export async function quoteFixture(page: Page) {
  const { auth, state: profile } = await profileFixture(page);
  const state = { posts: [] as { body: QuoteRequest; csrf: string | undefined }[], reads: 0, finished: 0,
    status: 201, code: 'ROUTING_UNAVAILABLE', offline: false, hold: null as Promise<void> | null,
    ttl: 300_000, gross: 6.15, malformed: false, last: null as Record<string, unknown> | null };
  function snapshot(body: QuoteRequest, id: string) {
    return { quoteId: id, ownerAccountId: auth.account?.accountId,
      route: { request: { pickup: body.pickup, dropoff: body.dropoff, stops: body.stops }, distanceMeters: 5000, durationSeconds: 600, provider: 'google_TEST_STUB' },
      tariff: { serviceType: body.serviceType, vehicleCategory: body.vehicleCategory, currency: 'EUR' }, currency: 'EUR',
      breakdown: { grossTotal: state.gross, netTotal: 5, vatTotal: 1.15, vatPercent: 23 },
      createdAt: new Date(Date.now() - 1000).toISOString(), expiresAt: new Date(Date.now() + state.ttl).toISOString() };
  }
  await page.route('**/api/v1/quotes**', async route => {
    if (route.request().method() === 'GET') { state.reads++; return route.fulfill({ json: state.last }); }
    const body = route.request().postDataJSON() as QuoteRequest;
    const csrf = route.request().headers()['x-test-csrf']; state.posts.push({ body, csrf });
    const result = snapshot(body, `40000000-0000-4000-8000-${String(state.posts.length).padStart(12, '0')}`);
    if (state.hold) await state.hold;
    state.finished++;
    if (state.offline) return route.abort('failed');
    if (csrf !== `synthetic_${auth.csrf}`) return route.fulfill({ status: 403, json: { status: 403, code: 'CSRF_INVALID', message: 'Synthetic test' } });
    if (state.status >= 400) return route.fulfill({ status: state.status, json: { status: state.status, code: state.code, message: 'Synthetic test' } });
    state.last = result;
    return route.fulfill({ status: 201, json: state.malformed ? { price: 0.01 } : result });
  });
  await page.route('**/api/v1/bookings**', () => { throw new Error('I06 must not call Booking API'); });
  return { auth, profile, state };
}
