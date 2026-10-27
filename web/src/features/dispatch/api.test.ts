import { beforeEach, expect, it, vi } from 'vitest';
import { AuthSession } from '../auth/session';
import { ApiError } from '../../shared/api/http';
import { abortBooking, createOffer, errorText, manualTakeover, parseAbort, parseCandidates, parseOffer, parseQueue, parseRecovery, readCandidates, readQueue, readRecovery, reasonText } from './api';
import { clearPending, loadPending, parsePending, savePending, type PendingAbort, type PendingOffer } from './pending';

const bookingId = '10000000-0000-4000-8000-000000000001', driverId = '20000000-0000-4000-8000-000000000002', vehicleId = '30000000-0000-4000-8000-000000000003', at = '2026-10-26T10:00:00.123456Z';
const pair = { bookingId, driverId }, item = { bookingId, status: 'SEARCHING', createdAt: at, searchDeadline: null, vehicleCategory: 'ECONOMY', paymentMethod: 'CASH', ready: true, unavailableReason: null };
const candidate = { driverId, vehicleId, vehicleCategory: 'ECONOMY', fleetId: null, eligibleSnapshot: true };
const offer = { ...pair, offerId: vehicleId, vehicleId, status: 'OFFERED', effectiveStatus: 'OFFERED', actionable: true, createdAt: at, expiresAt: at, unavailabilityReason: null, created: true };
const recovery = { bookingId, status: 'ASSIGNED', createdAt: at, arrivedAt: null, startedAt: null, driverId, vehicleId, capacityReserved: true };
const aborted = { bookingId, previousStatus: 'ASSIGNED', status: 'ABORTED', abortedAt: at, capacityReleased: true, decisionId: vehicleId };
const signal = () => new AbortController().signal;
beforeEach(() => { sessionStorage.clear(); vi.restoreAllMocks(); });

it.each([true, false])('manual takeover validates a booking-scoped receipt including changed=%s', async changed => {
  const session = new AuthSession(), request = vi.spyOn(session, 'request').mockResolvedValue({ bookingId, mode: 'MANUAL_TAKEOVER', changed });
  expect(await manualTakeover(session, bookingId, signal())).toEqual({ bookingId, mode: 'MANUAL_TAKEOVER', changed });
  expect(request).toHaveBeenCalledWith(`/admin/dispatch/queue/${bookingId}/manual-takeover`, expect.objectContaining({ method: 'POST', expectedStatus: 200 }));
  expect(request.mock.calls[0][1]?.body).toBeUndefined();
});
it.each([{ bookingId: driverId }, { mode: 'AUTO' }, { changed: 'true' }])('rejects an unverified takeover receipt %j', async patch => {
  const session = new AuthSession(); vi.spyOn(session, 'request').mockResolvedValue({ bookingId, mode: 'MANUAL_TAKEOVER', changed: true, ...patch });
  await expect(manualTakeover(session, bookingId, signal())).rejects.toThrow();
});

it('parses queue with null deadline and candidates with nullable fleet without invented fields', () => {
  expect(parseQueue({ items: [item], nextCursor: null }).items).toEqual([item]);
  expect(parseCandidates({ items: [candidate], nextCursor: null, ready: true, unavailableReason: null }).items).toEqual([candidate]);
  expect(parseCandidates({ items: [{ ...candidate, fleetId: vehicleId }], nextCursor: null, ready: true, unavailableReason: null }).items[0].fleetId).toBe(vehicleId);
});
it.each(['SEARCH_DEADLINE_ELAPSED', 'CUSTOMER_NOT_ACTIVE', 'DISPATCH_DISABLED', 'PAYMENT_NOT_SUPPORTED', 'FUTURE_REASON'])('preserves reason %s with safe diagnostic text', unavailableReason => {
  expect(parseQueue({ items: [{ ...item, ready: false, unavailableReason }], nextCursor: null }).items[0].unavailableReason).toBe(unavailableReason);
  expect(parseCandidates({ items: [], nextCursor: null, ready: false, unavailableReason }).ready).toBe(false);
  expect(reasonText(unavailableReason)).toContain(unavailableReason);
});
it.each(['bookingId', 'status', 'createdAt', 'searchDeadline', 'vehicleCategory', 'paymentMethod', 'ready', 'unavailableReason'])('requires queue field %s', field => {
  const value: Record<string, unknown> = { ...item }; delete value[field];
  expect(() => parseQueue({ items: [value], nextCursor: null })).toThrow();
});
it.each([{ bookingId: '1-1-1-1-1' }, { status: 'ASSIGNED' }, { createdAt: '2026-02-31T10:00:00Z' }, { createdAt: '2026-10-26' }, { searchDeadline: 'bad' }, { vehicleCategory: 'FAKE' }, { ready: true, unavailableReason: 'DISPATCH_DISABLED' }])('rejects malformed queue item %j', patch => {
  expect(() => parseQueue({ items: [{ ...item, ...patch }], nextCursor: null })).toThrow();
});
it.each([null, [], {}, { items: {}, nextCursor: null }, { items: [], nextCursor: undefined }, { items: [], nextCursor: 'bad?x=1' }, { items: Array(51).fill(item), nextCursor: null }])('rejects unexpected queue JSON %j', value => { expect(() => parseQueue(value)).toThrow(); });
it.each(['driverId', 'vehicleId', 'vehicleCategory', 'fleetId', 'eligibleSnapshot'])('requires candidate %s', field => {
  const value: Record<string, unknown> = { ...candidate }; delete value[field];
  expect(() => parseCandidates({ items: [value], nextCursor: null, ready: true, unavailableReason: null })).toThrow();
});
it.each([{ driverId: 'bad' }, { vehicleId: null }, { fleetId: 'bad' }, { eligibleSnapshot: 'true' }])('rejects malformed candidate %j', patch => {
  expect(() => parseCandidates({ items: [{ ...candidate, ...patch }], nextCursor: null, ready: true, unavailableReason: null })).toThrow();
});
it('distinguishes unavailable booking from ready without candidates and rejects inconsistent pages', () => {
  expect(parseCandidates({ items: [], nextCursor: null, ready: true, unavailableReason: null }).ready).toBe(true);
  expect(() => parseCandidates({ items: [candidate], nextCursor: null, ready: false, unavailableReason: 'DISPATCH_DISABLED' })).toThrow();
  expect(() => parseCandidates({ items: [], nextCursor: 'x'.repeat(39), ready: true, unavailableReason: null })).toThrow();
});
it.each([[201, true], [200, false]] as const)('accepts HTTP %i created=%s and preserves terminal receipt', (status, created) => {
  expect(parseOffer({ ...offer, created, status: created ? 'OFFERED' : 'ACCEPTED', actionable: created }, status, pair).created).toBe(created);
});
it.each([[200, true], [201, false], [202, true], [204, false]])('rejects HTTP %i created=%s', (status, created) => { expect(() => parseOffer({ ...offer, created }, status, pair)).toThrow(); });
it.each([{ bookingId: vehicleId }, { driverId: vehicleId }, { offerId: 'bad' }, { vehicleId: null }, { expiresAt: 'tomorrow' }, { actionable: 'true' }, { createdAt: undefined }, { unavailabilityReason: undefined }])('rejects unverifiable offer receipt %j', patch => { expect(() => parseOffer({ ...offer, ...patch }, 201, pair)).toThrow(); });
it.each(['ASSIGNED', 'ARRIVED', 'IN_PROGRESS'])('permits only active reserved recovery: %s', status => { expect(parseRecovery({ ...recovery, status }, bookingId).status).toBe(status); });
it.each([{ status: 'ABORTED' }, { status: 'SEARCHING' }, { capacityReserved: false }, { bookingId: vehicleId }, { arrivedAt: 'bad' }, { driverId: 'bad' }, { startedAt: undefined }])('rejects recovery %j', patch => { expect(() => parseRecovery({ ...recovery, ...patch }, bookingId)).toThrow(); });
it('validates abort receipt and identity', () => {
  expect(parseAbort(aborted, bookingId)).toEqual(aborted);
  for (const patch of [{ capacityReleased: false }, { status: 'ASSIGNED' }, { previousStatus: 'SEARCHING' }, { bookingId: vehicleId }, { decisionId: null }, { abortedAt: 'bad' }]) expect(() => parseAbort({ ...aborted, ...patch }, bookingId)).toThrow();
});
it('uses only AuthSession for reads, passing opaque cursors unchanged', async () => {
  const session = new AuthSession(), request = vi.spyOn(session, 'request').mockResolvedValue({ items: [], nextCursor: null });
  await readQueue(session, signal(), 'x'.repeat(39));
  expect(request.mock.calls[0][0]).toBe(`/admin/dispatch/queue?limit=20&cursor=${'x'.repeat(39)}`);
  request.mockResolvedValue({ items: [], nextCursor: null, ready: true, unavailableReason: null });
  await readCandidates(session, bookingId, signal(), 'y'.repeat(23));
  expect(request.mock.calls[1][0]).toBe(`/admin/dispatch/queue/${bookingId}/candidates?limit=20&cursor=${'y'.repeat(23)}`);
  request.mockResolvedValue(recovery); await readRecovery(session, bookingId, signal());
  expect(request.mock.calls.every(([, options]) => options?.signal && options.expectedStatus === 200 && !options.body)).toBe(true);
});
it('sends exactly two UUIDs without offer Idempotency-Key and checks actual HTTP status', async () => {
  const session = new AuthSession(), request = vi.spyOn(session, 'request').mockImplementation(async (_path, options) => { options?.onStatus?.(201); return offer; });
  expect((await createOffer(session, pair, signal())).created).toBe(true);
  expect(request.mock.calls[0][1]).toMatchObject({ method: 'POST', body: pair }); expect(request.mock.calls[0][1]?.headers).toBeUndefined();
  request.mockImplementation(async (_path, options) => { options?.onStatus?.(200); return offer; });
  await expect(createOffer(session, pair, signal())).rejects.toMatchObject({ kind: 'protocol' });
});
it('uses exact abort payload and stable UUID header, omitting note', async () => {
  const session = new AuthSession(), request = vi.spyOn(session, 'request').mockResolvedValue(aborted);
  const intent = { bookingId, reasonCode: 'OTHER' as const, key: vehicleId };
  await abortBooking(session, intent, signal()); await abortBooking(session, intent, signal());
  for (const [, options] of request.mock.calls) expect(options).toMatchObject({ method: 'POST', body: { reasonCode: 'OTHER' }, headers: { 'Idempotency-Key': vehicleId }, expectedStatus: 200 });
});
it('rejects invalid outgoing UUIDs/cursors before HTTP', async () => {
  const session = new AuthSession(), request = vi.spyOn(session, 'request');
  await expect(readQueue(session, signal(), 'bad')).rejects.toThrow();
  await expect(readQueue(session, signal(), '')).rejects.toThrow();
  await expect(readCandidates(session, 'bad', signal())).rejects.toThrow();
  await expect(createOffer(session, { bookingId, driverId: 'bad' }, signal())).rejects.toThrow();
  await expect(readRecovery(session, 'bad', signal())).rejects.toThrow();
  await expect(abortBooking(session, { bookingId, reasonCode: 'OTHER', key: 'bad' }, signal())).rejects.toThrow();
  expect(request).not.toHaveBeenCalled();
});
it.each([400, 401, 403, 404, 409, 503])('preserves HTTP %s diagnostics without echoing unsafe server text', status => {
  const message = errorText(new ApiError(status, 'FUTURE_CODE', '<script>secret</script>'));
  expect(message).toContain(`${status} FUTURE_CODE`); expect(message).not.toContain('secret');
});
const pendingOffer: PendingOffer = { type: 'offer', accountId: vehicleId, ...pair, createdAt: at };
const pendingAbort: PendingAbort = { type: 'abort', accountId: vehicleId, bookingId, reasonCode: 'OTHER', key: driverId, createdAt: at, blockedCode: '' };
it('restores minimal pending metadata without executing a POST, isolates accounts and clears confirmed intent', () => {
  savePending(pendingOffer); savePending(pendingAbort);
  expect(loadPending('offer', vehicleId)).toEqual(pendingOffer); expect(loadPending('abort', vehicleId)).toEqual(pendingAbort);
  expect(loadPending('offer', bookingId)).toBeNull(); clearPending(pendingOffer); expect(loadPending('offer', vehicleId)).toBeNull();
  expect(sessionStorage.length).toBe(1);
});
it.each([{ accountId: bookingId }, { key: 'bad' }, { reasonCode: 'FAKE' }, { note: 'private' }, { blockedCode: 'FAKE' }, { createdAt: 'bad' }])('rejects unsafe persisted intent %j', patch => {
  expect(() => parsePending({ ...pendingAbort, ...patch }, 'abort', vehicleId)).toThrow();
});
it('fails closed on unavailable or corrupted storage', () => {
  sessionStorage.setItem(`taxido.dispatch.abort.${vehicleId}`, '{bad'); expect(() => loadPending('abort', vehicleId)).toThrow();
  vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => { throw new Error('unavailable'); }); expect(() => savePending(pendingAbort)).toThrow();
});
