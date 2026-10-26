import { TransportError } from '../../shared/api/http';
import { uuid } from '../booking/api';
import { instant, object } from './api';

type Base = { accountId: string; driverId: string; createdAt: string };
export type OfferIntent = Base & { kind: 'accept' | 'decline'; offerId: string; bookingId: string; vehicleId: string };
export type PresenceIntent = Base & { kind: 'presence'; online: boolean };
export type LifecycleIntent = Base & { kind: 'lifecycle'; operation: 'ARRIVE' | 'START' | 'COMPLETE'; bookingId: string; vehicleId: string };
export type DriverIntent = OfferIntent | PresenceIntent | LifecycleIntent;
const key = (accountId: string) => `taxido.driver.pending.${accountId}`;
const unavailable = () => new TransportError('request', 'Recovery úložisko nie je bezpečne dostupné. Nové príkazy vyžadujú manuálne preverenie.');
export function parsePending(value: unknown, accountId: string): DriverIntent {
  const v = object(value), fields = v.kind === 'presence' ? ['kind', 'accountId', 'driverId', 'createdAt', 'online'] : ['kind', 'accountId', 'driverId', 'createdAt', v.kind === 'lifecycle' ? 'operation' : 'offerId', 'bookingId', 'vehicleId'];
  if (Object.keys(v).length !== fields.length || !fields.every(field => Object.hasOwn(v, field)) || !uuid(v.accountId) || v.accountId !== accountId || !uuid(v.driverId) || !instant(v.createdAt)) throw unavailable();
  if (v.kind === 'presence' ? typeof v.online !== 'boolean' : !uuid(v.bookingId) || !uuid(v.vehicleId) || (v.kind === 'lifecycle' ? !['ARRIVE', 'START', 'COMPLETE'].includes(v.operation as string) : !['accept', 'decline'].includes(v.kind as string) || !uuid(v.offerId))) throw unavailable();
  return Object.freeze({ ...v }) as DriverIntent;
}
export function loadPending(accountId: string): DriverIntent | null {
  try { const value = sessionStorage.getItem(key(accountId)); return value === null ? null : parsePending(JSON.parse(value), accountId); }
  catch { throw unavailable(); }
}
export function savePending(intent: DriverIntent) {
  try { parsePending(intent, intent.accountId); const value = JSON.stringify(intent); sessionStorage.setItem(key(intent.accountId), value); if (sessionStorage.getItem(key(intent.accountId)) !== value) throw unavailable(); }
  catch { throw unavailable(); }
}
export function clearPending(accountId: string) { try { sessionStorage.removeItem(key(accountId)); } catch { throw unavailable(); } }
