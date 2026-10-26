import type { AuthSession } from '../auth/session';
import { TransportError } from '../../shared/api/http';

export type LocationSample = { latitude: number; longitude: number; accuracyMeters: number; observedAt: string };
export type LocationReceipt = { driverId: string; observedAt: string; receivedAt: string; expiresAt: string };
export async function sendLocation(session: AuthSession, driverId: string, sample: LocationSample, signal: AbortSignal): Promise<LocationReceipt> {
  const value = await session.request('/drivers/me/location', { method: 'PUT', body: sample, expectedStatus: 200, signal: AbortSignal.any([signal, AbortSignal.timeout(15_000)]) });
  if (typeof value !== 'object' || value === null) throw new TransportError('protocol', 'Služba nepotvrdila prijatie polohy.');
  const v = value as Record<string, unknown>;
  // Server serializes Instant without mandatory .000 milliseconds. Compare instants, not only strings.
  if (v.driverId !== driverId || typeof v.observedAt !== 'string' || Date.parse(v.observedAt) !== Date.parse(sample.observedAt)
      || typeof v.receivedAt !== 'string' || typeof v.expiresAt !== 'string' || !Number.isFinite(Date.parse(v.receivedAt))
      || !Number.isFinite(Date.parse(v.expiresAt)) || Date.parse(v.expiresAt) <= Date.parse(v.receivedAt)
      || Date.parse(v.expiresAt) - Date.parse(v.receivedAt) > 120_000) throw new TransportError('protocol', 'Služba nepotvrdila prijatie polohy.');
  return { driverId, observedAt: v.observedAt as string, receivedAt: v.receivedAt as string, expiresAt: v.expiresAt as string };
}
