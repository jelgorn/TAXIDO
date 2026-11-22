import { test } from "node:test";
import assert from "node:assert/strict";
import { decodePolyline, routeGeometry } from "../src/features/route/polyline.ts";
test("decodes Google's precision-5 example and rejects truncated, overflowing and invalid geography", () => {
  const encoded = "_p~iF~ps|U_ulLnnqC_mqNvxq`@";
  assert.deepEqual(decodePolyline(encoded), [{ lat: 38.5, lng: -120.2 }, { lat: 40.7, lng: -120.95 }, { lat: 43.252, lng: -126.453 }]);
  for (const value of ["", "~", "?", "??", "!!!!!!", "~~~~~~~~~~~~??", "_p~iF~ps|U_ulLnnqC_mqNvxq`", "~".repeat(100001)]) assert.throws(() => decodePolyline(value));
  assert.deepEqual(routeGeometry({ provider: "isolated_fixture", encodedPolyline: null }), { provider: "isolated_fixture" });
  assert.deepEqual(routeGeometry({}), {});
  assert.deepEqual(routeGeometry({ provider: "google_test", encodedPolyline: encoded }), { provider: "google_test", encodedPolyline: encoded });
  for (const route of [{ provider: "google_test" }, { provider: "isolated_fixture", encodedPolyline: encoded }, { provider: "google_test", encodedPolyline: "~" }]) assert.throws(() => routeGeometry(route));
});
