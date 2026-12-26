import { ApiError } from './client.ts';
import { instant, uuid } from './bookings.ts';
export type Payment = {paymentId:string|null;bookingId:string;mode:'DEMO'|'GOPAY';environment:'SANDBOX'|'PRODUCTION'|null;status:'UNSETTLED'|'DEMO_AUTHORIZED'|'DEMO_SUCCEEDED'|'DEMO_REJECTED'|'UNKNOWN'|'AUTHORIZED'|'CAPTURED'|'VOIDED'|'REFUNDED'|'RECONCILIATION_REQUIRED';amount:number;currency:'EUR';createdAt:string;authorizedAt:string|null;settledAt:string|null;reconciliation?:'UNKNOWN'|'REVIEW';review?:'PENDING'|'CHARGED'|'RELEASED';reservationLost?:boolean};
export function paymentFrom(value:unknown,booking:{bookingId:string;grossTotal:number;currency:string}):Payment {
 const p=value as Payment;
 const demo=['UNSETTLED','DEMO_AUTHORIZED','DEMO_SUCCEEDED','DEMO_REJECTED','UNKNOWN'];
 const real=['UNSETTLED','AUTHORIZED','CAPTURED','VOIDED','REFUNDED','RECONCILIATION_REQUIRED'];
 if(!p || p.bookingId!==booking.bookingId || p.amount!==booking.grossTotal || p.currency!==booking.currency || p.currency!=='EUR' || !instant(p.createdAt)
  || !uuid(p.paymentId) || (p.mode==='DEMO' ? !demo.includes(p.status) : p.mode!=='GOPAY' || !real.includes(p.status) || !['SANDBOX','PRODUCTION'].includes(p.environment!))
  || p.mode!=='GOPAY' && p.environment!=null
  || p.reconciliation!=null && !['UNKNOWN','REVIEW'].includes(p.reconciliation)
  || p.review!=null && (p.mode!=='GOPAY' || !['PENDING','CHARGED','RELEASED'].includes(p.review))
  || (p.authorizedAt!==null && !instant(p.authorizedAt))
  || (p.settledAt!==null && (!instant(p.settledAt) || Date.parse(p.settledAt)<Date.parse(p.createdAt)))
  || p.mode==='DEMO' && (p.status==='DEMO_SUCCEEDED')!==(p.settledAt!==null)
  || ['DEMO_AUTHORIZED','AUTHORIZED','CAPTURED','VOIDED','REFUNDED'].includes(p.status) && !p.authorizedAt
  || ['CAPTURED','REFUNDED'].includes(p.status) && !p.settledAt
  || ['AUTHORIZED','VOIDED','UNSETTLED'].includes(p.status) && p.settledAt!==null
  || p.settledAt && (!p.authorizedAt || Date.parse(p.authorizedAt)>Date.parse(p.settledAt)))throw new ApiError(502,'INVALID_PAYMENT');
 return {paymentId:p.paymentId,bookingId:p.bookingId,mode:p.mode,environment:p.environment??null,
  status:p.status,amount:p.amount,currency:p.currency,createdAt:p.createdAt,authorizedAt:p.authorizedAt,settledAt:p.settledAt,
  ...(p.reconciliation?{reconciliation:p.reconciliation}:{}),...(p.review?{review:p.review}:{}),
  ...(p.reservationLost===true?{reservationLost:true}:{})};
}
export const paymentLabels:Record<Payment['status'],string>={UNSETTLED:'Čakáme na potvrdenie platby.',DEMO_AUTHORIZED:'Ukážková autorizácia · bez úhrady',DEMO_SUCCEEDED:'Ukážková platba · bez úhrady',DEMO_REJECTED:'Ukážková platba bola zamietnutá.',UNKNOWN:'Výsledok platby je zatiaľ neznámy.',AUTHORIZED:'Suma rezervovaná.',CAPTURED:'Platba úspešná.',VOIDED:'Rezervácia sumy bola zrušená.',REFUNDED:'Platba bola vrátená.',RECONCILIATION_REQUIRED:'Výsledok platby sa zatiaľ overuje.'};
/** The ride and the payment are separate states; together they say what happens to the reserved sum. */
export function paymentLabel(payment:Payment,bookingStatus:string) {
 if(payment.reservationLost && payment.review!=='RELEASED')return bookingStatus==='COMPLETED' ? 'Platba neúspešná. Rezervácia na karte zanikla, jazdu preveríme.'
  : 'Rezervácia na karte bola zrušená platobnou bránou. Nič sme nestiahli.';
 // A held charge is its own state: never "paid", and not a generic verification either.
 if(payment.review==='PENDING' && payment.status!=='VOIDED' && payment.status!=='REFUNDED')return 'Platbu preveruje podpora. Zatiaľ nie je zaplatená.';
 if(payment.review==='RELEASED' && payment.status==='VOIDED')return 'Po preverení sme rezerváciu zrušili. Za jazdu neplatíte.';
 if(payment.review==='CHARGED' && payment.status==='CAPTURED')return 'Platba úspešná po preverení jazdy.';
 if(payment.reconciliation && payment.status!=='REFUNDED' && payment.status!=='VOIDED')return paymentLabels.RECONCILIATION_REQUIRED;
 if(payment.status==='AUTHORIZED' && bookingStatus==='COMPLETED')return 'Spracovávame platbu po jazde.';
 if(payment.status==='AUTHORIZED' && ['CANCELLED','EXPIRED','ABORTED'].includes(bookingStatus))return 'Uvoľňujeme rezerváciu.';
 return paymentLabels[payment.status];
}
/** True while the provider still owes a final answer, so the view keeps itself current. */
// A lost reservation is a final answer: nothing to wait for.
export const paymentOpen=(payment:Payment,bookingStatus:string)=>payment.mode==='GOPAY' && !payment.reservationLost && (!!payment.reconciliation
 || ['UNSETTLED','RECONCILIATION_REQUIRED'].includes(payment.status)
 || payment.status==='AUTHORIZED' && ['COMPLETED','CANCELLED','EXPIRED','ABORTED'].includes(bookingStatus));
