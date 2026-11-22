import { ApiError, spring } from "./client.ts";
import type { WebSession } from "./session.ts";
import { uuid, type Booking } from "./bookings.ts";
import { categories } from "./ride-options.ts";
export type Assignment = { bookingId:string; status:"ASSIGNED"|"ARRIVED"|"IN_PROGRESS"; driverId:string; vehicle:{vehicleId:string;registrationNumber:string;brand:string;model:string;category:Booking["price"]["vehicleCategory"]} };
export const assigned = (status:string) => ["ASSIGNED","ARRIVED","IN_PROGRESS"].includes(status);
export function assignmentFrom(value:unknown,booking:Booking):Assignment {
  const d=value as Assignment, v=d?.vehicle;
  const text=(s:unknown)=>typeof s==="string" && s.trim()===s && s.length>0 && s.length<=100 && !/\p{Cc}/u.test(s);
  if(!d || !uuid(d.bookingId) || !uuid(d.driverId) || d.bookingId!==booking.bookingId || !assigned(d.status) || d.status!==booking.status
    || !v || !uuid(v.vehicleId) || typeof v.registrationNumber!=="string" || !/^[A-Z0-9]{5,10}$/.test(v.registrationNumber) || !text(v.brand) || !text(v.model) || !categories.includes(v.category) || v.category!==booking.price.vehicleCategory)
    throw new ApiError(502,"INVALID_ASSIGNMENT");
  return {bookingId:d.bookingId,status:d.status,driverId:d.driverId,vehicle:{vehicleId:v.vehicleId,registrationNumber:v.registrationNumber,brand:v.brand,model:v.model,category:v.category}};
}
export const assignmentApi = {
  async get(owner:WebSession,booking:Booking,accountId:string,current:()=>boolean,signal:AbortSignal) {
    if(!uuid(booking.bookingId) || !assigned(booking.status))throw new ApiError(400,"INVALID_ASSIGNMENT");
    const identity=await spring.me();
    if(!current() || identity.accountId!==accountId || !identity.roles.includes("CUSTOMER"))throw new ApiError(0,"SESSION_CHANGED");
    const result=await owner.get("/api/v1/bookings/"+booking.bookingId+"/assignment",signal);
    if(!current())throw new ApiError(0,"SESSION_CHANGED");
    return assignmentFrom(result,booking);
  },
};
