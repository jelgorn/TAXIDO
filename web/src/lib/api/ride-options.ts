import { feedback } from "../feedback.ts";
import { ApiError } from "./client.ts";
import type { Point, QuoteRequest } from "./contracts.ts";
import { routeGeometry } from "../../features/route/polyline.ts";

export const categories = ["ECONOMY", "BUSINESS", "FIRST_CLASS", "XXL"] as const;
export const MAX_ESTIMATE_TTL_MS = 120_000;
export type RideCategory = QuoteRequest["vehicleCategory"];
export type Availability = "UNPRICED" | "SERVICE_NOT_READY" | "NO_NEARBY_DRIVER" | "AVAILABILITY_UNKNOWN" | "CANDIDATE_DETECTED";
export type RideOption = { category: RideCategory; grossTotal: number | null; currency: "EUR" | null; availability: Availability };
export type RoutePoints = { pickup: Point; dropoff: Point };
export type RideOptions = {
  calculatedAt: string; expiresAt: string; acceptanceGuaranteed: false;
  route: { distanceMeters: number; durationSeconds: number; provider?: string; encodedPolyline?: string; operationalRequest?: RoutePoints }; categories: RideOption[];
  offerToken?: string;
};
export type RideOptionsRequest = Pick<QuoteRequest, "pickup" | "dropoff" | "labels"> & { stops?: unknown };
const invalid = () => new ApiError(502, "INVALID_RIDE_OPTIONS");
function object(value: unknown): Record<string, unknown> {
  if (!value || typeof value !== "object" || Array.isArray(value)) throw invalid();
  return value as Record<string, unknown>;
}
const metric = (value: unknown, max: number): value is number => typeof value === "number" && Number.isFinite(value) && value > 0 && value <= max;
export function rideOptionsFrom(value: unknown): RideOptions {
  const data = object(value), route = object(data.route);
  if (typeof data.calculatedAt !== "string" || typeof data.expiresAt !== "string" || data.acceptanceGuaranteed !== false
      || !Number.isFinite(Date.parse(data.calculatedAt)) || !Number.isFinite(Date.parse(data.expiresAt))
      || Date.parse(data.expiresAt) <= Date.parse(data.calculatedAt) || Date.parse(data.expiresAt) - Date.parse(data.calculatedAt) > MAX_ESTIMATE_TTL_MS
      || !metric(route.distanceMeters, 10_000_000) || !metric(route.durationSeconds, 604800)
      || data.offerToken != null && (typeof data.offerToken !== "string" || !/^[A-Za-z0-9_-]{43}$/.test(data.offerToken))
      || !Array.isArray(data.categories) || data.categories.length !== 4) throw invalid();
  const options = data.categories.map(value => {
    const option = object(value);
    if (!categories.includes(option.category as RideCategory)
        || typeof option.availability !== "string" || !["UNPRICED", "SERVICE_NOT_READY", "NO_NEARBY_DRIVER", "AVAILABILITY_UNKNOWN", "CANDIDATE_DETECTED"].includes(option.availability)
        || (option.availability === "UNPRICED" ? option.grossTotal !== null || option.currency !== null
          : !metric(option.grossTotal, Number.MAX_SAFE_INTEGER / 100) || Number(option.grossTotal.toFixed(2)) !== option.grossTotal || option.currency !== "EUR")) throw invalid();
    return { category: option.category as RideCategory, grossTotal: option.grossTotal as number | null,
      currency: option.currency as "EUR" | null, availability: option.availability as Availability };
  });
  if (new Set(options.map(option => option.category)).size !== 4) throw invalid();
  return { calculatedAt: data.calculatedAt, expiresAt: data.expiresAt, acceptanceGuaranteed: false,
    route: { distanceMeters: route.distanceMeters, durationSeconds: route.durationSeconds, ...routeGeometry(route),
      ...(route.operationalRequest == null ? {} : {operationalRequest: routePointsFrom(route.operationalRequest)}) }, categories: options,
    ...(data.offerToken == null ? {} : {offerToken: data.offerToken as string}) };
}
export function routePointsFrom(value: unknown): RoutePoints {
  const request = object(value) as RideOptionsRequest;
  // Stored snapshots may carry a constant empty "stops" array; a ride is only ever A to B.
  if (request.stops !== undefined && (!Array.isArray(request.stops) || request.stops.length !== 0)) throw invalid();
  return rideOptionsRequest(request);
}
export function routePoint(value: Point): Point {
  if (!value || !Number.isFinite(value.latitude) || !Number.isFinite(value.longitude)
      || Math.abs(value.latitude) > 90 || Math.abs(value.longitude) > 180
      || Number(value.latitude.toFixed(7)) !== value.latitude || Number(value.longitude.toFixed(7)) !== value.longitude)
    throw new ApiError(400, "INVALID_REQUEST");
  return { latitude: value.latitude, longitude: value.longitude };
}
export function rideOptionsRequest(request: RideOptionsRequest): RoutePoints {
  if (!request || (request.stops != null && (!Array.isArray(request.stops) || request.stops.length > 0))) throw new ApiError(400, "INVALID_REQUEST");
  const pickup = routePoint(request.pickup), dropoff = routePoint(request.dropoff);
  if (pickup.latitude === dropoff.latitude && pickup.longitude === dropoff.longitude) throw new ApiError(400, "INVALID_REQUEST");
  return { pickup, dropoff };
}
/** Independent credential-free transport. Never enters SpringClient's CSRF/refresh/mutation queue. */
export async function requestRideOptions(request: RideOptionsRequest, signal: AbortSignal, fetcher: typeof fetch = fetch): Promise<RideOptions> {
  const body = JSON.stringify({ ...rideOptionsRequest(request), ...(request.labels ? { labels: request.labels } : {}) });
  let response: Response;
  try {
    response = await fetcher("/api/v1/public/ride-options", { method: "POST", body,
      credentials: "omit", redirect: "error", cache: "no-store", signal: AbortSignal.any([signal, AbortSignal.timeout(30_000)]),
      headers: { Accept: "application/json", "Content-Type": "application/json" } });
  } catch { throw new ApiError(0, signal.aborted ? "REQUEST_ABORTED" : "NETWORK_UNAVAILABLE"); }
  if (response.status !== 200) {
    let code = "ESTIMATE_UNAVAILABLE";
    try { const error = object(await response.json()); if (typeof error.code === "string" && /^[A-Z0-9_]+$/.test(error.code)) code = error.code; } catch {}
    throw ApiError.fromResponse(response, code);
  }
  try { return rideOptionsFrom(await response.json()); } catch { throw invalid(); }
}
export function rideOptionsMessage(error: unknown) {
  if (!(error instanceof ApiError)) return "Ceny sa nepodarilo načítať. Skúste to znova na svoju žiadosť.";
  if (error.status === 403 || error.code === "ROUTING_UPSTREAM_ERROR") return "Výpočet trasy nie je dostupný. Ceny sa nepodarilo overiť.";
  if (error.status === 503 && error.code === "PUBLIC_ESTIMATES_DISABLED") return "Výpočet cien je na serveri vypnutý. Jazdu ani rezerváciu nemožno potvrdiť.";
  if (error.status === 503 && (error.code === "ROUTING_UNAVAILABLE" || error.code === "ROUTING_TIMEOUT")) return feedback.route.text;
  if (error.code === "ROUTE_POINT_SOURCE_UNSUPPORTED") return "Miesto z vyhľadávania tu zatiaľ nie je dostupné. Vyberte samostatný bod na mape.";
  if (error.status === 422) return "Nenašla sa overená cestná trasa. Skontrolujte miesto nástupu a cieľ.";
  if (error.status === 429) return "Limit výpočtov bol dosiahnutý. Počkajte a skúste znova neskôr.";
  if (error.status === 503) return "Overené ceny momentálne nie sú dostupné. Skúste znova neskôr.";
  if ([400, 405, 413, 415].includes(error.status)) return "Požiadavku na ceny server odmietol. Skontrolujte trasu alebo obnovte stránku.";
  if (error.status === 502) return "Server nevrátil platný odhad. Žiadna cena nebola potvrdená.";
  return "Spojenie so serverom zlyhalo. Ceny sa automaticky nenačítajú znova.";
}
export const availabilityLabel: Record<Availability, string> = {
  UNPRICED: "Cena nie je dostupná", SERVICE_NOT_READY: "Objednávky momentálne nie sú dostupné", NO_NEARBY_DRIVER: "Nenašiel sa vhodný vodič v okolí",
  AVAILABILITY_UNKNOWN: "Dostupnosť vodiča zatiaľ nepoznáme", CANDIDATE_DETECTED: "Vodič v okolí",
};
