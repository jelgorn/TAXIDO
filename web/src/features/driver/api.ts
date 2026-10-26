import type { AuthSession } from '../auth/session';
import { ApiError, TransportError } from '../../shared/api/http';
import { uuid } from '../booking/api';
import { vehicleCategories, type VehicleCategory } from '../route/draft';

export type DriverView = { driverId: string; accountId: string; approvalStatus: string; online: boolean; approvedAt: string | null; createdAt: string; updatedAt: string };
export type VehicleView = { vehicleId: string; registrationNumber: string; brand: string; model: string; passengerCapacity: number; category: VehicleCategory; approvalStatus: string; active: boolean; createdAt: string; updatedAt: string };
export type AssignedVehicleView = { assignmentId: string; vehicle: VehicleView; assignedAt: string; endedAt: string | null };
export type AreaPoint = { position: number; kind: 'PICKUP' | 'VIA' | 'DROPOFF'; latitude: number; longitude: number };
export type OfferView = { offerId: string; bookingId: string; vehicleId: string; status: string; effectiveStatus: string; actionable: boolean; createdAt: string; expiresAt: string; respondedAt: string | null; reasonCode: string | null; unavailabilityReason: string | null; vehicleCategory: VehicleCategory; routePrecision: 'APPROXIMATE_0_01_DEGREE'; routePreview: AreaPoint[] };
export type OfferPage = { items: OfferView[]; page: number; size: number; hasNext: boolean };
export type AcceptanceView = { bookingId: string; acceptedOfferId: string; status: 'ASSIGNED'; driverId: string; vehicleId: string; confirmedAt: string };
// I17 deliberately retains no precise stops from DriverBookingView. Fulfillment belongs to I18.
export type ActiveBooking = { bookingId: string; status: 'ASSIGNED' | 'ARRIVED' | 'IN_PROGRESS'; arrivedAt: string | null; startedAt: string | null; driverId: string; vehicleId: string };
export const invalid = () => new TransportError('protocol', 'Služba nevrátila overiteľné vodičské údaje.');
export function object(value: unknown): Record<string, unknown> {
  if (!value || typeof value !== 'object' || Array.isArray(value)) throw invalid();
  return value as Record<string, unknown>;
}
export const instant = (v: unknown): v is string => typeof v === 'string' && /^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(?:\.\d{1,9})?Z$/.test(v) && Number.isFinite(Date.parse(v)) && new Date(v).toISOString().slice(0, 19) === v.slice(0, 19);
const text = (v: unknown): v is string => typeof v === 'string' && v.trim().length > 0;
const nullableText = (v: unknown) => v === null || text(v), nullableDate = (v: unknown) => v === null || instant(v);
const category = (v: unknown) => typeof v === 'string' && Object.hasOwn(vehicleCategories, v);
const approval = (v: unknown) => ['PENDING', 'APPROVED', 'REJECTED', 'SUSPENDED'].includes(v as string);
export function parseDriver(value: unknown, accountId: string): DriverView {
  const v = object(value);
  if (!uuid(v.driverId) || !uuid(v.accountId) || v.accountId !== accountId || !approval(v.approvalStatus) || typeof v.online !== 'boolean' || !nullableDate(v.approvedAt) || !instant(v.createdAt) || !instant(v.updatedAt)) throw invalid();
  return v as DriverView;
}
export function parseVehicle(value: unknown): VehicleView {
  const v = object(value);
  if (!uuid(v.vehicleId) || !text(v.registrationNumber) || !text(v.brand) || !text(v.model) || !Number.isInteger(v.passengerCapacity) || (v.passengerCapacity as number) < 1 || !category(v.category) || !approval(v.approvalStatus) || typeof v.active !== 'boolean' || !instant(v.createdAt) || !instant(v.updatedAt)) throw invalid();
  return v as VehicleView;
}
export function parseVehicles(value: unknown): AssignedVehicleView[] {
  if (!Array.isArray(value)) throw invalid();
  return value.map(value => { const v = object(value); if (!uuid(v.assignmentId) || !instant(v.assignedAt) || !nullableDate(v.endedAt)) throw invalid(); return { assignmentId: v.assignmentId, vehicle: parseVehicle(v.vehicle), assignedAt: v.assignedAt, endedAt: v.endedAt as string | null }; });
}
export function parseOffer(value: unknown, expectedId?: string): OfferView {
  const v = object(value);
  if (!uuid(v.offerId) || expectedId && v.offerId !== expectedId || !uuid(v.bookingId) || !uuid(v.vehicleId) || !text(v.status) || !text(v.effectiveStatus) || typeof v.actionable !== 'boolean'
    || !instant(v.createdAt) || !instant(v.expiresAt) || !nullableDate(v.respondedAt) || !nullableText(v.reasonCode) || !nullableText(v.unavailabilityReason) || !category(v.vehicleCategory)
    || v.routePrecision !== 'APPROXIMATE_0_01_DEGREE' || !Array.isArray(v.routePreview) || v.routePreview.length < 2 || v.routePreview.length > 10) throw invalid();
  v.routePreview.forEach((value, index) => {
    const p = object(value), last = (v.routePreview as unknown[]).length - 1;
    if (p.position !== index || p.kind !== (index === 0 ? 'PICKUP' : index === last ? 'DROPOFF' : 'VIA') || typeof p.latitude !== 'number' || !Number.isFinite(p.latitude) || Math.abs(p.latitude) > 90 || typeof p.longitude !== 'number' || !Number.isFinite(p.longitude) || Math.abs(p.longitude) > 180) throw invalid();
  });
  return v as OfferView;
}
export function parsePage(value: unknown, page: number, size: number): OfferPage {
  const v = object(value);
  if (!Array.isArray(v.items) || v.items.length > size || v.page !== page || v.size !== size || typeof v.hasNext !== 'boolean') throw invalid();
  return { items: v.items.map(value => parseOffer(value)), page, size, hasNext: v.hasNext };
}
export function parseAcceptance(value: unknown, expected: { offerId: string; bookingId: string; driverId: string; vehicleId: string }): AcceptanceView {
  const v = object(value);
  if (v.acceptedOfferId !== expected.offerId || !uuid(v.acceptedOfferId) || v.bookingId !== expected.bookingId || v.driverId !== expected.driverId || v.vehicleId !== expected.vehicleId || v.status !== 'ASSIGNED' || !instant(v.confirmedAt)) throw invalid();
  return v as AcceptanceView;
}
export function parseActive(value: unknown): ActiveBooking {
  const v = object(value);
  if (!uuid(v.bookingId) || !uuid(v.driverId) || !uuid(v.vehicleId) || !['ASSIGNED', 'ARRIVED', 'IN_PROGRESS'].includes(v.status as string) || !nullableDate(v.arrivedAt) || !nullableDate(v.startedAt) || !Array.isArray(v.stops)) throw invalid();
  return { bookingId: v.bookingId, status: v.status as ActiveBooking['status'], driverId: v.driverId, vehicleId: v.vehicleId, arrivedAt: v.arrivedAt as string | null, startedAt: v.startedAt as string | null };
}
function options(signal: AbortSignal) { return { signal: AbortSignal.any([signal, AbortSignal.timeout(15_000)]), expectedStatus: 200 }; }
async function missingAsNull<T>(read: () => Promise<T>, code: string): Promise<T | null> {
  try { return await read(); } catch (e) { if (e instanceof ApiError && e.status === 404 && e.code === code) return null; throw e; }
}
export const readDriver = (session: AuthSession, accountId: string, signal: AbortSignal) => missingAsNull(async () => parseDriver(await session.request('/drivers/me', options(signal)), accountId), 'DRIVER_NOT_FOUND');
export const readVehicle = (session: AuthSession, signal: AbortSignal) => missingAsNull(async () => parseVehicle(await session.request('/drivers/me/active-vehicle', options(signal))), 'ACTIVE_VEHICLE_NOT_FOUND');
export async function readVehicles(session: AuthSession, signal: AbortSignal) { return parseVehicles(await session.request('/drivers/me/vehicles', options(signal))); }
export async function readOffers(session: AuthSession, page: number, signal: AbortSignal, size = 20) {
  if (!Number.isInteger(page) || page < 0 || page > 10000 || !Number.isInteger(size) || size < 1 || size > 100) throw invalid();
  return parsePage(await session.request(`/drivers/me/offers?page=${page}&size=${size}`, options(signal)), page, size);
}
export async function readOffer(session: AuthSession, id: string, signal: AbortSignal) {
  if (!uuid(id)) throw invalid(); return parseOffer(await session.request(`/drivers/me/offers/${id}`, options(signal)), id);
}
export const readActive = (session: AuthSession, signal: AbortSignal) => missingAsNull(async () => parseActive(await session.request('/drivers/me/active-booking', options(signal))), 'ACTIVE_BOOKING_NOT_FOUND');
export async function setPresence(session: AuthSession, accountId: string, driverId: string, online: boolean, signal: AbortSignal) {
  if (!uuid(accountId) || !uuid(driverId) || typeof online !== 'boolean') throw invalid();
  const result = parseDriver(await session.request('/drivers/me/presence', { ...options(signal), method: 'PATCH', body: { online } }), accountId);
  if (result.driverId !== driverId || result.online !== online) throw invalid(); return result;
}
export async function decideOffer(session: AuthSession, intent: { kind: 'accept' | 'decline'; offerId: string; bookingId: string; driverId: string; vehicleId: string }, signal: AbortSignal) {
  if (![intent.offerId, intent.bookingId, intent.driverId, intent.vehicleId].every(uuid)) throw invalid();
  const value = await session.request(`/drivers/me/offers/${intent.offerId}/${intent.kind}`, { ...options(signal), method: 'POST' });
  if (intent.kind === 'accept') return parseAcceptance(value, intent);
  const result = parseOffer(value, intent.offerId);
  if (result.status !== 'DECLINED' || result.bookingId !== intent.bookingId || result.vehicleId !== intent.vehicleId) throw invalid(); return result;
}
export function driverMessage(error: unknown) {
  if (error instanceof ApiError) {
    const messages: Record<string, string> = { DRIVER_NOT_FOUND: 'Vodičský profil ešte nebol vytvorený.', ACTIVE_VEHICLE_NOT_FOUND: 'Nemáte aktuálne priradené vozidlo.', DRIVER_NOT_APPROVED: 'Pre ONLINE je potrebný schválený profil.', FORBIDDEN: 'Vodičské oprávnenie bolo odmietnuté.', CSRF_INVALID: 'Bezpečnostné overenie sa zmenilo. Príkaz sa automaticky neopakuje.', UNAUTHENTICATED: 'Prihlásenie sa nepodarilo overiť.', OFFER_NOT_FOUND: 'Ponuka nie je dostupná pre váš účet.', OFFER_NOT_ACTIONABLE: 'Ponuka už neumožňuje nové rozhodnutie.', CANDIDATE_NOT_ELIGIBLE: 'Podmienky vodiča alebo vozidla sa zmenili.', DRIVER_NOT_ELIGIBLE: 'Vodič už nespĺňa podmienky.', CAPACITY_UNAVAILABLE: 'Vodič alebo vozidlo už má rezervovanú kapacitu.', ACTIVE_BOOKING_NOT_FOUND: 'Služba nevrátila aktívnu jazdu.', DISPATCH_UNAVAILABLE: 'Ponuky sú dočasne nedostupné.', DRIVERS_UNAVAILABLE: 'Vodičské údaje sú dočasne nedostupné.', IDENTITY_UNAVAILABLE: 'Overenie identity je dočasne nedostupné.', INVALID_REQUEST: 'Požiadavka nie je platná.' };
    return `${messages[error.code] ?? 'Server odmietol operáciu.'} [${error.status} ${error.code}]`;
  }
  return error instanceof TransportError ? error.message : 'Vodičské údaje sa nepodarilo bezpečne overiť.';
}
export const time = (value: string | null) => value === null ? 'Server neurčil' : new Date(value).toLocaleString('sk-SK');
