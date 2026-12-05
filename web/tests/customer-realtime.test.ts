import { test } from "node:test";
import assert from "node:assert/strict";
import { CustomerRealtime } from "../src/features/booking/customer-realtime.ts";
import { BookingDetail } from "../src/features/booking/booking-detail.ts";
import { WebSession } from "../src/lib/api/session.ts";
import { bookingApi, bookingFrom } from "../src/lib/api/bookings.ts";
import { bookingCustomer, bookingFixture } from "./fixtures/booking.ts";
import { quoteOwner } from "./fixtures/quote.ts";

test("protected GPS requires capability, expires locally and suppresses a denied binding", async t => {
  const now = Date.parse("2026-12-05T12:00:00Z");
  t.mock.timers.enable({apis:["setTimeout","Date"], now});
  const dom = Object.assign(new EventTarget(), {visibilityState:"visible"});
  Object.defineProperty(globalThis, "document", {value:dom, configurable:true});
  t.after(() => Reflect.deleteProperty(globalThis, "document"));
  const stamp = new Date(now).toISOString();
  const booking = {...bookingFixture(), status:"ASSIGNED"};
  const assignment = {bookingId:booking.bookingId, status:booking.status, driverId:quoteOwner, vehicle:{
    vehicleId:bookingCustomer, registrationNumber:"TEST123", brand:"Test", model:"Taxi", category:booking.price.vehicleCategory}};
  const payment = { bookingId:booking.bookingId, paymentId:null, method:"CASH", mode:"NONE", status:"UNRECORDED",
    amount:booking.price.grossTotal, currency:"EUR", createdAt:booking.createdAt, authorizedAt:null, settledAt:null };
  const me = {accountId:quoteOwner, email:"fixture@example.test", roles:["CUSTOMER" as const]};
  const owner = new WebSession({restore:async()=>me, login:async()=>me, refresh:async()=>me, logout:async()=>{}, get:async path=>{
    if (path === "/api/v1/customers/me") return {accountId:quoteOwner, customerId:bookingCustomer, firstName:"Test", lastName:"User",
      preferredLanguage:"sk", phoneNumber:"+421900000000", createdAt:stamp, updatedAt:stamp};
    assert.equal(path, "/api/v1/realtime/customer/active-v2/snapshot");
    return {value:{bookings:[{booking,assignment,payment}], paymentIntents:[], paymentRecovery:[]},
      watermark:"A".repeat(66), historyAction:"INVALIDATE_ALL"};
  }});
  const paths: string[] = [];
  let live = 0, peak = 0, capability = false;
  let send: (event: string, value: unknown) => void = () => assert.fail("stream closed");
  t.mock.method(globalThis, "fetch", async (path:string, init:RequestInit) => {
    paths.push(path);
    assert.equal(new Headers(init.headers).get("Last-Event-ID"), "A".repeat(66));
    let active = true;
    const body = new ReadableStream<Uint8Array>({
      start(controller) {
        live++;
        peak = Math.max(peak, live);
        send = (event, value) => controller.enqueue(new TextEncoder().encode("event: " + event + "\ndata: " + JSON.stringify(value) + "\n\n"));
        init.signal!.addEventListener("abort", () => {
          if (active) { active=false; live--; controller.close(); }
        }, {once:true});
      },
      cancel() { if (active) { active=false; live--; } }
    });
    const headers = {"Content-Type":"text/event-stream", ...(capability && {"X-Tracking-Authorization":"lease-v1"})};
    return new Response(body, {headers});
  });
  const realtime = new CustomerRealtime(owner, true);
  const viewer = {};
  const flush = () => new Promise<void>(resolve => setImmediate(resolve));
  await owner.restore();
  const off = realtime.connect();
  try {
    await flush();
    realtime.track(viewer, booking.bookingId);
    await flush();
    t.mock.timers.tick(2000); await flush();
    t.mock.timers.tick(2000); await flush();
    assert.equal(paths.length, 3);
    assert.ok(!paths.at(-1)?.includes("?"));
    assert.equal(realtime.location(viewer), null);
    realtime.track(viewer, booking.bookingId);
    await flush();
    assert.equal(paths.length, 3);
    capability = true;
    realtime.track(viewer, null);
    realtime.track(viewer, booking.bookingId);
    await flush();
    t.mock.timers.tick(2000); await flush();
    const observed = Date.now();
    const position = {latitude:48, longitude:17, accuracyMeters:5, observedAt:new Date(observed).toISOString(),
      expiresAt:new Date(observed+5_000).toISOString()};
    send("location.latest", position);
    await flush();
    assert.deepEqual(realtime.location(viewer), position);
    assert.equal(realtime.location({}), null);
    send("location.latest", {...position, latitude:49, observedAt:new Date(observed-1_000).toISOString()});
    await flush();
    assert.equal(realtime.location(viewer)?.latitude, 48);
    t.mock.timers.tick(5000);
    assert.equal(realtime.location(viewer), null);
    send("resync-required", {code:"RESYNC_REQUIRED"});
    await flush();
    assert.ok(!paths.at(-1)?.includes("?"));
    assert.equal(paths.length, 5);
    dom.visibilityState = "hidden";
    dom.dispatchEvent(new Event("visibilitychange"));
    await flush();
    assert.equal(live, 0);
    assert.equal(peak, 1);
  } finally { off(); }
});

for (const status of ["SEARCHING", "ASSIGNED", "IN_PROGRESS", "COMPLETED"] as const)
test("30 virtual minutes of visible " + status + " detail, healthy SSE and logout cleanup", async t => {
  t.mock.timers.enable({apis:["setTimeout","Date"], now:Date.parse("2026-12-04T12:00:00Z")});
  const dom = Object.assign(new EventTarget(), {visibilityState:"visible"});
  Object.defineProperty(globalThis, "document", {value:dom, configurable:true});
  t.after(() => Reflect.deleteProperty(globalThis, "document"));
  const me = {accountId:quoteOwner, email:"fixture@example.test", roles:["CUSTOMER" as const]};
  const stamp = new Date().toISOString();
  const moving = status === "IN_PROGRESS" || status === "COMPLETED";
  const assigned = status === "ASSIGNED" || status === "IN_PROGRESS";
  const booking = {...bookingFixture(), status, ...(moving && {arrivedAt:stamp, startedAt:stamp}),
    ...(status === "COMPLETED" && {completedAt:stamp})};
  const assignment = {bookingId:booking.bookingId, status, driverId:quoteOwner, vehicle:{vehicleId:bookingCustomer,
    registrationNumber:"TEST123", brand:"Test", model:"Taxi", category:booking.price.vehicleCategory}};
  const payment = { bookingId:booking.bookingId, paymentId:null, method:"CASH", mode:"NONE", status:"UNRECORDED",
    amount:booking.price.grossTotal, currency:"EUR", createdAt:booking.createdAt, authorizedAt:null, settledAt:null };
  const payload = {bookings:status === "COMPLETED" ? [] : [{booking, assignment:assigned ? assignment : null, payment}], paymentRecovery:[], paymentIntents:[]};
  let snapshots = 0, streams = 0, closes = 0;
  const owner = new WebSession({restore:async()=>me, login:async()=>me, refresh:async()=>me, logout:async()=>{}, get:async path=>{
    if (path === "/api/v1/customers/me") return {accountId:quoteOwner, customerId:bookingCustomer, firstName:"Test", lastName:"User",
      preferredLanguage:"sk", phoneNumber:"+421900000000", createdAt:stamp, updatedAt:stamp};
    assert.equal(path, "/api/v1/realtime/customer/active-v2/snapshot");
    snapshots++;
    return {value:payload, watermark:"A".repeat(66), historyAction:"INVALIDATE_ALL"};
  }});
  await owner.restore();
  let heartbeat: (() => void) | undefined;
  t.mock.method(globalThis, "fetch", async (_url: string, init: RequestInit) => {
    streams++;
    const body = new ReadableStream({start(controller) {
      heartbeat = () => controller.enqueue(new TextEncoder().encode(": heartbeat\n\n"));
      init.signal!.addEventListener("abort", () => { closes++; controller.close(); }, {once:true});
    }});
    return new Response(body, {headers:{"Content-Type":"text/event-stream"}});
  });
  const flush = () => new Promise<void>(r=>setImmediate(r));
  for (const realtime of [null, new CustomerRealtime(owner)]) {
    let details = 0;
    const flow = new BookingDetail(booking.bookingId, owner, {...bookingApi, detail:async()=>{
      details++; return bookingFrom(booking);
    }}, Date.now, {get:async () => assignment as Awaited<ReturnType<typeof import("../src/lib/api/assignment.ts").assignmentApi.get>>}, undefined, realtime);
    const off = flow.connect();
    flow.foreground(true);
    await flush();
    // Effect setup, cleanup and repeated setup in the same turn.
    realtime?.connect()();
    const disconnect = realtime?.connect();
    await flush();
    if (realtime) assert.equal(realtime.snapshot().healthy, true);
    const initial = details;
    for (let tick = 0; tick < 180; tick++) { heartbeat?.(); await flush(); t.mock.timers.tick(10000); await flush(); }
    assert.equal(details-initial, realtime || status === "COMPLETED" ? 0 : 180);
    if (realtime) {
      await owner.logout();
      await flush();
      assert.equal(flow.snapshot().booking, null);
      assert.equal(realtime.snapshot().active, null);
      assert.deepEqual([snapshots, streams, closes], [1,1,1]);
    }
    off();
    disconnect?.();
  }
});

for (const scenario of ["idle", "pending", "unavailable", "reconnect"] as const)
test("30 virtual minutes of " + scenario + " account transport with bounded retries", async t => {
  t.mock.timers.enable({apis:["setTimeout","Date"], now:Date.parse("2026-12-04T12:00:00Z")});
  t.mock.method(Math,"random",()=>0);
  Object.defineProperty(globalThis,"document",{value:Object.assign(new EventTarget(),{visibilityState:"visible"}), configurable:true});
  t.after(()=>Reflect.deleteProperty(globalThis,"document"));
  const me = {accountId:quoteOwner, email:"fixture@example.test", roles:["CUSTOMER" as const]};
  const stamp = new Date().toISOString();
  const booking = bookingFixture();
  const payment = { bookingId:booking.bookingId, paymentId:null, method:"CASH", mode:"NONE", status:"UNRECORDED",
    amount:booking.price.grossTotal, currency:"EUR", createdAt:stamp, authorizedAt:null, settledAt:null };
  const trackedDetail = scenario === "reconnect" || scenario === "unavailable";
  const intent = {intentId:bookingCustomer, quoteId:booking.quoteId, method:"CARD", mode:"GOPAY", amount:15, currency:"EUR",
    status:"UNKNOWN", createdAt:stamp, expiresAt:new Date(Date.now()+900000).toISOString(), authorizedAt:null, bookingId:null,
    revision:1, gwUrl:null, environment:"SANDBOX", checkoutResolved:false};
  const payload = {bookings:trackedDetail?[{booking,payment,assignment:null}]:[], paymentIntents:scenario==="pending"?[intent]:[], paymentRecovery:[]};
  const flush = () => new Promise<void>(r=>setImmediate(r));
  const owner = new WebSession({restore:async()=>me, login:async()=>me, refresh:async()=>me, logout:async()=>{}, get:async path=>{
    if (path === "/api/v1/customers/me") return {accountId:quoteOwner, customerId:bookingCustomer, firstName:"Test", lastName:"User",
      preferredLanguage:"sk", phoneNumber:"+421900000000", createdAt:stamp, updatedAt:stamp};
    assert.equal(path,"/api/v1/realtime/customer/active-v2/snapshot");
    snapshots++;
    return {value:payload, watermark:"A".repeat(66), historyAction:"INVALIDATE_ALL"};
  }});
  let streams=0, snapshots=0, details=0, live=0, peak=0;
  let socket: ReadableStreamDefaultController<Uint8Array> | undefined;
  t.mock.method(globalThis,"fetch",async (_path:string, init:RequestInit)=>{
    streams++;
    if (scenario==="unavailable") return new Response(null,{status:503,headers:{"Retry-After":"120"}});
    return new Response(new ReadableStream({start(controller){
      socket=controller; live++; peak=Math.max(peak,live);
      init.signal!.addEventListener("abort",()=>{if(socket===controller){live--; socket=undefined; controller.close();}},{once:true});
    }}),{headers:{"Content-Type":"text/event-stream"}});
  });
  await owner.restore();
  const realtime = new CustomerRealtime(owner);
  const detail = new BookingDetail(booking.bookingId,owner,{...bookingApi,detail:async()=>{details++;return bookingFrom(booking);}},
    Date.now,undefined,undefined,realtime);
  const off = trackedDetail ? detail.connect() : undefined;
  if (trackedDetail) detail.foreground(true);
  await flush();
  const disconnect = realtime.connect();
  try {
    await flush();
    for(let i=0;i<180;i++){
      if (scenario==="reconnect" && i===60 && socket) {
        socket.close(); socket=undefined; live--; await flush();
      }
      socket?.enqueue(new TextEncoder().encode(": heartbeat\n\n"));
      await flush(); t.mock.timers.tick(10000); await flush();
    }
    console.info("RT-04 web virtual 30m",scenario,{streams,snapshots,details,peakStreams:peak});
    if (scenario==="unavailable") { assert.equal(streams,16); assert.ok(details>=1 && details<=17); }
    else {
      assert.equal(streams,scenario==="reconnect"?2:1);
      assert.equal(peak,1);
      assert.equal(realtime.snapshot().healthy,true);
      if (scenario==="pending") assert.equal(realtime.snapshot().active?.paymentIntents.length,1);
    }
    assert.ok(snapshots>=1 && snapshots<=streams);
  } finally {off?.(); disconnect();}
});
