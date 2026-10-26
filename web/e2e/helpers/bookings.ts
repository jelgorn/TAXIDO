import type { Page } from '@playwright/test';
import { quoteFixture } from './quotes';
import type { BookingView } from '../../src/features/booking/api';

export const bookingId = '50000000-0000-4000-8000-000000000005';
export function bookingSnapshot(): BookingView {
  return { bookingId, customerId: '30000000-0000-4000-8000-000000000003', quoteId: '40000000-0000-4000-8000-000000000001', status: 'SEARCHING', paymentMethod: 'CASH', createdAt: new Date().toISOString(),
    contact: { name: 'Test Customer', phoneNumber: '+421905123456' },
    price: { tariffVersionId: '60000000-0000-4000-8000-000000000006', vehicleCategory: 'ECONOMY', currency: 'EUR', netTotal: 5, vatTotal: 1.15, grossTotal: 6.15 },
    stops: [{ position: 0, kind: 'PICKUP', latitude: 48.1, longitude: 17.1 }, { position: 1, kind: 'DROPOFF', latitude: 48.4, longitude: 17.4 }] };
}
export async function bookingFixture(page: Page) {
  const quote = await quoteFixture(page);
  const state = { view: bookingSnapshot(), posts: [] as { key: string | undefined; body: unknown; csrf: string | undefined }[], reads: 0, cancels: [] as (string | null)[],
    status: 201, code: 'QUOTE_ALREADY_USED', lost: false, hold: null as Promise<void> | null, cancelStatus: 200, cancelLost: false, cancelHold: null as Promise<void> | null,
    readStatus: 200, readHold: null as Promise<void> | null, activeReads: 0, maxReads: 0, receipts: new Map<string, BookingView>() };
  await page.route('**/api/v1/bookings**', async route => {
    const request = route.request(), method = request.method(), path = new URL(request.url()).pathname;
    const error = (status: number, code: string) => route.fulfill({ status, json: { status, code, message: 'Synthetic test' } });
    if (method === 'GET') {
      state.reads++; state.activeReads++; state.maxReads = Math.max(state.maxReads, state.activeReads);
      const view = structuredClone(state.view);
      if (state.readHold) await state.readHold;
      state.activeReads--;
      return state.readStatus === 200 ? route.fulfill({ json: view }) : error(state.readStatus, state.readStatus === 404 ? 'BOOKING_NOT_FOUND' : state.readStatus === 429 ? 'RATE_LIMITED' : 'BOOKINGS_UNAVAILABLE');
    }
    const csrf = request.headers()['x-test-csrf'];
    if (path.endsWith('/cancel')) {
      state.cancels.push(request.postData());
      if (state.cancelHold) await state.cancelHold;
      if (state.cancelStatus !== 200) { state.view.status = 'ASSIGNED'; return error(state.cancelStatus, 'BOOKING_STATE_CONFLICT'); }
      state.view.status = 'CANCELLED';
      return state.cancelLost ? route.abort('failed') : route.fulfill({ json: state.view });
    }
    const key = request.headers()['idempotency-key']; state.posts.push({ key, body: request.postDataJSON(), csrf });
    if (csrf !== `synthetic_${quote.auth.csrf}`) return error(403, 'CSRF_INVALID');
    if (state.status !== 201) return error(state.status, state.code);
    if (!key) return error(400, 'INVALID_IDEMPOTENCY_KEY');
    if (!state.receipts.has(key)) state.receipts.set(key, structuredClone(state.view));
    if (state.hold) await state.hold;
    return state.lost ? route.abort('failed') : route.fulfill({ status: 201, json: state.receipts.get(key) });
  });
  return { ...quote, booking: state };
}
export async function quoteReady(page: Page) {
  await page.goto('/jazda');
  for (const [label, value] of [['Vyzdvihnutie: zemepisná šírka', '48.1'], ['Vyzdvihnutie: zemepisná dĺžka', '17.1'], ['Cieľ: zemepisná šírka', '48.4'], ['Cieľ: zemepisná dĺžka', '17.4']]) await page.getByLabel(label, { exact: true }).fill(value);
  await page.getByRole('button', { name: 'Zistiť cenu', exact: true }).click();
}
export async function confirmCash(page: Page) {
  await page.getByRole('button', { name: 'Pokračovať na potvrdenie jazdy' }).click();
  await page.getByRole('checkbox', { name: 'Potvrdzujem objednávku a platbu v hotovosti.' }).check();
  await page.getByRole('button', { name: 'Potvrdiť objednávku s platbou v hotovosti' }).click();
}
