import { ApiError, spring } from "./client.ts";
import type { QuoteRequest } from "./contracts.ts";
import { categories, rideOptionsRequest } from "./ride-options.ts";
import type { WebSession } from "./session.ts";
import { routeGeometry } from "../../features/route/polyline.ts";

/** Validated projection of Spring PriceQuote; financial tariff snapshots stay on the server. */
export type PriceQuote = {
  quoteId: string; ownerAccountId: string; currency: "EUR";
  route: { request: ReturnType<typeof rideOptionsRequest>; distanceMeters: number; durationSeconds: number; provider?: string; encodedPolyline?: string };
  tariff: { id: string; vehicleCategory: QuoteRequest["vehicleCategory"]; serviceType: "TAXI" };
  breakdown: { grossTotal: number; netTotal: number; vatTotal: number };
  createdAt: string; expiresAt: string;
};
const invalid = () => new ApiError(502, "INVALID_QUOTE");
const uuid = (v: unknown): v is string => typeof v === "string" && /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(v);
const instant = (v: unknown): v is string => typeof v === "string" && /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?Z$/.test(v) && Number.isFinite(Date.parse(v)) && new Date(v).toISOString().slice(0,19) === v.slice(0,19);
const money = (v: unknown): v is number => typeof v === "number" && Number.isFinite(v) && v >= 0 && v <= Number.MAX_SAFE_INTEGER / 100 && Number(v.toFixed(2)) === v;
function object(v: unknown): Record<string, unknown> { if (!v || typeof v !== "object" || Array.isArray(v)) throw invalid(); return v as Record<string, unknown>; }
export function quoteFrom(value: unknown, accountId: string, expected?: QuoteRequest): PriceQuote {
  try {
    const d = object(value), route = object(d.route), tariff = object(d.tariff), breakdown = object(d.breakdown);
    const request = rideOptionsRequest(object(route.request) as unknown as QuoteRequest);
    const category = tariff.vehicleCategory as QuoteRequest["vehicleCategory"];
    if (!uuid(d.quoteId) || !uuid(d.ownerAccountId) || d.ownerAccountId !== accountId || d.currency !== "EUR"
      || !uuid(tariff.id) || !categories.includes(category) || tariff.serviceType !== "TAXI" || tariff.currency !== "EUR"
      || tariff.algorithm !== "LEGACY_KM_MIN_V1" || tariff.status !== "ACTIVE"
      || expected && (category !== expected.vehicleCategory || JSON.stringify(request) !== JSON.stringify(rideOptionsRequest(expected)))
      || typeof route.distanceMeters !== "number" || !Number.isFinite(route.distanceMeters) || route.distanceMeters <= 0 || route.distanceMeters > 10_000_000
      || typeof route.durationSeconds !== "number" || !Number.isFinite(route.durationSeconds) || route.durationSeconds <= 0 || route.durationSeconds > 604800
      || !money(breakdown.grossTotal) || breakdown.grossTotal <= 0 || !money(breakdown.netTotal) || !money(breakdown.vatTotal)
      || Math.round(breakdown.netTotal * 100) + Math.round(breakdown.vatTotal * 100) !== Math.round(breakdown.grossTotal * 100)
      || !instant(d.createdAt) || !instant(d.expiresAt) || Date.parse(d.expiresAt) <= Date.parse(d.createdAt)
      || Date.parse(d.expiresAt) - Date.parse(d.createdAt) > 86_400_000) throw invalid();
    return { quoteId: d.quoteId, ownerAccountId: d.ownerAccountId, currency: "EUR", route: { request, distanceMeters: route.distanceMeters, durationSeconds: route.durationSeconds, ...routeGeometry(route) },
      tariff: { id: tariff.id, vehicleCategory: category, serviceType: "TAXI" },
      breakdown: { grossTotal: breakdown.grossTotal, netTotal: breakdown.netTotal, vatTotal: breakdown.vatTotal }, createdAt: d.createdAt, expiresAt: d.expiresAt };
  } catch { throw invalid(); }
}
export async function readOwnQuote(owner: WebSession, quoteId: string, accountId: string, signal: AbortSignal): Promise<PriceQuote> {
  const quote = quoteFrom(await owner.get("/api/v1/quotes/" + quoteId, signal, false, accountId), accountId);
  if (quote.quoteId !== quoteId) throw invalid();
  return quote;
}
export async function requestQuote(request: QuoteRequest, accountId: string, current: () => boolean, signal: AbortSignal): Promise<PriceQuote> {
  const body = { ...rideOptionsRequest(request), serviceType: "TAXI", vehicleCategory: request.vehicleCategory, ...(request.labels ? {labels: request.labels} : {}) };
  const response = await spring.ownedMutation("/api/v1/quotes", body, 201, "POST", accountId, current, signal);
  const quote = quoteFrom(await response.json(), accountId, request);
  if (!current()) throw new ApiError(0, "SESSION_CHANGED");
  return quote;
}
export function quoteMessage(error: unknown) {
  if (error instanceof ApiError) {
    if (error.status === 401 || error.status === 403 || error.code === "SESSION_CHANGED") return "Prihlásenie, CUSTOMER oprávnenie alebo CSRF sa nepodarilo overiť. Začnite výber jazdy znova.";
    if (error.status === 409) return "Pre túto trasu a kategóriu nie je platná tarifa. Cena nebola potvrdená.";
    if (error.status === 422) return "Trasa nie je v podporovanom pokrytí alebo sa nenašla cestná trasa.";
    if (error.status === 429) return "Limit výpočtov bol dosiahnutý. Počkajte pred ďalším pokusom.";
    if ([400, 405, 413, 415].includes(error.status)) return "Požiadavku na ponuku server odmietol. Skontrolujte trasu a začnite výber znova.";
    if (error.code === "INVALID_QUOTE") return "Odpoveď servera nezodpovedá účtu, trase alebo kategórii. Pokračovanie je zablokované.";
  }
  return "Výsledok výpočtu je neistý alebo služba nie je dostupná. Požiadavka sa automaticky neopakuje; nový výpočet môže vytvoriť ďalšiu ponuku.";
}
