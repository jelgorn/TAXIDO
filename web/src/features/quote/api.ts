import type { AuthSession } from '../auth/session';
import { ApiError, TransportError } from '../../shared/api/http';
import type { QuoteRequest, RoutePoint, VehicleCategory } from '../route/draft';

export type QuoteView = {
  quoteId: string; grossTotal: number; netTotal: number; vatTotal: number; vatPercent: number; currency: string;
  distanceMeters: number; durationSeconds: number; vehicleCategory: VehicleCategory; createdAt: string; expiresAt: string;
};
const invalid = () => new TransportError('protocol', 'Služba nevrátila platnú cenovú ponuku pre tento návrh.');
function object(value: unknown): Record<string, unknown> {
  if (typeof value !== 'object' || value === null || Array.isArray(value)) throw invalid();
  return value as Record<string, unknown>;
}
function amount(value: unknown, positive = false): number {
  if (typeof value !== 'number' || !Number.isFinite(value) || (positive ? value <= 0 : value < 0)) throw invalid();
  return value;
}
function matches(value: unknown, expected: RoutePoint) {
  const point = object(value);
  if (point.latitude !== expected.latitude || point.longitude !== expected.longitude) throw invalid();
}
export function parseQuote(value: unknown, expected: QuoteRequest, accountId: string): QuoteView {
  const quote = object(value), route = object(quote.route), request = object(route.request), tariff = object(quote.tariff), breakdown = object(quote.breakdown);
  if (typeof quote.quoteId !== 'string' || !/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(quote.quoteId)
    || quote.ownerAccountId !== accountId || quote.currency !== 'EUR' || tariff.currency !== quote.currency
    || tariff.serviceType !== expected.serviceType || tariff.vehicleCategory !== expected.vehicleCategory
    || !Array.isArray(request.stops) || request.stops.length !== expected.stops.length
    || typeof quote.createdAt !== 'string' || !Number.isFinite(Date.parse(quote.createdAt))
    || typeof quote.expiresAt !== 'string' || !Number.isFinite(Date.parse(quote.expiresAt)) || Date.parse(quote.expiresAt) <= Date.parse(quote.createdAt)) throw invalid();
  matches(request.pickup, expected.pickup); matches(request.dropoff, expected.dropoff);
  request.stops.forEach((point, index) => matches(point, expected.stops[index]));
  const distanceMeters = amount(route.distanceMeters, true), durationSeconds = amount(route.durationSeconds, true);
  const vatPercent = amount(breakdown.vatPercent);
  if (distanceMeters > 10_000_000 || durationSeconds > 604_800 || vatPercent > 100) throw invalid();
  return { quoteId: quote.quoteId, grossTotal: amount(breakdown.grossTotal, true), netTotal: amount(breakdown.netTotal),
    vatTotal: amount(breakdown.vatTotal), vatPercent, currency: quote.currency, distanceMeters, durationSeconds,
    vehicleCategory: expected.vehicleCategory, createdAt: quote.createdAt, expiresAt: quote.expiresAt };
}
export async function requestQuote(session: AuthSession, body: QuoteRequest, accountId: string, signal: AbortSignal, quoteId?: string) {
  const result = await session.request(quoteId ? `/quotes/${quoteId}` : '/quotes', {
    ...(quoteId ? { expectedStatus: 200 } : { method: 'POST' as const, body, expectedStatus: 201 }),
    signal: AbortSignal.any([signal, AbortSignal.timeout(15_000)]),
  });
  const quote = parseQuote(result, body, accountId);
  if (quoteId && quote.quoteId !== quoteId) throw invalid();
  return quote;
}
export function quoteMessage(error: unknown): string {
  if (error instanceof ApiError) {
    const messages: Record<string, string> = {
      INVALID_REQUEST: 'Služba návrh odmietla. Skontrolujte body a kategóriu.',
      ROUTE_NOT_FOUND: 'Pre tieto body sa nenašla cestná trasa. Upravte návrh.',
      ROUTING_OUTSIDE_COVERAGE: 'Niektorý bod je mimo schváleného pokrytia služby.',
      ROUTING_UNAVAILABLE: 'Cestnú trasu teraz nemožno overiť. Cena nevznikla.',
      ROUTING_TIMEOUT: 'Overenie cestnej trasy trvalo príliš dlho. Cena nevznikla.',
      ROUTING_UPSTREAM_LIMITED: 'Poskytovateľ trasy dosiahol limit. Skúste to neskôr.',
      ROUTING_RATE_LIMITED: 'Dosiahli ste limit požiadaviek na trasu. Skúste to neskôr.',
      ROUTING_BUSY: 'Overovanie trás je práve vyťažené. Skúste to neskôr.',
      ROUTING_INVALID: 'Poskytovateľ nevrátil overiteľnú trasu. Cena nevznikla.',
      ROUTING_UPSTREAM_ERROR: 'Poskytovateľ cestnej trasy požiadavku odmietol. Cena nevznikla.',
      TARIFF_UNAVAILABLE: 'Pre túto trasu a kategóriu nie je schválená platná tarifa.',
      QUOTE_EXPIRED: 'Cenová ponuka už neplatí. Vyžiadajte novú cenu.',
      QUOTE_NOT_FOUND: 'Cenová ponuka nie je dostupná pre tento účet.',
      CSRF_INVALID: 'Bezpečnostné overenie sa zmenilo. Požiadavku sme nezopakovali.',
    };
    if (messages[error.code]) return messages[error.code];
    if (error.status === 401) return 'Platnosť prihlásenia sa zmenila. Overte svoj účet a vyžiadajte cenu znovu.';
    if (error.status === 403) return 'Na získanie ceny potrebujete oprávnenie zákazníka.';
    if (error.status === 422) return 'Cestnú trasu nemožno pre tieto body overiť.';
    if (error.status === 429) return 'Príliš veľa požiadaviek. Skúste to neskôr.';
    if (error.status === 503) return 'Cenová služba teraz nie je dostupná.';
  }
  if (error instanceof TransportError && error.kind === 'protocol') return error.message;
  return 'Odpoveď na cenu sa nepodarilo získať. Výsledok nevieme potvrdiť a požiadavku sme nezopakovali.';
}
export const money = (value: number, currency: string) => new Intl.NumberFormat('sk-SK', { style: 'currency', currency }).format(value);
export const kilometres = (meters: number) => `${new Intl.NumberFormat('sk-SK', { maximumFractionDigits: 2 }).format(meters / 1000)} km`;
export const travelMinutes = (seconds: number) => `${new Intl.NumberFormat('sk-SK', { maximumFractionDigits: 1 }).format(seconds / 60)} min`;
export const validityTime = (value: string) => new Intl.DateTimeFormat('sk-SK', { dateStyle: 'short', timeStyle: 'medium' }).format(new Date(value));
