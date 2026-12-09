import { test } from "node:test";
import assert from "node:assert/strict";
import { coordinatePoint, emptyRoute, manualPoint, routeReady, routeReducer, type RouteDraft, type RouteField } from "../src/features/route/draft.ts";
import { configuredMap } from "../src/features/route/map-config.ts";
import { devicePoint, gpsMessage } from "../src/features/route/geolocation.ts";
import { placeLocation } from "../src/features/route/places.ts";
function select(draft: RouteDraft, field: RouteField, latitude: number, longitude: number) {
  return routeReducer(draft, { type: "select", field, point: { latitude, longitude }, source: "manual", revision: draft.revision });
}
test("text and manual inputs are unverified until explicit selection; coordinates include 0,0", () => {
  let draft = routeReducer(emptyRoute(), { type: "text", field: "pickup", value: "Hodžovo námestie" });
  draft = routeReducer(draft, { type: "text", field: "dest", value: "Eurovea" });
  assert.equal(routeReady(draft), false); assert.equal(draft.pickup.coordinates, null);
  draft = select(draft, "pickup", 0, 0); draft = select(draft, "dest", 0, 1);
  assert.equal(routeReady(draft), true); assert.equal(draft.pickup.source, "manual");
  assert.equal(draft.pickup.text, "Poloha zo súradníc"); // A coordinate selection is not a verified postal address.
  assert.deepEqual(draft.pickup.coordinates, { latitude: 0, longitude: 0 });
  draft = routeReducer(draft, { type: "manual", field: "pickup", axis: "latitude", value: "48.1" });
  assert.equal(draft.pickup.coordinates, null); assert.equal(routeReady(draft), false);
});
test("coordinate ranges, finiteness, precision and backend numeric equality", () => {
  for (const [lat, lng] of [[90, 180], [-90, -180], [0, 0]]) assert.ok(coordinatePoint(lat!, lng!));
  for (const [lat, lng] of [[90.00000001, 0], [0, -180.1], [NaN, 0], [0, Infinity]]) assert.equal(coordinatePoint(lat!, lng!), null);
  assert.deepEqual(coordinatePoint(48.123456789, 17.123456789), { latitude: 48.1234568, longitude: 17.1234568 });
  for (const value of ["", " ", "NaN", "1e1", "48,1", "48.12345678", "90.0000001", "0x10"])
    assert.equal(manualPoint({ latitude: value, longitude: "0" }), null);
  assert.deepEqual(manualPoint({ latitude: "48.1000", longitude: "17.000" }), { latitude: 48.1, longitude: 17 });
  let draft = select(emptyRoute(), "pickup", -0, 0); draft = select(draft, "dest", 0, -0); assert.equal(routeReady(draft), false);
  draft = select(draft, "pickup", 48.123456781, 17); draft = select(draft, "dest", 48.123456782, 17); assert.equal(routeReady(draft), false);
});
test("swap carries full point identity/source and invalidates quote; editing erases verified coordinates", () => {
  let draft = select(emptyRoute(), "pickup", 48.1, 17.1); draft = select(draft, "dest", 48.2, 17.2);
  const pickup = draft.pickup, dest = draft.dest;
  draft = routeReducer({ ...draft, quoteId: "future-reference" }, { type: "swap" });
  assert.deepEqual(draft.pickup, dest); assert.deepEqual(draft.dest, pickup); assert.equal(draft.quoteId, null);
  draft = routeReducer(draft, { type: "text", field: "dest", value: "Changed" });
  assert.equal(draft.dest.coordinates, null); assert.equal(draft.dest.source, null); assert.deepEqual(draft.dest.input, { latitude: "", longitude: "" });
});
test("selection revision rejects late Places/GPS results after edits, swap, double selection and logout/reset", () => {
  for (const action of [{ type: "text", field: "pickup", value: "new" }, { type: "swap" }, { type: "reset" }, { type: "cancel-search" }] as const) {
    const original = select(emptyRoute(), "pickup", 48, 17);
    const changed = routeReducer(original, action);
    assert.equal(routeReducer(changed, { type: "select", field: "pickup", point: { latitude: 49, longitude: 18 }, source: "places", revision: original.revision }), changed);
  }
  const draft = select(emptyRoute(), "pickup", 48, 17);
  assert.equal(routeReducer(draft, { type: "select", field: "pickup", point: { latitude: 49, longitude: 18 }, source: "gps", revision: 0 }), draft);
});
test("Google config is explicitly enabled and complete, rejecting demo IDs or server fields", () => {
  assert.equal(configuredMap({ enabled: false }), null);
  const config = { enabled: true, provider: "google", browserApiKey: "synthetic-browser-key-for-tests", mapId: "1234567890abcdef", language: "sk", region: "SK" };
  assert.deepEqual(configuredMap({ ...config, serverKey: "discarded" }), config);
  for (const value of [null, {}, { ...config, enabled: "true" }, { ...config, mapId: "DEMO_MAP_ID" }, { ...config, browserApiKey: "" }, { ...config, language: "en" }, { ...config, provider: "other" }]) assert.throws(() => configuredMap(value));
});
test("GPS rejects inaccurate, invalid or missing readings and has distinct permission/timeout feedback", () => {
  assert.deepEqual(devicePoint({ latitude: 0, longitude: 0, accuracy: 10 }), { latitude: 0, longitude: 0 });
  for (const accuracy of [-1, NaN, Infinity, 101]) assert.equal(devicePoint({ latitude: 48, longitude: 17, accuracy }), null);
  assert.equal(devicePoint({ latitude: 91, longitude: 0, accuracy: 5 }), null);
  assert.notEqual(gpsMessage(1), gpsMessage(3)); assert.notEqual(gpsMessage(2), gpsMessage(3));
});
test("Places keeps the prediction session, fetches display name/address/id/location and rejects invalid details", async () => {
  for (const failure of ["none", "missing", "invalid", "denied", "address", "id"]) {
    const fields: unknown[] = [];
    const prediction = { toPlace: () => ({ async fetchFields(options: unknown) {
      fields.push(options); if (failure === "denied") throw Error("denied");
      return { place: { id: failure === "id" ? "" : "opaque-id", formattedAddress: failure === "address" ? "" : "Hodžovo námestie, Bratislava",
        location: failure === "missing" ? null : { lat: () => failure === "invalid" ? NaN : 48.123456789, lng: () => 17 } } };
    } }) } as unknown as google.maps.places.PlacePrediction;
    if (failure === "none") assert.deepEqual(await placeLocation(prediction), { point: { latitude: 48.1234568, longitude: 17 }, name: undefined, address: "Hodžovo námestie, Bratislava", placeId: "opaque-id" });
    else await assert.rejects(placeLocation(prediction));
    assert.deepEqual(fields, [{ fields: ["id", "displayName", "formattedAddress", "location"] }]);
  }
});

test("Places is a search preview until a route point is selected independently",()=>{
 let draft=select(emptyRoute(),"dest",49,18);
 draft=routeReducer(draft,{type:"select",field:"pickup",source:"places",point:{latitude:48,longitude:17},
  revision:draft.revision,address:"Vyhľadaná adresa",placeId:"test-place"});
 assert.equal(routeReady(draft),false);
 draft=routeReducer(draft,{type:"select",field:"pickup",source:"map",point:{latitude:48.2,longitude:17.2},revision:draft.revision});
 assert.equal(routeReady(draft),true);
 assert.equal(draft.pickup.placeId,undefined);
});

test("verified address and Place ID survive swap and disappear on text edit", () => {
  let draft = emptyRoute();
  draft = routeReducer(draft, { type: "select", field: "pickup", source: "places", point: { latitude: 48.1, longitude: 17.1 }, revision: 0,
    address: "Hodžovo námestie, Bratislava", placeId: "verified-id" });
  assert.equal(draft.pickup.text, "Hodžovo námestie, Bratislava"); assert.equal(draft.pickup.placeId, "verified-id");
  draft = routeReducer(draft, { type: "swap" }); assert.equal(draft.dest.placeId, "verified-id");
  draft = routeReducer(draft, { type: "text", field: "dest", value: "Edited address" });
  assert.equal(draft.dest.placeId, undefined); assert.equal(draft.dest.coordinates, null); assert.equal(draft.quoteId, null);
});

test("map point context, target change, clear and stale callbacks use the same revision guard",()=>{
 let d=emptyRoute();
 d=routeReducer(d,{type:"select",field:"pickup",source:"map",point:{latitude:48.1,longitude:17.1},revision:d.revision});
 assert.equal(d.pickup.text,"Bod vybraný na mape");assert.equal(d.pickup.source,"map");
 const old=d.revision;d=routeReducer(d,{type:"map-target",field:"dest"});assert.equal(d.mapTarget,"dest");
 assert.equal(routeReducer(d,{type:"select",field:"pickup",source:"map",point:{latitude:49,longitude:18},revision:old}),d);
 d=routeReducer(d,{type:"select",field:"dest",source:"map",point:{latitude:48.1,longitude:17.1},revision:d.revision});assert.equal(routeReady(d),false);
 d=routeReducer(d,{type:"clear",field:"pickup"});assert.equal(d.pickup.coordinates,null);assert.equal(d.pickup.text,"");
});

test("verified selection targets the same pickup/dropoff field for the next map action",()=>{
 let draft=select(emptyRoute(),"pickup",48.1,17.1);
 assert.equal(draft.mapTarget,"pickup");
 draft=select(draft,"dest",48.2,17.2);
 assert.equal(draft.mapTarget,"dest");
 const revision=draft.revision;
 assert.equal(routeReducer(draft,{type:"select",field:"pickup",source:"map",point:{latitude:49,longitude:18},revision:revision-1}),draft);
});
