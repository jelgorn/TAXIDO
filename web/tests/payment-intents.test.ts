import { test } from "node:test";
import assert from "node:assert/strict";
import { BookingCreation } from "../src/features/booking/create-booking.ts";
import { BookingRecovery } from "../src/features/booking/recovery.ts";
import { WebSession } from "../src/lib/api/session.ts";
import { bookingApi, bookingFrom } from "../src/lib/api/bookings.ts";
import { intentApi, intentFrom, type PaymentIntent } from "../src/lib/api/payment-intents.ts";
import { readContractJson } from "../src/lib/api/client.ts";
import { customerApi } from "../src/lib/api/customer-profile.ts";
import { bookingFixture, bookingCustomer } from "./fixtures/booking.ts";
import { quoteFixture, quoteOwner, quoteRequest } from "./fixtures/quote.ts";
import { quoteFrom } from "../src/lib/api/quotes.ts";
const identity={accountId:quoteOwner,email:"fixture@example.test",roles:["CUSTOMER" as const]};
async function setup(t:{after:(f:()=>void)=>void},status:PaymentIntent["status"],lose: boolean | "invalid" = false, resolved = true) {
  const q=quoteFrom(quoteFixture(),quoteOwner,quoteRequest);let raw:string|null=null,posts=0,reads=0,reconciles=0,current=status;
  const owner=new WebSession({restore:async()=>identity,login:async()=>identity,logout:async()=>{},refresh:async()=>identity,get:async()=>({})});
  const journal=new BookingRecovery(()=>({getItem:()=>raw,setItem:(_key,v)=>{raw=v;}}));
  const intent=(id:string)=>intentFrom({intentId:id,quoteId:q.quoteId,method:"CARD",mode:"GOPAY",environment:"SANDBOX",gwUrl:null,amount:q.breakdown.grossTotal,currency:"EUR",status:current,createdAt:q.createdAt,expiresAt:q.expiresAt,authorizedAt:["AUTHORIZED","BOOKING_CREATED"].includes(current)?q.createdAt:null,bookingId:current==="BOOKING_CREATED"?bookingFixture().bookingId:null,revision:3,checkoutResolved:resolved && ["REJECTED","EXPIRED"].includes(current)},id,q.quoteId);
  const api={...bookingApi,create:async()=>{throw Error("CARD must never call /bookings");},list:async()=>{throw Error("Intent recovery must not search ride lists");},detail:async()=>bookingFrom({...bookingFixture(),paymentMethod:"CARD"})};
  const intents: typeof intentApi = {...intentApi,create:async(id,_quote,key,_account,_current,_signal,beforeSend)=>{beforeSend?.();posts++;const stored=JSON.parse(raw!).records[0];assert.equal(stored.intentId,id);assert.equal(stored.idempotencyKey,key);
    if(lose==="invalid"){
      const duplicate=JSON.stringify(intent(id)).replace("{",'{"status":"UNKNOWN",');
      return intentFrom(await readContractJson(new Response(duplicate)),id,_quote);
    }
    if(lose)throw Error("lost response");return intent(id);},read:async(_o:WebSession,id:string)=>{reads++;return intent(id);},reconcile:async(id:string,_q:string,key:string)=>{reconciles++;assert.equal(JSON.parse(raw!).records[0].reconcileKey,key);current="BOOKING_CREATED";return intent(id);}};
  const profile={customerId:bookingCustomer,accountId:quoteOwner,firstName:"Test",lastName:"Customer",phoneNumber:"+421900123456",preferredLanguage:"sk" as const,createdAt:q.createdAt,updatedAt:q.createdAt};
  const flow=new BookingCreation(owner,journal,api,{...customerApi,get:async()=>profile},Date.now,intents);t.after(flow.connect());await owner.restore();
  return {flow,owner,journal,q,counts:()=>({posts,reads,reconciles}),raw:()=>raw,setStatus:(v:PaymentIntent["status"])=>{current=v;},resolve:()=>{resolved=true;}};
}
for(const [status,expected] of [["REJECTED","rejected"],["UNKNOWN","verifying"],["EXPIRED","expired"],["AUTHORIZED","authorized"],["BOOKING_CREATED","confirmed"]] as const)test(`CARD ${status} keeps correct intent recovery and Booking visibility`,async t=>{
  const s=await setup(t,status);await s.flow.create(s.q,()=>true,"CARD");assert.equal(s.flow.snapshot().status,expected);assert.equal(!!s.flow.snapshot().booking,status==="BOOKING_CREATED");assert.equal(s.counts().posts,1);
  assert.doesNotMatch(s.raw()!,/amount|phoneNumber|latitude|authorization|token/);
  assert.equal(s.flow.finish(),["REJECTED","EXPIRED","BOOKING_CREATED"].includes(status));
});
for (const status of ["REJECTED","EXPIRED"] as const) test(`${status} needs server checkout resolution before starting another payment`,async t=>{
  const s=await setup(t,status,false,false);
  await s.flow.create(s.q,()=>true);
  const pending=s.flow.snapshot().record;
  assert.equal(s.flow.snapshot().status,"verifying");
  assert.equal(s.flow.finish(),false);
  await s.flow.create(s.q,()=>true);
  assert.equal(s.counts().posts,1);
  s.resolve();
  await s.flow.recover();
  assert.equal(s.flow.snapshot().record?.idempotencyKey,pending?.idempotencyKey);
  assert.equal(s.flow.finish(),true);
});
test("lost CARD response recovers known intent by GET without another authorization",async t=>{const s=await setup(t,"BOOKING_CREATED",true);await s.flow.create(s.q,()=>true,"CARD");assert.equal(s.flow.snapshot().status,"confirmed");assert.deepEqual(s.counts(),{posts:1,reads:1,reconciles:0});});
test("malformed CARD acknowledgement keeps the recovery key and never replays the POST",async t=>{
  const s=await setup(t,"UNKNOWN","invalid");
  await s.flow.create(s.q,()=>true,"CARD");
  const pending=s.flow.snapshot().record!;
  assert.equal(s.flow.snapshot().status,"verifying");
  assert.ok(pending.idempotencyKey);
  const saved=s.journal.load(quoteOwner);
  assert.ok(saved && "idempotencyKey" in saved);
  assert.equal(saved.idempotencyKey,pending.idempotencyKey);
  assert.deepEqual(s.counts(),{posts:1,reads:1,reconciles:0});
});
test("UNKNOWN GET never mutates; only explicit reconciliation can confirm Booking",async t=>{const s=await setup(t,"UNKNOWN");await s.flow.create(s.q,()=>true,"CARD");await s.flow.recover();await s.flow.replay();assert.equal(s.counts().posts,1);assert.equal(s.flow.finish(),false);await s.flow.reconcile();assert.equal(s.flow.snapshot().status,"confirmed");assert.equal(s.counts().reconciles,1);});
test("AUTHORIZED binding replay retains original intent and key",async t=>{const s=await setup(t,"AUTHORIZED");await s.flow.create(s.q,()=>true,"CARD");const record=s.flow.snapshot().record;s.setStatus("BOOKING_CREATED");await s.flow.replay();assert.equal(s.flow.snapshot().status,"confirmed");assert.equal(s.flow.snapshot().record!.intentId,record!.intentId);assert.equal(s.flow.snapshot().record!.idempotencyKey,record!.idempotencyKey);});
test("logout hides CARD intent; recovery remains scoped to its owner",async t=>{const s=await setup(t,"UNKNOWN");await s.flow.create(s.q,()=>true,"CARD");s.owner.external("logout");assert.equal(s.flow.snapshot().record,null);assert.equal(s.flow.snapshot().intent,undefined);assert.ok(s.journal.load(quoteOwner));});
test("intent parser rejects foreign identity, invented Booking and malformed authority",()=>{const q=quoteFixture(),id=crypto.randomUUID();const p={intentId:id,quoteId:q.quoteId,method:"CARD",mode:"GOPAY",environment:"SANDBOX",gwUrl:null,amount:18.45,currency:"EUR",status:"UNKNOWN",createdAt:q.createdAt,expiresAt:q.expiresAt,authorizedAt:null,bookingId:null,revision:2};assert.equal(intentFrom(p,id,q.quoteId).status,"UNKNOWN");for(const bad of [{intentId:crypto.randomUUID()},{bookingId:crypto.randomUUID()},{method:"CASH"},{amount:-1},{revision:1.2},{status:"SEARCHING"},{status:"BOOKING_CREATED"}])assert.throws(()=>intentFrom({...p,...bad},id,q.quoteId));});


test("hosted checkout accepts only fixed GoPay HTTPS destinations and rejects demo creates",()=>{
 const q=quoteFixture(),id=crypto.randomUUID();
 const p={intentId:id,quoteId:q.quoteId,method:"CARD",mode:"GOPAY",environment:"SANDBOX",gwUrl:"https://gw.sandbox.gopay.com/gw/v3/checkout?token=opaque",amount:18.45,currency:"EUR",status:"PENDING_AUTHORIZATION",createdAt:q.createdAt,expiresAt:q.expiresAt,authorizedAt:null,bookingId:null,revision:0};
 assert.equal(intentFrom(p,id,q.quoteId).status,"PENDING_AUTHORIZATION");
 for(const gwUrl of ["javascript:alert(1)","https://evil.example/checkout","https://gw.sandbox.gopay.com.evil.example/","https://user:secret@gw.sandbox.gopay.com/","https://gw.sandbox.gopay.com:8443/","http://gw.sandbox.gopay.com/",undefined])assert.throws(()=>intentFrom({...p,gwUrl},id,q.quoteId));
 assert.throws(()=>intentFrom({...p,mode:"DEMO",environment:null,gwUrl:null},id,q.quoteId));
 assert.equal(intentFrom({...p,mode:"DEMO",environment:null,gwUrl:null},id,q.quoteId,true).mode,"DEMO");
 assert.throws(()=>intentFrom({...p,mode:"DEMO"},id,q.quoteId,true));
});
