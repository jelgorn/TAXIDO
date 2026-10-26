import { expect, it, vi } from 'vitest';
import { AuthSession } from '../auth/session';
import { ApiError } from '../../shared/api/http';
import { listMessage, parseBookingList, readBookingList } from './list-api';

const item = () => ({ bookingId: '50000000-0000-4000-8000-000000000005', quoteId: '40000000-0000-4000-8000-000000000001', status: 'SEARCHING', createdAt: '2026-10-26T10:00:00.123456Z', paymentMethod: 'CASH', vehicleCategory: 'ECONOMY', currency: 'EUR', grossTotal: 6.15 });
it('accepts exactly the eight I08 fields, preserves order, an empty page and explicit null', () => {
  expect(parseBookingList({ items: [item()], nextCursor: null }, 'ACTIVE')).toEqual({ items: [item()], nextCursor: null });
  expect(parseBookingList({ items: [], nextCursor: null }, 'HISTORY')).toEqual({ items: [], nextCursor: null });
});
it.each(['ASSIGNED', 'ARRIVED', 'IN_PROGRESS', 'COMPLETED', 'CANCELLED', 'EXPIRED', 'ABORTED'])('validates scope for %s', status => {
  const scope = ['ASSIGNED', 'ARRIVED', 'IN_PROGRESS'].includes(status) ? 'ACTIVE' : 'HISTORY';
  expect(parseBookingList({ items: [{ ...item(), status }], nextCursor: null }, scope).items[0].status).toBe(status);
  expect(() => parseBookingList({ items: [{ ...item(), status }], nextCursor: null }, scope === 'ACTIVE' ? 'HISTORY' : 'ACTIVE')).toThrow();
});
it.each(['missing', 'extra', 'uuid', 'quote', 'waiting', 'category', 'currency', 'payment', 'amount', 'infinite', 'timestamp', 'overflow-day'])('rejects invalid item %s', mode => {
  const value: Record<string, unknown> = item();
  if (mode === 'missing') delete value.quoteId;
  if (mode === 'extra') value.contact = { name: 'secret' };
  if (mode === 'uuid') value.bookingId = 'bad';
  if (mode === 'quote') value.quoteId = null;
  if (mode === 'waiting') value.status = 'WAITING_PAYMENT';
  if (mode === 'category') value.vehicleCategory = 'UNKNOWN';
  if (mode === 'currency') value.currency = 'USD';
  if (mode === 'payment') value.paymentMethod = 'CARD';
  if (mode === 'amount') value.grossTotal = '6.15';
  if (mode === 'infinite') value.grossTotal = Infinity;
  if (mode === 'timestamp') value.createdAt = 'tomorrow';
  if (mode === 'overflow-day') value.createdAt = '2026-02-31T10:00:00Z';
  expect(() => parseBookingList({ items: [value], nextCursor: null }, 'ACTIVE')).toThrow();
});
it.each([{}, { items: [], nextCursor: undefined }, { items: [], nextCursor: '' }, { items: [], nextCursor: 'bad&owner=x' }, { items: [], nextCursor: 'a'.repeat(513) }, { items: {}, nextCursor: null }, { items: [], nextCursor: null, totalCount: 0 }])('rejects invalid envelope without synthesizing empty results', value => {
  expect(() => parseBookingList(value, 'ACTIVE')).toThrow();
});
it('uses authenticated GET with default 20, no owner filter/body, and passes the cursor unchanged', async () => {
  const session = new AuthSession(), opaque = 'opaque_Cursor-Only', request = vi.spyOn(session, 'request').mockResolvedValue({ items: [item()], nextCursor: opaque });
  await readBookingList(session, 'ACTIVE', new AbortController().signal);
  expect(request).toHaveBeenCalledExactlyOnceWith('/bookings?scope=ACTIVE&limit=20', expect.objectContaining({ method: 'GET', expectedStatus: 200 }));
  expect(request.mock.calls[0][1]).not.toHaveProperty('body');
  request.mockResolvedValue({ items: [], nextCursor: null });
  await readBookingList(session, 'HISTORY', new AbortController().signal, opaque);
  expect(request.mock.calls[1][0]).toBe('/bookings?scope=HISTORY&limit=20&cursor=opaque_Cursor-Only');
});
it('rejects oversized pages and invalid outbound input before sending', async () => {
  expect(() => parseBookingList({ items: Array.from({ length: 21 }, item), nextCursor: null }, 'ACTIVE')).toThrow();
  const session = new AuthSession(), request = vi.spyOn(session, 'request');
  await expect(readBookingList(session, 'ACTIVE', new AbortController().signal, '', 51)).rejects.toThrow(); expect(request).not.toHaveBeenCalled();
});
it.each([400, 401, 403, 503])('keeps HTTP %s errors explicit and never echoes server text', async status => {
  const session = new AuthSession(), error = new ApiError(status, 'SYNTHETIC_ERROR', 'SERVER_SECRET');
  const request = vi.spyOn(session, 'request').mockRejectedValue(error);
  await expect(readBookingList(session, 'ACTIVE', new AbortController().signal)).rejects.toBe(error);
  expect(request).toHaveBeenCalledTimes(1); expect(listMessage(error)).not.toContain('SERVER_SECRET'); expect(listMessage(error).length).toBeGreaterThan(10);
});
