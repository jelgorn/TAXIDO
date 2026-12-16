import { test } from "node:test";
import assert from "node:assert/strict";
import { ApiError } from "../src/lib/api/client.ts";
import { categories, requestRideOptions, rideOptionsFrom, rideOptionsMessage, rideOptionsRequest, type RideOptions } from "../src/lib/api/ride-options.ts";
import { RideEstimates } from "../src/features/route/ride-options.ts";
import { rideOptionsFixture } from "./fixtures/ride-options.ts";

const request = { pickup: { latitude: 48.1, longitude: 17.1 }, dropoff: { latitude: 48.2, longitude: 17.2 } };
const json = (value: unknown, status = 200) => new Response(JSON.stringify(value), { status, headers: { "Content-Type": "application/json" } });
const deferred = <T>() => { let resolve!: (value: T) => void; const promise = new Promise<T>(r => { resolve = r; }); return { promise, resolve }; };

test("public contract validates four distinct categories, EUR, unknown and reserved availability, and strips extra server data", () => {
  const fixture = rideOptionsFixture();
  assert.deepEqual(rideOptionsFrom({ ...fixture, driverId: "private" }), fixture);
  assert.deepEqual(fixture.categories.map(option => option.category), categories);
  fixture.categories[0] = { category: "ECONOMY", grossTotal: null, currency: null, availability: "UNPRICED" };
  assert.deepEqual(rideOptionsFrom(fixture), fixture);
});
test("malformed, incomplete or fabricated positive guarantees never become an estimate", () => {
  for (const change of [
    { acceptanceGuaranteed: true }, { categories: [] }, { calculatedAt: "invalid" }, { expiresAt: "invalid" },
    { expiresAt: new Date(Date.now() + 121_000).toISOString() }, { route: { distanceMeters: 0, durationSeconds: 1 } },
    { categories: Array(4).fill(rideOptionsFixture().categories[0]) },
    ...[{ currency: "USD" }, { grossTotal: 1.234 }, { grossTotal: -1 }, { availability: "REQUESTABLE" }, { availability: ["AVAILABILITY_UNKNOWN"] }, { grossTotal: null }, { availability: "UNPRICED" }]
      .map(option => ({ categories: rideOptionsFixture().categories.map((item, i) => i ? item : { ...item, ...option }) })),
  ]) assert.throws(() => rideOptionsFrom({ ...rideOptionsFixture(), ...change }), ApiError);
});
test("price validity accepts 90/120 seconds and a shorter tariff deadline without extending it", async t => {
  for (const ttl of [2000, 90_000, 120_000]) {
    const result = rideOptionsFixture(1000); result.expiresAt = new Date(1000 + ttl).toISOString();
    assert.deepEqual(rideOptionsFrom(result), result);
    let now = 1000, calls = 0;
    const store = new RideEstimates(async () => { calls++; return result; }, () => now); t.after(() => store.invalidate(""));
    await store.load("route", request); store.select("route", "ECONOMY");
    now += ttl - 1; assert.ok(store.selected("route")); now++;
    assert.equal(store.selected("route"), null); assert.equal(store.snapshot().status, "expired"); assert.equal(calls, 1);
  }
});
test("only validated coordinates and at most eight consecutive-distinct stops leave the adapter", () => {
  const stops = Array.from({ length: 8 }, (_, i) => ({ latitude: 48.11 + i / 1000, longitude: 17.1 }));
  // Use normalized seven-decimal numbers as the route draft does.
  stops.forEach(p => { p.latitude = Number(p.latitude.toFixed(7)); });
  assert.deepEqual(rideOptionsRequest({ ...request, stops, ...{ tariffId: "ignored", price: 1 } }), { ...request, stops });
  for (const value of [NaN, Infinity, 91, -91, 48.12345678]) assert.throws(() => rideOptionsRequest({ ...request, pickup: { latitude: value, longitude: 17 } }), ApiError);
  assert.throws(() => rideOptionsRequest({ ...request, pickup: { latitude: 48, longitude: 181 } }), ApiError);
  assert.throws(() => rideOptionsRequest({ ...request, stops: [...stops, request.dropoff] }), ApiError);
  assert.throws(() => rideOptionsRequest({ ...request, stops: [request.pickup] }), ApiError);
  assert.throws(() => rideOptionsRequest({ ...request, dropoff: request.pickup }), ApiError);
  assert.deepEqual(rideOptionsRequest({ pickup: { latitude: 0, longitude: 0 }, dropoff: { latitude: 0, longitude: 1 } }).stops, []);
});
test("public transport omits credentials and redirects, has exact headers and body, and never enters auth refresh", async () => {
  let calls = 0;
  const fetcher: typeof fetch = async (path, init) => {
    calls++; assert.equal(path, "/api/v1/public/ride-options");
    assert.equal(init?.credentials, "omit"); assert.equal(init?.redirect, "error"); assert.equal(init?.cache, "no-store");
    assert.deepEqual(init?.headers, { Accept: "application/json", "Content-Type": "application/json" });
    assert.deepEqual(JSON.parse(String(init?.body)), { ...request, stops: [] });
    return json({ code: "UNAUTHENTICATED" }, 401);
  };
  await assert.rejects(requestRideOptions(request, new AbortController().signal, fetcher), (error: unknown) => error instanceof ApiError && error.status === 401);
  assert.equal(calls, 1);
});
test("success is decoded; all public error statuses and network failures fail once without fallback or retry", async () => {
  assert.deepEqual(await requestRideOptions(request, new AbortController().signal, async () => json(rideOptionsFixture(1000))), rideOptionsFixture(1000));
  for (const status of [400, 405, 413, 415, 422, 429, 503]) {
    let calls = 0;
    await assert.rejects(requestRideOptions(request, new AbortController().signal, async () => { calls++; return json({ code: status === 503 ? "PUBLIC_ESTIMATES_DISABLED" : "UNAVAILABLE" }, status); }), (error: unknown) => {
      assert.ok(error instanceof ApiError); assert.equal(error.status, status); assert.ok(rideOptionsMessage(error)); return true;
    });
    assert.equal(calls, 1);
  }
  await assert.rejects(requestRideOptions(request, new AbortController().signal, async () => { throw Error("private network details"); }), (error: unknown) => error instanceof ApiError && error.code === "NETWORK_UNAVAILABLE");
  let calls = 0;
  await assert.rejects(requestRideOptions({ ...request, pickup: { latitude: NaN, longitude: 0 } }, new AbortController().signal, async () => { calls++; return json({}); }));
  assert.equal(calls, 0);
});
test("selection is explicit, priced, fresh and invalidated by expiry or a new calculation", async t => {
  let now = 1000; const fixture = rideOptionsFixture(now);
  fixture.categories[0] = { category: "ECONOMY", grossTotal: null, currency: null, availability: "UNPRICED" };
  const store = new RideEstimates(async () => fixture, () => now); t.after(() => store.invalidate(""));
  await store.load("route", request); assert.equal(store.selected("route"), null);
  store.select("route", "ECONOMY"); assert.equal(store.selected("route"), null);
  store.select("route", "BUSINESS"); assert.equal(store.selected("route")?.category, "BUSINESS");
  assert.equal(store.selected("other-route"), null);
  await store.load("route", request); assert.equal(store.selected("route"), null);
  store.select("route", "XX7"); now += 90_000;
  assert.equal(store.selected("route"), null); assert.equal(store.snapshot().status, "expired"); assert.equal(store.snapshot().result, null);
});
test("late responses cannot overwrite edits, session changes, navigation or newer request generations even if fetch ignores abort", async t => {
  for (const scope of ["edited-revision", "stops-revision", "account-change", "session-change", "navigation"]) {
    const task = deferred<RideOptions>(); let signal!: AbortSignal;
    const store = new RideEstimates(async (_, s) => { signal = s; return task.promise; }, () => 1000); t.after(() => store.invalidate(""));
    const pending = store.load("old-route", request); store.invalidate(scope); assert.equal(signal.aborted, true);
    task.resolve(rideOptionsFixture(1000)); await pending; assert.equal(store.snapshot().status, "idle"); assert.equal(store.selected(scope), null);
  }
  const old = deferred<RideOptions>(); let count = 0;
  const store = new RideEstimates(async () => ++count === 1 ? old.promise : rideOptionsFixture(1000), () => 1000); t.after(() => store.invalidate(""));
  const pending = store.load("same-route", request); await store.load("same-route", request); store.select("same-route", "FIRST_CLASS");
  old.resolve(rideOptionsFixture(1000)); await pending; assert.equal(store.selected("same-route")?.category, "FIRST_CLASS");
});
test("already expired responses and failed requests never retain previous prices or selection", async t => {
  const store = new RideEstimates(async () => rideOptionsFixture(1000), () => 91_000); t.after(() => store.invalidate(""));
  await store.load("route", request); assert.equal(store.snapshot().status, "expired"); assert.equal(store.snapshot().result, null);
  let unavailable = false;
  const failed = new RideEstimates(async () => { if (unavailable) throw new ApiError(503, "PUBLIC_ESTIMATES_DISABLED"); return rideOptionsFixture(1000); }, () => 1000);
  t.after(() => failed.invalidate(""));
  await failed.load("route", request); failed.select("route", "ECONOMY"); assert.ok(failed.selected("route"));
  unavailable = true; await failed.load("route", request);
  assert.equal(failed.snapshot().status, "error"); assert.equal(failed.snapshot().result, null); assert.equal(failed.selected("route"), null);
  assert.match(rideOptionsMessage(failed.snapshot().error), /vypnutý/);
});

test("confirmed pickup, VIA and dropoff keep order and discard client metrics", () => {
  const stops = [{ latitude: 48.15, longitude: 17.15 }, { latitude: 48.18, longitude: 17.18 }];
  const input = { ...request, stops, distanceMeters: 10, grossTotal: 1 };
  assert.deepEqual(rideOptionsRequest(input), { ...request, stops });
  for (const invalid of [[request.pickup], [request.dropoff], [...stops, stops[1]],
    [{ latitude: 91, longitude: 17 }], [{ latitude: 48.12345678, longitude: 17 }],
    Array.from({ length: 9 }, (_, i) => ({ latitude: 48, longitude: i }))])
    assert.throws(() => rideOptionsRequest({ ...request, stops: invalid }), ApiError);
});
