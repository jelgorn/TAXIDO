import { act, renderHook } from '@testing-library/react';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { ApiError } from '../../shared/api/http';
import { OFFER_POLL_MS, useDriverRead } from './useDriverRead';
const deferred = <T,>() => { let resolve!: (value: T) => void; const promise = new Promise<T>(done => { resolve = done; }); return { promise, resolve }; };
beforeEach(() => { vi.useFakeTimers(); Object.defineProperty(document, 'hidden', { configurable: true, value: false }); });
afterEach(() => { vi.useRealTimers(); Object.defineProperty(document, 'hidden', { configurable: true, value: false }); });
it('polls only sequential foreground reads and refreshes on visibility/reconnect', async () => {
  const slow = deferred<string>(), read = vi.fn().mockReturnValueOnce(slow.promise).mockResolvedValue('fresh'), denied = vi.fn();
  const { result, unmount } = renderHook(() => useDriverRead(read, denied, true)); await act(async () => { await vi.advanceTimersByTimeAsync(30_000); }); expect(read).toHaveBeenCalledOnce();
  await act(async () => slow.resolve('first')); expect(result.current.value).toBe('first');
  await act(async () => { await vi.advanceTimersByTimeAsync(OFFER_POLL_MS); }); expect(read).toHaveBeenCalledTimes(2);
  await act(async () => { Object.defineProperty(document, 'hidden', { configurable: true, value: true }); document.dispatchEvent(new Event('visibilitychange')); await vi.advanceTimersByTimeAsync(60_000); }); expect(read).toHaveBeenCalledTimes(2); expect(result.current.fresh).toBe(false);
  await act(async () => { Object.defineProperty(document, 'hidden', { configurable: true, value: false }); document.dispatchEvent(new Event('visibilitychange')); }); expect(read).toHaveBeenCalledTimes(3);
  await act(async () => { window.dispatchEvent(new Event('online')); }); expect(read).toHaveBeenCalledTimes(4); unmount(); expect(read.mock.calls.at(-1)![0].aborted).toBe(true);
});
it('backs off on 503, invalidates stale data and permits manual refresh', async () => {
  const read = vi.fn().mockRejectedValueOnce(new ApiError(503, 'DISPATCH_UNAVAILABLE', 'secret')).mockResolvedValue('fresh'), denied = vi.fn();
  const { result } = renderHook(() => useDriverRead(read, denied, true)); await act(async () => {}); expect(result.current.error).toContain('503');
  await act(async () => { await vi.advanceTimersByTimeAsync(10_000); }); expect(read).toHaveBeenCalledOnce();
  await act(async () => result.current.refresh()); expect(read).toHaveBeenCalledTimes(2); expect(result.current.fresh).toBe(true);
});
it('retains the last confirmed value as stale on outage and removes it on authorization failure', async () => {
  const read = vi.fn().mockResolvedValueOnce('confirmed').mockRejectedValueOnce(new ApiError(503, 'DISPATCH_UNAVAILABLE', 'synthetic')).mockRejectedValueOnce(new ApiError(403, 'FORBIDDEN', 'synthetic')), denied = vi.fn();
  const { result } = renderHook(() => useDriverRead(read, denied, true)); await act(async () => {}); expect(result.current.fresh).toBe(true);
  await act(async () => { await vi.advanceTimersByTimeAsync(OFFER_POLL_MS); }); expect(result.current.value).toBe('confirmed'); expect(result.current.fresh).toBe(false); expect(result.current.error).toContain('503');
  await act(async () => result.current.refresh()); expect(result.current.value).toBeNull(); expect(denied).toHaveBeenCalledOnce();
});
it('hides previous resource immediately and ignores out-of-order responses even if abort is ignored', async () => {
  const old = deferred<string>(), first = vi.fn().mockReturnValue(old.promise), second = vi.fn().mockResolvedValue('new'), denied = vi.fn();
  const { result, rerender } = renderHook(({ read }) => useDriverRead(read, denied, true), { initialProps: { read: first } }); rerender({ read: second });
  await act(async () => {}); expect(first.mock.calls[0][0].aborted).toBe(true); await act(async () => old.resolve('old')); expect(result.current.value).toBe('new');
});
it.each([401, 403])('disconnects on HTTP %s without repeated polls', async status => {
  const denied = vi.fn(), read = vi.fn().mockRejectedValue(new ApiError(status, 'FORBIDDEN', 'secret')); renderHook(() => useDriverRead(read, denied, true)); await act(async () => { await vi.advanceTimersByTimeAsync(60_000); }); expect(denied).toHaveBeenCalledOnce(); expect(read).toHaveBeenCalledOnce();
});
