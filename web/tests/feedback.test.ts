import { test } from "node:test";
import assert from "node:assert/strict";
import { ApiError, ReadOwnerError, apiMessage } from "../src/lib/api/client.ts";
import { feedback } from "../src/lib/feedback.ts";
import { gpsMessage } from "../src/features/route/geolocation.ts";

test("customer messages resolve known outcomes without leaking a technical code", () => {
  assert.equal(apiMessage(new ApiError(403, "BACKEND_INTERNAL_CODE")), feedback.forbidden.text);
  assert.equal(gpsMessage(1).placement, "field");
  assert.notEqual(gpsMessage(2).text, gpsMessage(3).text);
  assert.equal(feedback.paymentUnavailable.placement, "banner");
  assert.equal(typeof feedback.routeSwapped, "string");
  assert.equal(feedback.cancelRide.placement, "dialog");
});

test("each sign-in problem has its own message", t => {
  const text = (status: number, code: string, retryAfterMs?: number) => apiMessage(Object.assign(new ApiError(status, code), { retryAfterMs }));
  assert.match(text(401, "INVALID_CREDENTIALS"), /^Prihlásenie sa nepodarilo/);
  assert.equal(text(401, "INVALID_REFRESH"), feedback.sessionExpired.text);
  assert.equal(text(400, "INVALID_VERIFICATION"), feedback.codeRejected.text);
  assert.equal(text(400, "INVALID_RESET"), feedback.resetRejected.text);
  assert.equal(text(429, "RATE_LIMITED"), feedback.rateLimited.text);
  assert.match(text(429, "RATE_LIMITED", 20_000), /o 1 minútu\.$/);
  assert.match(text(429, "RATE_LIMITED", 61_000), /o 2 minúty\.$/);
  assert.match(text(429, "RATE_LIMITED", 900_000), /o 15 minút\.$/);
  assert.equal(text(500, "INTERNAL_ERROR"), feedback.unavailable.text);
  assert.equal(text(0, "NETWORK"), feedback.unavailable.text);
  Object.defineProperty(globalThis, "navigator", { configurable: true, value: { onLine: false } });
  t.after(() => Reflect.deleteProperty(globalThis, "navigator"));
  assert.equal(text(0, "NETWORK"), feedback.offline.text);
  assert.equal(text(503, "AUTHENTICATION_UNAVAILABLE"), feedback.unavailable.text);
});

test("correlation survives read wrapping and unknown header values are discarded", () => {
  const id = "12345678-1234-1234-1234-123456789abc";
  const error = ApiError.fromResponse(new Response(null, {status: 429, headers: {"X-Request-ID":id}}), "LIMIT");
  assert.equal(new ReadOwnerError(error).correlationId, id);
  const rejected = ApiError.fromResponse(new Response(null, {status: 400, headers: {"X-Correlation-ID":"private address text"}}), "BAD");
  assert.equal(rejected.correlationId, undefined);
});
