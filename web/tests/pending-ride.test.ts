import { test } from "node:test";
import assert from "node:assert/strict";
import { PendingRide } from "../src/features/route/pending-ride.ts";
import { WebSession } from "../src/lib/api/session.ts";
import { ApiError } from "../src/lib/api/client.ts";
import { quoteFrom } from "../src/lib/api/quotes.ts";
import { rideOptionsFixture } from "./fixtures/ride-options.ts";
import { quoteFixture, quoteOwner, quoteRequest } from "./fixtures/quote.ts";
const identity = { accountId: quoteOwner, email: "fixture@example.test", roles: ["CUSTOMER" as const] };
const transport = { restore: async () => null, login: async () => identity, logout: async () => {}, refresh: async () => identity, get: async () => ({}) };
function deferred<T>() { let resolve!: (v: T) => void; const promise = new Promise<T>(r => { resolve = r; }); return { promise, resolve }; }
async function setup(t: { after: (f: () => void) => void }, api?: ConstructorParameters<typeof PendingRide>[1], owner = new WebSession(transport)) {
  await owner.restore(); let now = Date.now(); const ride = new PendingRide(owner, api, () => now);
  const off = owner.subscribe(ride.observeSession); t.after(() => { off(); ride.clear(); });
  const estimate = rideOptionsFixture(); ride.start(quoteRequest, 7, estimate.categories[0], estimate);
  return { ride, owner, advance: () => { now += 301000; }, rewind: () => { now -= 600000; } };
}
test("only explicit verified CUSTOMER login preserves intent; expired anonymous price remains comparison only", async t => {
  const { ride, advance } = await setup(t); const id = ride.snapshot().intent!.id; advance();
  await ride.login("fixture", "password"); assert.equal(ride.snapshot().status, "ready");
  assert.equal(ride.snapshot().intent!.id, id); assert.equal(ride.snapshot().intent!.accountId, quoteOwner); assert.equal(ride.snapshot().quote, null);
});
for (const kind of ["logout", "changed", "unmarked-login"] as const) test(`${kind} destroys route intent and acceptance`, async t => {
  const { ride, owner } = await setup(t);
  if (kind === "unmarked-login") await owner.login("x", "y");
  else owner.external(kind);
  assert.equal(ride.snapshot().intent, null);
});
test("failed login and DRIVER login never produce a bound checkout", async t => {
  for (const login of [async () => { throw new ApiError(401, "FAILED"); }, async () => ({ ...identity, roles: ["DRIVER" as const] })]) {
    const owner = new WebSession({ ...transport, login }); const { ride } = await setup(t, undefined, owner);
    await assert.rejects(ride.login("x", "y")); assert.equal(ride.snapshot().intent, null);
  }
});
test("a completed DRIVER login does not receive the route-preservation exception", async t => {
  const owner = new WebSession({ ...transport, login: async () => ({ ...identity, roles: ["DRIVER" as const] }) });
  const { ride } = await setup(t, undefined, owner); const preserved: boolean[] = [];
  const off = owner.subscribe(() => { preserved.push(ride.observeSession()); }); t.after(off);
  await assert.rejects(ride.login("driver", "password")); assert.deepEqual(preserved, [true, false]);
});
test("external logout during delayed login cannot revive intent", async t => {
  const wait = deferred<typeof identity>(); const owner = new WebSession({ ...transport, login: () => wait.promise });
  const { ride } = await setup(t, undefined, owner); const login = ride.login("x", "y"), rejected = assert.rejects(login);
  owner.external("logout"); wait.resolve(identity); await rejected; assert.equal(ride.snapshot().intent, null);
});
test("failure of an older login cannot clear a newly selected intent", async t => {
  const wait = deferred<typeof identity>(); const owner = new WebSession({ ...transport, login: () => wait.promise });
  const { ride } = await setup(t, undefined, owner); const login = ride.login("x", "y"), rejected = assert.rejects(login);
  owner.external("logout"); const estimate = rideOptionsFixture(); ride.start(quoteRequest, 8, estimate.categories[0], estimate);
  const id = ride.snapshot().intent!.id; wait.resolve(identity); await rejected; assert.equal(ride.snapshot().intent!.id, id);
});
test("registration/verification navigation retains pending login; leaving, cancellation or direct confirm cannot reuse it", async t => {
  const { ride } = await setup(t); for (const path of ["/registracia", "/overenie-emailu", "/prihlasenie"]) { ride.navigate(path); assert.ok(ride.snapshot().intent); }
  ride.navigate("/jazda/potvrdenie"); assert.equal(ride.snapshot().intent, null); await ride.calculate(); assert.equal(ride.snapshot().quote, null);
});
test("explicit quote is single flight and a lapsed quote is renewed only when the customer orders", async t => {
  const wait = deferred<ReturnType<typeof quoteFrom>>(); let calls = 0;
  const { ride, advance } = await setup(t, async () => { calls++; return wait.promise; }); await ride.login("x", "y");
  const first = ride.calculate(); await ride.calculate(); assert.equal(calls, 1); assert.equal(ride.snapshot().status, "loading");
  wait.resolve(quoteFrom(quoteFixture(), quoteOwner, quoteRequest)); await first;
  assert.equal(ride.snapshot().status, "quoted"); await ride.calculate(); assert.equal(calls, 1);
  await ride.accept(); assert.equal(ride.snapshot().status, "accepted"); const agreed = ride.snapshot().quote;
  assert.equal(await ride.orderable(), agreed); assert.equal(calls, 1);
  advance(); assert.equal(ride.snapshot().status, "accepted"); assert.equal(calls, 1);
});
for (const [name, gross, status] of [["the same", 18.45, "accepted"], ["a changed", 24.6, "quoted"]] as const) test(`thirty minutes later ${name} price is ${status}`, t => renewal(t, gross, status));
async function renewal(t: Parameters<typeof setup>[0], gross: number, status: string) {
  const tokens: (string | undefined)[] = []; let renewed = false, clock = Date.now();
  const owner = new WebSession(transport); await owner.restore();
  const ride = new PendingRide(owner, async request => {
    tokens.push(request.offerToken);
    const fixture = quoteFixture(quoteRequest, quoteOwner, clock, renewed ? gross : 18.45);
    Object.assign(fixture.route, { distanceMeters: null, durationSeconds: null, provider: "google_nationwide" });
    return quoteFrom(fixture, quoteOwner, request);
  }, () => clock);
  t.after(() => ride.clear());
  const estimate = { ...rideOptionsFixture(), offerToken: "t".repeat(43) }; ride.start(quoteRequest, 7, estimate.categories[0], estimate);
  await ride.login("x", "y"); await ride.calculate(); assert.equal(ride.snapshot().quote?.route.distanceMeters, null);
  assert.equal(ride.snapshot().intent?.route?.distanceMeters, estimate.route.distanceMeters);
  await ride.accept(); clock += 30 * 60_000; renewed = true;
  const order = await ride.orderable();
  assert.equal(ride.snapshot().status, status); assert.equal(order === null, status === "quoted");
  assert.equal(ride.snapshot().intent?.anonymous.grossTotal, 18.45);
  assert.deepEqual(tokens, [estimate.offerToken, estimate.offerToken]);
  if (status === "quoted") { await ride.accept(); assert.equal((await ride.orderable())?.breakdown.grossTotal, gross); assert.equal(tokens.length, 2); }
}
test("an outage while a lapsed quote is renewed orders nothing and can be tried again", async t => {
  let calls = 0; const { ride, advance } = await setup(t, async () => { if (++calls === 2) throw new ApiError(0, "NETWORK_UNAVAILABLE"); return quoteFrom(quoteFixture(quoteRequest, quoteOwner, Date.now() + (calls > 1 ? 301_000 : 0)), quoteOwner, quoteRequest); });
  await ride.login("x", "y"); await ride.calculate(); await ride.accept(); advance();
  assert.equal(await ride.orderable(), null); assert.equal(ride.snapshot().status, "error"); assert.equal(calls, 2);
  await ride.calculate(); assert.equal(ride.snapshot().status, "quoted"); assert.equal(calls, 3);
});
for (const change of ["account", "navigation", "route"] as const) test(`delayed quote cannot survive ${change} change`, async t => {
  const wait = deferred<ReturnType<typeof quoteFrom>>(); let signal!: AbortSignal;
  const { ride, owner } = await setup(t, async (_r, _a, _c, s) => { signal = s; return wait.promise; }); await ride.login("x", "y");
  const pending = ride.calculate(); if (change === "account") owner.external("changed"); else if (change === "navigation") ride.navigate("/ucet"); else ride.clear();
  assert.equal(signal.aborted, true); wait.resolve(quoteFrom(quoteFixture(), quoteOwner, quoteRequest)); await pending; assert.equal(ride.snapshot().intent, null);
});
test("uncertain quote error is never automatically retried", async t => {
  let calls = 0; const { ride } = await setup(t, async () => { calls++; throw new ApiError(0, "NETWORK_UNAVAILABLE"); });
  await ride.login("x", "y"); await ride.calculate(); assert.equal(ride.snapshot().status, "error"); assert.equal(calls, 1);
  await ride.accept(); assert.equal(ride.snapshot().status, "error"); assert.equal(calls, 1);
});
test("recovered own quote restores the A to B route and requires fresh acceptance before payment", async t => {
  const route = {...quoteRequest, dropoff: { latitude: 48.3, longitude: 17.3 }};
  const quote = quoteFrom(quoteFixture(route),quoteOwner);
  const requests: typeof route[] = [];
  const { ride, advance } = await setup(t, async request => {
    requests.push({...request});
    return quoteFrom(quoteFixture(route,quoteOwner,Date.now() + 301_000),quoteOwner);
  });
  assert.equal(ride.restoreQuote(quote,7),false);
  await ride.login("x","y");
  assert.equal(ride.restoreQuote(quote,7),"restored");
  assert.equal(ride.snapshot().intent?.revision,8);
  assert.equal("stops" in (ride.snapshot().intent?.request ?? {}),false);
  assert.equal(ride.snapshot().status,"quoted");
  assert.equal(requests.length,0);
  advance();
  assert.equal(await ride.orderable(),null);
  assert.equal(requests.length,0);
  await ride.accept();
  assert.deepEqual(requests,[route]);
  assert.equal(ride.snapshot().status,"accepted");
});
test("a backwards wall clock cannot extend the quote", async t => {
  let calls = 0;
  const { ride, rewind } = await setup(t, async () => { calls++; return quoteFrom(quoteFixture(quoteRequest, quoteOwner, Date.now() - (calls > 1 ? 600_000 : 0)), quoteOwner, quoteRequest); });
  await ride.login("x", "y"); await ride.calculate(); await ride.accept(); rewind();
  assert.equal((await ride.orderable())?.quoteId, quoteFixture().quoteId); assert.equal(calls, 2);
});

test("anonymous focus and same-account rotation keep intent, without a new quote", async t => {
  const rotating = deferred<typeof identity>(); let requests = 0;
  const owner = new WebSession({ ...transport, refresh: () => rotating.promise });
  const { ride, advance } = await setup(t, async () => { requests++; return quoteFrom(quoteFixture(), quoteOwner, quoteRequest); }, owner);
  const intentId = ride.snapshot().intent!.id;
  await owner.restore(); assert.equal(ride.snapshot().intent!.id, intentId);
  await ride.login("x", "y"); await ride.calculate(); await ride.accept();
  const binding = owner.snapshot().generation;
  const refresh = owner.refresh(); advance(); rotating.resolve(identity); await refresh;
  assert.equal(owner.snapshot().generation, binding);
  assert.equal(ride.snapshot().status, "accepted");
  assert.equal(ride.snapshot().intent!.id, intentId); assert.equal(requests, 1);
});
