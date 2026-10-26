import type { Page } from '@playwright/test';
import { authFixture } from './auth';

// Explicit mock backend; these fixtures provide no Spring/PostgreSQL integration evidence.
export const admin = { accountId: '90000000-0000-4000-8000-000000000009', email: 'admin@example.test', roles: ['ADMIN'] };
export const bookingA = '10000000-0000-4000-8000-000000000001', bookingB = '10000000-0000-4000-8000-000000000002';
export const driverA = '20000000-0000-4000-8000-000000000001', driverB = '20000000-0000-4000-8000-000000000002', vehicle = '30000000-0000-4000-8000-000000000001';
export const at = '2026-10-26T10:00:00Z', queueCursor = 'q'.repeat(39), candidateCursor = 'c'.repeat(23);
export const queueItem = (bookingId = bookingA) => ({ bookingId, status: 'SEARCHING', createdAt: at, searchDeadline: null, vehicleCategory: 'ECONOMY', paymentMethod: 'CASH', ready: true, unavailableReason: null });
export const candidate = (driverId = driverA) => ({ driverId, vehicleId: vehicle, vehicleCategory: 'ECONOMY', fleetId: null, eligibleSnapshot: true });
export async function dispatchFixture(page: Page, identity: typeof admin | null = admin) {
  const auth = await authFixture(page, identity);
  const state = { queue: [queueItem()], queueNext: null as string | null, nextQueue: [queueItem(bookingB)], loop: false, queueError: 0, candidateError: 0, ready: true, candidates: [candidate()], candidateNext: null as string | null,
    queues: [] as string[], candidateQueries: [] as string[], offers: [] as { bookingId: string; driverId: string }[], offerError: 0, loseOffer: false, created: false,
    aborts: [] as { body: unknown; key: string }[], abortError: '', loseAbort: false, aborted: false, recovery404: false };
  await page.route('**/api/v1/admin/**', async route => {
    const request = route.request(), url = new URL(request.url()), path = url.pathname;
    const error = (status: number, code: string) => route.fulfill({ status, json: { status, code, message: 'Synthetic mock error' } });
    if (!auth.account?.roles.includes('ADMIN')) return error(403, 'FORBIDDEN');
    if (path.endsWith('/dispatch/queue')) {
      state.queues.push(url.search);
      if (state.queueError) return error(state.queueError, state.queueError === 403 ? 'FORBIDDEN' : 'DISPATCH_UNAVAILABLE');
      const more = url.searchParams.has('cursor');
      return route.fulfill({ json: { items: more ? [...state.queue, ...state.nextQueue] : state.queue, nextCursor: more ? state.loop ? state.queueNext : null : state.queueNext } });
    }
    if (path.endsWith('/candidates')) {
      state.candidateQueries.push(url.search);
      if (state.candidateError) return error(state.candidateError, state.candidateError === 404 ? 'BOOKING_NOT_FOUND' : 'DISPATCH_UNAVAILABLE');
      return route.fulfill({ json: { items: state.ready ? state.candidates : [], nextCursor: state.ready ? state.candidateNext : null, ready: state.ready, unavailableReason: state.ready ? null : 'DISPATCH_DISABLED' } });
    }
    if (request.method() === 'POST') {
      if (request.headers()['x-test-csrf'] !== `synthetic_${auth.csrf}`) return error(403, 'CSRF_INVALID');
      if (path.endsWith('/dispatch/offers')) {
        state.offers.push(request.postDataJSON());
        if (state.offerError) return error(state.offerError, state.offerError === 409 ? 'CANDIDATE_NOT_ELIGIBLE' : 'DISPATCH_UNAVAILABLE');
        const created = !state.created; state.created = true;
        if (state.loseOffer) { state.loseOffer = false; return route.abort('failed'); }
        return route.fulfill({ status: created ? 201 : 200, json: { ...request.postDataJSON(), offerId: vehicle, vehicleId: vehicle, status: 'OFFERED', effectiveStatus: 'OFFERED', actionable: true, createdAt: at, expiresAt: at, unavailabilityReason: null, created } });
      }
      if (path.endsWith('/abort')) {
        state.aborts.push({ body: request.postDataJSON(), key: request.headers()['idempotency-key'] });
        if (state.abortError) return error(409, state.abortError);
        state.aborted = true;
        if (state.loseAbort) { state.loseAbort = false; return route.abort('failed'); }
        return route.fulfill({ json: { bookingId: bookingA, previousStatus: 'ASSIGNED', status: 'ABORTED', abortedAt: at, capacityReleased: true, decisionId: vehicle } });
      }
    }
    if (path.includes('/bookings/')) {
      if (state.aborted || state.recovery404) return error(404, 'BOOKING_NOT_FOUND');
      return route.fulfill({ json: { bookingId: bookingA, status: 'ASSIGNED', createdAt: at, arrivedAt: null, startedAt: null, driverId: driverA, vehicleId: vehicle, capacityReserved: true } });
    }
    throw new Error(`Unexpected mock dispatch request ${path}`);
  });
  return { state, auth };
}
export async function chooseOffer(page: Page, booking = bookingA, driver = driverA) {
  await page.getByRole('button', { name: `Vybrať objednávku ${booking}`, exact: true }).click();
  await page.getByRole('button', { name: `Vybrať vodiča ${driver}`, exact: true }).click();
}
export async function prepareAbort(page: Page) {
  await page.getByLabel('Booking ID (UUID)', { exact: true }).fill(bookingA); await page.getByRole('button', { name: 'Načítať recovery detail' }).click();
  await page.getByLabel('Dôvod ukončenia').selectOption('DRIVER_UNAVAILABLE'); await page.getByRole('button', { name: 'Pripraviť ukončenie jazdy' }).click();
}
