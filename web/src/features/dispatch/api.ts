import type { AuthSession } from '../auth/session';
import { ApiError, TransportError } from '../../shared/api/http';
import { uuid } from '../booking/api';
import type { VehicleCategory } from '../route/draft';
import { vehicleCategories } from '../route/draft';

export type QueueItem = { bookingId: string; status: 'SEARCHING'; createdAt: string; searchDeadline: string | null; vehicleCategory: VehicleCategory; paymentMethod: string; ready: boolean; unavailableReason: string | null };
export type Candidate = { driverId: string; vehicleId: string; vehicleCategory: VehicleCategory; fleetId: string | null; eligibleSnapshot: boolean };
export type Page<T> = { items: T[]; nextCursor: string | null };
export type CandidatePage = Page<Candidate> & { ready: boolean; unavailableReason: string | null };
export type OfferIntent = { bookingId: string; driverId: string };
export type OfferReceipt = OfferIntent & { offerId: string; vehicleId: string; status: string; effectiveStatus: string; actionable: boolean; createdAt: string; expiresAt: string; unavailabilityReason: string | null; created: boolean };
export const reasons = { DRIVER_UNAVAILABLE: 'Vodič nie je dostupný', VEHICLE_BREAKDOWN: 'Porucha vozidla', SAFETY_INCIDENT: 'Bezpečnostný incident', OPERATIONAL_FAILURE: 'Prevádzkové zlyhanie', OTHER: 'Iný dôvod' } as const;
export type AbortReason = keyof typeof reasons;
export type RecoveryView = { bookingId: string; status: 'ASSIGNED' | 'ARRIVED' | 'IN_PROGRESS'; createdAt: string; arrivedAt: string | null; startedAt: string | null; driverId: string; vehicleId: string; capacityReserved: true };
export type AbortView = { bookingId: string; previousStatus: RecoveryView['status']; status: 'ABORTED'; abortedAt: string; capacityReleased: true; decisionId: string };
export const invalid = () => new TransportError('protocol', 'Služba nevrátila overiteľnú odpoveď dispečingu. Obnovte čítanie od začiatku.');
export function object(value: unknown): Record<string, unknown> {
  if (!value || typeof value !== 'object' || Array.isArray(value)) throw invalid();
  return value as Record<string, unknown>;
}
const text = (v: unknown): v is string => typeof v === 'string' && v.trim().length > 0;
export const instant = (v: unknown): v is string => typeof v === 'string' && /^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(?:\.\d{1,9})?Z$/.test(v) && Number.isFinite(Date.parse(v)) && new Date(v).toISOString().slice(0, 19) === v.slice(0, 19);
const nullableText = (v: unknown) => v === null || text(v);
const nullableDate = (v: unknown) => v === null || instant(v);
const category = (v: unknown) => typeof v === 'string' && Object.hasOwn(vehicleCategories, v);
const active = (v: unknown) => ['ASSIGNED', 'ARRIVED', 'IN_PROGRESS'].includes(v as string);
function readiness(v: Record<string, unknown>) {
  if (typeof v.ready !== 'boolean' || !nullableText(v.unavailableReason) || v.ready !== (v.unavailableReason === null)) throw invalid();
}
// Cursors remain opaque. Only the documented wire envelope is checked; never decode or rewrite them.
export function cursor(v: unknown, queue: boolean): string | null {
  if (v === null) return null;
  if (typeof v !== 'string' || !(queue ? /^[A-Za-z0-9_-]{39}$/ : /^[A-Za-z0-9_-]{23}$/).test(v)) throw invalid();
  return v;
}
export function parseQueue(value: unknown): Page<QueueItem> {
  const page = object(value), nextCursor = cursor(page.nextCursor, true);
  if (!Array.isArray(page.items) || page.items.length > 50) throw invalid();
  const items = page.items.map(value => {
    const v = object(value); readiness(v);
    if (!uuid(v.bookingId) || v.status !== 'SEARCHING' || !instant(v.createdAt) || !nullableDate(v.searchDeadline) || !category(v.vehicleCategory) || !text(v.paymentMethod)) throw invalid();
    return v as QueueItem;
  });
  return { items, nextCursor };
}
export function parseCandidates(value: unknown): CandidatePage {
  const page = object(value); readiness(page);
  const nextCursor = cursor(page.nextCursor, false);
  if (!Array.isArray(page.items) || page.items.length > 50 || (!page.ready && (page.items.length || nextCursor !== null))) throw invalid();
  const items = page.items.map(value => {
    const v = object(value);
    if (!uuid(v.driverId) || !uuid(v.vehicleId) || !category(v.vehicleCategory) || !(v.fleetId === null || uuid(v.fleetId)) || typeof v.eligibleSnapshot !== 'boolean') throw invalid();
    return v as Candidate;
  });
  return { items, nextCursor, ready: page.ready as boolean, unavailableReason: page.unavailableReason as string | null };
}
export function parseOffer(value: unknown, status: number, intent: OfferIntent): OfferReceipt {
  const v = object(value);
  if (!uuid(v.offerId) || !uuid(v.bookingId) || !uuid(v.driverId) || !uuid(v.vehicleId)
    || v.bookingId !== intent.bookingId || v.driverId !== intent.driverId
    || !((status === 201 && v.created === true) || (status === 200 && v.created === false))
    || !text(v.status) || !text(v.effectiveStatus) || typeof v.actionable !== 'boolean'
    || !instant(v.createdAt) || !instant(v.expiresAt) || !nullableText(v.unavailabilityReason)) throw invalid();
  return v as OfferReceipt;
}
export function parseRecovery(value: unknown, id: string): RecoveryView {
  const v = object(value);
  if (!uuid(v.bookingId) || v.bookingId !== id || !active(v.status) || !instant(v.createdAt) || !nullableDate(v.arrivedAt) || !nullableDate(v.startedAt)
    || !uuid(v.driverId) || !uuid(v.vehicleId) || v.capacityReserved !== true) throw invalid();
  return v as RecoveryView;
}
export function parseAbort(value: unknown, id: string): AbortView {
  const v = object(value);
  if (!uuid(v.bookingId) || v.bookingId !== id || !active(v.previousStatus) || v.status !== 'ABORTED' || !instant(v.abortedAt) || v.capacityReleased !== true || !uuid(v.decisionId)) throw invalid();
  return v as AbortView;
}
const options = (signal: AbortSignal) => ({ signal: AbortSignal.any([signal, AbortSignal.timeout(15_000)]) });
export async function readQueue(session: AuthSession, signal: AbortSignal, after?: string) {
  return parseQueue(await session.request(`/admin/dispatch/queue?limit=20${after !== undefined ? `&cursor=${encodeURIComponent(cursor(after, true)!)}` : ''}`, { ...options(signal), expectedStatus: 200 }));
}
export async function readCandidates(session: AuthSession, id: string, signal: AbortSignal, after?: string) {
  if (!uuid(id)) throw invalid();
  return parseCandidates(await session.request(`/admin/dispatch/queue/${id}/candidates?limit=20${after !== undefined ? `&cursor=${encodeURIComponent(cursor(after, false)!)}` : ''}`, { ...options(signal), expectedStatus: 200 }));
}
export async function createOffer(session: AuthSession, intent: OfferIntent, signal: AbortSignal) {
  if (!uuid(intent.bookingId) || !uuid(intent.driverId)) throw invalid();
  let status = 0;
  const value = await session.request('/admin/dispatch/offers', { ...options(signal), method: 'POST', body: { bookingId: intent.bookingId, driverId: intent.driverId }, onStatus: value => { status = value; } });
  return parseOffer(value, status, intent);
}
export async function manualTakeover(session: AuthSession, bookingId: string, signal: AbortSignal) {
  if (!uuid(bookingId)) throw invalid();
  const value = object(await session.request(`/admin/dispatch/queue/${bookingId}/manual-takeover`, { ...options(signal), method: 'POST', expectedStatus: 200 }));
  if (value.bookingId !== bookingId || value.mode !== 'MANUAL_TAKEOVER' || typeof value.changed !== 'boolean') throw invalid();
  return value;
}
export async function readRecovery(session: AuthSession, id: string, signal: AbortSignal) {
  if (!uuid(id)) throw invalid();
  return parseRecovery(await session.request(`/admin/bookings/${id}`, { ...options(signal), expectedStatus: 200 }), id);
}
export async function abortBooking(session: AuthSession, intent: { bookingId: string; reasonCode: AbortReason; key: string }, signal: AbortSignal) {
  if (!uuid(intent.bookingId) || !uuid(intent.key) || !Object.hasOwn(reasons, intent.reasonCode)) throw invalid();
  return parseAbort(await session.request(`/admin/bookings/${intent.bookingId}/abort`, { ...options(signal), method: 'POST', body: { reasonCode: intent.reasonCode }, headers: { 'Idempotency-Key': intent.key }, expectedStatus: 200 }), intent.bookingId);
}
const unavailable: Record<string, string> = { SEARCH_DEADLINE_ELAPSED: 'Čas hľadania uplynul', CUSTOMER_NOT_ACTIVE: 'Zákazník nie je aktívny', DISPATCH_DISABLED: 'Vytváranie ponúk je vypnuté', PAYMENT_NOT_SUPPORTED: 'Platba nie je podporovaná' };
export const reasonText = (reason: string | null) => reason === null ? 'Bez dôvodu nedostupnosti' : `${unavailable[reason] ?? 'Server označil výsledok ako nedostupný'} (${reason})`;
export function errorText(error: unknown) {
  if (error instanceof ApiError) {
    if (error.code === 'AUTOMATIC_OFFER_PENDING') return 'Aktívna ponuka sa musí najprv vyriešiť alebo expirovať. Manuálne prevzatie sa nepotvrdilo. (409 AUTOMATIC_OFFER_PENDING)';
    if (error.code === 'MANUAL_TAKEOVER_REQUIRED') return 'Objednávku spravuje automatický dispečing. Pred novou manuálnou ponukou ju výslovne prevezmite. (409 MANUAL_TAKEOVER_REQUIRED)';
    const messages: Record<string, string> = { INVALID_REQUEST: 'Neplatná požiadavka alebo cursor. Obnovte prvú stránku.', UNAUTHENTICATED: 'Prihlásenie sa nepodarilo overiť.', FORBIDDEN: 'Prístup bol odmietnutý. Overte aktuálne oprávnenia.', CSRF_INVALID: 'Bezpečnostné overenie sa zmenilo. Mutácia sa automaticky neopakuje.', BOOKING_NOT_FOUND: 'Objednávka neexistuje alebo už nie je dostupná pre toto čítanie. Stav ASSIGNED tým nie je potvrdený.', CANDIDATE_NOT_ELIGIBLE: 'Vodič už nespĺňa podmienky. Obnovte kandidátov.', DISPATCH_DISABLED: 'Tvorba ponúk je vypnutá.', OFFER_STATE_CONFLICT: 'Stav ponuky sa zmenil.', BOOKING_STATE_CONFLICT: 'Stav objednávky sa zmenil.', IDEMPOTENCY_CONFLICT: 'Zámer je v konflikte. Vyžaduje manuálne preverenie.', RECOVERY_STATE_INCONSISTENT: 'Recovery údaje nie sú konzistentné. Vyžadujú manuálne preverenie.', DISPATCH_UNAVAILABLE: 'Dispečing je dočasne nedostupný.', IDENTITY_UNAVAILABLE: 'Overenie identity je dočasne nedostupné.' };
    return `${messages[error.code] ?? 'Server odmietol operáciu.'} [${error.status} ${error.code}]`;
  }
  return error instanceof TransportError ? error.message : 'Operáciu sa nepodarilo bezpečne overiť.';
}
