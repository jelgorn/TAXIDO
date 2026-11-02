import test from "node:test";
import assert from "node:assert/strict";
import { BookingDetail, statusLabels, terminal } from "../src/features/booking/booking-detail.ts";
import { bookingApi, bookingFrom } from "../src/lib/api/bookings.ts";
import { ApiError } from "../src/lib/api/client.ts";
import { WebSession } from "../src/lib/api/session.ts";
import { bookingFixture } from "./fixtures/booking.ts";
import { quoteOwner } from "./fixtures/quote.ts";
const identity = {accountId:quoteOwner,email:"fixture@example.test",roles:["CUSTOMER"] as ("CUSTOMER")[]};
const tick = () => new Promise<void>(r=>setImmediate(r));
async function setup(t: {after:(fn:()=>void)=>void}, overrides: Partial<typeof bookingApi>={}) {
  const owner=new WebSession({restore:async()=>identity,login:async()=>identity,logout:async()=>{},refresh:async()=>identity,get:async()=>({})});
  await owner.restore(); let reads=0,posts=0;
  const flow=new BookingDetail(bookingFixture().bookingId,owner,{...bookingApi,detail:async()=>{reads++;return bookingFrom(bookingFixture());},cancel:async()=>{posts++;return bookingFrom(bookingFixture());},...overrides});
  const off=flow.connect();t.after(off);flow.foreground(true);await tick();return {flow,owner,reads:()=>reads,posts:()=>posts};
}
test("every server status has Slovak text and only terminal/unsupported states stop polling",()=>{
  assert.equal(Object.keys(statusLabels).length,9);
  for(const s of ["COMPLETED","CANCELLED","EXPIRED","ABORTED","WAITING_PAYMENT"] as const) assert.equal(terminal(s),true);
  for(const s of ["SEARCHING","ASSIGNED","ARRIVED","IN_PROGRESS"] as const) assert.equal(terminal(s),false);
});
test("10 second polling, hidden pause, foreground refresh, unmount stops all work",async t=>{
  t.mock.timers.enable({apis:["setTimeout"]});const s=await setup(t);
  assert.equal(s.reads(),1);t.mock.timers.tick(10000);await tick();assert.equal(s.reads(),2);
  s.flow.foreground(false);t.mock.timers.tick(60000);await tick();assert.equal(s.reads(),2);
  s.flow.foreground(true);await tick();assert.equal(s.reads(),3);assert.equal(s.posts(),0);
});
test("single-flight ignores manual refresh and cancellation while GET is unresolved; late hidden reply is discarded",async t=>{
  let resolve!: (v:ReturnType<typeof bookingFrom>)=>void;let reads=0;
  const s=await setup(t,{detail:async()=>{reads++;return new Promise(r=>{resolve=r;});}});
  void s.flow.refresh();s.flow.confirmCancel();await s.flow.cancel();assert.equal(reads,1);assert.equal(s.posts(),0);
  s.flow.foreground(false);resolve(bookingFrom(bookingFixture()));await tick();assert.equal(s.flow.snapshot().booking,null);
});
test("cancel requires confirmation and uses GET not receipt; conflict returns current ASSIGNED",async t=>{
  let assigned=false,posts=0;
  const s=await setup(t,{detail:async()=>bookingFrom({...bookingFixture(),status:assigned?"ASSIGNED":"SEARCHING"}),cancel:async()=>{posts++;assigned=true;throw new ApiError(409,"BOOKING_STATE_CONFLICT");}});
  await s.flow.cancel();assert.equal(posts,0);s.flow.confirmCancel();await s.flow.cancel();
  assert.equal(posts,1);assert.equal(s.flow.snapshot().booking?.status,"ASSIGNED");s.flow.confirmCancel();await s.flow.cancel();assert.equal(posts,1);
});
test("lost cancel receipt reconciles CANCELLED; terminal stops timer and never retries POST",async t=>{
  t.mock.timers.enable({apis:["setTimeout"]});let cancelled=false,posts=0;
  const s=await setup(t,{detail:async()=>bookingFrom({...bookingFixture(),status:cancelled?"CANCELLED":"SEARCHING"}),cancel:async()=>{posts++;cancelled=true;throw new ApiError(0,"NETWORK_UNAVAILABLE");}});
  s.flow.confirmCancel();await Promise.all([s.flow.cancel(),s.flow.cancel()]);assert.equal(posts,1);assert.equal(s.flow.snapshot().booking?.status,"CANCELLED");
  t.mock.timers.tick(100000);await tick();assert.equal(posts,1);
});
test("failed reconciliation keeps SEARCHING stale and cancel uncertainty distinct",async t=>{
  let outage=false;const s=await setup(t,{detail:async()=>{if(outage)throw new ApiError(503,"OUTAGE");return bookingFrom(bookingFixture());},cancel:async()=>{outage=true;throw new ApiError(0,"NETWORK_UNAVAILABLE");}});
  s.flow.confirmCancel();await s.flow.cancel();assert.equal(s.flow.snapshot().cancelUncertain,true);assert.equal(s.flow.snapshot().stale,true);assert.equal(s.flow.snapshot().booking?.status,"SEARCHING");s.flow.confirmCancel();assert.equal(s.flow.snapshot().confirming,false);
});
test("logout and delayed old owner reply cannot expose Booking",async t=>{
  const s=await setup(t);assert.ok(s.flow.snapshot().booking);await s.owner.logout();assert.equal(s.flow.snapshot().booking,null);await s.flow.refresh();assert.equal(s.reads(),1);
});
test("404 erases prior data and stops automatic polling",async t=>{
  t.mock.timers.enable({apis:["setTimeout"]});let missing=false,calls=0;
  const s=await setup(t,{detail:async()=>{calls++;if(missing)throw new ApiError(404,"BOOKING_NOT_FOUND");return bookingFrom(bookingFixture());}});
  missing=true;await s.flow.refresh();assert.equal(s.flow.snapshot().booking,null);t.mock.timers.tick(1000000);await tick();assert.equal(calls,2);
});
test("429 Retry-After blocks immediate manual retries",async t=>{
  let calls=0;await setup(t,{detail:async()=>{calls++;const e=new ApiError(429,"RATE_LIMITED");e.retryAfterMs=60000;throw e;}}).then(async s=>{await s.flow.refresh();s.flow.foreground(false);s.flow.foreground(true);await tick();assert.equal(calls,1);});
});

test("backoff is bounded to five failures and focus cannot bypass it",async t=>{
  t.mock.timers.enable({apis:["setTimeout","Date"],now:100000});let calls=0;
  const s=await setup(t,{detail:async()=>{calls++;throw new ApiError(503,"OUTAGE");}});
  for(const delay of [10000,20000,40000,80000]){s.flow.focus();t.mock.timers.tick(delay);await tick();}
  assert.equal(calls,5);t.mock.timers.tick(1000000);await tick();assert.equal(calls,5);
  await s.flow.refresh();assert.equal(calls,6);
});
test("focus refresh is throttled and session switch clears owned data",async t=>{
  t.mock.timers.enable({apis:["setTimeout","Date"],now:100000});
  const s=await setup(t);s.flow.focus();await tick();assert.equal(s.reads(),1);
  s.owner.external("changed");assert.equal(s.flow.snapshot().booking,null);
});

test("transport retains Retry-After seconds for bounded detail backoff",async()=>{
  const {SpringClient}=await import("../src/lib/api/client.ts");
  const client=new SpringClient({cookie:()=>"",fetch:async()=>Response.json({code:"RATE_LIMITED"},{status:429,headers:{"Retry-After":"60"}})});
  await assert.rejects(client.get("/api/v1/bookings/"+bookingFixture().bookingId),e=>e instanceof ApiError && e.status===429 && e.retryAfterMs===60000);
});
test("same-account session refresh and visibility cannot reset Retry-After",async t=>{
  let calls=0;const s=await setup(t,{detail:async()=>{calls++;const e=new ApiError(429,"RATE_LIMITED");e.retryAfterMs=60000;throw e;}});
  await s.owner.refresh();await tick();s.flow.foreground(false);s.flow.foreground(true);s.flow.focus();await tick();assert.equal(calls,1);
});
test("late Booking reply after logout is discarded and cannot revive private state",async t=>{
  let resolve!: (b:ReturnType<typeof bookingFrom>)=>void;
  const s=await setup(t,{detail:async()=>new Promise(r=>{resolve=r;})});
  await s.owner.logout();resolve(bookingFrom(bookingFixture()));await tick();assert.equal(s.flow.snapshot().booking,null);
});
