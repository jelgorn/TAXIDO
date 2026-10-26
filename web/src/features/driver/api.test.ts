import { beforeEach, expect, it, vi } from 'vitest';
import { AuthSession } from '../auth/session';
import { ApiError } from '../../shared/api/http';
import { acceptance, activeBooking, at, driverAccount, driverId, offer, offerId, otherOfferId, profile, vehicle, vehicleId, bookingId } from '../../test/driver-fixtures';
import { decideOffer, driverMessage, parseAcceptance, parseActive, parseDriver, parseOffer, parsePage, parseVehicle, parseVehicles, readActive, readDriver, readOffer, readOffers, readVehicle, setPresence } from './api';
import { clearPending, loadPending, parsePending, savePending, type DriverIntent } from './pending';
const signal = () => new AbortController().signal;
beforeEach(() => { vi.restoreAllMocks(); sessionStorage.clear(); });
it('parses Java driver, vehicle, assignment and nullable timestamps', () => {
  expect(parseDriver(profile, driverAccount)).toEqual(profile); expect(parseDriver({ ...profile, approvalStatus: 'PENDING', approvedAt: null }, driverAccount).approvedAt).toBeNull();
  expect(parseVehicle(vehicle)).toEqual(vehicle); expect(parseVehicles([{ assignmentId: offerId, vehicle, assignedAt: at, endedAt: null }])[0].vehicle).toEqual(vehicle);
});
it.each(Object.keys(profile))('requires DriverView.%s', field => { const value: Record<string, unknown> = { ...profile }; delete value[field]; expect(() => parseDriver(value, driverAccount)).toThrow(); });
it.each(Object.keys(vehicle))('requires VehicleView.%s', field => { const value: Record<string, unknown> = { ...vehicle }; delete value[field]; expect(() => parseVehicle(value)).toThrow(); });
it.each([{ accountId: vehicleId }, { driverId: 'bad' }, { createdAt: '2026-02-31T10:00:00Z' }, { updatedAt: 'today' }, { approvedAt: '' }, { online: 'true' }, { approvalStatus: 'UNKNOWN' }])('rejects invalid driver %j', patch => { expect(() => parseDriver({ ...profile, ...patch }, driverAccount)).toThrow(); });
it.each([null, [], { ...vehicle, passengerCapacity: 0 }, { ...vehicle, category: 'FAKE' }, { ...vehicle, active: 'true' }, { ...vehicle, vehicleId: 'bad' }])('rejects invalid vehicle %j', value => { expect(() => parseVehicle(value)).toThrow(); });
it.each(Object.keys(offer))('requires OfferView.%s', field => { const value: Record<string, unknown> = { ...offer }; delete value[field]; expect(() => parseOffer(value)).toThrow(); });
it.each([{ offerId: 'bad' }, { bookingId: null }, { actionable: 'true' }, { respondedAt: 'bad' }, { routePrecision: 'EXACT' }, { routePreview: [] }, { routePreview: [{ ...offer.routePreview[0], latitude: 91 }, offer.routePreview[1]] }])('rejects malformed offer %j', patch => { expect(() => parseOffer({ ...offer, ...patch }, offerId)).toThrow(); });
it.each(['OFFERED', 'ACCEPTED', 'DECLINED', 'EXPIRED', 'REVOKED', 'FUTURE_STATUS'])('preserves server offer status %s without synthesizing transitions', status => { expect(parseOffer({ ...offer, status, effectiveStatus: status, actionable: false, unavailabilityReason: 'FUTURE_REASON' }).status).toBe(status); });
it('validates actual page/size envelope rather than I16 cursors', () => {
  expect(parsePage({ items: [offer], page: 2, size: 20, hasNext: true }, 2, 20).page).toBe(2);
  for (const value of [null, [], { items: [], page: 0, size: 20, hasNext: true }, { items: [], page: 2, size: 10, hasNext: true }, { items: [], page: 2, size: 20 }, { items: Array(21).fill(offer), page: 2, size: 20, hasNext: false }]) expect(() => parsePage(value, 2, 20)).toThrow();
});
const intent = { kind: 'accept' as const, offerId, bookingId, vehicleId, driverId };
it('validates acceptance against all original resource identities and confirmedAt', () => {
  expect(parseAcceptance(acceptance, intent)).toEqual(acceptance);
  for (const patch of [{ acceptedOfferId: otherOfferId }, { bookingId: vehicleId }, { driverId: vehicleId }, { vehicleId: driverId }, { status: 'OFFERED' }, { confirmedAt: 'bad' }]) expect(() => parseAcceptance({ ...acceptance, ...patch }, intent)).toThrow();
});
it('projects minimal active-booking state without retaining precise stops or contacts', () => {
  const result = parseActive(activeBooking); expect(result.status).toBe('ASSIGNED'); expect(result).not.toHaveProperty('stops'); expect(JSON.stringify(result)).not.toContain('48.123456');
  for (const patch of [{ status: 'COMPLETED' }, { arrivedAt: undefined }, { driverId: 'bad' }]) expect(() => parseActive({ ...activeBooking, ...patch })).toThrow();
});
it('sends exactly presence online and no body/key on accept or decline through AuthSession', async () => {
  const session = new AuthSession(), request = vi.spyOn(session, 'request').mockResolvedValue({ ...profile, online: true });
  await setPresence(session, driverAccount, driverId, true, signal()); expect(request.mock.calls[0]).toEqual(['/drivers/me/presence', expect.objectContaining({ method: 'PATCH', body: { online: true }, expectedStatus: 200 })]);
  request.mockResolvedValue(acceptance); await decideOffer(session, intent, signal());
  request.mockResolvedValue({ ...offer, status: 'DECLINED', actionable: false }); await decideOffer(session, { ...intent, kind: 'decline' }, signal());
  for (const [, options] of request.mock.calls.slice(1)) { expect(options?.method).toBe('POST'); expect(options).not.toHaveProperty('body'); expect(options).not.toHaveProperty('headers'); }
});
it('uses page/size default 20 and validates all outbound identifiers before HTTP', async () => {
  const session = new AuthSession(), request = vi.spyOn(session, 'request').mockResolvedValue({ items: [], page: 1, size: 20, hasNext: false });
  await readOffers(session, 1, signal()); expect(request.mock.calls[0][0]).toBe('/drivers/me/offers?page=1&size=20'); request.mockClear();
  for (const page of [-1, 0.5, 10001]) await expect(readOffers(session, page, signal())).rejects.toThrow();
  await expect(readOffers(session, 0, signal(), 101)).rejects.toThrow(); await expect(readOffer(session, 'bad', signal())).rejects.toThrow(); await expect(decideOffer(session, { ...intent, offerId: 'bad' }, signal())).rejects.toThrow(); expect(request).not.toHaveBeenCalled();
});
it('maps only the documented 404 codes to empty profile/vehicle/active state', async () => {
  const session = new AuthSession(), request = vi.spyOn(session, 'request');
  request.mockRejectedValue(new ApiError(404, 'DRIVER_NOT_FOUND', 'test')); expect(await readDriver(session, driverAccount, signal())).toBeNull();
  request.mockRejectedValue(new ApiError(404, 'ACTIVE_VEHICLE_NOT_FOUND', 'test')); expect(await readVehicle(session, signal())).toBeNull();
  request.mockRejectedValue(new ApiError(404, 'ACTIVE_BOOKING_NOT_FOUND', 'test')); expect(await readActive(session, signal())).toBeNull();
  request.mockRejectedValue(new ApiError(404, 'HTTP_ERROR', 'test')); await expect(readActive(session, signal())).rejects.toMatchObject({ code: 'HTTP_ERROR' });
});
it.each([400, 401, 403, 404, 409, 503])('renders diagnostic %s with a safe unknown-code fallback', status => { const text = driverMessage(new ApiError(status, 'FUTURE_CODE', '<script>secret</script>')); expect(text).toContain(`${status} FUTURE_CODE`); expect(text).not.toContain('secret'); });
const pending: DriverIntent = { ...intent, accountId: driverAccount, createdAt: at };
it('restores only original account-scoped operation metadata, never posts automatically', () => {
  savePending(pending); expect(loadPending(driverAccount)).toEqual(pending); expect(loadPending(vehicleId)).toBeNull(); clearPending(driverAccount); expect(sessionStorage.length).toBe(0);
  savePending({ kind: 'presence', accountId: driverAccount, driverId, online: true, createdAt: at }); expect(loadPending(driverAccount)?.kind).toBe('presence');
});
it.each([{ accountId: vehicleId }, { offerId: 'bad' }, { kind: 'arrive' }, { createdAt: 'bad' }, { routePreview: offer.routePreview }, { note: 'private' }])('rejects invalid pending metadata %j', patch => { expect(() => parsePending({ ...pending, ...patch }, driverAccount)).toThrow(); });
it('fails closed on blocked or corrupt storage', () => {
  sessionStorage.setItem(`taxido.driver.pending.${driverAccount}`, 'bad'); expect(() => loadPending(driverAccount)).toThrow();
  vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => { throw new Error('denied'); }); expect(() => savePending(pending)).toThrow();
});
