import { ApiError } from './client.ts';
import { instant, uuid } from './bookings.ts';
export type PaymentMethod = 'CASH' | 'CARD';
export type Payment = {paymentId:string|null;bookingId:string;method:PaymentMethod;mode:'DEMO'|'NONE'|'GOPAY';environment:'SANDBOX'|'PRODUCTION'|null;status:'UNRECORDED'|'UNSETTLED'|'DEMO_AUTHORIZED'|'DEMO_SUCCEEDED'|'DEMO_REJECTED'|'UNKNOWN'|'AUTHORIZED'|'CAPTURED'|'VOIDED'|'REFUNDED'|'RECONCILIATION_REQUIRED';amount:number;currency:'EUR';createdAt:string;authorizedAt:string|null;settledAt:string|null};
export function paymentFrom(value:unknown,booking:{bookingId:string;paymentMethod:PaymentMethod;grossTotal:number;currency:string}):Payment {
 const p=value as Payment;
 const demo=['UNSETTLED','DEMO_AUTHORIZED','DEMO_SUCCEEDED','DEMO_REJECTED','UNKNOWN'];
 const real=['UNSETTLED','AUTHORIZED','CAPTURED','VOIDED','REFUNDED','RECONCILIATION_REQUIRED'];
 if(!p || p.bookingId!==booking.bookingId || p.method!==booking.paymentMethod || p.amount!==booking.grossTotal || p.currency!==booking.currency || p.currency!=='EUR' || !instant(p.createdAt)
  || (p.mode==='NONE' ? p.status!=='UNRECORDED' || p.paymentId!==null || p.method!=='CASH' || p.authorizedAt!==null || p.settledAt!==null
    : !uuid(p.paymentId) || (p.mode==='DEMO' ? !demo.includes(p.status) : p.mode!=='GOPAY' || p.method!=='CARD' || !real.includes(p.status) || !['SANDBOX','PRODUCTION'].includes(p.environment!)))
  || p.mode!=='GOPAY' && p.environment!=null
  || (p.authorizedAt!==null && (!instant(p.authorizedAt) || p.method!=='CARD'))
  || (p.settledAt!==null && (!instant(p.settledAt) || Date.parse(p.settledAt)<Date.parse(p.createdAt)))
  || p.mode==='DEMO' && (p.status==='DEMO_SUCCEEDED')!==(p.settledAt!==null)
  || ['DEMO_AUTHORIZED','AUTHORIZED','CAPTURED','VOIDED','REFUNDED'].includes(p.status) && !p.authorizedAt
  || ['CAPTURED','REFUNDED'].includes(p.status) && !p.settledAt
  || ['AUTHORIZED','VOIDED','UNSETTLED','UNRECORDED'].includes(p.status) && p.settledAt!==null
  || p.method==='CARD' && p.settledAt && (!p.authorizedAt || Date.parse(p.authorizedAt)>Date.parse(p.settledAt)))throw new ApiError(502,'INVALID_PAYMENT');
 return {paymentId:p.paymentId,bookingId:p.bookingId,method:p.method,mode:p.mode,environment:p.environment??null,
  status:p.status,amount:p.amount,currency:p.currency,createdAt:p.createdAt,authorizedAt:p.authorizedAt,settledAt:p.settledAt};
}
export const paymentLabels:Record<Payment['status'],string>={UNRECORDED:'Úhrada nie je evidovaná',UNSETTLED:'Čakáme na potvrdenie platby.',DEMO_AUTHORIZED:'Ukážková autorizácia · bez úhrady',DEMO_SUCCEEDED:'Ukážková platba · bez úhrady',DEMO_REJECTED:'Ukážková platba bola zamietnutá.',UNKNOWN:'Výsledok platby je zatiaľ neznámy.',AUTHORIZED:'Suma je rezervovaná na karte.',CAPTURED:'Platba bola zaúčtovaná.',VOIDED:'Rezervácia sumy bola zrušená.',REFUNDED:'Platba bola vrátená.',RECONCILIATION_REQUIRED:'Stav platby sa ešte overuje.'};
