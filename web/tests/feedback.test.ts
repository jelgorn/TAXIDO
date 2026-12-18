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

test("correlation survives read wrapping and unknown header values are discarded", () => {
  const id = "12345678-1234-1234-1234-123456789abc";
  const error = ApiError.fromResponse(new Response(null, {status: 429, headers: {"X-Request-ID":id}}), "LIMIT");
  assert.equal(new ReadOwnerError(error).correlationId, id);
  const rejected = ApiError.fromResponse(new Response(null, {status: 400, headers: {"X-Correlation-ID":"private address text"}}), "BAD");
  assert.equal(rejected.correlationId, undefined);
});
