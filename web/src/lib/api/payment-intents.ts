import { ApiError, readContractJson, spring, type ResourceReadGuard } from "./client.ts";
import { uuid, instant } from "./bookings.ts";
import type { WebSession } from "./session.ts";
export type PaymentIntent = { intentId:string;quoteId:string;method:"CARD";mode:"GOPAY"|"DEMO";gwUrl:string|null;environment:"SANDBOX"|"PRODUCTION"|null;amount:number;currency:"EUR";status:"PENDING_AUTHORIZATION"|"UNKNOWN"|"AUTHORIZED"|"REJECTED"|"EXPIRED"|"BOOKING_CREATED";createdAt:string;expiresAt:string;authorizedAt:string|null;bookingId:string|null;revision:number;checkoutResolved?:boolean;providerState?:string|null };
export function intentFrom(value:unknown,id:string,quote:string,allowHistorical=false):PaymentIntent {
  const p=value as PaymentIntent;
  if(!p || p.intentId!==id || !uuid(id) || p.quoteId!==quote || !uuid(quote) || p.method!=="CARD" || (p.mode!=="GOPAY" && !(allowHistorical && p.mode==="DEMO")) || p.currency!=="EUR"
    || (p.mode==="GOPAY" ? !["SANDBOX","PRODUCTION"].includes(p.environment!) : p.environment!==null)
    || (p.gwUrl!==null && (!goPayCheckoutUrl(p.gwUrl) || p.mode!=="GOPAY" || new URL(p.gwUrl).hostname!==(p.environment==="SANDBOX"?"gw.sandbox.gopay.com":"gate.gopay.cz")))
    || !Number.isFinite(p.amount) || p.amount<=0 || p.amount>Number.MAX_SAFE_INTEGER/100 || Number(p.amount.toFixed(2))!==p.amount
    || !["PENDING_AUTHORIZATION","UNKNOWN","AUTHORIZED","REJECTED","EXPIRED","BOOKING_CREATED"].includes(p.status)
    || p.checkoutResolved !== undefined && typeof p.checkoutResolved !== "boolean"
    || p.checkoutResolved === true && !["REJECTED","EXPIRED"].includes(p.status)
    || p.providerState != null && typeof p.providerState !== "string"
    || !instant(p.createdAt) || !instant(p.expiresAt) || Date.parse(p.expiresAt)<=Date.parse(p.createdAt) || !Number.isSafeInteger(p.revision) || p.revision<0
    || p.authorizedAt!==null && (!instant(p.authorizedAt) || Date.parse(p.authorizedAt)<Date.parse(p.createdAt))
    || ["AUTHORIZED","BOOKING_CREATED"].includes(p.status) && !p.authorizedAt
    || (p.status==="BOOKING_CREATED" ? !uuid(p.bookingId) : p.bookingId!==null))throw new ApiError(502,"INVALID_PAYMENT_INTENT");
  return {intentId:p.intentId,quoteId:p.quoteId,method:p.method,mode:p.mode,gwUrl:p.gwUrl,
    environment:p.environment,amount:p.amount,currency:p.currency,status:p.status,createdAt:p.createdAt,
    expiresAt:p.expiresAt,authorizedAt:p.authorizedAt,bookingId:p.bookingId,revision:p.revision,
    ...(p.checkoutResolved === undefined ? {} : {checkoutResolved:p.checkoutResolved}),
    ...(p.providerState === undefined ? {} : {providerState:p.providerState})};
}
export function goPayCheckoutUrl(value:unknown):value is string {
  if(typeof value!=="string")return false;
  try {const url=new URL(value);return url.protocol==="https:" && ["gw.sandbox.gopay.com","gate.gopay.cz"].includes(url.hostname) && !url.username && !url.password && !url.port && !url.hash;}
  catch {return false;}
}
export const intentApi = {
  create:async(id:string,quote:string,key:string,account:string,current:()=>boolean,signal:AbortSignal,beforeSend?:()=>void)=>{
    if(!uuid(id)||!uuid(quote)||!uuid(key))throw new ApiError(400,"INVALID_REQUEST");
    const r=await spring.ownedMutation("/api/v1/payment-intents",{intentId:id,quoteId:quote},200,"POST",account,current,signal,key,beforeSend);
    const p=intentFrom(await readContractJson(r),id,quote);if(!current())throw new ApiError(0,"SESSION_CHANGED");return p;
  },
  read:async(owner:WebSession,id:string,quote:string,account:string,current:()=>boolean,signal:AbortSignal,guard?:ResourceReadGuard)=>{
    if(!uuid(id)||!uuid(quote))throw new ApiError(400,"INVALID_REQUEST");
    if (!current()) throw new ApiError(0,"STALE_SESSION");
    const p=intentFrom(await owner.get(`/api/v1/payment-intents/${id}`,signal,false,account,guard),id,quote,true);if(!current())throw new ApiError(0,"SESSION_CHANGED");return p;
  },
  reconcile:async(id:string,quote:string,key:string,account:string,current:()=>boolean,signal:AbortSignal)=>{
    if(!uuid(id)||!uuid(quote)||!uuid(key))throw new ApiError(400,"INVALID_REQUEST");
    const r=await spring.ownedMutation(`/api/v1/payment-intents/${id}/reconcile`,{},200,"POST",account,current,signal,key);
    const p=intentFrom(await readContractJson(r),id,quote);if(!current())throw new ApiError(0,"SESSION_CHANGED");return p;
  },
};
