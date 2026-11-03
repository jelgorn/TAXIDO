import { ApiError } from './client.ts';
import { instant, uuid } from './bookings.ts';
export type PaymentMethod = 'CASH' | 'CARD';
export type Payment = {paymentId:string|null;bookingId:string;method:PaymentMethod;mode:'DEMO'|'NONE';status:'UNRECORDED'|'UNSETTLED'|'DEMO_AUTHORIZED'|'DEMO_SUCCEEDED'|'DEMO_REJECTED'|'UNKNOWN';amount:number;currency:'EUR';createdAt:string;authorizedAt:string|null;settledAt:string|null};
export function paymentFrom(value:unknown,booking:{bookingId:string;paymentMethod:PaymentMethod;grossTotal:number;currency:string}):Payment {
 const p=value as Payment;
 if(!p || p.bookingId!==booking.bookingId || p.method!==booking.paymentMethod || p.amount!==booking.grossTotal || p.currency!==booking.currency || p.currency!=='EUR' || !instant(p.createdAt)
  || !['UNRECORDED','UNSETTLED','DEMO_AUTHORIZED','DEMO_SUCCEEDED','DEMO_REJECTED','UNKNOWN'].includes(p.status)
  || (p.mode==='NONE' ? p.status!=='UNRECORDED' || p.paymentId!==null || p.method!=='CASH' || p.authorizedAt!==null || p.settledAt!==null : p.mode!=='DEMO' || !uuid(p.paymentId) || p.status==='UNRECORDED')
  || (p.authorizedAt!==null && (!instant(p.authorizedAt) || p.method!=='CARD' || Date.parse(p.authorizedAt)<Date.parse(p.createdAt)))
  || (p.settledAt!==null && (!instant(p.settledAt) || Date.parse(p.settledAt)<Date.parse(p.createdAt)))
  || (p.status==='DEMO_SUCCEEDED')!==(p.settledAt!==null) || p.status==='DEMO_AUTHORIZED' && !p.authorizedAt
  || p.method==='CARD' && p.settledAt && (!p.authorizedAt || Date.parse(p.authorizedAt)>Date.parse(p.settledAt)))throw new ApiError(502,'INVALID_PAYMENT');
 return {paymentId:p.paymentId,bookingId:p.bookingId,method:p.method,mode:p.mode,status:p.status,amount:p.amount,currency:p.currency,createdAt:p.createdAt,authorizedAt:p.authorizedAt,settledAt:p.settledAt};
}
export const paymentLabels:Record<Payment['status'],string>={UNRECORDED:'Úhrada nie je evidovaná',UNSETTLED:'Čaká sa na úhradu',DEMO_AUTHORIZED:'Demo autorizácia karty',DEMO_SUCCEEDED:'Demo platba úspešná',DEMO_REJECTED:'Demo platba zamietnutá',UNKNOWN:'Výsledok platby sa overuje'};
