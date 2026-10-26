import { beforeEach, expect, it, vi } from 'vitest';
import { AuthSession } from '../auth/session';
import { ApiError } from '../../shared/api/http';
import { activeBooking, at, bookingId, driverAccount, driverId, vehicleId } from '../../test/driver-fixtures';
import { fulfillRide, parseCompletion, parseContact, parseRide, readRide } from './fulfillment';
import { loadPending, parsePending, savePending, type LifecycleIntent } from './pending';
const identity = { bookingId, driverId, vehicleId };
const completion = { ...identity, status: 'COMPLETED', arrivedAt: at, startedAt: at, completedAt: at, completed: true };
const intent: LifecycleIntent = { ...identity, accountId: driverAccount, kind: 'lifecycle', operation: 'COMPLETE', createdAt: at };
beforeEach(() => { vi.restoreAllMocks(); sessionStorage.clear(); });
it.each(['ASSIGNED', 'ARRIVED', 'IN_PROGRESS'])('retains exact stops and validates %s timestamps', status => {
  const ride = { ...activeBooking, status, arrivedAt: status === 'ASSIGNED' ? null : at, startedAt: status === 'IN_PROGRESS' ? at : null };
  expect(parseRide(ride)).toEqual(ride); expect(parseRide(ride).stops[0].latitude).toBe(48.123456);
});
it.each([{ status: 'COMPLETED' }, { status: 'ARRIVED' }, { status: 'IN_PROGRESS', arrivedAt: at }, { arrivedAt: at }, { startedAt: at }, { stops: [] }, { stops: Array(11).fill(activeBooking.stops[0]) }])('rejects invalid ride %j', patch => expect(() => parseRide({ ...activeBooking, ...patch })).toThrow());
it.each([{ position: 1 }, { kind: 'VIA' }, { latitude: 91 }, { longitude: -181 }, { latitude: Infinity }, { longitude: '17' }])('rejects invalid exact stop %j', patch => {
  expect(() => parseRide({ ...activeBooking, stops: [{ ...activeBooking.stops[0], ...patch }, activeBooking.stops[1]] })).toThrow();
});
it('accepts ordered vias and geographic boundaries, rejects misplaced dropoff', () => {
  const stops = [{ position: 0, kind: 'PICKUP', latitude: -90, longitude: -180 }, { position: 1, kind: 'VIA', latitude: 90, longitude: 180 }, { position: 2, kind: 'DROPOFF', latitude: 0, longitude: 0 }];
  expect(parseRide({ ...activeBooking, stops }).stops).toEqual(stops); expect(() => parseRide({ ...activeBooking, stops: stops.toReversed() })).toThrow();
});
it('rejects timestamp inversion even within one millisecond', () => {
  expect(() => parseRide({ ...activeBooking, status: 'IN_PROGRESS', arrivedAt: at, startedAt: '2026-10-26T10:00:00.123455Z' })).toThrow();
  expect(() => parseCompletion({ ...completion, completedAt: '2026-10-26T10:00:00.123455Z' }, identity)).toThrow();
});
it.each(Object.keys(completion))('requires CompletionView.%s', field => {
  const value: Record<string, unknown> = { ...completion }; delete value[field]; expect(() => parseCompletion(value, identity)).toThrow();
});
it.each([{ bookingId: vehicleId }, { driverId: vehicleId }, { vehicleId: driverId }, { status: 'IN_PROGRESS' }, { completed: false }, { completed: 'true' }, { completedAt: '2026-02-30T00:00:00Z' }])('rejects invalid completion %j', patch => expect(() => parseCompletion({ ...completion, ...patch }, identity)).toThrow());
it('projects contact only for the expected booking, with a safe telephone value', () => {
  const contact = { bookingId, customer: { name: 'Synthetic I18', phoneNumber: '+421900000000', email: 'discard@example.test' } };
  expect(parseContact(contact, bookingId)).toEqual({ bookingId, customer: { name: 'Synthetic I18', phoneNumber: '+421900000000' } });
  for (const value of [{ ...contact, bookingId: vehicleId }, { ...contact, customer: { name: '', phoneNumber: '+421900000000' } }, { ...contact, customer: { name: 'Test', phoneNumber: 'javascript:alert(1)' } }, { ...contact, customer: { name: 'Test\nsecret', phoneNumber: '+421900000000' } }]) expect(() => parseContact(value, bookingId)).toThrow();
});
it('extends the same pending slot with minimal immutable lifecycle metadata and rejects PII', () => {
  savePending(intent); expect(loadPending(driverAccount)).toEqual(intent); expect(loadPending(vehicleId)).toBeNull(); expect(Object.isFrozen(loadPending(driverAccount))).toBe(true);
  for (const patch of [{ customer: 'private' }, { stops: activeBooking.stops }, { operation: 'ABORT' }, { accountId: vehicleId }]) expect(() => parsePending({ ...intent, ...patch }, driverAccount)).toThrow();
});
it('uses no body, key or client status on lifecycle commands, validates original identities', async () => {
  const session = new AuthSession(), request = vi.spyOn(session, 'request').mockResolvedValue(completion), signal = new AbortController().signal;
  expect(await fulfillRide(session, intent, signal)).toEqual(completion);
  expect(request.mock.calls[0]).toEqual([`/drivers/me/bookings/${bookingId}/complete`, expect.objectContaining({ method: 'POST', expectedStatus: 200, signal: expect.any(AbortSignal) })]);
  expect(request.mock.calls[0][1]).not.toHaveProperty('body'); expect(request.mock.calls[0][1]).not.toHaveProperty('headers');
  request.mockResolvedValue({ ...completion, bookingId: vehicleId }); await expect(fulfillRide(session, intent, signal)).rejects.toThrow();
  request.mockResolvedValue({ ...activeBooking, status: 'ARRIVED', arrivedAt: at }); await fulfillRide(session, { ...intent, operation: 'ARRIVE' }, signal);
  request.mockResolvedValue({ ...activeBooking, status: 'IN_PROGRESS', arrivedAt: at, startedAt: at }); await fulfillRide(session, { ...intent, operation: 'START' }, signal);
});
it('only interprets the documented active 404 as empty', async () => {
  const session = new AuthSession(), request = vi.spyOn(session, 'request'), signal = new AbortController().signal;
  request.mockRejectedValue(new ApiError(404, 'ACTIVE_BOOKING_NOT_FOUND', 'synthetic')); expect(await readRide(session, signal)).toBeNull();
  request.mockRejectedValue(new ApiError(404, 'BOOKING_NOT_FOUND', 'synthetic')); await expect(readRide(session, signal)).rejects.toThrow();
});
