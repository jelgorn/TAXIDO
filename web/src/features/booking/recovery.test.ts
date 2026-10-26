import { expect, it, vi } from 'vitest';
import { AuthSession, type SessionState } from '../auth/session';
import { ApiError } from '../../shared/api/http';
import { BookingRecovery, parsePending, recoveryKey } from './recovery';
import { bookingSnapshot } from '../../../e2e/helpers/bookings';

function fixture() {
  const session = new AuthSession(), storage = new Map<string, string>();
  let auth: SessionState = { status: 'authenticated', generation: 1, logoutPending: false, issue: null, identity: { accountId: '10000000-0000-4000-8000-000000000001', email: 'test@example.test', roles: ['CUSTOMER'] } };
  let notify = () => {};
  vi.spyOn(session, 'getSnapshot').mockImplementation(() => auth);
  vi.spyOn(session, 'subscribe').mockImplementation(fn => { notify = fn; return () => {}; });
  const request = vi.spyOn(session, 'request').mockResolvedValue(bookingSnapshot());
  const store = { getItem: (key: string) => storage.get(key) ?? null, setItem: (key: string, value: string) => { storage.set(key, value); }, removeItem: (key: string) => { storage.delete(key); } };
  const recovery = new BookingRecovery(session, store); recovery.connect();
  return { session, request, recovery, storage, store, update: (patch: Partial<SessionState>) => { auth = { ...auth, ...patch }; notify(); } };
}
it('guards double submission synchronously and persists only IDs, key and time before POST', async () => {
  const f = fixture(), b = bookingSnapshot(); let finish!: (value: unknown) => void;
  f.request.mockImplementation(() => new Promise(resolve => { finish = resolve; }));
  f.recovery.start(b.quoteId); f.recovery.start(b.quoteId); void f.recovery.recover();
  expect(f.request).toHaveBeenCalledTimes(1);
  const saved = parsePending(f.storage.get(recoveryKey)!);
  expect(Object.keys(saved!).sort()).toEqual(['accountId', 'createdAt', 'key', 'quoteId']);
  expect(saved!.key).toMatch(/^[0-9a-f-]{36}$/);
  finish(b); await vi.waitFor(() => expect(f.recovery.getSnapshot().sending).toBe(false));
  expect(f.recovery.getSnapshot().pending?.bookingId).toBe(b.bookingId);
  f.recovery.reconciled(b.bookingId, b.quoteId); expect(f.storage.size).toBe(0);
});
it('lost committed response survives reload and explicit replay keeps the exact key/body', async () => {
  const f = fixture(), b = bookingSnapshot(); f.request.mockRejectedValueOnce(new Error('lost after commit'));
  f.recovery.start(b.quoteId); await vi.waitFor(() => expect(f.recovery.getSnapshot().message).toContain('Výsledok objednávky sa nepodarilo potvrdiť'));
  const reload = new BookingRecovery(f.session, f.store); reload.connect();
  expect(f.request).toHaveBeenCalledTimes(1); await reload.recover();
  expect(f.request.mock.calls[1][1]?.body).toEqual(f.request.mock.calls[0][1]?.body);
  expect(f.request.mock.calls[1][1]?.headers).toEqual(f.request.mock.calls[0][1]?.headers);
  expect(reload.getSnapshot().pending?.bookingId).toBe(b.bookingId);
});
it.each(['anonymous', 'logging-out', 'other-account'] as const)('%s invalidates recovery and ignores a late create response', async mode => {
  const f = fixture(), b = bookingSnapshot(); let finish!: (value: unknown) => void;
  f.request.mockImplementation(() => new Promise(resolve => { finish = resolve; })); f.recovery.start(b.quoteId);
  f.update(mode === 'other-account' ? { generation: 2, identity: { accountId: crypto.randomUUID(), email: 'other@example.test', roles: ['CUSTOMER'] } } : { status: mode, generation: 2, identity: null });
  finish(b); await Promise.resolve(); await Promise.resolve();
  expect(f.recovery.getSnapshot().pending).toBeNull(); expect(f.storage.size).toBe(0);
});
it('same-account revalidation pauses sending but keeps the stable command for explicit recovery', async () => {
  const f = fixture(), b = bookingSnapshot(); f.request.mockReturnValue(new Promise(() => {})); f.recovery.start(b.quoteId);
  const saved = f.storage.get(recoveryKey); f.update({ status: 'loading', generation: 2 });
  expect(f.recovery.getSnapshot().sending).toBe(false); expect(f.storage.get(recoveryKey)).toBe(saved);
});
it('a CSRF rejection during recovery cannot erase evidence of an earlier uncertain commit', async () => {
  const f = fixture(); f.request.mockRejectedValueOnce(new Error('lost'));
  f.recovery.start(bookingSnapshot().quoteId); await vi.waitFor(() => expect(f.recovery.getSnapshot().sending).toBe(false));
  const saved = f.storage.get(recoveryKey);
  f.request.mockRejectedValueOnce(new ApiError(403, 'CSRF_INVALID', 'safe')); await f.recovery.recover();
  expect(f.storage.get(recoveryKey)).toBe(saved); expect(f.recovery.getSnapshot().pending).not.toBeNull();
});
it.each(['QUOTE_EXPIRED', 'QUOTE_ALREADY_USED', 'CUSTOMER_NOT_FOUND', 'CSRF_INVALID', 'IDEMPOTENCY_CONFLICT', 'BOOKINGS_UNAVAILABLE'])('handles %s with no automatic retry or replacement key', async code => {
  const f = fixture(); f.request.mockRejectedValue(new ApiError(code === 'BOOKINGS_UNAVAILABLE' ? 503 : code === 'CSRF_INVALID' ? 403 : 409, code, 'SECRET'));
  f.recovery.start(bookingSnapshot().quoteId); await vi.waitFor(() => expect(f.recovery.getSnapshot().sending).toBe(false));
  expect(f.request).toHaveBeenCalledTimes(1); expect(f.recovery.getSnapshot().message).not.toContain('SECRET');
  expect(f.recovery.getSnapshot().pending !== null).toBe(['IDEMPOTENCY_CONFLICT', 'BOOKINGS_UNAVAILABLE'].includes(code));
});
it('refuses a create when recovery cannot be persisted and rejects storage with extra data', () => {
  const f = fixture(); f.store.setItem = () => { throw new Error('denied'); };
  f.recovery.start(bookingSnapshot().quoteId); expect(f.request).not.toHaveBeenCalled();
  expect(parsePending('{"contact":"secret"}')).toBeNull();
});
