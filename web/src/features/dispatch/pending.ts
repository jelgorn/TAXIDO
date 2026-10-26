import { instant, object, reasons, type AbortReason, type OfferIntent } from './api';
import { uuid } from '../booking/api';
import { TransportError } from '../../shared/api/http';

export type PendingOffer = OfferIntent & { type: 'offer'; accountId: string; createdAt: string };
export type PendingAbort = { type: 'abort'; accountId: string; bookingId: string; reasonCode: AbortReason; key: string; createdAt: string; blockedCode: '' | 'IDEMPOTENCY_CONFLICT' | 'RECOVERY_STATE_INCONSISTENT' };
export type Pending = PendingOffer | PendingAbort;
const storageKey = (type: Pending['type'], accountId: string) => `taxido.dispatch.${type}.${accountId}`;
const storageError = () => new TransportError('request', 'Recovery úložisko nie je bezpečne dostupné alebo obsahuje neplatný zámer. Nové operácie sú zablokované; vyžaduje sa manuálne preverenie.');
export function parsePending(value: unknown, type: Pending['type'], accountId: string): Pending {
  const v = object(value);
  const keys = type === 'offer' ? ['type', 'accountId', 'bookingId', 'driverId', 'createdAt'] : ['type', 'accountId', 'bookingId', 'reasonCode', 'key', 'createdAt', 'blockedCode'];
  if (Object.keys(v).length !== keys.length || !keys.every(key => Object.hasOwn(v, key)) || v.type !== type || v.accountId !== accountId || !uuid(v.accountId) || !uuid(v.bookingId) || !instant(v.createdAt)) throw storageError();
  if (type === 'offer' ? !uuid(v.driverId) : !uuid(v.key) || typeof v.reasonCode !== 'string' || !Object.hasOwn(reasons, v.reasonCode) || !['', 'IDEMPOTENCY_CONFLICT', 'RECOVERY_STATE_INCONSISTENT'].includes(v.blockedCode as string)) throw storageError();
  return v as Pending;
}
export function loadPending(type: 'offer', accountId: string): PendingOffer | null;
export function loadPending(type: 'abort', accountId: string): PendingAbort | null;
export function loadPending(type: Pending['type'], accountId: string): Pending | null {
  try {
    const value = sessionStorage.getItem(storageKey(type, accountId));
    return value === null ? null : parsePending(JSON.parse(value), type, accountId);
  } catch { throw storageError(); }
}
export function savePending(intent: Pending) {
  try {
    parsePending(intent, intent.type, intent.accountId);
    const key = storageKey(intent.type, intent.accountId), serialized = JSON.stringify(intent);
    sessionStorage.setItem(key, serialized);
    if (sessionStorage.getItem(key) !== serialized) throw storageError();
  } catch { throw storageError(); }
}
export function clearPending(intent: Pending) {
  try { sessionStorage.removeItem(storageKey(intent.type, intent.accountId)); }
  catch { throw storageError(); }
}
