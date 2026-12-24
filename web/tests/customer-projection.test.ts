import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { CustomerProjection } from "../src/features/booking/customer-projection.ts";
import { bookingCustomer, bookingFixture } from "./fixtures/booking.ts";

const cursor = "A".repeat(66), next = "B".repeat(66);
const booking = bookingFixture();
const payment = { bookingId:booking.bookingId, paymentId:"77777777-7777-4777-8777-777777777777", mode:"GOPAY",environment:"SANDBOX",status:"AUTHORIZED",
  amount:booking.price.grossTotal, currency:"EUR", createdAt:booking.createdAt, authorizedAt:booking.createdAt, settledAt:null };
const intent = JSON.parse(readFileSync(new URL("../../contracts/fixtures/rest/payment-intent.json", import.meta.url), "utf8"));
const value = { bookings:[{booking, payment, assignment:null}], paymentIntents:[intent], paymentRecovery:[] };
const snapshot = {value, watermark:cursor, historyAction:"INVALIDATE_ALL"};
const envelope = JSON.parse(readFileSync(new URL("../../contracts/fixtures/realtime/v1-booking-changed.json", import.meta.url), "utf8"));
const now = () => Date.parse(envelope.occurredAt);
function frame(revision = 4, id = envelope.eventId, token = next) {
  return {event:"booking.changed", cursor:token, data:JSON.stringify({...envelope, cursor:token, aggregateRevision:revision, eventId:id})};
}
const proof = {aggregateRevision:4, value:{active:value, aggregateType:"BOOKING", aggregateId:envelope.aggregateId,
  present:false, historyAction:"INVALIDATE_ALL"}};

test("active-v2 retains the open intent and invalidates paginated history independently of history size", async () => {
  const view = new CustomerProjection(bookingCustomer);
  await view.bootstrap(async () => snapshot);
  assert.deepEqual(view.snapshot()?.active.paymentIntents.map(p => p.intentId), [intent.intentId]);
  let reads = 0;
  await view.apply(frame(), async (id, token) => {
    reads++;
    assert.equal(id, envelope.eventId);
    assert.equal(token, next);
    return proof;
  }, now);
  const applied = view.snapshot();
  assert.equal(applied?.cursor, next);
  assert.equal(applied?.historyGeneration, 2);
  await view.apply(frame(), async () => { throw Error("duplicate must not read"); }, now);
  assert.equal(view.snapshot(), applied);
  await assert.rejects(view.apply(frame(6, booking.bookingId), async () => { throw Error("gap must resync"); }, now), /RESYNC_REQUIRED/);
  assert.equal(reads, 1);
  assert.equal(view.snapshot(), applied);
});

test("REST evidence, including equal-valued reads, fences pending snapshot and proof publication", async () => {
  const view = new CustomerProjection(bookingCustomer);
  await view.bootstrap(async () => snapshot);
  const before = view.snapshot();
  const gate = Promise.withResolvers<unknown>();
  const bootstrap = view.bootstrap(() => gate.promise);
  view.observeRest();
  gate.resolve({...snapshot, value:{...value, bookings:[]}});
  await assert.rejects(bootstrap, /RESYNC_REQUIRED/);
  await assert.rejects(view.apply(frame(), async () => { view.observeRest(); return proof; }, now), /RESYNC_REQUIRED/);
  assert.equal(view.snapshot(), before);
});

test("invalid identity, partial collection, proof mismatch or a control frame cannot advance a cursor", async () => {
  const view = new CustomerProjection(bookingCustomer);
  await assert.rejects(new CustomerProjection(booking.bookingId).bootstrap(async () => snapshot), /RESYNC_REQUIRED/);
  await assert.rejects(view.bootstrap(async () => ({...snapshot, value:{bookings:[], paymentRecovery:[]}})), /RESYNC_REQUIRED/);
  await view.bootstrap(async () => snapshot);
  for (const invalid of [{...proof, aggregateRevision:3}, {...proof, value:{...proof.value, aggregateId:booking.bookingId}}])
    await assert.rejects(view.apply(frame(), async () => invalid, now), /RESYNC_REQUIRED/);
  await assert.rejects(view.apply({event:"resync-required", cursor:null, data:"{}"}, async () => proof, now), /RESYNC_REQUIRED/);
  assert.equal(view.snapshot()?.cursor, cursor);
});
test("capacity recovery keeps the last valid checkpoint through a rejected and delayed bootstrap", async () => {
  const view = new CustomerProjection(bookingCustomer);
  await view.bootstrap(async () => snapshot);
  const eventId = (i: number) => "10000000-0000-4000-8000-" + i.toString(16).padStart(12, "0");
  for (let i = 0; i < 512; i++) {
    await view.apply(frame(i + 1, eventId(i)), async () => ({...proof, aggregateRevision:i+1}), now);
  }
  const last = view.snapshot();
  await assert.rejects(view.apply(frame(513,eventId(512)), async () => proof, now), /RESYNC_REQUIRED/);
  await assert.rejects(view.bootstrap(async () => { throw Error("snapshot busy"); }), /snapshot busy/);
  const gate = Promise.withResolvers<unknown>();
  const pending = view.bootstrap(() => gate.promise);
  assert.equal(view.snapshot(), last);
  gate.resolve({...snapshot, watermark:"C".repeat(66)});
  await pending;
  await view.apply(frame(513,eventId(512)), async () => ({...proof, aggregateRevision:513}), now);
  assert.equal(view.snapshot()?.cursor, next);
});
