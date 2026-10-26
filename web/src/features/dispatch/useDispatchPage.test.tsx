import { act, renderHook, waitFor } from '@testing-library/react';
import { expect, it, vi } from 'vitest';
import { ApiError } from '../../shared/api/http';
import { useDispatchPage } from './useDispatchPage';
import type { Page } from './api';

const id = (item: { id: string }) => item.id;
const deferred = <T,>() => { let resolve!: (value: T) => void; const promise = new Promise<T>(done => { resolve = done; }); return { promise, resolve }; };
it('loads, paginates with deduplication and refreshes without cursor', async () => {
  const read = vi.fn().mockResolvedValueOnce({ items: [{ id: 'a' }], nextCursor: 'opaque' }).mockResolvedValueOnce({ items: [{ id: 'a' }, { id: 'b' }], nextCursor: null }).mockResolvedValue({ items: [], nextCursor: null });
  const denied = vi.fn(), { result } = renderHook(() => useDispatchPage(read, id, denied));
  expect(result.current.busy).toBe(true); await waitFor(() => expect(result.current.page?.items).toEqual([{ id: 'a' }]));
  act(() => { result.current.more(); result.current.more(); }); await waitFor(() => expect(result.current.page?.items).toEqual([{ id: 'a' }, { id: 'b' }]));
  expect(read).toHaveBeenCalledTimes(2); expect(read.mock.calls[1][1]).toBe('opaque');
  act(() => result.current.refresh()); await waitFor(() => expect(result.current.page?.items).toEqual([])); expect(read.mock.calls[2][1]).toBeUndefined();
});
it('rejects a cursor cycle and invalidates the stale page', async () => {
  const read = vi.fn().mockResolvedValueOnce({ items: [{ id: 'a' }], nextCursor: 'opaque' }).mockResolvedValue({ items: [], nextCursor: 'opaque' });
  const denied = vi.fn(), { result } = renderHook(() => useDispatchPage(read, id, denied));
  await waitFor(() => expect(result.current.busy).toBe(false)); act(() => result.current.more());
  await waitFor(() => expect(result.current.error).toContain('overiteľnú')); expect(result.current.page).toBeNull();
});
it('aborts and rejects old responses after resource change even when the transport ignores abort', async () => {
  const old = deferred<Page<{ id: string }>>(), readOld = vi.fn().mockReturnValue(old.promise), readNew = vi.fn().mockResolvedValue({ items: [{ id: 'new' }], nextCursor: null }), denied = vi.fn();
  const { result, rerender, unmount } = renderHook(({ read }) => useDispatchPage(read, id, denied), { initialProps: { read: readOld } });
  rerender({ read: readNew }); await waitFor(() => expect(result.current.page?.items).toEqual([{ id: 'new' }]));
  expect(readOld.mock.calls[0][0].aborted).toBe(true);
  await act(async () => old.resolve({ items: [{ id: 'old' }], nextCursor: null })); expect(result.current.page?.items).toEqual([{ id: 'new' }]);
  unmount(); expect(readNew.mock.calls[0][0].aborted).toBe(true);
});
it.each([401, 403])('disconnects on HTTP %s', async status => {
  const read = vi.fn().mockRejectedValue(new ApiError(status, 'FORBIDDEN', 'secret')), denied = vi.fn();
  renderHook(() => useDispatchPage(read, id, denied)); await waitFor(() => expect(denied).toHaveBeenCalledOnce()); expect(denied.mock.calls[0][0]).not.toContain('secret');
});
it.each([400, 404, 409, 503])('invalidates eligibility on read HTTP %s and allows first-page refresh', async status => {
  const read = vi.fn().mockResolvedValueOnce({ items: [{ id: 'a' }], nextCursor: null }).mockRejectedValueOnce(new ApiError(status, 'TEST_ERROR', 'secret')).mockResolvedValue({ items: [], nextCursor: null }), denied = vi.fn();
  const { result } = renderHook(() => useDispatchPage(read, id, denied)); await waitFor(() => expect(result.current.busy).toBe(false));
  act(() => result.current.refresh()); await waitFor(() => expect(result.current.error).toContain(String(status))); expect(result.current.page).toBeNull();
  act(() => result.current.refresh()); await waitFor(() => expect(result.current.page?.items).toEqual([]));
});
