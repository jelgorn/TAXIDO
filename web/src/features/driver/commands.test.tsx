import { act, renderHook, waitFor } from '@testing-library/react';
import { beforeEach, expect, it, vi } from 'vitest';
import { AuthSession } from '../auth/session';
import { ApiError, TransportError } from '../../shared/api/http';
import { acceptance, activeBooking, at, bookingId, driverAccount, driverId, offer, offerId, otherOfferId, profile, vehicleId } from '../../test/driver-fixtures';
import { useDriverCommands } from './useDriverCommands';
import { savePending, type DriverIntent } from './pending';
const session = new AuthSession();
vi.mock('../auth/AuthProvider', () => ({ useAuth: () => ({ session, identity: { accountId: driverAccount } }) }));
const intent: DriverIntent = { kind: 'accept', accountId: driverAccount, driverId, offerId, bookingId, vehicleId, createdAt: at };
const deferred = <T,>() => { let resolve!: (value: T) => void; const promise = new Promise<T>(done => { resolve = done; }); return { promise, resolve }; };
beforeEach(() => { vi.restoreAllMocks(); sessionStorage.clear(); });
it('blocks synchronous double submit and binds a successful acceptance to its immutable offer', async () => {
  const pending = deferred<typeof acceptance>(), request = vi.spyOn(session, 'request').mockReturnValue(pending.promise), denied = vi.fn(), changed = vi.fn();
  const { result } = renderHook(() => useDriverCommands(denied, changed));
  act(() => { void result.current.execute(intent); void result.current.execute({ ...intent, offerId: otherOfferId }); }); expect(request).toHaveBeenCalledOnce(); expect(result.current.pending).toEqual(intent);
  await act(async () => pending.resolve(acceptance)); expect(result.current.result?.acceptance).toEqual(acceptance); expect(result.current.pending).toBeNull(); expect(sessionStorage.length).toBe(0);
});
it('reconciles a committed accept through the original offer and matching active booking without another POST', async () => {
  const request = vi.spyOn(session, 'request').mockImplementation(async path => {
    if (path.endsWith('/accept')) throw new TransportError('network', 'lost');
    return path.endsWith('/active-booking') ? activeBooking : { ...offer, status: 'ACCEPTED', effectiveStatus: 'ACCEPTED', actionable: false, respondedAt: at };
  });
  const denied = vi.fn(), changed = vi.fn(), { result } = renderHook(() => useDriverCommands(denied, changed));
  await act(async () => result.current.execute(intent)); expect(result.current.result?.active?.status).toBe('ASSIGNED'); expect(result.current.pending).toBeNull(); expect(request.mock.calls.filter(([, options]) => options?.method === 'POST')).toHaveLength(1);
});
it('404 active booking and an OFFERED detail retain unknown intent across remount; only explicit original retry posts', async () => {
  const request = vi.spyOn(session, 'request').mockImplementation(async path => {
    if (path.endsWith('/accept')) throw new TransportError('network', 'lost');
    if (path.endsWith('/active-booking')) throw new ApiError(404, 'ACTIVE_BOOKING_NOT_FOUND', 'absent'); return offer;
  });
  const denied = vi.fn(), changed = vi.fn(), first = renderHook(() => useDriverCommands(denied, changed));
  await act(async () => first.result.current.execute(intent)); expect(first.result.current.pending).toEqual(intent); expect(first.result.current.result).toBeNull(); first.unmount();
  const second = renderHook(() => useDriverCommands(denied, changed)); await waitFor(() => expect(second.result.current.busy).toBe(false)); expect(request.mock.calls.filter(([, options]) => options?.method === 'POST')).toHaveLength(1);
  request.mockResolvedValue(acceptance); await act(async () => second.result.current.retry()); expect(request.mock.calls.at(-1)![0]).toBe(`/drivers/me/offers/${offerId}/accept`); expect(second.result.current.pending).toBeNull();
});
it('does not substitute another active booking as proof of the pending acceptance', async () => {
  savePending(intent); vi.spyOn(session, 'request').mockImplementation(async path => path.endsWith('/active-booking') ? { ...activeBooking, bookingId: vehicleId } : { ...offer, status: 'ACCEPTED', actionable: false });
  const denied = vi.fn(), changed = vi.fn(), { result } = renderHook(() => useDriverCommands(denied, changed)); await waitFor(() => expect(result.current.busy).toBe(false)); expect(result.current.pending).toEqual(intent); expect(result.current.result).toBeNull();
});
it('reconciles decline response loss from a server-confirmed DECLINED offer', async () => {
  vi.spyOn(session, 'request').mockImplementation(async path => { if (path.endsWith('/decline')) throw new TransportError('network', 'lost'); return path.endsWith('/active-booking') ? activeBooking : { ...offer, status: 'DECLINED', actionable: false }; });
  const denied = vi.fn(), changed = vi.fn(), { result } = renderHook(() => useDriverCommands(denied, changed)); await act(async () => result.current.execute({ ...intent, kind: 'decline' })); expect(result.current.result?.offer?.status).toBe('DECLINED'); expect(result.current.pending).toBeNull();
});
it('reads actual presence after lost PATCH rather than toggling local state', async () => {
  const request = vi.spyOn(session, 'request').mockImplementation(async path => { if (path.endsWith('/presence')) throw new TransportError('network', 'lost'); return { ...profile, online: true }; });
  const denied = vi.fn(), changed = vi.fn(), { result } = renderHook(() => useDriverCommands(denied, changed)); await act(async () => result.current.execute({ kind: 'presence', accountId: driverAccount, driverId, online: true, createdAt: at })); expect(result.current.result?.profile?.online).toBe(true); expect(request.mock.calls.map(([path]) => path)).toEqual(['/drivers/me/presence', '/drivers/me']);
});
it('refreshes offer and active reads after 409 without automatic mutation retries', async () => {
  const request = vi.spyOn(session, 'request').mockImplementation(async path => { if (path.endsWith('/accept')) throw new ApiError(409, 'OFFER_NOT_ACTIONABLE', 'secret'); return path.endsWith('/active-booking') ? activeBooking : { ...offer, actionable: false }; });
  const denied = vi.fn(), changed = vi.fn(), { result } = renderHook(() => useDriverCommands(denied, changed)); await act(async () => result.current.execute(intent)); expect(result.current.error).toContain('OFFER_NOT_ACTIONABLE'); expect(result.current.pending).toBeNull(); expect(request).toHaveBeenCalledTimes(3); expect(changed).toHaveBeenCalled();
});
it('fails closed on storage denial and disconnects on 403', async () => {
  const request = vi.spyOn(session, 'request').mockRejectedValue(new ApiError(403, 'FORBIDDEN', 'secret')), denied = vi.fn(), changed = vi.fn();
  const { result } = renderHook(() => useDriverCommands(denied, changed)); const storage = vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => { throw new Error('denied'); });
  await act(async () => result.current.execute(intent)); expect(request).not.toHaveBeenCalled(); storage.mockRestore();
  await act(async () => result.current.execute(intent)); expect(denied).toHaveBeenCalledOnce(); expect(result.current.result).toBeNull();
});
it('unmount aborts the request and preserves only the original recovery hint', async () => {
  const pending = deferred<typeof acceptance>(), request = vi.spyOn(session, 'request').mockReturnValue(pending.promise), denied = vi.fn(), changed = vi.fn();
  const rendered = renderHook(() => useDriverCommands(denied, changed)); act(() => { void rendered.result.current.execute(intent); }); rendered.unmount(); expect(request.mock.calls[0][1]?.signal?.aborted).toBe(true);
  await act(async () => pending.resolve(acceptance)); expect(changed).not.toHaveBeenCalled(); expect(sessionStorage.length).toBe(1);
});
