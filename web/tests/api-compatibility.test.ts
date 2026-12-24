import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { ApiError, identityFrom, readContractJson, SpringClient } from "../src/lib/api/client.ts";
import { intentFrom } from "../src/lib/api/payment-intents.ts";

const fixture = (name: string) => JSON.parse(readFileSync(
  new URL(`../../contracts/fixtures/rest/${name}.json`, import.meta.url), "utf8"));

test("REST reads reject duplicate members and tolerate escaped punctuation in values", async () => {
  const value = { metadata: { note: 'contains "a": followed by text', empty: { "": true } } };
  assert.deepEqual(await readContractJson(Response.json(value)), value);
  const body = '{"metadata":{"hint":true,"h\\u0069nt":true}}';
  const client = new SpringClient({ fetch: async () => new Response(body), cookie: () => "" });
  await assert.rejects(client.get("/api/v1/bookings"), { code: "INVALID_RESPONSE" });
});

test("identity accepts reordered additive responses and projects only verified fields", () => {
  const baseline = fixture("identity");
  assert.deepEqual(identityFrom(baseline), baseline);
  assert.deepEqual(identityFrom(fixture("identity-additive")), baseline);
  for (const patch of [
    { accountId: undefined }, { accountId: null }, { accountId: "foreign-id" },
    { roles: "CUSTOMER" }, { roles: [] }, { roles: ["CUSTOMER", "CUSTOMER"] }, { roles: ["OPERATOR"] },
  ]) assert.throws(() => identityFrom({ ...baseline, ...patch }), { code: "INVALID_IDENTITY" });
});

test("payment intent reads the documented recovery flags and ignores unrelated metadata", () => {
  const { providerState, checkoutResolved, method, ...baseline } = fixture("payment-intent");
  assert.equal(method, "CARD");
  assert.equal(providerState, null);
  assert.equal(checkoutResolved, false);
  const parse = (value: unknown) => intentFrom(value, baseline.intentId, baseline.quoteId);
  assert.deepEqual(parse(baseline), baseline);
  assert.deepEqual(parse({ metadata: { status: "PAID" }, ...fixture("payment-intent") }), {...baseline, providerState:null, checkoutResolved:false});
  for (const patch of [
    { revision: undefined }, { revision: null }, { revision: 1.5 }, { revision: "2" }, { amount: "18.45" },
    { amount: -1 }, { currency: "USD" }, { status: "PAID" }, { quoteId: crypto.randomUUID() },
    { expiresAt: baseline.createdAt }, { bookingId: undefined }, {checkoutResolved:"true"}, {checkoutResolved:true},
  ]) assert.throws(() => parse({ ...baseline, ...patch }), ApiError);
});
