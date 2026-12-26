import test from 'node:test';
import assert from 'node:assert/strict';
import {paymentFrom,paymentLabel,paymentLabels,paymentOpen,type Payment} from '../src/lib/api/payments.ts';
import {bookingFixture} from './fixtures/booking.ts';
import {BookingRecovery} from '../src/features/booking/recovery.ts';
const b=bookingFixture(),binding={bookingId:b.bookingId,grossTotal:b.price.grossTotal,currency:'EUR'};
const p={paymentId:crypto.randomUUID(),bookingId:b.bookingId,method:'CARD',mode:'DEMO',status:'DEMO_AUTHORIZED',amount:b.price.grossTotal,currency:'EUR',createdAt:b.createdAt,authorizedAt:b.createdAt,settledAt:null};
test('payment projection binds amount, currency, booking and demo timestamps',()=>{
 assert.equal(paymentFrom(p,binding).status,'DEMO_AUTHORIZED');
 assert.deepEqual(paymentFrom({...p,metadata:{status:'CAPTURED'}},binding),paymentFrom(p,binding));
 for(const patch of [{amount:999},{currency:'USD'},{bookingId:crypto.randomUUID()},{status:'PAID'},{status:'DEMO_SUCCEEDED'},{authorizedAt:null},{mode:'NONE'}])assert.throws(()=>paymentFrom({...p,...patch},binding));
 assert.equal(paymentFrom({...p,status:'DEMO_SUCCEEDED',settledAt:b.createdAt},binding).status,'DEMO_SUCCEEDED');
});
test('durable recovery cannot silently replace the original payment intent',()=>{
 let saved:string|null=null;const journal=new BookingRecovery(()=>({getItem:()=>saved,setItem:(_key,value)=>{saved=value;}}));
 const r={accountId:crypto.randomUUID(),customerId:b.customerId,quoteId:b.quoteId,idempotencyKey:crypto.randomUUID(),intentId:crypto.randomUUID(),createdAt:new Date().toISOString(),state:'pending' as const,digest:'a'.repeat(64)};
 journal.save(r);assert.equal(journal.load(r.accountId)?.state,'pending');assert.throws(()=>journal.save({...r,intentId:crypto.randomUUID()}));
});


test('GoPay projection distinguishes authorization, capture, refund and unknown operations',()=>{
 const real={...p,mode:'GOPAY',environment:'SANDBOX',status:'AUTHORIZED'};
 assert.equal(paymentFrom(real,binding).settledAt,null);
 for(const status of ['CAPTURED','REFUNDED']) {
  assert.throws(()=>paymentFrom({...real,status},binding));
  assert.equal(paymentFrom({...real,status,settledAt:b.createdAt},binding).status,status);
 }
 assert.equal(paymentFrom({...real,status:'RECONCILIATION_REQUIRED'},binding).settledAt,null);
 for(const patch of [{environment:'DEMO'},{status:'DEMO_SUCCEEDED'},{status:'VOIDED',settledAt:b.createdAt}])assert.throws(()=>paymentFrom({...real,...patch},binding));
});

test('customer payment labels separate reserved funds, settled payment and simulated money',()=>{
 assert.equal(paymentLabels.AUTHORIZED,'Suma rezervovaná.');
 assert.equal(paymentLabels.CAPTURED,'Platba úspešná.');
 assert.equal(paymentLabels.VOIDED,'Rezervácia sumy bola zrušená.');
 assert.equal(paymentLabels.RECONCILIATION_REQUIRED,'Výsledok platby sa zatiaľ overuje.');
 for(const status of ['DEMO_AUTHORIZED','DEMO_SUCCEEDED'] as const)assert.match(paymentLabels[status],/bez úhrady/);
});
test('authorization can precede booking binding while settlement must follow both',()=>{
 const earlier=new Date(Date.parse(b.createdAt)-5000).toISOString();
 for(const mode of ['DEMO','GOPAY']) {
  const payment={...p,mode,environment:mode==='GOPAY'?'SANDBOX':null,status:mode==='GOPAY'?'AUTHORIZED':'DEMO_AUTHORIZED',authorizedAt:earlier};
  assert.equal(paymentFrom(payment,binding).authorizedAt,earlier);
  const status=mode==='GOPAY'?'CAPTURED':'DEMO_SUCCEEDED';
  assert.equal(paymentFrom({...payment,status,settledAt:b.createdAt},binding).settledAt,b.createdAt);
  for(const patch of [{authorizedAt:'invalid'},{authorizedAt:new Date(Date.parse(b.createdAt)+1000).toISOString(),status,settledAt:b.createdAt},{status,settledAt:earlier}])assert.throws(()=>paymentFrom({...payment,...patch},binding));
 }
});

test('payment label combines the ride with the payment and never calls a hold a charge',()=>{
 const payment=(status:string,extra={})=>({mode:'GOPAY',status,...extra}) as Payment;
 const cases:[string,string,object,string,boolean][]=[
  ['AUTHORIZED','SEARCHING',{},'Suma rezervovaná.',false],
  ['AUTHORIZED','IN_PROGRESS',{},'Suma rezervovaná.',false],
  ['AUTHORIZED','COMPLETED',{},'Spracovávame platbu po jazde.',true],
  ['AUTHORIZED','CANCELLED',{},'Uvoľňujeme rezerváciu.',true],
  ['AUTHORIZED','EXPIRED',{},'Uvoľňujeme rezerváciu.',true],
  ['AUTHORIZED','ABORTED',{},'Uvoľňujeme rezerváciu.',true],
  ['AUTHORIZED','COMPLETED',{reconciliation:'UNKNOWN'},'Výsledok platby sa zatiaľ overuje.',true],
  ['RECONCILIATION_REQUIRED','COMPLETED',{},'Výsledok platby sa zatiaľ overuje.',true],
  ['CAPTURED','COMPLETED',{},'Platba úspešná.',false],
  ['CAPTURED','COMPLETED',{reconciliation:'REVIEW'},'Výsledok platby sa zatiaľ overuje.',true],
  ['REFUNDED','COMPLETED',{},'Platba bola vrátená.',false],
 ];
 for(const [status,ride,extra,label,open] of cases) {
  assert.equal(paymentLabel(payment(status,extra),ride),label);
  assert.equal(paymentOpen(payment(status,extra),ride),open);
 }
});

test('a reservation GoPay ended is final, never shown as paid or still processing',()=>{
 const real={...p,mode:'GOPAY',environment:'SANDBOX',status:'VOIDED',reservationLost:true};
 const cancelled=paymentFrom(real,binding);
 assert.match(paymentLabel(cancelled,'CANCELLED'),/zrušená platobnou bránou/);
 assert.equal(paymentOpen(cancelled,'CANCELLED'),false);
 const unpaid=paymentFrom({...real,status:'RECONCILIATION_REQUIRED',reconciliation:'REVIEW'},binding);
 assert.match(paymentLabel(unpaid,'COMPLETED'),/neúspešná/);
 assert.equal(paymentOpen(unpaid,'COMPLETED'),false);
});
test('a held charge is its own state and is never shown as paid',()=>{
 const held={...p,mode:'GOPAY',environment:'SANDBOX',status:'AUTHORIZED',reconciliation:'REVIEW',review:'PENDING'};
 const pending=paymentFrom(held,binding);
 assert.equal(pending.review,'PENDING');
 for(const status of ['COMPLETED','ABORTED'])assert.equal(paymentLabel(pending,status),'Platbu preveruje podpora. Zatiaľ nie je zaplatená.');
 const released=paymentFrom({...held,reconciliation:undefined,status:'VOIDED',review:'RELEASED'},binding);
 assert.match(paymentLabel(released,'COMPLETED'),/neplatíte/);
 const charged=paymentFrom({...held,reconciliation:undefined,status:'CAPTURED',settledAt:b.createdAt,review:'CHARGED'},binding);
 assert.equal(paymentLabel(charged,'COMPLETED'),'Platba úspešná po preverení jazdy.');
 // Decided but not yet confirmed by the provider: still not paid.
 assert.equal(paymentLabel(paymentFrom({...held,reconciliation:undefined,review:'CHARGED'},binding),'COMPLETED'),'Spracovávame platbu po jazde.');
 for(const patch of [{review:'PAID'},{mode:'DEMO',environment:null,status:'DEMO_AUTHORIZED',reconciliation:undefined}])assert.throws(()=>paymentFrom({...held,...patch},binding));
});
