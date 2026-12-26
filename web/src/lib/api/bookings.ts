import { placeLabelFrom, rideDetailsFrom, type PlaceLabel, type RideDriver, type RideVehicle } from "./ride-detail-fields.ts";
import { ApiError, spring, type ResourceReadGuard } from "./client.ts";
import type { WebSession } from "./session.ts";
import type { PriceQuote } from "./quotes.ts";
import { decodePolyline } from "../../features/route/polyline.ts";
import { categories, rideOptionsRequest, routePoint } from "./ride-options.ts";
export const bookingStatuses = ["WAITING_PAYMENT", "SEARCHING", "ASSIGNED", "ARRIVED", "IN_PROGRESS", "COMPLETED", "CANCELLED", "EXPIRED", "ABORTED"] as const;
export type BookingStatus = typeof bookingStatuses[number];
export type Recovery = { replacementPending: boolean; releaseReason?: string; decisionDeadline?: string; driverUnreachable: boolean; endRequested: boolean; underReview: boolean };
export const problemCategories = { SAFETY: "Bezpečnosť", ROUTE: "Trasa", DRIVER: "Vodič", VEHICLE: "Vozidlo", PAYMENT: "Platba", OTHER: "Iné" } as const;
export type ProblemCategory = keyof typeof problemCategories;
export type Booking = {
  recovery?: Recovery;
  bookingId: string; customerId: string; quoteId: string; status: BookingStatus; createdAt: string;
  driver?: RideDriver; vehicle?: RideVehicle; rating?: number;
  routeGeometry?: { provider: string; encodedPolyline: string };
  arrivedAt?: string; startedAt?: string; completedAt?: string; abortedAt?: string;
  price: { tariffVersionId: string; vehicleCategory: PriceQuote["tariff"]["vehicleCategory"]; currency: "EUR"; netTotal: number; vatTotal: number; grossTotal: number };
  stops: { position: number; kind: "PICKUP" | "VIA" | "DROPOFF"; latitude: number | null; longitude: number | null; name?: string | null; formattedAddress?: string | null; placeId?: string | null; source?: string; verification?: PlaceLabel["verification"] }[];
};
export type BookingItem = { bookingId: string; quoteId: string; status: BookingStatus; createdAt: string; vehicleCategory: Booking["price"]["vehicleCategory"]; currency: "EUR"; grossTotal: number; stops?: {position: number; kind: "PICKUP" | "VIA" | "DROPOFF"; name: string | null; formattedAddress: string | null}[] };
export const uuid = (v: unknown): v is string => typeof v === "string" && /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(v);
export const instant = (v: unknown): v is string => typeof v === "string" && /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?Z$/.test(v) && Number.isFinite(Date.parse(v)) && new Date(v).toISOString().slice(0,19) === v.slice(0,19);
const invalid = () => new ApiError(502, "INVALID_BOOKING");
const object = (v: unknown): Record<string, unknown> => { if (!v || typeof v !== "object" || Array.isArray(v)) throw invalid(); return v as Record<string, unknown>; };
const money = (v: unknown): v is number => typeof v === "number" && Number.isFinite(v) && v >= 0 && v <= Number.MAX_SAFE_INTEGER / 100 && Number(v.toFixed(2)) === v;
function recoveryFrom(value: unknown): Recovery {
  const r = object(value);
  if ([r.replacementPending, r.driverUnreachable, r.endRequested, r.underReview].some(flag => typeof flag !== "boolean")
    || r.releaseReason !== undefined && (typeof r.releaseReason !== "string" || !/^[A-Z_]{1,40}$/.test(r.releaseReason))
    || r.decisionDeadline !== undefined && !instant(r.decisionDeadline)) throw invalid();
  return { replacementPending: r.replacementPending as boolean, driverUnreachable: r.driverUnreachable as boolean, endRequested: r.endRequested as boolean, underReview: r.underReview as boolean,
    ...(r.releaseReason === undefined ? {} : { releaseReason: r.releaseReason }), ...(r.decisionDeadline === undefined ? {} : { decisionDeadline: r.decisionDeadline }) };
}
export function bookingFrom(value: unknown): Booking {
  try {
    const d = object(value), p = object(d.price), contact = object(d.contact);
    if (!uuid(d.bookingId) || !uuid(d.customerId) || !uuid(d.quoteId) || !bookingStatuses.includes(d.status as BookingStatus)
      || !instant(d.createdAt) || !uuid(p.tariffVersionId) || !categories.includes(p.vehicleCategory as Booking["price"]["vehicleCategory"])
      || p.currency !== "EUR" || !money(p.grossTotal) || p.grossTotal <= 0 || !money(p.netTotal) || !money(p.vatTotal)
      || Math.round(p.netTotal * 100) + Math.round(p.vatTotal * 100) !== Math.round(p.grossTotal * 100)
      || typeof contact.name !== "string" || !contact.name.trim() || contact.name.length > 201 || /\p{Cc}/u.test(contact.name)
      || typeof contact.phoneNumber !== "string" || !/^\+[1-9][0-9]{6,14}$/.test(contact.phoneNumber)
      || !Array.isArray(d.stops) || d.stops.length < 2 || d.stops.length > 10) throw invalid();
    const stops = d.stops.map((raw, i) => {
      const s = object(raw), kind = i === 0 ? "PICKUP" : i === (d.stops as unknown[]).length - 1 ? "DROPOFF" : "VIA";
      if (s.position !== i || s.kind !== kind) throw invalid();
      if (!(s.latitude == null && s.longitude == null) &&
          !(typeof s.latitude === "number" && typeof s.longitude === "number")) throw invalid();
      const label = placeLabelFrom(s);
      if (s.latitude == null && (label.name || label.formattedAddress || label.placeId)) throw invalid();
      return { position: i, kind, latitude: s.latitude as number ?? null, longitude: s.longitude as number ?? null, ...label };
    });
    const coordinates = stops.flatMap(s=>s.latitude === null || s.longitude === null ? [] : [{latitude: s.latitude, longitude: s.longitude}]);
    if (coordinates.length) {
      if (coordinates.length === stops.length) {
        rideOptionsRequest({ pickup: coordinates[0], dropoff: coordinates.at(-1)! });
      } else {
        if (stops.some(s => s.latitude === null && s.source !== "PLACES")) throw invalid();
        coordinates.forEach(routePoint);
      }
    }
    const times: Partial<Pick<Booking,"arrivedAt" | "startedAt" | "completedAt" | "abortedAt">> = {};
    let latest = Date.parse(d.createdAt);
    for (const key of ["arrivedAt", "startedAt", "completedAt", "abortedAt"] as const) {
      if (d[key] !== undefined) { if (!instant(d[key]) || Date.parse(d[key]) < latest) throw invalid(); latest = Date.parse(d[key]); times[key] = d[key]; }
    }
    if (["ARRIVED", "IN_PROGRESS", "COMPLETED"].includes(d.status as string) && !times.arrivedAt
      || ["IN_PROGRESS", "COMPLETED"].includes(d.status as string) && !times.startedAt
      || d.status === "COMPLETED" && !times.completedAt || d.status === "ABORTED" && !times.abortedAt
      || times.completedAt && d.status !== "COMPLETED" || times.abortedAt && d.status !== "ABORTED"
      || times.arrivedAt && !["ARRIVED","IN_PROGRESS","COMPLETED","ABORTED"].includes(d.status as string)
      || times.startedAt && (!times.arrivedAt || !["IN_PROGRESS","COMPLETED","ABORTED"].includes(d.status as string))) throw invalid();
    let routeGeometry: Booking["routeGeometry"];
    if (d.status === "COMPLETED" && d.routeGeometry != null) {
      const geometry = object(d.routeGeometry);
      if (typeof geometry.provider !== "string" || !/^[A-Za-z0-9_-]{1,64}$/.test(geometry.provider)
        || typeof geometry.encodedPolyline !== "string") throw invalid();
      decodePolyline(geometry.encodedPolyline);
      routeGeometry = { provider: geometry.provider, encodedPolyline: geometry.encodedPolyline };
    }
    return { bookingId: d.bookingId, customerId: d.customerId, quoteId: d.quoteId, status: d.status as BookingStatus, createdAt: d.createdAt, ...times, ...(routeGeometry ? {routeGeometry} : {}), ...(d.recovery === undefined ? {} : {recovery: recoveryFrom(d.recovery)}), ...rideDetailsFrom(d,d.bookingId,p.vehicleCategory as string,d.status as string),
      price: { tariffVersionId: p.tariffVersionId, vehicleCategory: p.vehicleCategory as Booking["price"]["vehicleCategory"], currency: "EUR", netTotal: p.netTotal, vatTotal: p.vatTotal, grossTotal: p.grossTotal }, stops: stops as Booking["stops"] };
  } catch { throw invalid(); }
}
export function bookingPageFrom(value: unknown): { items: BookingItem[]; nextCursor: string | null } {
  const d = object(value);
  if (!Array.isArray(d.items) || d.items.length > 50 || !(d.nextCursor === null || typeof d.nextCursor === "string" && /^[A-Za-z0-9_-]{39}$/.test(d.nextCursor))) throw invalid();
  const items = d.items.map(raw => {
    const i = object(raw);
    if (!uuid(i.bookingId) || !uuid(i.quoteId) || !bookingStatuses.includes(i.status as BookingStatus) || !instant(i.createdAt)
      || i.currency !== "EUR" || !categories.includes(i.vehicleCategory as BookingItem["vehicleCategory"]) || !money(i.grossTotal) || i.grossTotal <= 0) throw invalid();
    return { bookingId: i.bookingId, quoteId: i.quoteId, status: i.status as BookingStatus, createdAt: i.createdAt, currency: "EUR" as const, vehicleCategory: i.vehicleCategory as BookingItem["vehicleCategory"], grossTotal: i.grossTotal, ...(i.stops === undefined ? {} : {stops: listStops(i.stops)}) };
  });
  if (new Set(items.map(i => i.bookingId)).size !== items.length || d.nextCursor && !items.length) throw invalid();
  return { items, nextCursor: d.nextCursor as string | null };
}
/** Financial binding only: no coordinates, contacts or snapshot persistence. */
export async function priceDigest(quoteId: string, price: Booking["price"]): Promise<string> {
  const bytes = new TextEncoder().encode(JSON.stringify([quoteId, price.tariffVersionId, price.vehicleCategory, price.currency, Math.round(price.netTotal * 100), Math.round(price.vatTotal * 100), Math.round(price.grossTotal * 100)]));
  return Array.from(new Uint8Array(await crypto.subtle.digest("SHA-256", bytes)), b => b.toString(16).padStart(2,"0")).join("");
}
function listStops(value: unknown): NonNullable<BookingItem["stops"]> {
  if (!Array.isArray(value) || value.length > 10 || value.length === 1) throw invalid();
  return value.map((v,i) => { const s=object(v), kind=i===0?"PICKUP":i===value.length-1?"DROPOFF":"VIA";
    if(s.position!==i || s.kind!==kind)throw invalid();
    const label=placeLabelFrom(s);
    return {position:i,kind,name:label.name,formattedAddress:label.formattedAddress};
  });
}
export async function rateBooking(id: string,stars: number,accountId: string,current: () => boolean,signal: AbortSignal) {
  if (!uuid(id) || !Number.isInteger(stars) || stars<1 || stars>5) throw invalid();
  await spring.ownedMutation(`/api/v1/bookings/${id}/rating`,{stars},200,"POST",accountId,current,signal);
}
export const quotePrice = (q: PriceQuote): Booking["price"] => ({ tariffVersionId: q.tariff.id, vehicleCategory: q.tariff.vehicleCategory, currency: q.currency, ...q.breakdown });
/** Customer self-service while a ride is stuck or being cut short. A lost response is reconciled by reading, never replayed. */
export async function rideCommand(id: string, action: "replacement" | "end-request" | "problem", body: { category?: ProblemCategory; note?: string }, accountId: string, current: () => boolean, signal: AbortSignal) {
  if (!uuid(id)) throw invalid();
  await spring.ownedMutation(`/api/v1/bookings/${id}/${action}`, body, 200, "POST", accountId, current, signal);
}
export const bookingApi = {
  rate: rateBooking,
  command: rideCommand,
  cancel: async (id: string, accountId: string, current: () => boolean, signal: AbortSignal) => {
    if (!uuid(id)) throw invalid();
    const response = await spring.ownedMutation(`/api/v1/bookings/${id}/cancel`, {}, 200, "POST", accountId, current, signal);
    const result = bookingFrom(await response.json());
    if (!current()) throw new ApiError(0,"SESSION_CHANGED");
    if (result.bookingId !== id) throw invalid(); return result;
  },
  detail: async (owner: WebSession, id: string, accountId: string, current: () => boolean, signal: AbortSignal, guard?: ResourceReadGuard) => {
    if (!uuid(id)) throw invalid();
    if (!current()) throw new ApiError(0,"STALE_SESSION");
    const result = bookingFrom(await owner.get(`/api/v1/bookings/${id}`,signal,false,accountId,guard)); if (!current()) throw new ApiError(0,"SESSION_CHANGED"); if (result.bookingId !== id) throw invalid(); return result;
  },
  list: async (owner: WebSession, scope: "ACTIVE" | "HISTORY", cursor: string | null, accountId: string, current: () => boolean, signal: AbortSignal, limit = 50) => {
    if (!["ACTIVE","HISTORY"].includes(scope) || !Number.isInteger(limit) || limit < 1 || limit > 50 || cursor !== null && !/^[A-Za-z0-9_-]{39}$/.test(cursor)) throw invalid();
    if (!current()) throw new ApiError(0,"STALE_SESSION");
    const result = bookingPageFrom(await owner.get(`/api/v1/bookings?scope=${scope}&limit=${limit}${cursor ? `&cursor=${encodeURIComponent(cursor)}` : ""}`,signal,false,accountId)); if (!current()) throw new ApiError(0,"SESSION_CHANGED");
    const statuses = scope === "ACTIVE" ? ["SEARCHING","ASSIGNED","ARRIVED","IN_PROGRESS"] : ["COMPLETED","CANCELLED","EXPIRED","ABORTED"];
    if (result.items.length > limit || result.items.some(i => !statuses.includes(i.status))) throw invalid(); return result;
  },
};
