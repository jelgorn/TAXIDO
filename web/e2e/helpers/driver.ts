import type { Page } from '@playwright/test';
import { authFixture, driver } from './auth';
import { acceptance, activeBooking, at, offer, otherOfferId, profile, vehicle } from '../../src/test/driver-fixtures';
// Explicit mock backend. No Spring/PostgreSQL integration evidence is supplied by this fixture.
export async function driverFixture(page: Page, identity: typeof driver | null = driver) {
  const auth = await authFixture(page, identity);
  const state = { profile: { ...profile }, vehicle: { ...vehicle }, missingProfile: false, noVehicle: false, offers: [{ ...offer }], hasNext: false, nextOffers: [{ ...offer, offerId: otherOfferId }], active: null as typeof activeBooking | null,
    readError: 0, detailError: 0, commandError: 0, loseCommand: false, holdReconciliation: false, presenceLoss: false,
    requests: [] as string[], presence: [] as unknown[], decisions: [] as { path: string; body: string | null; key?: string }[] };
  await page.route('**/api/v1/drivers/me**', async route => {
    const request = route.request(), url = new URL(request.url()), path = url.pathname.replace('/api/v1', '');
    state.requests.push(`${request.method()} ${path}${url.search}`);
    const json = (value: unknown) => route.fulfill({ json: value });
    const error = (status: number, code: string) => route.fulfill({ status, json: { status, code, message: 'Synthetic mock error' } });
    if (!auth.account || auth.expired) return error(401, 'UNAUTHENTICATED');
    if (!auth.account.roles.includes('DRIVER')) return error(403, 'FORBIDDEN');
    if (request.method() === 'GET' && state.readError) return error(state.readError, state.readError === 403 ? 'FORBIDDEN' : 'DISPATCH_UNAVAILABLE');
    if (path === '/drivers/me') return state.missingProfile ? error(404, 'DRIVER_NOT_FOUND') : json({ ...state.profile, accountId: auth.account.accountId });
    if (path === '/drivers/me/active-vehicle') return state.noVehicle ? error(404, 'ACTIVE_VEHICLE_NOT_FOUND') : json(state.vehicle);
    if (path === '/drivers/me/vehicles') return json(state.noVehicle ? [] : [{ assignmentId: vehicle.vehicleId, vehicle: state.vehicle, assignedAt: at, endedAt: null }]);
    if (path === '/drivers/me/active-booking') return state.active && !state.holdReconciliation ? json(state.active) : error(404, 'ACTIVE_BOOKING_NOT_FOUND');
    if (path === '/drivers/me/active-booking/customer-contact') return error(404, 'FULFILLMENT_NOT_FOUND');
    if (path === '/drivers/me/offers') return json({ items: url.searchParams.get('page') === '0' ? state.offers : state.nextOffers, page: Number(url.searchParams.get('page')), size: 20, hasNext: url.searchParams.get('page') === '0' && state.hasNext });
    if (request.method() === 'PATCH' || request.method() === 'POST') {
      if (request.headers()['x-test-csrf'] !== `synthetic_${auth.csrf}`) return error(403, 'CSRF_INVALID');
      if (path.endsWith('/presence')) {
        state.presence.push(request.postDataJSON()); state.profile.online = request.postDataJSON().online;
        if (state.presenceLoss) { state.presenceLoss = false; return route.abort('failed'); } return json({ ...state.profile, accountId: auth.account.accountId });
      }
      state.decisions.push({ path, body: request.postData(), key: request.headers()['idempotency-key'] });
      if (state.commandError) return error(state.commandError, state.commandError === 409 ? 'OFFER_NOT_ACTIONABLE' : 'DISPATCH_UNAVAILABLE');
      const item = [...state.offers, ...state.nextOffers].find(item => path.includes(item.offerId))!;
      if (path.endsWith('/accept')) { item.status = 'ACCEPTED'; item.effectiveStatus = 'ACCEPTED'; item.actionable = false; item.respondedAt = at; state.active = { ...activeBooking, bookingId: item.bookingId }; }
      else { item.status = 'DECLINED'; item.effectiveStatus = 'DECLINED'; item.actionable = false; item.respondedAt = at; }
      if (state.loseCommand) { state.loseCommand = false; return route.abort('failed'); }
      return json(path.endsWith('/accept') ? { ...acceptance, acceptedOfferId: item.offerId, bookingId: item.bookingId } : item);
    }
    if (path.includes('/offers/')) {
      if (state.detailError) return error(state.detailError, 'OFFER_NOT_FOUND');
      const item = [...state.offers, ...state.nextOffers].find(item => path.endsWith(item.offerId)); if (!item) return error(404, 'OFFER_NOT_FOUND');
      return json(state.holdReconciliation ? { ...item, status: 'OFFERED', effectiveStatus: 'OFFERED', actionable: true } : item);
    }
    throw new Error(`Unexpected I17 mock request ${path}`);
  });
  return { state, auth };
}
