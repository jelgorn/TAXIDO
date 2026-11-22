import { test } from "node:test";
import assert from "node:assert/strict";
import { WebSession } from "../src/lib/api/session.ts";
import { ApiError } from "../src/lib/api/client.ts";
const identity = { accountId: "11111111-1111-4111-8111-111111111111", email: "one@example.test", roles: ["CUSTOMER" as const] };
function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((done) => { resolve = done; });
  return { promise, resolve };
}
const transport = () => ({ restore: async () => identity, login: async () => identity,
  logout: async () => {}, refresh: async () => identity, get: async () => ({}) });
test("slow restore cannot resurrect an account after logout", async () => {
  const old = deferred<typeof identity>();
  const owner = new WebSession({ ...transport(), restore: () => old.promise });
  const restoring = owner.restore();
  await owner.logout(); old.resolve(identity); await restoring;
  assert.equal(owner.snapshot().status, "anonymous");
  assert.equal(owner.snapshot().identity, null);
});
test("old login cannot overwrite an explicit account switch", async () => {
  const old = deferred<typeof identity>(); let count = 0;
  const second = { ...identity, email: "two@example.test" };
  const owner = new WebSession({ ...transport(), login: () => ++count === 1 ? old.promise : Promise.resolve(second) });
  const first = owner.login("one", "password");
  const rejected = assert.rejects(first, ApiError);
  await owner.login("two", "password"); old.resolve(identity); await rejected;
  assert.equal(owner.snapshot().identity?.email, second.email);
});
test("refresh is coordinated, bounded; revoked session loses identity", async () => {
  let rotations = 0;
  const pending = deferred<typeof identity>();
  const owner = new WebSession({ ...transport(), refresh: () => { rotations++; return pending.promise; } });
  await owner.restore();
  const a = owner.refresh(), b = owner.refresh(); pending.resolve(identity);
  await Promise.all([a, b]); assert.equal(rotations, 1);
  const revoked = new WebSession({ ...transport(), refresh: async () => { throw new ApiError(401, "REVOKED"); } });
  await revoked.refresh(); assert.equal(revoked.snapshot().status, "expired");
  assert.equal(revoked.snapshot().identity, null);
});
test("uncertain logout blocks restoration and supports explicit retry", async () => {
  let attempts = 0, reads = 0;
  const owner = new WebSession({ ...transport(), restore: async () => { reads++; return identity; }, logout: async () => { if (++attempts === 1) throw new ApiError(0, "NETWORK_UNAVAILABLE"); } });
  await owner.restore(); await assert.rejects(owner.logout()); await owner.restore();
  assert.equal(owner.snapshot().status, "unavailable"); assert.equal(reads, 1);
  await owner.logout(); assert.equal(owner.snapshot().status, "anonymous");
});
test("cross-tab invalidation removes identity and rejects delayed private GET", async () => {
  const pending = deferred<object>();
  const owner = new WebSession({ ...transport(), get: () => pending.promise });
  await owner.restore(); const read = owner.get("/api/v1/customers/me");
  const rejected = assert.rejects(read, ApiError);
  owner.external("logout"); pending.resolve({ private: true }); await rejected;
  assert.equal(owner.snapshot().identity, null);
  await owner.restore(); assert.equal(owner.snapshot().status, "anonymous");
});
test("safe read retries once after 401; outage never becomes authenticated", async () => {
  let reads = 0, refreshes = 0;
  const owner = new WebSession({ ...transport(), get: async () => { reads++; throw new ApiError(401, "EXPIRED"); }, refresh: async () => { refreshes++; return identity; } });
  await owner.restore(); await assert.rejects(owner.get("/api/v1/customers/me"));
  assert.equal(reads, 2); assert.equal(refreshes, 1);
  const down = new WebSession({ ...transport(), restore: async () => { throw new ApiError(0, "NETWORK_UNAVAILABLE"); } });
  await down.restore(); assert.equal(down.snapshot().status, "unavailable");
});
