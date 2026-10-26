import type { AuthSession } from '../auth/session';
import { ApiError } from '../../shared/api/http';
import { uuid } from '../booking/api';
import { instant, invalid, object, parseActive, type ActiveBooking, type AreaPoint } from './api';
import type { LifecycleIntent } from './pending';

export type Ride = ActiveBooking & { stops: AreaPoint[] };
export type CustomerContact = { bookingId: string; customer: { name: string; phoneNumber: string } };
export type Completion = { bookingId: string; status: 'COMPLETED'; driverId: string; vehicleId: string; arrivedAt: string; startedAt: string; completedAt: string; completed: true };
type RideIdentity = { bookingId: string; driverId: string; vehicleId: string };
const sameRide = (value: RideIdentity, expected: RideIdentity) => value.bookingId === expected.bookingId && value.driverId === expected.driverId && value.vehicleId === expected.vehicleId;
// Compare nanosecond wire precision, rather than silently truncating to JS milliseconds.
function ordered(first: string, second: string) {
  const normalized = (value: string) => value.slice(0, 19) + (value.match(/\.(\d+)Z$/)?.[1] ?? '').padEnd(9, '0');
  return normalized(first) <= normalized(second);
}
export function parseRide(value: unknown, expected?: RideIdentity): Ride {
  const active = parseActive(value), v = object(value), stops = v.stops as unknown[];
  if (expected && !sameRide(active, expected) || stops.length < 2 || stops.length > 10
    || active.status === 'ASSIGNED' && (active.arrivedAt !== null || active.startedAt !== null)
    || active.status === 'ARRIVED' && (!instant(active.arrivedAt) || active.startedAt !== null)
    || active.status === 'IN_PROGRESS' && (!instant(active.arrivedAt) || !instant(active.startedAt) || !ordered(active.arrivedAt, active.startedAt))) throw invalid();
  return { ...active, stops: stops.map((value, index) => {
    const p = object(value);
    if (p.position !== index || p.kind !== (index === 0 ? 'PICKUP' : index === stops.length - 1 ? 'DROPOFF' : 'VIA')
      || typeof p.latitude !== 'number' || !Number.isFinite(p.latitude) || Math.abs(p.latitude) > 90
      || typeof p.longitude !== 'number' || !Number.isFinite(p.longitude) || Math.abs(p.longitude) > 180) throw invalid();
    return { position: index, kind: p.kind as AreaPoint['kind'], latitude: p.latitude, longitude: p.longitude };
  }) };
}
export function parseContact(value: unknown, bookingId: string): CustomerContact {
  const v = object(value), customer = object(v.customer);
  if (!uuid(v.bookingId) || v.bookingId !== bookingId || typeof customer.name !== 'string' || !customer.name.trim()
    || [...customer.name].some(char => char.charCodeAt(0) < 32 || char.charCodeAt(0) === 127) || typeof customer.phoneNumber !== 'string' || !/^\+[1-9]\d{7,14}$/.test(customer.phoneNumber)) throw invalid();
  return { bookingId: v.bookingId, customer: { name: customer.name, phoneNumber: customer.phoneNumber } };
}
export function parseCompletion(value: unknown, expected: RideIdentity): Completion {
  const v = object(value);
  if (![v.bookingId, v.driverId, v.vehicleId].every(uuid) || !sameRide(v as RideIdentity, expected) || v.status !== 'COMPLETED' || v.completed !== true
    || !instant(v.arrivedAt) || !instant(v.startedAt) || !instant(v.completedAt) || !ordered(v.arrivedAt, v.startedAt) || !ordered(v.startedAt, v.completedAt)) throw invalid();
  return { bookingId: v.bookingId as string, driverId: v.driverId as string, vehicleId: v.vehicleId as string, status: 'COMPLETED', completed: true, arrivedAt: v.arrivedAt, startedAt: v.startedAt, completedAt: v.completedAt };
}
const options = (signal: AbortSignal) => ({ signal: AbortSignal.any([signal, AbortSignal.timeout(15_000)]), expectedStatus: 200 });
export async function readRide(session: AuthSession, signal: AbortSignal): Promise<Ride | null> {
  try { return parseRide(await session.request('/drivers/me/active-booking', options(signal))); }
  catch (e) { if (e instanceof ApiError && e.status === 404 && e.code === 'ACTIVE_BOOKING_NOT_FOUND') return null; throw e; }
}
export async function readContact(session: AuthSession, bookingId: string, signal: AbortSignal) {
  return parseContact(await session.request('/drivers/me/active-booking/customer-contact', options(signal)), bookingId);
}
export async function fulfillRide(session: AuthSession, intent: LifecycleIntent, signal: AbortSignal) {
  if (![intent.bookingId, intent.driverId, intent.vehicleId].every(uuid) || !['ARRIVE', 'START', 'COMPLETE'].includes(intent.operation)) throw invalid();
  const value = await session.request(`/drivers/me/bookings/${intent.bookingId}/${intent.operation.toLowerCase()}`, { ...options(signal), method: 'POST' });
  if (intent.operation === 'COMPLETE') return parseCompletion(value, intent);
  const ride = parseRide(value, intent);
  if (ride.status !== (intent.operation === 'ARRIVE' ? 'ARRIVED' : 'IN_PROGRESS')) throw invalid();
  return ride;
}
