import test from "node:test";
import assert from "node:assert/strict";
import { CustomerBookingList } from "../src/features/booking/customer-booking-list.ts";
import { bookingApi, bookingPageFrom, type BookingItem } from "../src/lib/api/bookings.ts";
import { ApiError } from "../src/lib/api/client.ts";
import { WebSession } from "../src/lib/api/session.ts";
import { quoteOwner } from "./fixtures/quote.ts";
const id=(i:number)=>"55555555-5555-4555-8555-"+i.toString().padStart(12,"0");
const cursor="A".repeat(39),cursor2="B".repeat(39);
const item=(i=1,status:BookingItem["status"]="SEARCHING"):BookingItem=>({bookingId:id(i),quoteId:id(i+100),status,createdAt:"2026-01-01T00:00:00Z",paymentMethod:"CASH",vehicleCategory:"ECONOMY",currency:"EUR",grossTotal:10});
const tick=()=>new Promise<void>(r=>setImmediate(r));
async function setup(t:{after:(fn:()=>void)=>void},list?:typeof bookingApi.list) {
  let accountId=quoteOwner;const identity=()=>({accountId,email:"fixture@example.test",roles:["CUSTOMER"] as ("CUSTOMER")[]});
  const owner=new WebSession({restore:async()=>identity(),login:async()=>identity(),logout:async()=>{},refresh:async()=>identity(),get:async()=>({})});
  await owner.restore();let calls=0;
  const flow=new CustomerBookingList(owner,{list:async(...args)=>{calls++;return list?list(...args):{items:[],nextCursor:null};}});
  const off=flow.connect();t.after(off);await tick();
  return {flow,owner,calls:()=>calls,switch:async()=>{accountId=id(999);await owner.login("x","x");await tick();}};
}
test("empty ACTIVE/HISTORY are server results; 20 limit, no automatic polling, safe tab invalidation",async t=>{
  let scope="";const s=await setup(t,async(_o,selected,c,_a,_current,_signal,limit)=>{scope=selected;assert.equal(c,null);assert.equal(limit,20);return {items:[],nextCursor:null};});
  assert.equal(s.calls(),1);assert.equal(s.flow.snapshot().stale,false);
  s.flow.select("HISTORY");await tick();assert.equal(scope,"HISTORY");assert.deepEqual(s.flow.snapshot().items,[]);s.flow.more();await tick();assert.equal(s.calls(),2);
});
test("opaque pages, same createdAt ordering, all categories and cross-page ID deduplication",async t=>{
  const s=await setup(t,async(_o,_s,c)=>c?{items:[item(2),{...item(3),vehicleCategory:"FIRST_CLASS"},{...item(4),vehicleCategory:"XX7"}],nextCursor:null}:{items:[item(1),{...item(2),vehicleCategory:"BUSINESS"}],nextCursor:cursor});
  s.flow.more();s.flow.more();await tick();assert.equal(s.calls(),2);assert.deepEqual(s.flow.snapshot().items.map(i=>i.bookingId),[1,2,3,4].map(id));assert.equal(s.flow.snapshot().nextCursor,null);s.flow.more();assert.equal(s.calls(),2);
});
test("single flight across tab switch and stale response cannot restore old scope",async t=>{
  let release!:(v:{items:BookingItem[];nextCursor:null})=>void;let n=0;
  const s=await setup(t,async()=>{n++;return n===1?new Promise(r=>{release=r;}):{items:[item(2,"CANCELLED")],nextCursor:null};});
  s.flow.select("HISTORY");s.flow.refresh();assert.equal(s.calls(),1);release({items:[item()],nextCursor:null});await tick();assert.equal(s.calls(),2);assert.equal(s.flow.snapshot().items[0].status,"CANCELLED");
});
test("refresh replaces old membership after lifecycle migration",async t=>{
  let finished=false;const s=await setup(t,async(_o,scope)=>({items:scope==="HISTORY"?(finished?[item(1,"COMPLETED")]:[]):(finished?[]:[item(1,"IN_PROGRESS")]),nextCursor:null}));
  finished=true;s.flow.refresh();await tick();assert.deepEqual(s.flow.snapshot().items,[]);s.flow.select("HISTORY");await tick();assert.equal(s.flow.snapshot().items[0].status,"COMPLETED");
});
test("hidden response is discarded; re-entry starts a fresh first page",async t=>{
  let release!:(v:{items:BookingItem[];nextCursor:null})=>void,n=0;
  const s=await setup(t,async()=>++n===1?new Promise(r=>{release=r;}):{items:[item(2)],nextCursor:null});
  s.flow.foreground(false);release({items:[item()],nextCursor:null});await tick();assert.deepEqual(s.flow.snapshot().items,[]);s.flow.foreground(true);await tick();assert.equal(s.flow.snapshot().items[0].bookingId,id(2));
});
test("logout clears IDs and cursors; late private response cannot revive them",async t=>{
  let release!:(v:{items:BookingItem[];nextCursor:string})=>void;
  const s=await setup(t,async()=>new Promise(r=>{release=r;}));await s.owner.logout();release({items:[item()],nextCursor:cursor});await tick();assert.deepEqual(s.flow.snapshot().items,[]);assert.equal(s.flow.snapshot().nextCursor,null);
});
test("account switch erases prior results and loads only new account",async t=>{
  const s=await setup(t,async(_o,_s,_c,a)=>({items:[item(a===quoteOwner?1:2)],nextCursor:cursor}));
  await s.switch();assert.deepEqual(s.flow.snapshot().items.map(i=>i.bookingId),[id(2)]);
});
for(const status of [401,403,404])test(status+" clears private list",async t=>{
  let denied=false;const s=await setup(t,async()=>{if(denied)throw new ApiError(status,"DENIED");return {items:[item()],nextCursor:cursor};});denied=true;s.flow.refresh();await tick();assert.deepEqual(s.flow.snapshot().items,[]);assert.equal(s.flow.snapshot().nextCursor,null);
});
test("503/timeout preserve stale results; no auto retry, manual backoff and Retry-After survive same-account refresh",async t=>{
  let outage=false;const s=await setup(t,async()=>{if(outage){const e=new ApiError(503,"OUTAGE");e.retryAfterMs=60000;throw e;}return {items:[item()],nextCursor:cursor};});
  outage=true;s.flow.refresh();await tick();assert.equal(s.flow.snapshot().stale,true);assert.equal(s.flow.snapshot().items.length,1);
  s.flow.refresh();s.flow.more();s.flow.focus();await s.owner.refresh();await tick();assert.equal(s.calls(),2);
});
test("repeated cursor fails closed; invalid cursor and malformed list cannot drive pagination",async t=>{
  const s=await setup(t,async(_o,_s,c)=>({items:[item(c?2:1)],nextCursor:cursor}));s.flow.more();await tick();assert.equal(s.flow.snapshot().stale,true);assert.equal(s.flow.snapshot().items.length,1);
  for(const c of ["", "cursor", cursor+"!"])assert.throws(()=>bookingPageFrom({items:[item()],nextCursor:c}));
  assert.throws(()=>bookingPageFrom({items:Array.from({length:51},(_,i)=>item(i)),nextCursor:null}));
  assert.throws(()=>bookingPageFrom({items:[item(),item()],nextCursor:cursor2}));
});

test("typed API preserves recovery limit 50, accepts list limit 20 and rejects scope/limit violations",async t=>{
  const {spring}=await import("../src/lib/api/client.ts");
  const identity={accountId:quoteOwner,email:"fixture@example.test",roles:["CUSTOMER"] as ("CUSTOMER")[]};
  t.mock.method(spring,"me",async()=>identity);
  let path="",status:BookingItem["status"]="SEARCHING";
  const owner=new WebSession({restore:async()=>identity,login:async()=>identity,logout:async()=>{},refresh:async()=>identity,get:async p=>{path=p;return {items:[item(1,status)],nextCursor:null};}});
  await owner.restore();
  const args=[owner,"ACTIVE" as const,null,quoteOwner,()=>true,new AbortController().signal] as const;
  await bookingApi.list(...args);assert.match(path,/limit=50/);await bookingApi.list(...args,20);assert.match(path,/limit=20/);
  for(const limit of [0,51,1.5])await assert.rejects(bookingApi.list(...args,limit));
  status="WAITING_PAYMENT";await assert.rejects(bookingApi.list(...args,20));status="CANCELLED";await assert.rejects(bookingApi.list(...args,20));
  for(const s of ["COMPLETED","CANCELLED","EXPIRED","ABORTED"] as const){status=s;await bookingApi.list(owner,"HISTORY",null,quoteOwner,()=>true,new AbortController().signal,20);}
});
test("timeout failure and repeated manual actions cannot silently retry or mutate",async t=>{
  const s=await setup(t,async()=>{throw new ApiError(0,"NETWORK_UNAVAILABLE");});
  s.flow.more();s.flow.refresh();await tick();assert.equal(s.calls(),1);assert.equal(s.flow.snapshot().stale,true);
});
test("read-triggered session renewal cannot restart an unbounded list loop",async t=>{
  t.mock.timers.enable({apis:["Date"],now:100000});let renew=true;
  const s=await setup(t,async owner=>{if(renew){renew=false;await owner.refresh();}return {items:[item()],nextCursor:null};});
  await tick();assert.equal(s.calls(),1);assert.deepEqual(s.flow.snapshot().items,[]);
  s.flow.refresh();await tick();assert.equal(s.calls(),1);t.mock.timers.tick(11000);s.flow.refresh();await tick();assert.equal(s.calls(),2);assert.equal(s.flow.snapshot().items.length,1);
});
