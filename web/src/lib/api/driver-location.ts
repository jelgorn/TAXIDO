import { ApiError } from "./client.ts";
import { uuid, instant } from "./bookings.ts";
import type { WebSession } from "./session.ts";
export type DriverLocation = {latitude:number;longitude:number;accuracyMeters:number;observedAt:string;expiresAt:string};
export function locationFrom(value:unknown,now=Date.now(),streaming=false):DriverLocation {
  const d=value as DriverLocation;
  if(!d || typeof d.latitude!=="number" || !Number.isFinite(d.latitude) || Math.abs(d.latitude)>90
    || typeof d.longitude!=="number" || !Number.isFinite(d.longitude) || Math.abs(d.longitude)>180
    || typeof d.accuracyMeters!=="number" || !Number.isFinite(d.accuracyMeters) || d.accuracyMeters<=0 || d.accuracyMeters>10000
    || !instant(d.observedAt) || !instant(d.expiresAt) || Date.parse(d.expiresAt)<Date.parse(d.observedAt)
    || (streaming ? d.accuracyMeters>100 || Date.parse(d.expiresAt)<=Date.parse(d.observedAt) ||
       Date.parse(d.expiresAt)-Date.parse(d.observedAt)>45000 : Date.parse(d.expiresAt)<=now ||
       Date.parse(d.expiresAt)-Date.parse(d.observedAt)>120000) || Date.parse(d.observedAt)>now+5000)
    throw new ApiError(502,"INVALID_DRIVER_LOCATION");
  return {latitude:d.latitude,longitude:d.longitude,accuracyMeters:d.accuracyMeters,observedAt:d.observedAt,expiresAt:d.expiresAt};
}
export const driverLocationApi = {
  async get(owner:WebSession,id:string,account:string,current:()=>boolean,signal:AbortSignal) {
    if(!uuid(id))throw new ApiError(400,"INVALID_REQUEST");
    if (!current()) throw new ApiError(0,"STALE_SESSION");
    const d=await owner.get("/api/v1/bookings/"+id+"/driver-location",signal,true,account);
    if(!current())throw new ApiError(0,"SESSION_CHANGED");
    return d===null?null:locationFrom(d);
  },
};
