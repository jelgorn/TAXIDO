import test from 'node:test';
import assert from 'node:assert/strict';
import {paymentFrom,paymentLabels} from '../src/lib/api/payments.ts';
import {bookingFixture} from './fixtures/booking.ts';
import {BookingRecovery} from '../src/features/booking/recovery.ts';
const b=bookingFixture(),binding={bookingId:b.bookingId,paymentMethod:'CARD' as const,grossTotal:b.price.grossTotal,currency:'EUR'};
const p={paymentId:crypto.randomUUID(),bookingId:b.bookingId,method:'CARD',mode:'DEMO',status:'DEMO_AUTHORIZED',amount:b.price.grossTotal,currency:'EUR',createdAt:b.createdAt,authorizedAt:b.createdAt,settledAt:null};
test('payment projection binds method, amount, currency, booking and demo timestamps',()=>{
 assert.equal(paymentFrom(p,binding).status,'DEMO_AUTHORIZED');
 assert.deepEqual(paymentFrom({...p,metadata:{status:'CAPTURED'}},binding),paymentFrom(p,binding));
 for(const patch of [{amount:999},{currency:'USD'},{method:'CASH'},{bookingId:crypto.randomUUID()},{status:'PAID'},{status:'DEMO_SUCCEEDED'},{authorizedAt:null},{mode:'NONE'}])assert.throws(()=>paymentFrom({...p,...patch},binding));
 assert.equal(paymentFrom({...p,status:'DEMO_SUCCEEDED',settledAt:b.createdAt},binding).status,'DEMO_SUCCEEDED');
});
test('durable recovery cannot silently replace the selected payment method',()=>{
 let saved:string|null=null;const journal=new BookingRecovery(()=>({getItem:()=>saved,setItem:(_key,value)=>{saved=value;}}));
 const r={accountId:crypto.randomUUID(),customerId:b.customerId,quoteId:b.quoteId,idempotencyKey:crypto.randomUUID(),paymentMethod:'CARD' as const,createdAt:new Date().toISOString(),state:'pending' as const,digest:'a'.repeat(64)};
 journal.save(r);assert.equal(journal.load(r.accountId)?.state,'pending');assert.throws(()=>journal.save({...r,paymentMethod:'CASH'}));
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
 assert.equal(paymentLabels.AUTHORIZED,'Suma je rezervovaná na karte.');
 assert.equal(paymentLabels.CAPTURED,'Platba bola zaúčtovaná.');
 assert.equal(paymentLabels.VOIDED,'Rezervácia sumy bola zrušená.');
 assert.equal(paymentLabels.RECONCILIATION_REQUIRED,'Stav platby sa ešte overuje.');
 for(const status of ['DEMO_AUTHORIZED','DEMO_SUCCEEDED'] as const)assert.match(paymentLabels[status],/bez úhrady/);
});
test('authorization can precede booking binding while settlement must follow both',()=>{
 const earlier=new Date(Date.parse(b.createdAt)-5000).toISOString();
 for(const mode of ['DEMO','GOPAY']) {
  const payment={...p,mode,environment:mode==='GOPAY'?'SANDBOX':null,status:mode==='GOPAY'?'AUTHORIZED':'DEMO_AUTHORIZED',authorizedAt:earlier};
  assert.equal(paymentFrom(payment,binding).authorizedAt,earlier);
  const status=mode==='GOPAY'?'CAPTURED':'DEMO_SUCCEEDED';
  assert.equal(paymentFrom({...payment,status,settledAt:b.createdAt},binding).settledAt,b.createdAt);
  for(const patch of [{authorizedAt:'invalid'},{authorizedAt:new Date(Date.parse(b.createdAt)+1000).toISOString(),status,settledAt:b.createdAt},{status,settledAt:earlier},{method:'CASH'}])assert.throws(()=>paymentFrom({...payment,...patch},binding));
 }
});
