import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { ApiError, identityFrom } from "../src/lib/api/client.ts";
import { intentFrom } from "../src/lib/api/payment-intents.ts";

const fixture = (name: string) => JSON.parse(readFileSync(
  new URL(`../../contracts/fixtures/rest/${name}.json`, import.meta.url), "utf8"));

test("identity accepts reordered additive responses and projects only verified fields", () => {
  const baseline = fixture("identity");
  assert.deepEqual(identityFrom(baseline), baseline);
  assert.deepEqual(identityFrom(fixture("identity-additive")), baseline);
  for (const patch of [
    { accountId: undefined }, { accountId: null }, { accountId: "foreign-id" },
    { roles: "CUSTOMER" }, { roles: [] }, { roles: ["CUSTOMER", "CUSTOMER"] }, { roles: ["OPERATOR"] },
  ]) assert.throws(() => identityFrom({ ...baseline, ...patch }), { code: "INVALID_IDENTITY" });
});

test("payment intent additive metadata cannot change authority or escape into recovery", () => {
  const { providerState, checkoutResolved, ...baseline } = fixture("payment-intent");
  assert.equal(providerState, null);
  assert.equal(checkoutResolved, false);
  const parse = (value: unknown) => intentFrom(value, baseline.intentId, baseline.quoteId);
  assert.deepEqual(parse(baseline), baseline);
  assert.deepEqual(parse({ metadata: { status: "PAID" }, ...fixture("payment-intent") }), baseline);
  for (const patch of [
    { revision: undefined }, { revision: null }, { revision: 1.5 }, { revision: "2" }, { amount: "18.45" },
    { amount: -1 }, { currency: "USD" }, { status: "PAID" }, { quoteId: crypto.randomUUID() },
    { expiresAt: baseline.createdAt }, { bookingId: undefined },
  ]) assert.throws(() => parse({ ...baseline, ...patch }), ApiError);
});
