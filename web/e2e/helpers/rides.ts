import type { Page } from '@playwright/test';
import { bookingFixture } from './bookings';
import { listStatuses, type BookingList, type BookingListItem, type BookingScope } from '../../src/features/booking/list-api';

export function rideItem(index: number, status = 'SEARCHING'): BookingListItem {
  return { bookingId: `50000000-0000-4000-8000-${String(index).padStart(12, '0')}`, quoteId: `40000000-0000-4000-8000-${String(index === 5 ? 1 : index).padStart(12, '0')}`,
    status, createdAt: new Date(Date.UTC(2026, 9, 26, 10) - index * 60_000).toISOString(), paymentMethod: 'CASH', vehicleCategory: 'ECONOMY', currency: 'EUR', grossTotal: 6.15 };
}
export async function emptyRides(page: Page) {
  await page.route('**/api/v1/bookings?*', route => route.fulfill({ json: { items: [], nextCursor: null } }));
}
// Explicit synthetic I08 HTTP contract. No real backend, address or vehicle data.
export async function ridesFixture(page: Page) {
  const fixture = await bookingFixture(page);
  const state = { rows: [rideItem(5), rideItem(6, 'ASSIGNED'), rideItem(7, 'COMPLETED'), rideItem(8, 'CANCELLED'), rideItem(9, 'EXPIRED'), rideItem(10, 'ABORTED')],
    calls: [] as { scope: BookingScope; cursor: string | null; query: string; method: string }[], holds: {} as Partial<Record<BookingScope, Promise<void>>>,
    status: 200, offline: false, override: undefined as unknown, transform: null as ((page: BookingList, cursor: string | null) => BookingList) | null };
  await page.route('**/api/v1/bookings?*', async route => {
    const url = new URL(route.request().url()), scope = url.searchParams.get('scope') as BookingScope, cursor = url.searchParams.get('cursor');
    state.calls.push({ scope, cursor, query: url.search, method: route.request().method() });
    const rows = state.rows.map(item => item.bookingId === fixture.booking.view.bookingId ? { ...item, status: fixture.booking.view.status } : item)
      .filter(item => (listStatuses[scope] as readonly string[]).includes(item.status));
    const offset = cursor === null ? 0 : Number(cursor.slice('synthetic_cursor_'.length));
    let value: BookingList = { items: structuredClone(rows.slice(offset, offset + 20)), nextCursor: rows.length > offset + 20 ? `synthetic_cursor_${offset + 20}` : null };
    if (state.transform) value = state.transform(value, cursor);
    const status = state.status, response = state.override === undefined ? value : structuredClone(state.override), offline = state.offline;
    if (state.holds[scope]) await state.holds[scope];
    if (offline) return route.abort('failed');
    if (status !== 200) return route.fulfill({ status, json: { status, code: status === 400 ? 'INVALID_REQUEST' : status === 503 ? 'BOOKINGS_UNAVAILABLE' : 'FORBIDDEN', message: 'Synthetic test' } });
    return route.fulfill({ json: response });
  });
  return { ...fixture, rides: state };
}
