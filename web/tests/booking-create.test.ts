import { test } from "node:test";
import assert from "node:assert/strict";
import { BookingCreation } from "../src/features/booking/create-booking.ts";
import { BookingRecovery, RECOVERY_KEY, RETENTION_MS } from "../src/features/booking/recovery.ts";
import { WebSession } from "../src/lib/api/session.ts";
import { ApiError } from "../src/lib/api/client.ts";
import { bookingFrom, type BookingItem, bookingApi } from "../src/lib/api/bookings.ts";
import { quoteFrom } from "../src/lib/api/quotes.ts";
import { customerApi } from "../src/lib/api/customer-profile.ts";
import { bookingFixture, bookingCustomer } from "./fixtures/booking.ts";
import { quoteFixture, quoteOwner, quoteRequest } from "./fixtures/quote.ts";
const identity = { accountId: quoteOwner, email: "fixture@example.test", roles: ["CUSTOMER" as const] };
const transport = { restore: async () => identity, login: async () => identity, logout: async () => {}, refresh: async () => identity, get: async () => ({}) };
const profile = { customerId: bookingCustomer, accountId: quoteOwner, firstName: "Fixture", lastName: "Customer", phoneNumber: "+421900123456", preferredLanguage: "sk" as const, createdAt: new Date().toISOString(), updatedAt: new Date().toISOString() };
const quote = () => quoteFrom(quoteFixture(),quoteOwner,quoteRequest);
function deferred<T>() { let resolve!: (v: T) => void; const promise = new Promise<T>(r => { resolve = r; }); return { promise,resolve }; }
class Memory { value: string | null = null; getItem() { return this.value; } setItem(_key: string,value: string) { this.value = value; } }
function item(): BookingItem { const b = bookingFrom(bookingFixture()); return { bookingId: b.bookingId, quoteId: b.quoteId, status: b.status, createdAt: b.createdAt, paymentMethod: "CASH", vehicleCategory: b.price.vehicleCategory, currency: "EUR", grossTotal: b.price.grossTotal }; }
async function setup(t: { after: (f: () => void) => void }, overrides: Partial<typeof bookingApi> = {}, profiles: typeof customerApi = { ...customerApi, get: async () => profile }, memory = new Memory()) {
  const owner = new WebSession(transport), journal = new BookingRecovery(()=>memory); let posts = 0;
  const api = { ...bookingApi, create: async () => { posts++; return bookingFrom(bookingFixture()); }, list: async () => ({ items: [item()], nextCursor: null }), detail: async () => bookingFrom(bookingFixture()), ...overrides };
  const flow = new BookingCreation(owner,journal,api,profiles); const off = flow.connect(); t.after(off); await owner.restore();
  return { owner,journal,flow,memory,api,posts:()=>posts };
}
test("CASH create stores stable metadata before POST, is single flight and only confirms fresh GET", async t => {
  const wait = deferred<ReturnType<typeof bookingFrom>>(); let calls = 0;
  const s = await setup(t,{ create: async (_quote,key) => { calls++; assert.equal(JSON.parse(s.memory.value!).records[0].idempotencyKey,key); return wait.promise; } });
  const first = s.flow.create(quote(),()=>true); await s.flow.create(quote(),()=>true);
  while (!calls) await new Promise(r=>setImmediate(r)); wait.resolve(bookingFrom(bookingFixture())); await first;
  assert.equal(calls,1); assert.equal(s.flow.snapshot().status,"confirmed");
  assert.doesNotMatch(s.memory.value!,/latitude|longitude|Fixture Customer|phoneNumber|grossTotal|18\.45|token/);
});
test("lost acknowledgement is recovered by quoteId discovery and GET, never a second POST", async t => {
  let posts = 0; const s = await setup(t,{ create: async () => { posts++; throw new ApiError(503,"LOST_AFTER_COMMIT"); } });
  await s.flow.create(quote(),()=>true); assert.equal(posts,1); assert.equal(s.flow.snapshot().status,"confirmed");
});
test("reload of uncertain create keeps the original key and does not mutate automatically", async t => {
  let posts = 0; const s = await setup(t,{ create: async () => { posts++; throw new ApiError(0,"NETWORK"); }, list: async () => ({ items: [], nextCursor: null }) });
  await s.flow.create(quote(),()=>true); assert.equal(s.flow.snapshot().status,"uncertain"); const key = s.flow.snapshot().record!.idempotencyKey;
  const restored = new BookingCreation(s.owner,s.journal,{ ...s.api, list: async () => ({ items: [item()], nextCursor: null }) }); const off = restored.connect(); t.after(off);
  assert.equal(restored.snapshot().status,"recovery"); assert.equal(posts,1); assert.equal(restored.snapshot().record!.idempotencyKey,key);
  await restored.recover(); assert.equal(restored.snapshot().status,"confirmed"); assert.equal(posts,1);
});
test("explicit replay keeps key/payload, ignores historical receipt status and GETs current status", async t => {
  let fail = true; const keys: string[] = [];
  const s = await setup(t,{ create: async (_q,key) => { keys.push(key); if(fail) throw new ApiError(0,"NETWORK"); return bookingFrom(bookingFixture()); },
    list: async () => ({ items: [], nextCursor: null }), detail: async () => bookingFrom({ ...bookingFixture(), status: "CANCELLED" }) });
  await s.flow.create(quote(),()=>true); fail = false; await s.flow.replay();
  assert.equal(keys.length,2); assert.equal(keys[0],keys[1]); assert.equal(s.flow.snapshot().booking!.status,"CANCELLED");
});
test("discovery respects bounded ACTIVE/HISTORY pagination and never treats no match as absence", async t => {
  let pages = 0; const scopes: string[] = [];
  const s = await setup(t,{ create: async () => { throw new ApiError(503,"UNAVAILABLE"); }, list: async (_o,scope) => { scopes.push(scope); pages++; return { items: [item()].map(i=>({ ...i,quoteId: crypto.randomUUID() })), nextCursor: "a".repeat(38)+pages }; } });
  await s.flow.create(quote(),()=>true); assert.equal(pages,6); assert.deepEqual(scopes,["ACTIVE","ACTIVE","ACTIVE","HISTORY","HISTORY","HISTORY"]); assert.equal(s.flow.snapshot().status,"uncertain");
});
test("known id with failed first GET is uncertain and later uses only GET detail", async t => {
  let fail = true, lists = 0; const s = await setup(t,{ list: async () => { lists++; return { items: [],nextCursor:null }; }, detail: async () => { if(fail) throw new ApiError(503,"DB"); return bookingFrom(bookingFixture()); } });
  await s.flow.create(quote(),()=>true); assert.equal(s.flow.snapshot().status,"uncertain"); assert.ok(s.flow.snapshot().record!.bookingId);
  fail = false; await s.flow.recover(); assert.equal(s.flow.snapshot().status,"confirmed"); assert.equal(lists,0); assert.equal(s.posts(),1);
});
test("foreign/mismatched booking data never becomes confirmed", async t => {
  const s = await setup(t,{ detail: async () => bookingFrom({ ...bookingFixture(), customerId: crypto.randomUUID() }) });
  await s.flow.create(quote(),()=>true); assert.equal(s.flow.snapshot().status,"uncertain"); assert.equal(s.flow.snapshot().booking,null);
});
test("missing profile, unaccepted and expired quotes never allocate a key or POST", async t => {
  const s = await setup(t,{}, { ...customerApi,get: async () => null });
  await s.flow.create(quote(),()=>false); assert.equal(s.posts(),0); assert.equal(s.memory.value,null);
  await s.flow.create(quoteFrom(quoteFixture(quoteRequest,quoteOwner,Date.now()-400000),quoteOwner,quoteRequest),()=>true); assert.equal(s.memory.value,null);
  await s.flow.create(quote(),()=>true); assert.equal(s.flow.snapshot().status,"profile"); assert.equal(s.posts(),0); assert.equal(s.memory.value,null);
});
test("storage write failure blocks POST before any mutation", async t => {
  const memory = new Memory(); memory.setItem = () => { throw new Error("quota"); };
  const s = await setup(t,{},undefined,memory); await s.flow.create(quote(),()=>true); assert.equal(s.posts(),0); assert.equal(s.flow.snapshot().status,"blocked");
});
test("logout discards private RAM and delayed response; metadata is inert and restored only to its owner", async t => {
  const wait = deferred<ReturnType<typeof bookingFrom>>(); let sent = false;
  const s = await setup(t,{ create: async () => { sent = true; return wait.promise; } }); const first = s.flow.create(quote(),()=>true);
  while (!sent) await new Promise(r=>setImmediate(r)); const key = s.flow.snapshot().record!.idempotencyKey;
  s.owner.external("logout"); wait.resolve(bookingFrom(bookingFixture())); await first; assert.equal(s.flow.snapshot().record,null); assert.equal(s.flow.snapshot().booking,null);
  await s.owner.login("one","password"); assert.equal(s.flow.snapshot().record!.idempotencyKey,key); assert.equal(s.flow.snapshot().status,"recovery");
});
test("bounded recovery schema isolates accounts, purges expired identifiers and blocks corrupt records", () => {
  const memory = new Memory(); let now = Date.now(); const journal = new BookingRecovery(()=>memory,()=>now);
  const r = { accountId: quoteOwner, customerId: bookingCustomer, quoteId: quoteFixture().quoteId, idempotencyKey: crypto.randomUUID(), paymentMethod: "CASH" as const, createdAt: new Date(now).toISOString(), state: "pending" as const, digest: "a".repeat(64) };
  journal.save(r); assert.equal(journal.load(crypto.randomUUID()),null); assert.equal(journal.load(quoteOwner)!.state,"pending");
  assert.throws(()=>journal.save({ ...r,idempotencyKey:crypto.randomUUID() })); now += RETENTION_MS+1;
  assert.equal(journal.load(quoteOwner)!.state,"expired"); assert.doesNotMatch(memory.value!,new RegExp(r.quoteId));
  assert.throws(()=>journal.save(r)); memory.setItem(RECOVERY_KEY,'{"version":1,"records":[{"phoneNumber":"forbidden"}]}'); assert.throws(()=>journal.load(quoteOwner)); assert.equal(memory.value,'{"version":1,"blocked":true}');
});
test("an account switch cannot inherit another customer's recovery or delayed receipt",async t=>{
  let who = identity; const owner = new WebSession({...transport,restore:async()=>who}); const memory = new Memory(), journal = new BookingRecovery(()=>memory);
  const wait = deferred<ReturnType<typeof bookingFrom>>(); let sent=false;
  const api = {...bookingApi,create:async()=>{sent=true;return wait.promise;}};
  const flow = new BookingCreation(owner,journal,api,{...customerApi,get:async()=>profile}); const off=flow.connect();t.after(off);await owner.restore();
  const first=flow.create(quote(),()=>true);while(!sent)await new Promise(r=>setImmediate(r));
  who={...identity,accountId:"99999999-9999-4999-8999-999999999999"};owner.external("changed");await owner.restore();wait.resolve(bookingFrom(bookingFixture()));await first;
  assert.equal(flow.snapshot().record,null);assert.equal(flow.snapshot().booking,null);assert.equal(journal.load(who.accountId),null);assert.ok(journal.load(quoteOwner));
});
test("four account slots remain bounded without evicting unresolved keys",()=>{
  const memory=new Memory(), journal=new BookingRecovery(()=>memory);
  for(let i=0;i<4;i++)journal.save({accountId:crypto.randomUUID(),customerId:bookingCustomer,quoteId:quoteFixture().quoteId,idempotencyKey:crypto.randomUUID(),paymentMethod:"CASH",createdAt:new Date().toISOString(),state:"pending",digest:"a".repeat(64)});
  assert.throws(()=>journal.save({accountId:crypto.randomUUID(),customerId:bookingCustomer,quoteId:quoteFixture().quoteId,idempotencyKey:crypto.randomUUID(),paymentMethod:"CASH",createdAt:new Date().toISOString(),state:"pending",digest:"a".repeat(64)}));assert.equal(JSON.parse(memory.value!).records.length,4);
});
