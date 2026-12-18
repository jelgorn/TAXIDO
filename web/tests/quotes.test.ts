import { test } from "node:test";
import assert from "node:assert/strict";
import { quoteFrom, requestQuote } from "../src/lib/api/quotes.ts";
import { spring } from "../src/lib/api/client.ts";
import { categories } from "../src/lib/api/ride-options.ts";
import { quoteFixture, quoteOwner, quoteRequest } from "./fixtures/quote.ts";

test("only a Places ID may resolve to a different operational point", () => {
  const place = { name: null, formattedAddress: null, placeId: "fixture-object", source: "PLACES" };
  const gps = { name: null, formattedAddress: null, placeId: null, source: "GPS" };
  const request = { ...quoteRequest, labels: [place, gps] };
  const fixture = quoteFixture(request);
  const operationalRequest = { ...fixture.route.request, pickup: { latitude: 48.1007, longitude: 17.1 } };
  const response = { ...fixture, placesPositions: [0], route: { ...fixture.route, operationalRequest } };
  assert.deepEqual(quoteFrom(response, quoteOwner, request).route.operationalRequest, operationalRequest);
  assert.throws(() => quoteFrom(response, quoteOwner, { ...request, labels: [{ ...place, placeId: null }, gps] }));
  assert.throws(() => quoteFrom({ ...response, route: { ...response.route, operationalRequest: {
    ...operationalRequest, dropoff: { latitude: 48.2007, longitude: 17.2 },
  } } }, quoteOwner, request));
});
for (const vehicleCategory of categories) test(`quote validates actual ${vehicleCategory} response and projects only verified fields`, () => {
  const request = { ...quoteRequest, vehicleCategory }, fixture = quoteFixture(request);
  const result = quoteFrom(fixture, quoteOwner, request);
  assert.equal(result.tariff.vehicleCategory, vehicleCategory); assert.equal(result.breakdown.grossTotal, 18.45);
  assert.equal(result.route.provider, fixture.route.provider); assert.equal("perKmNet" in result.tariff, false);
});
const invalid = {
  id: (q: ReturnType<typeof quoteFixture>) => { q.quoteId = "invalid"; },
  owner: (q: ReturnType<typeof quoteFixture>) => { q.ownerAccountId = q.quoteId; },
  category: (q: ReturnType<typeof quoteFixture>) => { q.tariff.vehicleCategory = "XX7"; },
  route: (q: ReturnType<typeof quoteFixture>) => { q.route.request.dropoff.latitude = 49; },
  stop: (q: ReturnType<typeof quoteFixture>) => { q.route.request.stops = [{ latitude: 48.15, longitude: 17.15 }]; },
  metric: (q: ReturnType<typeof quoteFixture>) => { q.route.distanceMeters = Infinity; },
  currency: (q: ReturnType<typeof quoteFixture>) => { q.currency = "USD"; },
  price: (q: ReturnType<typeof quoteFixture>) => { q.breakdown.grossTotal = 0; },
  precision: (q: ReturnType<typeof quoteFixture>) => { q.breakdown.grossTotal = 18.451; },
  vat: (q: ReturnType<typeof quoteFixture>) => { q.breakdown.vatTotal = 99; },
  time: (q: ReturnType<typeof quoteFixture>) => { q.createdAt = "invalid"; },
  expiry: (q: ReturnType<typeof quoteFixture>) => { q.expiresAt = q.createdAt; },
  inactive: (q: ReturnType<typeof quoteFixture>) => { q.tariff.status = "DRAFT"; },
};
for (const [name, change] of Object.entries(invalid)) test(`quote rejects ${name} mismatch`, () => {
  const q = structuredClone(quoteFixture()); change(q); assert.throws(() => quoteFrom(q, quoteOwner, quoteRequest));
});

test("quote geometry belongs to the same validated server quote and rejects malformed Google geometry", () => {
  const fixture = quoteFixture();
  const quote = { ...fixture, route: { ...fixture.route, provider: "google_test", encodedPolyline: "_pqdH_zjgB_pR_pR" } };
  assert.equal(quoteFrom(quote, quoteOwner, quoteRequest).route.encodedPolyline, quote.route.encodedPolyline);
  for (const encodedPolyline of ["", "~", null]) assert.throws(() => quoteFrom({ ...quote, route: { ...quote.route, encodedPolyline } }, quoteOwner, quoteRequest));
});
test("owned Google quote recovery keeps the fare and attribution without route results", () => {
  const fixture = quoteFixture();
  const route = { ...fixture.route, provider: "google_test", distanceMeters: null, durationSeconds: null, encodedPolyline: null };
  const recovered = quoteFrom({ ...fixture, route }, quoteOwner);
  assert.equal(recovered.breakdown.grossTotal, fixture.breakdown.grossTotal);
  assert.equal(recovered.route.provider, "google_test");
  assert.equal(recovered.route.distanceMeters, null);
  assert.equal(recovered.route.encodedPolyline, undefined);
  assert.throws(() => quoteFrom({ ...fixture, route }, quoteOwner, quoteRequest));
  assert.throws(() => quoteFrom({ ...fixture, route: { ...route, durationSeconds: 100 } }, quoteOwner));
});

test("quote preserves ordered stops and does not alias request data", () => {
  const request = { ...quoteRequest, stops: [{ latitude: 48.15, longitude: 17.15 }] };
  const q = quoteFixture(request); const result = quoteFrom(q, quoteOwner, request);
  q.route.request.stops[0].latitude = 0; assert.equal(result.route.request.stops![0].latitude, 48.15);
});
test("quote adapter uses owned POST once, strips internal input and rechecks ownership after JSON decoding", async () => {
  const original = spring.ownedMutation; let calls = 0, current = true;
  spring.ownedMutation = async (path, body, expected, method, account, stillCurrent) => {
    calls++; assert.equal(path, "/api/v1/quotes"); assert.equal(method, "POST"); assert.equal(expected, 201); assert.equal(account, quoteOwner);
    assert.deepEqual(body, quoteRequest); assert.equal(stillCurrent(), true);
    return { json: async () => { current = false; return quoteFixture(); } } as Response;
  };
  try {
    await assert.rejects(requestQuote({ ...quoteRequest, ...{ grossTotal: 0, ownerAccountId: "forbidden" } }, quoteOwner, () => current, new AbortController().signal), { code: "SESSION_CHANGED" });
    assert.equal(calls, 1);
  } finally { spring.ownedMutation = original; }
});
