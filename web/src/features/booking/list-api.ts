import type { AuthSession } from '../auth/session';
import { ApiError, TransportError } from '../../shared/api/http';
import { vehicleCategories, type VehicleCategory } from '../route/draft';
import { uuid } from './api';

export const listStatuses = { ACTIVE: ['SEARCHING', 'ASSIGNED', 'ARRIVED', 'IN_PROGRESS'], HISTORY: ['COMPLETED', 'CANCELLED', 'EXPIRED', 'ABORTED'] } as const;
export type BookingScope = keyof typeof listStatuses;
export type BookingListItem = { bookingId: string; quoteId: string; status: string; createdAt: string; paymentMethod: 'CASH'; vehicleCategory: VehicleCategory; currency: 'EUR'; grossTotal: number };
export type BookingList = { items: BookingListItem[]; nextCursor: string | null };
export const listProtocolError = () => new TransportError('protocol', 'Služba nevrátila overiteľný zoznam jázd. Obnovte zoznam od prvej stránky.');
function object(value: unknown): Record<string, unknown> {
  if (!value || typeof value !== 'object' || Array.isArray(value)) throw listProtocolError();
  return value as Record<string, unknown>;
}
// Validate only a bounded transport token. Its contents, date and ID stay opaque.
const cursorToken = (value: unknown): value is string => typeof value === 'string' && /^[A-Za-z0-9_-]{1,512}$/.test(value);
function timestamp(value: unknown): value is string {
  return typeof value === 'string' && /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?Z$/.test(value)
    && Number.isFinite(Date.parse(value)) && new Date(value).toISOString().slice(0, 19) === value.slice(0, 19);
}
export function parseBookingList(value: unknown, scope: BookingScope, limit = 20): BookingList {
  const page = object(value);
  if (Object.keys(page).length !== 2 || !Array.isArray(page.items) || page.items.length > limit || (page.items.length === 0 && page.nextCursor !== null)
    || (page.nextCursor !== null && !cursorToken(page.nextCursor))) throw listProtocolError();
  const fields = ['bookingId', 'quoteId', 'status', 'createdAt', 'paymentMethod', 'vehicleCategory', 'currency', 'grossTotal'];
  const items = page.items.map(value => {
    const item = object(value);
    if (Object.keys(item).length !== fields.length || !fields.every(field => Object.hasOwn(item, field))
      || !uuid(item.bookingId) || !uuid(item.quoteId) || typeof item.status !== 'string' || !(listStatuses[scope] as readonly string[]).includes(item.status)
      || !timestamp(item.createdAt) || item.paymentMethod !== 'CASH' || item.currency !== 'EUR'
      || typeof item.vehicleCategory !== 'string' || !Object.hasOwn(vehicleCategories, item.vehicleCategory)
      || typeof item.grossTotal !== 'number' || !Number.isFinite(item.grossTotal) || item.grossTotal <= 0) throw listProtocolError();
    return item as unknown as BookingListItem;
  });
  return { items, nextCursor: page.nextCursor as string | null };
}
export async function readBookingList(session: AuthSession, scope: BookingScope, signal: AbortSignal, cursor?: string, limit = 20) {
  if (!Object.hasOwn(listStatuses, scope) || !Number.isInteger(limit) || limit < 1 || limit > 50 || (cursor !== undefined && !cursorToken(cursor))) throw listProtocolError();
  const query = new URLSearchParams({ scope, limit: String(limit) });
  if (cursor !== undefined) query.set('cursor', cursor);
  const value = await session.request(`/bookings?${query}`, { method: 'GET', expectedStatus: 200, signal: AbortSignal.any([signal, AbortSignal.timeout(15_000)]) });
  return parseBookingList(value, scope, limit);
}
export function listMessage(error: unknown): string {
  if (error instanceof ApiError) {
    if (error.status === 400) return 'Pokračovanie zoznamu služba odmietla. Obnovte zoznam od prvej stránky.';
    if (error.status === 401) return 'Prihlásenie už nie je platné. Overte svoj účet.';
    if (error.status === 403) return 'Na zobrazenie jázd potrebujete oprávnenie zákazníka.';
    if (error.status === 503) return 'Služba objednávok je dočasne nedostupná. Zoznam nevieme potvrdiť.';
    if (error.status === 429) return 'Príliš veľa požiadaviek. Počkajte a potom obnovte zoznam.';
  }
  if (error instanceof TransportError && error.kind === 'protocol') return error.message;
  return 'Zoznam sa nepodarilo načítať včas. Skontrolujte pripojenie a skúste to znovu.';
}
