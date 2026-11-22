import test from "node:test";
import assert from "node:assert/strict";
import { SpringClient, ApiError } from "../src/lib/api/client.ts";
import { WebSession } from "../src/lib/api/session.ts";
import { locationFrom } from "../src/lib/api/driver-location.ts";
import { BookingDetail } from "../src/features/booking/booking-detail.ts";
import { bookingApi, bookingFrom } from "../src/lib/api/bookings.ts";
import { bookingFixture } from "./fixtures/booking.ts";
import { quoteOwner } from "./fixtures/quote.ts";
const sample=(now=Date.now())=>({latitude:0,longitude:0,accuracyMeters:5,observedAt:new Date(now).toISOString(),expiresAt:new Date(now+45000).toISOString()});
test("zero coordinates valid, expiry exact, strict finite values and configured policy envelope",()=>{
  const n=Date.now();assert.equal(!!locationFrom(sample(n),n),true);
  for(const patch of [{latitude:91},{longitude:181},{latitude:NaN},{longitude:Infinity},{accuracyMeters:0},{accuracyMeters:10001},{observedAt:"bad"},{expiresAt:new Date(n).toISOString()},{observedAt:new Date(n+6000).toISOString()},{expiresAt:new Date(n+121000).toISOString()}])
    assert.throws(()=>locationFrom({...sample(n),...patch},n),e=>e instanceof ApiError);
});
test("200/204 variant is exact-path only and preserves credentials/cache/redirect",async()=>{
  let code=204, calls=0;
  const c=new SpringClient({cookie:()=>"",fetch:async(_p,init)=>{calls++;assert.equal(init?.credentials,"same-origin");assert.equal(init?.cache,"no-store");assert.equal(init?.redirect,"error");return code===204?new Response(null,{status:204}):Response.json(sample());}});
  const path="/api/v1/bookings/"+bookingFixture().bookingId+"/driver-location";
  assert.equal(await c.get(path,undefined,true),null);await assert.rejects(c.get(path));await assert.rejects(c.get("/api/v1/bookings",undefined,true));assert.equal(calls,2);code=200;assert.equal(!!(await c.get(path,undefined,true)),true);
});
test("safe 401 refresh retains 204 variant and retries at most once",async()=>{
  const identity={accountId:quoteOwner,email:"fixture@example.test",roles:["CUSTOMER"] as ("CUSTOMER")[]};let reads=0,refreshes=0;
  const owner=new WebSession({restore:async()=>identity,login:async()=>identity,logout:async()=>{},refresh:async()=>{refreshes++;return identity;},get:async(_p,_s,empty)=>{assert.equal(empty,true);if(++reads===1)throw new ApiError(401,"UNAUTHENTICATED");return null;}});
  await owner.restore();assert.equal(await owner.get("/api/v1/bookings/"+bookingFixture().bookingId+"/driver-location",undefined,true),null);assert.equal(reads,2);assert.equal(refreshes,1);
});
const tick=()=>new Promise<void>(r=>setImmediate(r));
async function setup(t:{after:(f:()=>void)=>void},get=async()=>sample() as ReturnType<typeof sample>|null) {
  const identity={accountId:quoteOwner,email:"fixture@example.test",roles:["CUSTOMER"] as ("CUSTOMER")[]};
  const owner=new WebSession({restore:async()=>identity,login:async()=>identity,logout:async()=>{},refresh:async()=>identity,get:async()=>({})});await owner.restore();
  let status="ASSIGNED",gps=0,reads=0,driver=quoteOwner;
  const flow=new BookingDetail(bookingFixture().bookingId,owner,{...bookingApi,detail:async()=>{reads++;return bookingFrom({...bookingFixture(),status});}},Date.now,{get:async()=>({bookingId:bookingFixture().bookingId,status:status as "ASSIGNED",driverId:driver,vehicle:{vehicleId:quoteOwner,registrationNumber:"TEST04E",brand:"Fixture",model:"Fixture",category:"ECONOMY"}})},{get:async()=>{gps++;return get();}});
  const off=flow.connect();t.after(off);flow.foreground(true);await tick();return {flow,owner,reads:()=>reads,gps:()=>gps,status:(s:string)=>{status=s;},driver:()=>{driver="99999999-9999-4999-8999-999999999999";}};
}
test("explicit opt-in, 20-second cadence, no extra polling loop and immediate opt-out",async t=>{
  t.mock.timers.enable({apis:["Date","setTimeout"],now:100000});const s=await setup(t);assert.equal(s.gps(),0);
  s.flow.setTracking(true);await tick();assert.equal(s.gps(),1);t.mock.timers.tick(10000);await tick();assert.equal(s.gps(),1);
  t.mock.timers.tick(10000);await tick();assert.equal(s.gps(),2);s.flow.setTracking(false);assert.equal(s.flow.snapshot().location,null);t.mock.timers.tick(60000);await tick();assert.equal(s.gps(),2);
});
test("204 deletes point, exact expiry removes it without HTTP, no expiry re-request",async t=>{
  t.mock.timers.enable({apis:["Date","setTimeout"],now:100000});let empty=false;
  const s=await setup(t,async()=>empty?null:{...sample(),expiresAt:new Date(Date.now()+5000).toISOString()});s.flow.setTracking(true);await tick();assert.equal(!!s.flow.snapshot().location,true);
  t.mock.timers.tick(5000);await tick();assert.equal(s.flow.snapshot().location,null);assert.equal(s.gps(),1);
  empty=true;t.mock.timers.tick(20000);await tick();assert.equal(s.flow.snapshot().location,null);
});
test("hidden, logout, terminal and changed assignment clear location",async t=>{
  const s=await setup(t);s.flow.setTracking(true);await tick();s.flow.foreground(false);assert.equal(s.flow.snapshot().location,null);
  s.flow.foreground(true);await tick();s.driver();await s.flow.refresh();assert.equal(s.flow.snapshot().location,null);
  s.status("CANCELLED");await s.flow.refresh();assert.equal(s.flow.snapshot().location,null);assert.equal(s.flow.snapshot().tracking,false);await s.owner.logout();assert.equal(s.flow.snapshot().location,null);
});
test("late GPS after opt-out cannot revive sample or corrupt assignment",async t=>{
  let resolve!:(p:ReturnType<typeof sample>)=>void;const s=await setup(t,()=>new Promise(r=>{resolve=r;}));
  s.flow.setTracking(true);await tick();s.flow.setTracking(false);resolve(sample());await tick();assert.equal(s.flow.snapshot().location,null);assert.equal(s.flow.snapshot().tracking,false);
});
for(const code of [401,403,404,409,429,503,0])test("GPS failure "+code+" is fail-closed with bounded retries",async t=>{
  const s=await setup(t,async()=>{const e=new ApiError(code,"UNAVAILABLE");e.retryAfterMs=60000;throw e;});s.flow.setTracking(true);await tick();assert.equal(s.flow.snapshot().location,null);await s.flow.refresh();assert.equal(s.gps(),1);
});
test("204 removes a still-fresh previous point before its expiry",async t=>{
  t.mock.timers.enable({apis:["Date","setTimeout"],now:100000});let empty=false;
  const s=await setup(t,async()=>empty?null:sample());s.flow.setTracking(true);await tick();assert.equal(!!s.flow.snapshot().location,true);
  empty=true;t.mock.timers.tick(20000);await tick();assert.equal(s.gps(),2);assert.equal(s.flow.snapshot().location,null);
});
test("new assignment binding erases previous driver's fresh point without bypassing 20s admission",async t=>{
  const s=await setup(t);s.flow.setTracking(true);await tick();assert.equal(!!s.flow.snapshot().location,true);
  s.driver();await s.flow.refresh();assert.equal(s.flow.snapshot().location,null);assert.equal(s.gps(),1);
});
test("GPS backoff does not stop healthy Booking/assignment polling or bypass Retry-After on opt-out",async t=>{
  t.mock.timers.enable({apis:["Date","setTimeout"],now:100000});
  const s=await setup(t,async()=>{const e=new ApiError(503,"UNAVAILABLE");e.retryAfterMs=60000;throw e;});
  s.flow.setTracking(true);await tick();const before=s.reads();t.mock.timers.tick(10000);await tick();assert.equal(s.reads(),before+1);assert.equal(s.gps(),1);
  s.flow.setTracking(false);s.flow.setTracking(true);await tick();assert.equal(s.gps(),1);assert.equal(s.flow.snapshot().stale,false);
});
test("malformed 200 null is not misclassified as 204",async()=>{
  const client=new SpringClient({cookie:()=>"",fetch:async()=>Response.json(null)});
  await assert.rejects(client.get("/api/v1/bookings/"+bookingFixture().bookingId+"/driver-location",undefined,true),e=>e instanceof ApiError && e.status===502);
});
