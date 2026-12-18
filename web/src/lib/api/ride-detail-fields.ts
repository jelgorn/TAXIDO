import { ApiError } from "./client.ts";

export type PlaceLabel = { name: string | null; formattedAddress: string | null; placeId: string | null; source: string; verification: "UNVERIFIED" };
export type RideDriver = { driverId: string; displayName: string | null; profileImageReference: string | null; ratingAverage: number | null; ratingCount: number };
export type RideVehicle = { vehicleId: string; brand: string; model: string; color: string | null; registrationNumber: string; category: string };
const invalid = () => new ApiError(502,"INVALID_BOOKING");
const text = (v: unknown, max: number): v is string => typeof v === "string" && v.trim() === v && v.length > 0 && v.length <= max && !/\p{Cc}/u.test(v);
const nullable = (v: unknown, max: number) => v == null || text(v,max);
const id = (v: unknown): v is string => typeof v === "string" && /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(v);
export function placeLabelFrom(v: Record<string,unknown>): PlaceLabel {
  if (!nullable(v.name,200) || !nullable(v.formattedAddress,500) || !nullable(v.placeId,300)
    || v.source != null && !["PLACES","MAP","GPS","MANUAL","UNKNOWN"].includes(v.source as string)
    || v.verification != null && v.verification !== "UNVERIFIED") throw invalid();
  return {name: v.name as string ?? null, formattedAddress: v.formattedAddress as string ?? null, placeId: v.placeId as string ?? null, source: v.source as string ?? "UNKNOWN", verification:"UNVERIFIED"};
}
export function stopLabel(s?: {name?: string | null; formattedAddress?: string | null; kind?: string; latitude?: number | null; longitude?: number | null}) {
  return s?.name || s?.formattedAddress || (s?.latitude != null && s.longitude != null ? `${s.latitude}, ${s.longitude}`
    : s?.kind === "DROPOFF" ? "Cieľ jazdy" : s?.kind === "VIA" ? "Zastávka" : "Miesto nástupu");
}
export function rideDetailsFrom(d: Record<string,unknown>, bookingId: string, category: string, status: string) {
  const driver = d.driver as RideDriver | undefined, vehicle = d.vehicle as RideVehicle | undefined;
  if (!!driver !== !!vehicle || driver && !["ASSIGNED","ARRIVED","IN_PROGRESS","COMPLETED","ABORTED"].includes(status)) throw invalid();
  if (driver && (!id(driver.driverId) || !nullable(driver.displayName,100)
    || driver.profileImageReference !== null && driver.profileImageReference !== `/api/v1/bookings/${bookingId}/driver-image`
    || !Number.isSafeInteger(driver.ratingCount) || driver.ratingCount < 0
    || (driver.ratingCount === 0 ? driver.ratingAverage !== null : typeof driver.ratingAverage !== "number" || !Number.isFinite(driver.ratingAverage) || driver.ratingAverage < 1 || driver.ratingAverage > 5))) throw invalid();
  if (vehicle && (!id(vehicle.vehicleId) || !text(vehicle.brand,100) || !text(vehicle.model,100) || !nullable(vehicle.color,80)
    || !text(vehicle.registrationNumber,10) || !/^[A-Z0-9]{5,10}$/.test(vehicle.registrationNumber) || vehicle.category !== category)) throw invalid();
  if (d.rating != null && (status !== "COMPLETED" || !Number.isInteger(d.rating) || (d.rating as number) < 1 || (d.rating as number) > 5 || !driver)) throw invalid();
  return { ...(driver ? {driver,vehicle} : {}), ...(d.rating == null ? {} : {rating: d.rating as number}) };
}
