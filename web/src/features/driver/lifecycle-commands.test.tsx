import { act, renderHook, waitFor } from '@testing-library/react';
import { beforeEach, expect, it, vi } from 'vitest';
import { AuthSession } from '../auth/session';
import { ApiError, TransportError } from '../../shared/api/http';
import { activeBooking, at, bookingId, driverAccount, driverId, offerId, vehicleId } from '../../test/driver-fixtures';
import { useDriverCommands } from './useDriverCommands';
import { savePending, type LifecycleIntent } from './pending';
const session = new AuthSession(), defaultDenied = vi.fn(), defaultChanged = vi.fn();
vi.mock('../auth/AuthProvider', () => ({ useAuth: () => ({ session, identity: { accountId: driverAccount } }) }));
const intent: LifecycleIntent = { kind: 'lifecycle', operation: 'COMPLETE', accountId: driverAccount, driverId, bookingId, vehicleId, createdAt: at };
const completion = { bookingId, driverId, vehicleId, status: 'COMPLETED', completed: true, arrivedAt: at, startedAt: at, completedAt: at };
const deferred = <T,>() => { let resolve!: (value: T) => void; const promise = new Promise<T>(done => { resolve = done; }); return { promise, resolve }; };
beforeEach(() => { vi.restoreAllMocks(); sessionStorage.clear(); });
it('lost COMPLETE plus empty active never proves success; reload and explicit replay retain A while B is active', async () => {
  const request = vi.spyOn(session, 'request').mockImplementation(async path => { if (path.endsWith('/complete')) throw new TransportError('network', 'lost'); throw new ApiError(404, 'ACTIVE_BOOKING_NOT_FOUND', 'none'); });
  const denied = vi.fn(), changed = vi.fn(), first = renderHook(() => useDriverCommands(denied, changed));
  await act(async () => first.result.current.execute(intent)); expect(first.result.current.result).toBeNull(); expect(first.result.current.pending).toEqual(intent); first.unmount();
  request.mockResolvedValue({ ...activeBooking, bookingId: vehicleId });
  const second = renderHook(() => useDriverCommands(denied, changed)); await waitFor(() => expect(second.result.current.busy).toBe(false)); expect(second.result.current.pending).toEqual(intent);
  expect(request.mock.calls.filter(([, options]) => options?.method === 'POST')).toHaveLength(1);
  await act(async () => second.result.current.execute({ kind: 'accept', accountId: driverAccount, driverId, bookingId: vehicleId, vehicleId, offerId, createdAt: at }));
  expect(request.mock.calls.filter(([, options]) => options?.method === 'POST')).toHaveLength(1);
  request.mockResolvedValue(completion); await act(async () => second.result.current.retry());
  await waitFor(() => expect(second.result.current.pending).toBeNull()); expect(request.mock.calls.at(-1)![0]).toBe(`/drivers/me/bookings/${bookingId}/complete`); expect(second.result.current.result?.completion?.bookingId).toBe(bookingId);
});
it.each(['ARRIVE', 'START'] as const)('%s explicit idempotent retry uses original ride after lost response and unhelpful reads', async operation => {
  const current = { ...intent, operation }, request = vi.spyOn(session, 'request').mockRejectedValue(new TransportError('network', 'lost')), denied = vi.fn(), changed = vi.fn();
  const { result } = renderHook(() => useDriverCommands(denied, changed)); await act(async () => result.current.execute(current)); expect(result.current.pending).toEqual(current);
  request.mockResolvedValue({ ...activeBooking, status: operation === 'ARRIVE' ? 'ARRIVED' : 'IN_PROGRESS', arrivedAt: at, startedAt: operation === 'START' ? at : null });
  await act(async () => result.current.retry()); await waitFor(() => expect(result.current.pending).toBeNull()); expect(request.mock.calls.at(-1)![0]).toBe(`/drivers/me/bookings/${bookingId}/${operation.toLowerCase()}`);
});
it.each(['ARRIVE', 'START'] as const)('reconciles lost %s only as server-confirmed current state', async operation => {
  vi.spyOn(session, 'request').mockImplementation(async path => { if (!path.endsWith('/active-booking')) throw new TransportError('network', 'lost'); return { ...activeBooking, status: 'IN_PROGRESS', arrivedAt: at, startedAt: at }; });
  const { result } = renderHook(() => useDriverCommands(defaultDenied, defaultChanged)); await act(async () => result.current.execute({ ...intent, operation })); expect(result.current.pending).toBeNull(); expect(result.current.result?.active?.status).toBe('IN_PROGRESS'); expect(result.current.result?.message).toContain('Nejde o receipt');
});
it.each([404, 409, 503])('pending COMPLETE replay retains uncertainty on %s without creating replacement commands', async status => {
  savePending(intent); const request = vi.spyOn(session, 'request').mockRejectedValue(new ApiError(status, 'BOOKING_STATE_CONFLICT', 'synthetic')), denied = vi.fn(), changed = vi.fn();
  const { result } = renderHook(() => useDriverCommands(denied, changed)); await waitFor(() => expect(result.current.busy).toBe(false));
  await act(async () => result.current.retry()); await waitFor(() => expect(result.current.busy).toBe(false)); expect(result.current.pending).toEqual(intent); expect(result.current.result).toBeNull(); expect(request.mock.calls.filter(([, options]) => options?.method === 'POST')).toHaveLength(1);
});
it.each([401, 403])('disconnects lifecycle on %s with no automatic POST replay', async status => {
  const request = vi.spyOn(session, 'request').mockRejectedValue(new ApiError(status, 'FORBIDDEN', 'synthetic')), denied = vi.fn();
  const { result } = renderHook(() => useDriverCommands(denied, vi.fn())); await act(async () => result.current.execute(intent)); expect(denied).toHaveBeenCalledOnce(); expect(request).toHaveBeenCalledOnce(); expect(result.current.pending).toEqual(intent);
});
it('malformed completion retains pending and cannot be inferred from a later ride', async () => {
  vi.spyOn(session, 'request').mockImplementation(async path => path.endsWith('/complete') ? { ...completion, bookingId: vehicleId } : { ...activeBooking, bookingId: vehicleId });
  const { result } = renderHook(() => useDriverCommands(defaultDenied, defaultChanged)); await act(async () => result.current.execute(intent)); expect(result.current.pending).toEqual(intent); expect(result.current.result).toBeNull();
});
it('storage failure prevents POST and synchronous lock blocks lifecycle and I17 decisions together', async () => {
  const slow = deferred<typeof completion>(), request = vi.spyOn(session, 'request').mockReturnValue(slow.promise), denied = vi.fn(), changed = vi.fn();
  const { result } = renderHook(() => useDriverCommands(denied, changed)); const storage = vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => { throw new Error('blocked'); });
  await act(async () => result.current.execute(intent)); expect(request).not.toHaveBeenCalled(); storage.mockRestore();
  act(() => { void result.current.execute(intent); void result.current.execute(intent); void result.current.execute({ kind: 'presence', accountId: driverAccount, driverId, online: true, createdAt: at }); }); expect(request).toHaveBeenCalledOnce();
  await act(async () => slow.resolve(completion)); expect(result.current.pending).toBeNull();
});
it('late completion after unmount cannot publish a receipt or remove recovery metadata', async () => {
  const slow = deferred<typeof completion>(), request = vi.spyOn(session, 'request').mockReturnValue(slow.promise), changed = vi.fn();
  const hook = renderHook(() => useDriverCommands(defaultDenied, changed)); act(() => { void hook.result.current.execute(intent); }); hook.unmount(); expect(request.mock.calls[0][1]?.signal?.aborted).toBe(true);
  await act(async () => slow.resolve(completion)); expect(changed).not.toHaveBeenCalled(); expect(sessionStorage.length).toBe(1);
});
it('pending I17 accept blocks new lifecycle intents', async () => {
  savePending({ kind: 'accept', accountId: driverAccount, driverId, bookingId, vehicleId, offerId, createdAt: at });
  const request = vi.spyOn(session, 'request').mockRejectedValue(new ApiError(503, 'DISPATCH_UNAVAILABLE', 'synthetic')), denied = vi.fn(), changed = vi.fn();
  const { result } = renderHook(() => useDriverCommands(denied, changed)); await waitFor(() => expect(result.current.busy).toBe(false)); await act(async () => result.current.execute(intent)); expect(request.mock.calls.some(([, options]) => options?.method === 'POST')).toBe(false); expect(result.current.pending?.kind).toBe('accept');
});
it('caller mutation cannot change the in-flight original lifecycle identity', async () => {
  const slow = deferred<typeof completion>(), request = vi.spyOn(session, 'request').mockReturnValue(slow.promise), mutable = { ...intent }, denied = vi.fn(), changed = vi.fn();
  const { result } = renderHook(() => useDriverCommands(denied, changed)); act(() => { void result.current.execute(mutable); }); mutable.bookingId = vehicleId;
  expect(result.current.pending?.kind === 'lifecycle' && result.current.pending.bookingId).toBe(bookingId); await act(async () => slow.resolve(completion));
  expect(request.mock.calls[0][0]).toBe(`/drivers/me/bookings/${bookingId}/complete`); expect(result.current.result?.completion?.bookingId).toBe(bookingId);
});
