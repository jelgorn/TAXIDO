import { act, renderHook, waitFor } from '@testing-library/react';
import { beforeEach, expect, it, vi } from 'vitest';
import { AuthSession } from '../auth/session';
import { ApiError } from '../../shared/api/http';
import { activeBooking, bookingId, vehicleId } from '../../test/driver-fixtures';
import { parseRide, type Ride } from './fulfillment';
import { useDriverContact } from './useDriverContact';
const a = parseRide(activeBooking), b = parseRide({ ...activeBooking, bookingId: vehicleId });
const contact = (id: string, name = 'Synthetic I18') => ({ bookingId: id, customer: { name, phoneNumber: '+421900000000' } });
const deferred = <T,>() => { let resolve!: (value: T) => void; const promise = new Promise<T>(done => { resolve = done; }); return { promise, resolve }; };
beforeEach(() => { vi.restoreAllMocks(); sessionStorage.clear(); });
it('never fetches contact without a valid active snapshot', () => {
  const session = new AuthSession(), request = vi.spyOn(session, 'request'), denied = vi.fn(); renderHook(() => useDriverContact(session, null, denied)); expect(request).not.toHaveBeenCalled();
});
it('does not render B contact in A context, or store contact in browser storage', async () => {
  const session = new AuthSession(); vi.spyOn(session, 'request').mockResolvedValue(contact(vehicleId)); const denied = vi.fn();
  const { result } = renderHook(() => useDriverContact(session, a, denied)); await waitFor(() => expect(result.current?.error).toBeTruthy()); expect(result.current?.value).toBeNull(); expect(sessionStorage.length).toBe(0);
});
it('a newer booking read cancels A contact and discards late A responses even when transport ignores abort', async () => {
  const session = new AuthSession(), slow = deferred<unknown>(), request = vi.spyOn(session, 'request').mockReturnValueOnce(slow.promise).mockResolvedValue(contact(vehicleId, 'Synthetic B')), denied = vi.fn();
  const { result, rerender } = renderHook(({ ride }: { ride: Ride | null }) => useDriverContact(session, ride, denied), { initialProps: { ride: a as Ride | null } });
  rerender({ ride: b }); expect(request.mock.calls[0][1]?.signal?.aborted).toBe(true); await waitFor(() => expect(result.current?.value?.bookingId).toBe(vehicleId));
  await act(async () => slow.resolve(contact(bookingId, 'Synthetic A'))); expect(result.current?.value?.customer.name).toBe('Synthetic B');
  rerender({ ride: null }); expect(result.current).toBeNull();
});
it('revalidation of the same booking invalidates the previous read-bound contact', async () => {
  const session = new AuthSession(), slow = deferred<unknown>(), request = vi.spyOn(session, 'request').mockResolvedValueOnce(contact(bookingId)).mockReturnValueOnce(slow.promise), denied = vi.fn();
  const { result, rerender } = renderHook(({ ride }) => useDriverContact(session, ride, denied), { initialProps: { ride: a } }); await waitFor(() => expect(result.current?.value).toBeTruthy());
  rerender({ ride: { ...a } }); expect(result.current).toBeNull(); expect(request).toHaveBeenCalledTimes(2);
});
it.each([401, 403, 404, 503])('removes contact on %s and disconnects unauthorized sessions', async status => {
  const session = new AuthSession(), request = vi.spyOn(session, 'request').mockResolvedValueOnce(contact(bookingId)).mockRejectedValueOnce(new ApiError(status, 'FULFILLMENT_NOT_FOUND', 'synthetic')), denied = vi.fn();
  const { result, rerender } = renderHook(({ ride }) => useDriverContact(session, ride, denied), { initialProps: { ride: a } }); await waitFor(() => expect(result.current?.value).toBeTruthy());
  rerender({ ride: { ...a } }); await waitFor(() => expect(result.current?.error).toBeTruthy()); expect(result.current?.value).toBeNull(); expect(denied).toHaveBeenCalledTimes([401, 403].includes(status) ? 1 : 0); expect(request).toHaveBeenCalledTimes(2);
});
it('session change/unmount aborts and ignores old PII responses', async () => {
  const session = new AuthSession(), slow = deferred<unknown>(), request = vi.spyOn(session, 'request').mockReturnValue(slow.promise), denied = vi.fn();
  const { unmount } = renderHook(() => useDriverContact(session, a, denied)); unmount(); expect(request.mock.calls[0][1]?.signal?.aborted).toBe(true);
  await act(async () => slow.resolve(contact(bookingId))); expect(denied).not.toHaveBeenCalled(); expect(sessionStorage.length).toBe(0);
});
