import type { AuthSession } from '../auth/session';
import { ApiError, TransportError } from '../../shared/api/http';
import { vehicleCategories, type VehicleCategory } from '../route/draft';

export const uuid = (value: unknown): value is string => typeof value === 'string' && /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(value);
export const statusText: Record<string, string> = {
  SEARCHING: 'Objednávka bola vytvorená a čaká na pridelenie vodiča.', ASSIGNED: 'Vodič bol priradený.',
  ARRIVED: 'Vodič dorazil.', IN_PROGRESS: 'Jazda prebieha.', COMPLETED: 'Jazda bola dokončená.',
  CANCELLED: 'Objednávka bola zrušená.', EXPIRED: 'Platnosť hľadania vodiča uplynula.',
  ABORTED: 'Jazda bola ukončená prevádzkovým zásahom.',
};
export const terminal = (status: string) => ['COMPLETED', 'CANCELLED', 'EXPIRED', 'ABORTED'].includes(status);
export type BookingView = {
  bookingId: string; customerId: string; quoteId: string; status: string; paymentMethod: 'CASH'; createdAt: string;
  arrivedAt?: string | null; startedAt?: string | null; completedAt?: string | null; abortedAt?: string | null;
  contact: { name: string; phoneNumber: string };
  price: { tariffVersionId: string; vehicleCategory: VehicleCategory; currency: 'EUR'; netTotal: number; vatTotal: number; grossTotal: number };
  stops: { position: number; kind: 'PICKUP' | 'VIA' | 'DROPOFF'; latitude: number; longitude: number }[];
};
const invalid = () => new TransportError('protocol', 'Služba nevrátila overiteľný detail jazdy.');
function object(value: unknown): Record<string, unknown> {
  if (typeof value !== 'object' || value === null || Array.isArray(value)) throw invalid();
  return value as Record<string, unknown>;
}
const text = (value: unknown) => typeof value === 'string' && value.trim().length > 0;
const date = (value: unknown) => typeof value === 'string' && Number.isFinite(Date.parse(value));
const number = (value: unknown): value is number => typeof value === 'number' && Number.isFinite(value);
export function parseBooking(value: unknown, expectedId?: string): BookingView {
  const b = object(value), contact = object(b.contact), price = object(b.price);
  if (!uuid(b.bookingId) || (expectedId && b.bookingId !== expectedId) || !uuid(b.customerId) || !uuid(b.quoteId)
    || !text(b.status) || b.paymentMethod !== 'CASH' || !date(b.createdAt)
    || !text(contact.name) || !text(contact.phoneNumber) || !uuid(price.tariffVersionId)
    || typeof price.vehicleCategory !== 'string' || !Object.hasOwn(vehicleCategories, price.vehicleCategory) || price.currency !== 'EUR'
    || !['netTotal', 'vatTotal', 'grossTotal'].every(key => number(price[key]) && price[key] >= 0)
    || !Array.isArray(b.stops) || b.stops.length < 2 || b.stops.length > 10) throw invalid();
  for (const key of ['arrivedAt', 'startedAt', 'completedAt', 'abortedAt']) {
    if (b[key] !== undefined && b[key] !== null && !date(b[key])) throw invalid();
  }
  b.stops.forEach((value, index) => {
    const stop = object(value), kind = index === 0 ? 'PICKUP' : index === (b.stops as unknown[]).length - 1 ? 'DROPOFF' : 'VIA';
    if (stop.position !== index || stop.kind !== kind || !number(stop.latitude) || Math.abs(stop.latitude) > 90
      || !number(stop.longitude) || Math.abs(stop.longitude) > 180) throw invalid();
  });
  // Unknown statuses remain readable, with no cancel control or assumed payment flow.
  return b as unknown as BookingView;
}
export async function readBooking(session: AuthSession, id: string, signal: AbortSignal) {
  return parseBooking(await session.request(`/bookings/${id}`, { expectedStatus: 200, signal: AbortSignal.any([signal, AbortSignal.timeout(15_000)]) }), id);
}
export async function createBooking(session: AuthSession, quoteId: string, key: string, signal: AbortSignal) {
  const receipt = parseBooking(await session.request('/bookings', { method: 'POST', expectedStatus: 201,
    body: { quoteId, paymentMethod: 'CASH' }, headers: { 'Idempotency-Key': key }, signal: AbortSignal.any([signal, AbortSignal.timeout(15_000)]) }));
  if (receipt.quoteId !== quoteId) throw invalid();
  return receipt.bookingId;
}
export async function cancelBooking(session: AuthSession, id: string, signal: AbortSignal) {
  await session.request(`/bookings/${id}/cancel`, { method: 'POST', expectedStatus: 200, signal: AbortSignal.any([signal, AbortSignal.timeout(15_000)]) });
}
export function bookingMessage(error: unknown): string {
  if (error instanceof ApiError) {
    const messages: Record<string, string> = {
      QUOTE_EXPIRED: 'Cenová ponuka už neplatí. Novú cenu si vyžiadajte vedome.',
      QUOTE_ALREADY_USED: 'Táto ponuka už bola použitá. Ďalšiu objednávku sme nevytvorili.',
      QUOTE_NOT_FOUND: 'Cenová ponuka nie je dostupná pre tento účet.',
      IDEMPOTENCY_CONFLICT: 'Pôvodný kľúč je spojený s iným zámerom. Objednávku nemožno bezpečne potvrdiť.',
      INVALID_IDEMPOTENCY_KEY: 'Služba odmietla kľúč objednávky.',
      BOOKING_STATE_CONFLICT: 'Stav jazdy sa zmenil. Zrušenie už nemusí byť dostupné.',
      BOOKING_CONFLICT: 'Služba hlási konflikt objednávky. Požiadavku sme automaticky nezopakovali.',
      CUSTOMER_NOT_FOUND: 'Najprv doplňte zákaznícky profil.', INVALID_CUSTOMER_PROFILE: 'Skontrolujte údaje zákazníckeho profilu.',
      BOOKINGS_UNAVAILABLE: 'Služba objednávok je dočasne nedostupná.',
      BOOKING_NOT_FOUND: 'Objednávka neexistuje alebo k nej nemáte prístup.',
      CSRF_INVALID: 'Bezpečnostné overenie sa zmenilo. Požiadavku sme nezopakovali.',
    };
    if (messages[error.code]) return messages[error.code];
    if (error.status === 429) return 'Príliš veľa požiadaviek. Overenie zopakujeme s odstupom.';
    if (error.status === 503) return 'Služba objednávok je dočasne nedostupná.';
    if (error.status === 401 || error.status === 403) return 'Overte prihlásenie a oprávnenie zákazníka.';
  }
  return 'Aktuálny výsledok sa nepodarilo overiť. Skontrolujte pripojenie.';
}
