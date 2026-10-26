import { act, renderHook } from '@testing-library/react';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { AuthSession } from '../auth/session';
import { ApiError } from '../../shared/api/http';
import { driverAccount, driverId, profile } from '../../test/driver-fixtures';
import { useDriverLocation, GPS_UPLOAD_INTERVAL_MS } from './useDriverLocation';
import { sendLocation } from './location';

let success: PositionCallback, failure: PositionErrorCallback;
const watch = vi.fn(), clear = vi.fn(), denied = vi.fn();
let nav: { geolocation: { watchPosition: typeof watch; clearWatch: typeof clear }; onLine: boolean };
const scope = { accountId: driverAccount, driverId, generation: 1, eligible: true, ready: true };
let session: AuthSession, request: ReturnType<typeof vi.spyOn>;
const identity = { accountId: driverAccount, email: 'synthetic@example.test', roles: ['DRIVER'] as const };
function position(timestamp = Date.now(), accuracy = 10): GeolocationPosition {
  return { timestamp, coords: { latitude: 48.123456, longitude: 17.123456, accuracy, altitude: null, altitudeAccuracy: null, heading: null, speed: null, toJSON: () => ({}) }, toJSON: () => ({}) };
}
const receipt = (observedAt: string) => ({ driverId, observedAt, receivedAt: new Date().toISOString(), expiresAt: new Date(Date.now() + 30_000).toISOString() });
async function tick(ms = 0) { await act(async () => { await vi.advanceTimersByTimeAsync(ms); }); }
beforeEach(() => {
  vi.useFakeTimers(); vi.setSystemTime(new Date('2026-10-26T12:00:00Z'));
  watch.mockImplementation((a: PositionCallback, b: PositionErrorCallback) => { success = a; failure = b; return 1; }); clear.mockReset(); denied.mockReset();
  nav = { geolocation: { watchPosition: watch, clearWatch: clear }, onLine: true }; vi.stubGlobal('navigator', nav); vi.stubGlobal('isSecureContext', true);
  vi.spyOn(document, 'hidden', 'get').mockReturnValue(false);
  session = new AuthSession(); vi.spyOn(session, 'getSnapshot').mockReturnValue({ status: 'authenticated', generation: 1, identity: { ...identity, roles: ['DRIVER'] }, issue: null, logoutPending: false });
  request = vi.spyOn(session, 'request').mockImplementation(async (_path, options) => receipt((options?.body as { observedAt: string }).observedAt));
  sessionStorage.clear(); localStorage.clear();
});
afterEach(() => { vi.useRealTimers(); });

it('never requests GPS until explicit consent, then sends only the location DTO through AuthSession', async () => {
  const { result } = renderHook(() => useDriverLocation(session, scope, denied)); expect(watch).not.toHaveBeenCalled();
  act(() => result.current.start()); expect(watch).toHaveBeenCalledTimes(1);
  await act(async () => success(position()));
  expect(result.current.status).toBe('available');
  expect(request).toHaveBeenCalledWith('/drivers/me/location', expect.objectContaining({ method: 'PUT', body: { latitude: 48.123456, longitude: 17.123456, accuracyMeters: 10, observedAt: '2026-10-26T12:00:00.000Z' } }));
  expect(localStorage.length + sessionStorage.length).toBe(0);
  act(() => result.current.stop()); expect(clear).toHaveBeenCalledWith(1); expect(result.current.enabled).toBe(false);
  await act(async () => success(position(Date.now() + 1))); expect(request).toHaveBeenCalledTimes(1);
});
it('permission denial stops the watch, sends nothing and does not silently retry', async () => {
  const { result } = renderHook(() => useDriverLocation(session, scope, denied)); act(() => result.current.start());
  act(() => failure({ code: 1, message: 'synthetic', PERMISSION_DENIED: 1, POSITION_UNAVAILABLE: 2, TIMEOUT: 3 }));
  expect(result.current.status).toBe('denied'); expect(clear).toHaveBeenCalled(); await tick(60_000); expect(request).not.toHaveBeenCalled();
});
it('coalesces newer samples, throttles uploads and never overlaps a request', async () => {
  let resolve!: (value: unknown) => void;
  request.mockImplementationOnce(() => new Promise(r => { resolve = r; }));
  const { result } = renderHook(() => useDriverLocation(session, scope, denied)); act(() => result.current.start());
  act(() => success(position())); await tick();
  act(() => { success(position(Date.now() + 1)); success(position(Date.now() + 2)); success(position(Date.now() - 1)); });
  await tick(GPS_UPLOAD_INTERVAL_MS); expect(request).toHaveBeenCalledTimes(1);
  await act(async () => resolve(receipt('2026-10-26T12:00:00.000Z'))); expect(request).toHaveBeenCalledTimes(2);
  expect((request.mock.calls[1][1]?.body as { observedAt: string }).observedAt).toBe('2026-10-26T12:00:00.002Z');
});
it('hidden tab stops and aborts; foreground/reconnect requires a new sample rather than replaying the old PUT', async () => {
  let resolve!: (value: unknown) => void;
  request.mockImplementationOnce(() => new Promise(r => { resolve = r; }));
  const { result } = renderHook(() => useDriverLocation(session, scope, denied)); act(() => result.current.start()); act(() => success(position())); await tick();
  const old = success, hidden = vi.spyOn(document, 'hidden', 'get').mockReturnValue(true);
  act(() => document.dispatchEvent(new Event('visibilitychange'))); expect(clear).toHaveBeenCalled(); expect(request.mock.calls[0][1]?.signal?.aborted).toBe(true);
  await act(async () => { old(position(Date.now() + 1)); resolve(receipt('2026-10-26T12:00:00.000Z')); }); expect(result.current.status).not.toBe('available');
  hidden.mockReturnValue(false); act(() => document.dispatchEvent(new Event('visibilitychange'))); expect(watch).toHaveBeenCalledTimes(2); expect(request).toHaveBeenCalledTimes(1);
  nav.onLine = false; act(() => window.dispatchEvent(new Event('offline'))); nav.onLine = true; act(() => window.dispatchEvent(new Event('online')));
  expect(request).toHaveBeenCalledTimes(1); await act(async () => success(position(Date.now() + 2))); await tick(GPS_UPLOAD_INTERVAL_MS); expect(request).toHaveBeenCalledTimes(2);
});
it('an old response cannot restore another account and consent does not carry across generations', async () => {
  let resolve!: (value: unknown) => void; request.mockImplementationOnce(() => new Promise(r => { resolve = r; }));
  const { result, rerender } = renderHook(({ current }) => useDriverLocation(session, current, denied), { initialProps: { current: scope } });
  act(() => result.current.start()); act(() => success(position())); await tick();
  vi.mocked(session.getSnapshot).mockReturnValue({ status: 'authenticated', generation: 2, identity: { accountId: profile.driverId, email: 'other@example.test', roles: ['DRIVER'] }, issue: null, logoutPending: false });
  rerender({ current: { ...scope, accountId: profile.driverId, generation: 2 } }); expect(request.mock.calls[0][1]?.signal?.aborted).toBe(true);
  await act(async () => resolve(receipt('2026-10-26T12:00:00.000Z'))); expect(result.current.status).toBe('off'); expect(result.current.enabled).toBe(false); expect(watch).toHaveBeenCalledTimes(1);
});
it('unmount/offline eligibility stops GPS without changing a ride or writing storage', async () => {
  const { result, rerender, unmount } = renderHook(({ eligible }) => useDriverLocation(session, { ...scope, eligible }, denied), { initialProps: { eligible: true } });
  act(() => result.current.start()); rerender({ eligible: false }); expect(result.current.enabled).toBe(false); expect(clear).toHaveBeenCalled();
  rerender({ eligible: true }); expect(watch).toHaveBeenCalledTimes(1); act(() => result.current.start()); unmount();
  expect(clear).toHaveBeenCalledTimes(2); expect(localStorage.length + sessionStorage.length).toBe(0); expect(request).not.toHaveBeenCalled();
});
it.each([401, 403])('a real transport %s boundary stops collection and never retries the business PUT', async status => {
  request.mockRejectedValue(new ApiError(status, 'FORBIDDEN', 'untrusted 48.123456'));
  const { result } = renderHook(() => useDriverLocation(session, scope, denied)); act(() => result.current.start()); await act(async () => success(position()));
  await tick(60_000); expect(request).toHaveBeenCalledTimes(1); expect(denied).toHaveBeenCalledTimes(1); expect(clear).toHaveBeenCalled();
});
it('reports inaccurate samples and expiry truthfully, without client matching', async () => {
  request.mockRejectedValueOnce(new ApiError(422, 'LOCATION_INACCURATE', 'untrusted'));
  const { result } = renderHook(() => useDriverLocation(session, scope, denied)); act(() => result.current.start()); await act(async () => success(position())); expect(result.current.status).toBe('inaccurate');
  await tick(5_000); await act(async () => success(position())); expect(result.current.status).toBe('available'); await tick(30_000); expect(result.current.status).toBe('stale');
});
it('unsupported insecure contexts never call Geolocation and malformed receipts are rejected', async () => {
  vi.stubGlobal('isSecureContext', false); const { result } = renderHook(() => useDriverLocation(session, scope, denied)); act(() => result.current.start()); expect(watch).not.toHaveBeenCalled(); expect(result.current.status).toBe('unavailable');
  request.mockResolvedValue({ ...receipt('2026-10-26T12:00:00Z'), driverId: profile.accountId });
  await expect(sendLocation(session, driverId, { latitude: 48, longitude: 17, accuracyMeters: 10, observedAt: '2026-10-26T12:00:00Z' }, new AbortController().signal)).rejects.toThrow('Služba nepotvrdila');
});
it('a queued callback from an old watch cannot submit after visibility resumes', async () => {
  const { result } = renderHook(() => useDriverLocation(session, scope, denied)); act(() => result.current.start()); const old = success;
  const hidden = vi.spyOn(document, 'hidden', 'get').mockReturnValue(true); act(() => document.dispatchEvent(new Event('visibilitychange')));
  hidden.mockReturnValue(false); act(() => document.dispatchEvent(new Event('visibilitychange')));
  await act(async () => old(position())); expect(request).not.toHaveBeenCalled();
  await act(async () => success(position())); expect(request).toHaveBeenCalledTimes(1);
});
it('a rejected future timestamp cannot poison later valid device samples', async () => {
  request.mockRejectedValueOnce(new ApiError(422, 'LOCATION_IN_FUTURE', 'untrusted'));
  const { result } = renderHook(() => useDriverLocation(session, scope, denied)); act(() => result.current.start()); await act(async () => success(position(Date.now() + 60_000)));
  await tick(GPS_UPLOAD_INTERVAL_MS); await act(async () => success(position())); expect(request).toHaveBeenCalledTimes(2); expect(result.current.status).toBe('available');
});
