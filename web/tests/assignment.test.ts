import test from "node:test";
import assert from "node:assert/strict";
import { assignmentFrom, type Assignment } from "../src/lib/api/assignment.ts";
import { bookingFrom, bookingApi } from "../src/lib/api/bookings.ts";
import { BookingDetail } from "../src/features/booking/booking-detail.ts";
import { bookingFixture } from "./fixtures/booking.ts";
import { quoteOwner } from "./fixtures/quote.ts";
import { WebSession } from "../src/lib/api/session.ts";
import { ApiError } from "../src/lib/api/client.ts";
const booking=()=>bookingFrom({...bookingFixture(),status:"ASSIGNED"});
const assignment=():Assignment=>({bookingId:booking().bookingId,status:"ASSIGNED",driverId:quoteOwner,vehicle:{vehicleId:quoteOwner,registrationNumber:"TEST04D",brand:"Fixture",model:"Reserved",category:"ECONOMY"}});
test("valid reservation projection drops unknown private fields",()=>{assert.deepEqual(assignmentFrom({...assignment(),phone:"private"},booking()),assignment());});
for(const patch of [{bookingId:"bad"},{bookingId:quoteOwner},{driverId:"bad"},{status:"COMPLETED"},{status:"ARRIVED"},{vehicle:null},{vehicle:{...assignment().vehicle,vehicleId:"bad"}},{vehicle:{...assignment().vehicle,category:"XX7"}},{vehicle:{...assignment().vehicle,brand:""}},{vehicle:{...assignment().vehicle,registrationNumber:"bad plate"}}])
test("invalid assignment fails closed "+JSON.stringify(Object.keys(patch)),()=>assert.throws(()=>assignmentFrom({...assignment(),...patch},booking())));
const tick=()=>new Promise<void>(r=>setImmediate(r));
async function setup(t:{after:(f:()=>void)=>void},get:(owner:WebSession)=>Promise<Assignment>=async()=>assignment()) {
  const identity={accountId:quoteOwner,email:"fixture@example.test",roles:["CUSTOMER"] as ("CUSTOMER")[]};
  const owner=new WebSession({restore:async()=>identity,login:async()=>identity,logout:async()=>{},refresh:async()=>identity,get:async()=>({})});await owner.restore();
  let status="ASSIGNED",calls=0;
  const flow=new BookingDetail(booking().bookingId,owner,{...bookingApi,detail:async()=>{const b=bookingFixture();return bookingFrom({...b,status,...(status==="COMPLETED"?{arrivedAt:b.createdAt,startedAt:b.createdAt,completedAt:b.createdAt}:{})});}},Date.now,{get:async()=>{calls++;return get(owner);}});
  const off=flow.connect();t.after(off);flow.foreground(true);await tick();return {flow,owner,calls:()=>calls,set:(s:string)=>{status=s;}};
}
test("one chain, no assignment for SEARCHING/terminal; terminal erases previous vehicle",async t=>{
  const s=await setup(t);assert.ok(s.flow.snapshot().assignment);
  // Use CANCELLED to avoid fabricating completion timestamps in this focused model fixture.
  s.set("COMPLETED");await s.flow.refresh();assert.equal(s.flow.snapshot().assignment,null);assert.equal(s.calls(),1);s.set("SEARCHING");await s.flow.refresh();assert.equal(s.calls(),1);
});
test("late assignment after logout cannot revive reservation",async t=>{
  let resolve!:(a:Assignment)=>void;const s=await setup(t,()=>new Promise(r=>{resolve=r;}));
  await s.owner.logout();resolve(assignment());await tick();assert.equal(s.flow.snapshot().assignment,null);
});
for(const code of [401,403,404,429,503,0])test("assignment error "+code+" never preserves private vehicle",async t=>{
  const s=await setup(t,async()=>{const e=new ApiError(code,"UNAVAILABLE");e.retryAfterMs=60000;throw e;});assert.equal(s.flow.snapshot().assignment,null);assert.equal(s.flow.snapshot().stale,true);await s.flow.refresh();assert.equal(s.calls(),1);
});
test("registration arrays cannot pass string coercion",()=>assert.throws(()=>assignmentFrom({...assignment(),vehicle:{...assignment().vehicle,registrationNumber:["TEST04D"]}},booking())));
test("mismatched later status cannot replace Booking status or publish vehicle",async t=>{
  const s=await setup(t,async()=>({...assignment(),status:"ARRIVED"}));assert.equal(s.flow.snapshot().booking?.status,"ASSIGNED");assert.equal(s.flow.snapshot().assignment,null);
});
test("hidden page drops pending assignment and does not create a second flight",async t=>{
  let resolve!:(a:Assignment)=>void;const s=await setup(t,()=>new Promise(r=>{resolve=r;}));s.flow.foreground(false);resolve(assignment());await tick();assert.equal(s.flow.snapshot().assignment,null);assert.equal(s.calls(),1);
});
test("ARRIVED and IN_PROGRESS identification requires exactly matching status",()=>{
  const base=bookingFixture(),at=base.createdAt;
  for(const status of ["ARRIVED","IN_PROGRESS"] as const){
    const b=bookingFrom({...base,status,arrivedAt:at,...(status==="IN_PROGRESS"?{startedAt:at}:{})});
    assert.equal(assignmentFrom({...assignment(),status},b).status,status);
  }
});
test("same-owner recovery completes assignment without restarting the detail chain",async t=>{
  t.mock.timers.enable({apis:["setTimeout","Date"],now:100000});
  const s=await setup(t,async owner=>{await owner.refresh();return assignment();});
  assert.equal(s.calls(),1);assert.deepEqual(s.flow.snapshot().assignment,assignment());
  t.mock.timers.tick(9999);await tick();assert.equal(s.calls(),1);
  t.mock.timers.tick(1);await tick();assert.equal(s.calls(),2);
});
test("account switch clears an existing vehicle before new-owner reads and cannot restore it",async t=>{
  let account=quoteOwner;const identity=()=>({accountId:account,email:"fixture@example.test",roles:["CUSTOMER"] as ("CUSTOMER")[]});
  const owner=new WebSession({restore:async()=>identity(),login:async()=>identity(),logout:async()=>{},refresh:async()=>identity(),get:async()=>({})});await owner.restore();
  const flow=new BookingDetail(booking().bookingId,owner,{...bookingApi,detail:async()=>{if(account!==quoteOwner)throw new ApiError(404,"BOOKING_NOT_FOUND");return booking();}},Date.now,{get:async()=>assignment()});
  const off=flow.connect();t.after(off);flow.foreground(true);await tick();assert.ok(flow.snapshot().assignment);
  account="99999999-9999-4999-8999-999999999999";const task=owner.login("fixture","fixture");assert.equal(flow.snapshot().assignment,null);await task;await tick();assert.equal(flow.snapshot().assignment,null);assert.equal(flow.snapshot().booking,null);
});
