import { ApiError, spring } from "./client.ts";
import { uuid, instant } from "./bookings.ts";
import type { WebSession } from "./session.ts";
export type PaymentIntent = { intentId:string;quoteId:string;method:"CARD";mode:"DEMO";amount:number;currency:"EUR";status:"PENDING_AUTHORIZATION"|"UNKNOWN"|"AUTHORIZED"|"REJECTED"|"EXPIRED"|"BOOKING_CREATED";createdAt:string;expiresAt:string;authorizedAt:string|null;bookingId:string|null;revision:number };
export function intentFrom(value:unknown,id:string,quote:string):PaymentIntent {
  const p=value as PaymentIntent;
  if(!p || p.intentId!==id || !uuid(id) || p.quoteId!==quote || !uuid(quote) || p.method!=="CARD" || p.mode!=="DEMO" || p.currency!=="EUR"
    || !Number.isFinite(p.amount) || p.amount<=0 || p.amount>Number.MAX_SAFE_INTEGER/100 || Number(p.amount.toFixed(2))!==p.amount
    || !["PENDING_AUTHORIZATION","UNKNOWN","AUTHORIZED","REJECTED","EXPIRED","BOOKING_CREATED"].includes(p.status)
    || !instant(p.createdAt) || !instant(p.expiresAt) || Date.parse(p.expiresAt)<=Date.parse(p.createdAt) || !Number.isSafeInteger(p.revision) || p.revision<0
    || p.authorizedAt!==null && (!instant(p.authorizedAt) || Date.parse(p.authorizedAt)<Date.parse(p.createdAt))
    || ["AUTHORIZED","BOOKING_CREATED"].includes(p.status) && !p.authorizedAt
    || (p.status==="BOOKING_CREATED" ? !uuid(p.bookingId) : p.bookingId!==null))throw new ApiError(502,"INVALID_PAYMENT_INTENT");
  return p;
}
export const intentApi = {
  create:async(id:string,quote:string,key:string,account:string,current:()=>boolean,signal:AbortSignal)=>{
    if(!uuid(id)||!uuid(quote)||!uuid(key))throw new ApiError(400,"INVALID_REQUEST");
    const r=await spring.ownedMutation("/api/v1/payment-intents",{intentId:id,quoteId:quote},200,"POST",account,current,signal,key);
    const p=intentFrom(await r.json(),id,quote);if(!current())throw new ApiError(0,"SESSION_CHANGED");return p;
  },
  read:async(owner:WebSession,id:string,quote:string,account:string,current:()=>boolean,signal:AbortSignal)=>{
    if(!uuid(id)||!uuid(quote))throw new ApiError(400,"INVALID_REQUEST");
    const identity=await spring.me();if(!current()||identity.accountId!==account||!identity.roles.includes("CUSTOMER"))throw new ApiError(0,"SESSION_CHANGED");
    const p=intentFrom(await owner.get(`/api/v1/payment-intents/${id}`,signal),id,quote);if(!current())throw new ApiError(0,"SESSION_CHANGED");return p;
  },
  reconcile:async(id:string,quote:string,key:string,account:string,current:()=>boolean,signal:AbortSignal)=>{
    if(!uuid(id)||!uuid(quote)||!uuid(key))throw new ApiError(400,"INVALID_REQUEST");
    const r=await spring.ownedMutation(`/api/v1/payment-intents/${id}/reconcile`,{},200,"POST",account,current,signal,key);
    const p=intentFrom(await r.json(),id,quote);if(!current())throw new ApiError(0,"SESSION_CHANGED");return p;
  },
};
