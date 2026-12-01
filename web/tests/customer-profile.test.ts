import { test } from "node:test";
import assert from "node:assert/strict";
import { ApiError, SpringClient, spring } from "../src/lib/api/client.ts";
import { WebSession } from "../src/lib/api/session.ts";
import { CustomerProfileStore, customerApi, profileChanges, profileFrom, profileInput } from "../src/lib/api/customer-profile.ts";
import type { CustomerProfile } from "../src/lib/api/contracts.ts";
const accountId = "11111111-1111-4111-8111-111111111111";
const identity = { accountId, email: "one@example.test", roles: ["CUSTOMER" as const] };
const profile: CustomerProfile = { accountId, customerId: "22222222-2222-4222-8222-222222222222", firstName: "Ľubomír", lastName: "Novák", phoneNumber: "+421900123456", preferredLanguage: "sk", createdAt: "2026-11-01T12:00:00.123456Z", updatedAt: "2026-11-01T12:00:00.123456Z" };
const transport = () => ({ restore: async () => identity, login: async () => identity, logout: async () => {}, refresh: async () => identity, get: async (): Promise<unknown> => profile });
function deferred<T>() { let resolve!: (v: T) => void; const promise = new Promise<T>((r) => { resolve = r; }); return { promise, resolve }; }
const tick = () => new Promise<void>((r) => setImmediate(r));
async function fixture(api: Partial<typeof customerApi> = {}, owner = new WebSession(transport())) {
  await owner.restore();
  const store = new CustomerProfileStore(owner, { get: async () => profile, save: async () => profile, ...api });
  const disconnect = store.connect(); await tick(); return { owner, store, disconnect };
}
test("strict DTO projects only verified fields and rejects malformed/mismatched data", () => {
  assert.deepEqual(profileFrom({ ...profile, secret: "discard" }, accountId), profile);
  for (const [key, value] of Object.entries({ customerId: "invalid", accountId: "33333333-3333-4333-8333-333333333333", firstName: " ", lastName: "a\nb", phoneNumber: "0900123456", preferredLanguage: "de", createdAt: "2026-02-30T12:00:00Z", updatedAt: "2026-01-01" }))
    assert.throws(() => profileFrom({ ...profile, [key]: value }, accountId), ApiError);
  for (const key of Object.keys(profile)) { const value = { ...profile } as Record<string, unknown>; delete value[key]; assert.throws(() => profileFrom(value, accountId), ApiError); }
  for (const value of [null, [], {}, "profile"]) assert.throws(() => profileFrom(value, accountId), ApiError);
});
test("input validates names, E.164, language, strips like Spring and excludes arbitrary fields", () => {
  const input = profileInput({ ...profile, firstName: "  Ľubomír  ", phoneNumber: " +421900123456 " });
  assert.equal(input.firstName, profile.firstName); assert.equal(input.phoneNumber, profile.phoneNumber);
  assert.deepEqual(Object.keys(input).sort(), ["firstName", "lastName", "phoneNumber", "preferredLanguage"]);
  for (const [key, value] of [["firstName", ""], ["lastName", "a".repeat(101)], ["firstName", "x\u0000"], ["phoneNumber", "+01234567"], ["phoneNumber", "+123456"], ["phoneNumber", "+" + "1".repeat(16)], ["preferredLanguage", "fr"]])
    assert.throws(() => profileInput({ ...profile, [key!]: value }), ApiError);
  assert.deepEqual(profileChanges(profile, input), {});
  assert.deepEqual(profileChanges(profile, { ...input, phoneNumber: "+421900999999" }), { phoneNumber: "+421900999999" });
});
test("only genuine CUSTOMER_NOT_FOUND 404 means missing, including GET recovery after refresh", async () => {
  let reads = 0;
  const owner = new WebSession({ ...transport(), get: async () => { if (++reads === 1) throw new ApiError(401, "EXPIRED"); throw new ApiError(404, "CUSTOMER_NOT_FOUND"); } });
  await owner.restore();
  assert.equal(await customerApi.get(owner, accountId, new AbortController().signal), null);
  assert.equal(owner.snapshot().status, "authenticated"); assert.equal(reads, 2);
  const other = new WebSession({ ...transport(), get: async () => { throw new ApiError(404, "PROXY_NOT_FOUND"); } });
  await other.restore(); await assert.rejects(customerApi.get(other, accountId, new AbortController().signal), ApiError);
});
test("missing profile requires complete draft and explicit save; no unchanged PATCH", async () => {
  const writes: unknown[] = [];
  const { store, disconnect } = await fixture({ get: async () => null, save: async (body, create) => { writes.push({ body, create }); return profile; } });
  assert.equal(store.snapshot().status, "missing"); await store.save(); assert.equal(store.snapshot().status, "invalid"); assert.equal(writes.length, 0);
  store.edit("firstName", profile.firstName); store.edit("lastName", profile.lastName); store.edit("phoneNumber", profile.phoneNumber);
  await store.save(); assert.equal(store.snapshot().status, "saved"); assert.equal(writes.length, 1);
  await store.save(); assert.equal(writes.length, 1);
  store.edit("phoneNumber", "+421900999999"); await store.save();
  assert.deepEqual(writes[1], { body: { phoneNumber: "+421900999999" }, create: false }); disconnect();
});
test("duplicate submits share one write and wait for server confirmation", async () => {
  const pending = deferred<CustomerProfile>(); let writes = 0;
  const { store, disconnect } = await fixture({ save: async () => { writes++; return pending.promise; } });
  store.edit("firstName", "Ján"); const saving = store.save(); await store.save();
  assert.equal(writes, 1); assert.equal(store.snapshot().status, "saving");
  pending.resolve({ ...profile, firstName: "Ján" }); await saving; assert.equal(store.snapshot().status, "saved"); disconnect();
});
test("logout erases draft and discards old GET and PATCH", async () => {
  for (const mutation of [false, true]) {
    const pending = deferred<CustomerProfile>();
    const { store, owner, disconnect } = await fixture(mutation ? { save: () => pending.promise } : {});
    store.edit("firstName", "Private A");
    const operation = mutation ? store.save() : Promise.resolve();
    owner.external("logout"); assert.equal(store.snapshot().draft.firstName, "");
    pending.resolve(profile); await operation; assert.equal(store.snapshot().draft.firstName, ""); disconnect();
  }
  const pending = deferred<CustomerProfile | null>();
  const owner = new WebSession(transport()); await owner.restore();
  const store = new CustomerProfileStore(owner, { get: () => pending.promise, save: async () => profile });
  const disconnect = store.connect(); owner.external("logout"); pending.resolve(profile); await tick();
  assert.equal(store.snapshot().profile, null); disconnect();
});
test("account switch while PATCH is pending binds the new draft to B", async () => {
  const pending = deferred<CustomerProfile>();
  let active = identity;
  const owner = new WebSession({ ...transport(), restore: async () => active, login: async () => active });
  const { store, disconnect } = await fixture({ get: async () => ({ ...profile, accountId: active.accountId, firstName: active.accountId === accountId ? "Account A" : "Account B" }), save: () => pending.promise }, owner);
  store.edit("firstName", "Private A"); const saving = store.save();
  await owner.logout(); active = { ...identity, accountId: profile.customerId, email: "two@example.test" }; await owner.login("two", "password"); await tick();
  assert.equal(store.snapshot().draft.firstName, "Account B"); pending.resolve({ ...profile, firstName: "Private A" }); await saving;
  assert.equal(store.snapshot().draft.firstName, "Account B"); disconnect();
});
test("safe GET recovery cannot retry a private request as a different account", async () => {
  let reads = 0;
  const owner = new WebSession({ ...transport(), get: async () => { reads++; throw new ApiError(401, "EXPIRED"); }, refresh: async () => ({ ...identity, accountId: profile.customerId }) });
  await owner.restore(); await assert.rejects(owner.get("/api/v1/customers/me")); assert.equal(reads, 1);
});
test("same-account refresh lets the pending profile GET finish once", async () => {
  const old = deferred<typeof profile>(); let reads = 0, oldSignal: AbortSignal | undefined;
  const { store, owner, disconnect } = await fixture({ get: async (_owner, _id, signal) => { reads++; oldSignal = signal; return old.promise; } });
  await owner.refresh(); assert.equal(oldSignal?.aborted, false); assert.equal(reads, 1);
  old.resolve(profile); await tick(); assert.equal(store.snapshot().draft.firstName, profile.firstName);
  disconnect();
});
test("transient verification failure hides profile operations and preserves its dirty draft for the same account", async () => {
  let unavailable = false, writes = 0;
  const owner = new WebSession({ ...transport(), restore: async () => {
    if (unavailable) throw new ApiError(503, "UNAVAILABLE");
    return { ...identity };
  } });
  const { store, disconnect } = await fixture({ save: async () => { writes++; return profile; } }, owner);
  store.edit("firstName", "Draft"); unavailable = true; await owner.restore();
  assert.equal(owner.snapshot().identity, null);
  store.edit("firstName", "Unverified edit"); await store.save(); assert.equal(writes, 0);
  unavailable = false; await owner.restore(); assert.equal(store.snapshot().draft.firstName, "Draft");
  await store.save(); assert.equal(writes, 1); disconnect();
});
test("uncertain mutation is never replayed; safe GET confirms or exposes current server state", async () => {
  for (const outcome of ["committed", "unchanged", "offline"] as const) {
    let reads = 0, writes = 0;
    const { store, disconnect } = await fixture({
      get: async () => { if (++reads === 1) return profile; if (outcome === "offline") throw new ApiError(0, "NETWORK_UNAVAILABLE"); return { ...profile, firstName: outcome === "committed" ? "Ján" : profile.firstName }; },
      save: async () => { writes++; throw new ApiError(503, "LOST_RESPONSE"); },
    });
    store.edit("firstName", "Ján"); await store.save();
    assert.equal(writes, 1); assert.equal(reads, 2); assert.equal(store.snapshot().status, outcome === "committed" ? "saved" : outcome === "offline" ? "uncertain" : "ready");
    if (outcome === "offline") { await store.save(); assert.equal(writes, 1); } disconnect();
  }
});
test("unauthenticated/DRIVER cannot load profile; outage and CSRF have distinct states", async () => {
  for (const status of [0, 401, 403, 500]) {
    const { store, disconnect } = await fixture({ get: async () => { throw new ApiError(status, "DENIED"); } });
    assert.equal(store.snapshot().status, status === 403 ? "forbidden" : "error"); assert.equal(store.snapshot().profile, null); disconnect();
  }
  const owner = new WebSession({ ...transport(), restore: async () => ({ ...identity, roles: [] }) }); let reads = 0;
  const { store, disconnect } = await fixture({ get: async () => { reads++; return profile; } }, owner);
  assert.equal(reads, 0); assert.equal(store.snapshot().status, "forbidden"); disconnect();
});
test("owned mutations check account before send, after CSRF and after result; support 200/201 and PATCH", async () => {
  for (const status of [200, 201]) {
    let current = true; let writes = 0;
    const client = new SpringClient({ cookie: () => "X=csrf", fetch: async (input, init) => {
      if (String(input).endsWith("/csrf")) return Response.json({ headerName: "X-XSRF-TOKEN", cookieName: "X" });
      if (init?.method) { writes++; assert.equal(init.credentials, "same-origin"); assert.equal(init.cache, "no-store"); assert.equal((init.headers as Record<string, string>)["X-XSRF-TOKEN"], "csrf"); return Response.json(profile, { status }); }
      return Response.json(identity);
    } });
    const result = await client.ownedMutation("/api/v1/customers/me", profileInput(profile), [200, 201], status === 201 ? "POST" : "PATCH", accountId, () => current, new AbortController().signal);
    assert.equal(result.status, status); current = false;
    await assert.rejects(client.ownedMutation("/api/v1/customers/me", {}, 200, "PATCH", accountId, () => current, new AbortController().signal)); assert.equal(writes, 1);
  }
  for (const changeAt of ["identity", "csrf", "result"]) {
    let current = true, writes = 0;
    const client = new SpringClient({ cookie: () => "X=csrf", fetch: async (input, init) => {
      if (String(input).endsWith("/csrf")) { if (changeAt === "csrf") current = false; return Response.json({ headerName: "X-XSRF-TOKEN", cookieName: "X" }); }
      if (init?.method) { writes++; current = false; return Response.json(profile); }
      return Response.json({ ...identity, accountId: changeAt === "identity" ? profile.customerId : accountId });
    } });
    await assert.rejects(client.ownedMutation("/api/v1/customers/me", {}, 200, "PATCH", accountId, () => current, new AbortController().signal), ApiError);
    assert.equal(writes, changeAt === "result" ? 1 : 0);
  }
});
test("profile adapter rejects account invalidation while the response body is still arriving", async (t) => {
  let current = true;
  let stream!: ReadableStreamDefaultController<Uint8Array>;
  const response = new Response(new ReadableStream<Uint8Array>({ start(controller) { stream = controller; } }));
  t.mock.method(spring, "ownedMutation", async () => response);
  const saving = customerApi.save(profileInput(profile), true, accountId, () => current, new AbortController().signal);
  await tick(); current = false;
  const rejected = assert.rejects(saving, (error: unknown) => error instanceof ApiError && error.code === "SESSION_CHANGED");
  stream.enqueue(new TextEncoder().encode(JSON.stringify(profile))); stream.close(); await rejected;
});
