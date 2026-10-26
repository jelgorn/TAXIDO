import { expect, type Page } from '@playwright/test';
import { activeBooking, at, bookingId } from '../../src/test/driver-fixtures';
import { driverFixture } from './driver';
// Explicit mock backend only. Real Spring/PostgreSQL coverage lives in e2e-real.
export async function activeRideFixture(page: Page) {
  const base = await driverFixture(page);
  base.state.active = structuredClone(activeBooking);
  const ride = { contactId: bookingId, contactError: 0, commandError: 0, loseNext: false, malformed: false,
    posts: [] as string[], receipts: new Map<string, unknown>() };
  await page.route('**/api/v1/drivers/me/active-booking/customer-contact', route => {
    if (ride.contactError || !base.state.active) { const status = ride.contactError || 404; return route.fulfill({ status, json: { status, code: 'FULFILLMENT_NOT_FOUND', message: 'Synthetic mock error' } }); }
    return route.fulfill({ json: { bookingId: ride.contactId, customer: { name: ride.contactId === bookingId ? 'Synthetic I18 A' : 'Synthetic I18 B', phoneNumber: '+421900000000' } } });
  });
  await page.route('**/api/v1/drivers/me/bookings/*/*', async route => {
    const request = route.request(), path = new URL(request.url()).pathname, parts = path.split('/'), id = parts.at(-2)!, operation = parts.at(-1)!;
    expect(request.method()).toBe('POST'); expect(request.postData()).toBeNull(); expect(request.headers().authorization).toBeUndefined(); expect(request.headers()['idempotency-key']).toBeUndefined(); expect(request.headers()['x-test-csrf']).toBeTruthy(); ride.posts.push(path);
    if (ride.commandError) return route.fulfill({ status: ride.commandError, json: { status: ride.commandError, code: 'BOOKING_STATE_CONFLICT', message: 'Synthetic' } });
    let response = ride.receipts.get(id);
    if (!response) {
      expect(base.state.active?.bookingId).toBe(id);
      if (operation === 'complete') { response = { ...base.state.active, stops: undefined, status: 'COMPLETED', arrivedAt: at, startedAt: at, completedAt: at, completed: true }; ride.receipts.set(id, response); base.state.active = null; }
      else { Object.assign(base.state.active!, { status: operation === 'arrive' ? 'ARRIVED' : 'IN_PROGRESS', arrivedAt: at, startedAt: operation === 'start' ? at : null }); response = base.state.active; }
    }
    if (ride.loseNext) { ride.loseNext = false; return route.abort('failed'); }
    return route.fulfill({ json: ride.malformed ? { ...response as object, completed: false } : response });
  });
  return { ...base, ride };
}
export async function confirmStep(page: Page, label: string) {
  await page.getByRole('button', { name: label, exact: true }).click();
  await page.getByRole('region', { name: `Potvrdenie: ${label}`, exact: true }).getByRole('button', { name: `Áno, ${label.toLocaleLowerCase('sk-SK')}`, exact: true }).click();
}
