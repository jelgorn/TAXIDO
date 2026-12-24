import { test } from "node:test";
import assert from "node:assert/strict";
import { CustomerRealtime, customerRealtime } from "../src/features/booking/customer-realtime.ts";
import { BookingDetail } from "../src/features/booking/booking-detail.ts";
import { WebSession } from "../src/lib/api/session.ts";
import { bookingApi, bookingFrom } from "../src/lib/api/bookings.ts";
import { bookingCustomer, bookingFixture } from "./fixtures/booking.ts";
import { quoteOwner } from "./fixtures/quote.ts";

test("customer realtime and tracking default to OFF", () => {
  assert.equal(customerRealtime, null);
  assert.equal(new CustomerRealtime().trackingEnabled, false);
});

test("repeated account controls enable REST until snapshot and stream recover", async t => {
  t.mock.timers.enable({apis:["setTimeout","Date"], now:Date.parse("2026-12-05T12:00:00Z")});
  t.mock.method(Math,"random",()=>0);
  Object.defineProperty(globalThis, "document", {value:Object.assign(new EventTarget(),{visibilityState:"visible"}), configurable:true});
  t.after(() => Reflect.deleteProperty(globalThis, "document"));
  const flush = () => new Promise<void>(resolve => setImmediate(resolve));
  const tick = async (ms: number) => { t.mock.timers.tick(ms); await flush(); };
  const stamp = new Date().toISOString();
  const initial = bookingFixture();
  const assigned = {...initial, status:"ASSIGNED" as const};
  const assignment = {bookingId:initial.bookingId, status:assigned.status, driverId:quoteOwner, vehicle:{
    vehicleId:bookingCustomer, registrationNumber:"TEST123", brand:"Test", model:"Taxi", category:initial.price.vehicleCategory}};
  const payment = { bookingId:initial.bookingId, paymentId:"77777777-7777-4777-8777-777777777777", mode:"GOPAY",environment:"SANDBOX",status:"AUTHORIZED",
    amount:initial.price.grossTotal, currency:"EUR", createdAt:initial.createdAt, authorizedAt:initial.createdAt, settledAt:null };
  let booking = initial;
  let details = 0, live = 0, peak = 0;
  const cursors: Array<string | null> = [];
  let watermark = "A".repeat(66);
  const snapshot = Promise.withResolvers<void>();
  const fallback = Promise.withResolvers<void>();
  const me = {accountId:quoteOwner, email:"fixture@example.test", roles:["CUSTOMER" as const]};
  const owner = new WebSession({restore:async()=>me, login:async()=>me, refresh:async()=>me, logout:async()=>{}, get:async path=>{
    if (path === "/api/v1/customers/me") return {accountId:quoteOwner, customerId:bookingCustomer, firstName:"Test", lastName:"User",
      preferredLanguage:"sk", phoneNumber:"+421900000000", createdAt:stamp, updatedAt:stamp};
    assert.equal(path, "/api/v1/realtime/customer/active-v2/snapshot");
    if (watermark.startsWith("B")) await snapshot.promise;
    return {value:{bookings:[{booking, payment, assignment:booking === assigned ? assignment : null}],
      paymentIntents:[], paymentRecovery:[]}, watermark, historyAction:"INVALIDATE_ALL"};
  }});
  let send: (frame: string) => void = () => assert.fail("stream closed");
  t.mock.method(globalThis, "fetch", async (path: string, init: RequestInit) => {
    const stream = "/api/v1/realtime/customer/stream";
    const protectedStream = path === stream + "?trackingBooking=" + initial.bookingId;
    assert.ok(path === stream || protectedStream, "only SSE uses fetch in this fixture");
    assert.equal(init.method, "GET");
    cursors.push(new Headers(init.headers).get("Last-Event-ID"));
    let active = true;
    const close = () => { if (!active) return false; active = false; live--; return true; };
    const body = new ReadableStream<Uint8Array>({
      start(controller) {
        live++; peak = Math.max(peak, live);
        send = frame => controller.enqueue(new TextEncoder().encode(frame));
        init.signal!.addEventListener("abort", () => { if (close()) controller.close(); }, {once:true});
      },
      cancel() { close(); },
    });
    return new Response(body, {headers:{"Content-Type":"text/event-stream", ...(protectedStream && {"X-Tracking-Authorization":"lease-v1"})}});
  });
  await owner.restore();
  const realtime = new CustomerRealtime(owner, true);
  const detail = new BookingDetail(initial.bookingId, owner, {...bookingApi, detail:async()=>{
    details++;
    if (booking === assigned) await fallback.promise;
    return bookingFrom(booking);
  }}, Date.now, {get:async () => assignment}, undefined, realtime);
  const off = detail.connect();
  detail.foreground(true);
  const disconnect = realtime.connect();
  try {
    await flush();
    assert.equal(realtime.snapshot().healthy, true);
    assert.equal(detail.snapshot().booking?.status, "SEARCHING");
    const control = 'event: resync-required\ndata: {"code":"RESYNC_REQUIRED"}\n\n';
    send(control); await flush();
    await tick(2000);
    assert.equal(live, 1);
    assert.deepEqual(cursors, [watermark, watermark]);
    send(control); await flush();
    assert.equal(live, 0);
    assert.equal(realtime.snapshot().healthy, false, "a closed account stream must let consumers use REST fallback");
    booking = assigned;
    const beforeFallback = details;
    await tick(9999);
    assert.equal(details, beforeFallback);
    await tick(1);
    assert.equal(details, beforeFallback + 1);
    await tick(1000);
    fallback.resolve(); await flush();
    assert.equal(detail.snapshot().booking?.status, "ASSIGNED");
    await tick(8999);
    assert.equal(cursors.length, 2);
    assert.equal(live, 0);

    watermark = "B".repeat(66);
    await tick(1);
    assert.equal(cursors.length, 2);
    assert.equal(realtime.snapshot().healthy, false);
    snapshot.resolve(); await flush();
    assert.deepEqual(cursors, ["A".repeat(66), "A".repeat(66), watermark]);
    assert.equal(realtime.snapshot().healthy, true);
    assert.equal(live, 1);
    const healthyReads = details;
    detail.setTracking(true); await flush();
    assert.equal(detail.snapshot().tracking, true);
    assert.equal(live, 0);
    assert.equal(realtime.snapshot().healthy, true);
    await tick(2000);
    assert.equal(live, 1);
    assert.equal(cursors.length, 4);
    for (let i=0; i<180; i++) { send(": heartbeat\n\n"); await flush(); await tick(10000); }
    assert.equal(details, healthyReads);
    assert.equal(peak, 1);
  } finally { off(); disconnect(); }
});

for (const scenario of ["denial and expiry", "grant renewal after control", "queued GPS during credential rotation",
  "ride change while hidden after a disconnect", "404", "409", "429", "503", "cursor rejection",
  "new booking during recovery", "terminal during recovery", "rotation during recovery",
  "logout during recovery", "repeated controls and EOF"] as const)
test("protected GPS lifecycle: " + scenario, async t => {
  const now = Date.parse("2026-12-05T12:00:00Z");
  t.mock.timers.enable({apis:["setTimeout","Date"], now});
  t.mock.method(Math,"random",()=>0);
  const dom = Object.assign(new EventTarget(), {visibilityState:"visible"});
  Object.defineProperty(globalThis, "document", {value:dom, configurable:true});
  t.after(() => Reflect.deleteProperty(globalThis, "document"));
  const stamp = new Date(now).toISOString();
  const booking = {...bookingFixture(), status:"ASSIGNED"};
  const assignment = {bookingId:booking.bookingId, status:booking.status, driverId:quoteOwner, vehicle:{
    vehicleId:bookingCustomer, registrationNumber:"TEST123", brand:"Test", model:"Taxi", category:booking.price.vehicleCategory}};
  const payment = { bookingId:booking.bookingId, paymentId:"77777777-7777-4777-8777-777777777777", mode:"GOPAY",environment:"SANDBOX",status:"AUTHORIZED",
    amount:booking.price.grossTotal, currency:"EUR", createdAt:booking.createdAt, authorizedAt:booking.createdAt, settledAt:null };
  const pending = {intentId:bookingCustomer, quoteId:booking.quoteId, method:"CARD", mode:"GOPAY", amount:15, currency:"EUR",
    status:"UNKNOWN", createdAt:stamp, expiresAt:new Date(now+900_000).toISOString(), authorizedAt:null, bookingId:null,
    revision:1, gwUrl:null, environment:"SANDBOX", checkoutResolved:false};
  let watermark = "A".repeat(66);
  let activeBooking = booking.bookingId;
  let terminal = false, snapshots = 0, admissionStatus = 0;
  let conflict = "RIDE_TRACKING_INACTIVE";
  let snapshotGate: Promise<void> | undefined;
  const me = {accountId:quoteOwner, email:"fixture@example.test", roles:["CUSTOMER" as const]};
  const owner = new WebSession({restore:async()=>me, login:async()=>me, refresh:async()=>me, logout:async()=>{}, get:async path=>{
    if (path === "/api/v1/customers/me") return {accountId:quoteOwner, customerId:bookingCustomer, firstName:"Test", lastName:"User",
      preferredLanguage:"sk", phoneNumber:"+421900000000", createdAt:stamp, updatedAt:stamp};
    assert.equal(path, "/api/v1/realtime/customer/active-v2/snapshot");
    snapshots++;
    await snapshotGate;
    return {value:{bookings:terminal ? [] : [{booking:{...booking,bookingId:activeBooking}, assignment:{...assignment,bookingId:activeBooking},
      payment:{...payment,bookingId:activeBooking}}], paymentIntents:[pending], paymentRecovery:[]},
      watermark, historyAction:"INVALIDATE_ALL"};
  }});
  const paths: string[] = [];
  let live = 0, peak = 0, capability = false;
  let send: (event: string, value: unknown) => void = () => assert.fail("stream closed");
  let drop: () => void = () => assert.fail("stream closed");
  t.mock.method(globalThis, "fetch", async (path:string, init:RequestInit) => {
    paths.push(path);
    assert.equal(new Headers(init.headers).get("Last-Event-ID"), watermark);
    if (path.includes("?") && admissionStatus) {
      const status = admissionStatus;
      admissionStatus = 0;
      if (status === 409) return Response.json({code:conflict}, {status});
      return new Response(null, {status, headers: status === 429 || status === 503 ? {"Retry-After":"12"} : {}});
    }
    let active = true;
    const body = new ReadableStream<Uint8Array>({
      start(controller) {
        live++;
        peak = Math.max(peak, live);
        send = (event, value) => controller.enqueue(new TextEncoder().encode("event: " + event + "\ndata: " + JSON.stringify(value) + "\n\n"));
        drop = () => { if (active) { active=false; live--; controller.close(); } };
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
    assert.equal(live, 0);
    assert.equal(realtime.snapshot().healthy, true, "planned scope change keeps the reconciled account state");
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
    if (scenario === "queued GPS during credential rotation") {
      watermark = "B".repeat(66);
      send("location.latest", {...position, latitude:49, observedAt:new Date(observed+1_000).toISOString()});
      await owner.refresh();
      await flush();
      assert.equal(realtime.location(viewer), null);
      assert.equal(realtime.snapshot().active?.paymentIntents[0]?.intentId, pending.intentId);
      assert.ok(!paths.at(-1)?.includes("?"));
      t.mock.timers.tick(2000); await flush();
      assert.equal(realtime.location(viewer), null);
      assert.ok(paths.at(-1)?.endsWith(booking.bookingId));
      assert.equal(peak, 1);
      return;
    }
    if (scenario === "ride change while hidden after a disconnect") {
      drop(); await flush();
      assert.equal(realtime.location(viewer), null);
      dom.visibilityState = "hidden";
      dom.dispatchEvent(new Event("visibilitychange"));
      activeBooking = crypto.randomUUID();
      watermark = "B".repeat(66);
      const nextViewer = {};
      realtime.track(nextViewer, activeBooking);
      dom.visibilityState = "visible";
      dom.dispatchEvent(new Event("visibilitychange"));
      t.mock.timers.tick(9999); await flush();
      assert.equal(paths.length, 4);
      t.mock.timers.tick(1); await flush();
      assert.ok(!paths.at(-1)?.includes("?"));
      assert.equal(realtime.snapshot().active?.paymentIntents[0]?.intentId, pending.intentId);
      t.mock.timers.tick(2000); await flush();
      assert.ok(paths.at(-1)?.endsWith(activeBooking));
      send("location.latest", {...position, latitude:49, observedAt:new Date(Date.now()).toISOString(),
        expiresAt:new Date(Date.now()+5000).toISOString()});
      await flush();
      assert.equal(realtime.location(nextViewer)?.latitude, 49);
      assert.equal(realtime.location(viewer), null);
      assert.equal(peak, 1);
      return;
    }
    if (scenario !== "denial and expiry") {
      watermark = "B".repeat(66);
      t.mock.timers.tick(2000);
      assert.equal(realtime.location(viewer)?.latitude, 48);
    } else {
      t.mock.timers.tick(5000);
      assert.equal(realtime.location(viewer), null);
    }
    let releaseSnapshot: (() => void) | undefined;
    if (scenario.endsWith("during recovery")) snapshotGate = new Promise(resolve => { releaseSnapshot = resolve; });
    send("resync-required", {code:"RESYNC_REQUIRED"});
    // Bytes already buffered on the revoked stream belong to the old generation.
    send("location.latest", {...position, latitude:50, observedAt:new Date(Date.now()).toISOString()});
    await flush();
    assert.equal(realtime.location(viewer), null);
    if (releaseSnapshot) {
      assert.equal(snapshots, 2);
      assert.equal(live, 0);
      const switchTo = {};
      if (scenario === "new booking during recovery") {
        activeBooking = crypto.randomUUID();
        realtime.track(switchTo, activeBooking);
      }
      if (scenario === "terminal during recovery") terminal = true;
      if (scenario === "rotation during recovery") {
        watermark = "C".repeat(66);
        await owner.refresh();
      }
      if (scenario === "logout during recovery") await owner.logout();
      releaseSnapshot();
      await flush();
      if (scenario === "logout during recovery") {
        assert.equal(paths.length, 4);
        assert.equal(realtime.snapshot().active, null);
        assert.equal(live, 0);
        return;
      }
      assert.equal(paths.length, 5);
      assert.ok(!paths.at(-1)?.includes("?"));
      t.mock.timers.tick(2000); await flush();
      assert.equal(realtime.location(viewer), null);
      if (terminal) {
        assert.equal(paths.length, 5);
      } else {
        assert.equal(paths.length, 6);
        assert.ok(paths.at(-1)?.endsWith(activeBooking));
        send("location.latest", {...position, latitude:49, observedAt:new Date(Date.now()).toISOString(),
          expiresAt:new Date(Date.now()+5000).toISOString()});
        await flush();
        assert.equal(realtime.location(scenario === "new booking during recovery" ? switchTo : viewer)?.latitude, 49);
      }
      assert.equal(peak, 1);
      return;
    }
    assert.ok(!paths.at(-1)?.includes("?"));
    assert.equal(paths.length, 5);
    if (scenario === "cursor rejection") {
      conflict = "RESYNC_REQUIRED";
      admissionStatus = 409;
      t.mock.timers.tick(2000); await flush();
      assert.equal(paths.length, 6);
      watermark = "C".repeat(66);
      t.mock.timers.tick(20000); await flush();
      assert.equal(snapshots, 3);
      assert.equal(paths.length, 7);
      assert.ok(!paths.at(-1)?.includes("?"));
      t.mock.timers.tick(2000); await flush();
      assert.equal(paths.length, 8);
      assert.ok(paths.at(-1)?.endsWith(booking.bookingId));
      assert.equal(peak, 1);
      return;
    }
    if (scenario === "404" || scenario === "409" || scenario === "429" || scenario === "503") {
      admissionStatus = Number(scenario);
      t.mock.timers.tick(2000); await flush();
      assert.equal(paths.length, 6);
      assert.equal(realtime.location(viewer), null);
      if (scenario === "404" || scenario === "409") {
        t.mock.timers.tick(2000); await flush();
        assert.equal(paths.length, 7);
        await owner.refresh(); await flush();
        assert.equal(snapshots, 3);
        t.mock.timers.tick(10000); await flush();
        assert.equal(paths.length, 8);
        assert.ok(!paths.at(-1)?.includes("?"));
      } else {
        t.mock.timers.tick(11999); await flush();
        assert.equal(paths.length, 6);
        t.mock.timers.tick(8001); await flush();
        assert.equal(paths.length, 7);
        assert.ok(paths.at(-1)?.endsWith(booking.bookingId));
      }
      assert.equal(peak, 1);
      return;
    }
    if (scenario === "repeated controls and EOF") {
      t.mock.timers.tick(2000); await flush();
      send("resync-required", {code:"RESYNC_REQUIRED"});
      await flush();
      t.mock.timers.tick(19999); await flush();
      assert.equal(paths.length, 6);
      t.mock.timers.tick(1); await flush();
      assert.equal(paths.length, 7);
      assert.ok(!paths.at(-1)?.includes("?"));
      t.mock.timers.tick(2000); await flush();
      assert.equal(paths.length, 8);
      drop(); await flush();
      t.mock.timers.tick(39999); await flush();
      assert.equal(paths.length, 8);
      t.mock.timers.tick(1); await flush();
      assert.equal(paths.length, 9);
      assert.ok(!paths.at(-1)?.includes("?"));
      assert.equal(peak, 1);
      return;
    }
    if (scenario === "grant renewal after control") {
      assert.equal(realtime.snapshot().active?.paymentIntents[0]?.intentId, pending.intentId);
      t.mock.timers.tick(2000); await flush();
      assert.ok(paths.at(-1)?.endsWith(booking.bookingId), "the renewed grant needs a new protected admission");
      send("location.latest", {...position, latitude:49, observedAt:new Date(Date.now()).toISOString(),
        expiresAt:new Date(Date.now()+5000).toISOString()});
      await flush();
      assert.equal(realtime.location(viewer)?.latitude, 49);
    }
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
  const payment = { bookingId:booking.bookingId, paymentId:"77777777-7777-4777-8777-777777777777", mode:"GOPAY",environment:"SANDBOX",status:"AUTHORIZED",
    amount:booking.price.grossTotal, currency:"EUR", createdAt:booking.createdAt, authorizedAt:booking.createdAt, settledAt:null };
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
  const payment = { bookingId:booking.bookingId, paymentId:"77777777-7777-4777-8777-777777777777", mode:"GOPAY",environment:"SANDBOX",status:"AUTHORIZED",
    amount:booking.price.grossTotal, currency:"EUR", createdAt:stamp, authorizedAt:stamp, settledAt:null };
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
