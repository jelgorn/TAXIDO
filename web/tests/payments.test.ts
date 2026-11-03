import test from 'node:test';
import assert from 'node:assert/strict';
import {paymentFrom} from '../src/lib/api/payments.ts';
import {bookingFixture} from './fixtures/booking.ts';
import {BookingRecovery} from '../src/features/booking/recovery.ts';
const b=bookingFixture(),binding={bookingId:b.bookingId,paymentMethod:'CARD' as const,grossTotal:b.price.grossTotal,currency:'EUR'};
const p={paymentId:crypto.randomUUID(),bookingId:b.bookingId,method:'CARD',mode:'DEMO',status:'DEMO_AUTHORIZED',amount:b.price.grossTotal,currency:'EUR',createdAt:b.createdAt,authorizedAt:b.createdAt,settledAt:null};
test('payment projection binds method, amount, currency, booking and demo timestamps',()=>{
 assert.equal(paymentFrom(p,binding).status,'DEMO_AUTHORIZED');
 for(const patch of [{amount:999},{currency:'USD'},{method:'CASH'},{bookingId:crypto.randomUUID()},{status:'PAID'},{status:'DEMO_SUCCEEDED'},{authorizedAt:null},{mode:'NONE'}])assert.throws(()=>paymentFrom({...p,...patch},binding));
 assert.equal(paymentFrom({...p,status:'DEMO_SUCCEEDED',settledAt:b.createdAt},binding).status,'DEMO_SUCCEEDED');
});
test('durable recovery cannot silently replace the selected payment method',()=>{
 let saved:string|null=null;const journal=new BookingRecovery(()=>({getItem:()=>saved,setItem:(_key,value)=>{saved=value;}}));
 const r={accountId:crypto.randomUUID(),customerId:b.customerId,quoteId:b.quoteId,idempotencyKey:crypto.randomUUID(),paymentMethod:'CARD' as const,createdAt:new Date().toISOString(),state:'pending' as const,digest:'a'.repeat(64)};
 journal.save(r);assert.equal(journal.load(r.accountId)?.state,'pending');assert.throws(()=>journal.save({...r,paymentMethod:'CASH'}));
});
