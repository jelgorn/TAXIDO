import { test } from "node:test";
import assert from "node:assert/strict";
import { BookingCreation } from "../src/features/booking/create-booking.ts";
import { BookingRecovery, RECOVERY_KEY, RETENTION_MS } from "../src/features/booking/recovery.ts";
import { WebSession } from "../src/lib/api/session.ts";
import { ApiError } from "../src/lib/api/client.ts";
import { bookingFrom, type BookingItem, bookingApi } from "../src/lib/api/bookings.ts";
import { quoteFrom } from "../src/lib/api/quotes.ts";
import { intentApi, intentFrom } from "../src/lib/api/payment-intents.ts";
import { customerApi } from "../src/lib/api/customer-profile.ts";
import { bookingFixture, bookingCustomer } from "./fixtures/booking.ts";
import { quoteFixture, quoteOwner, quoteRequest } from "./fixtures/quote.ts";
const identity = { accountId: quoteOwner, email: "fixture@example.test", roles: ["CUSTOMER" as const] };
const transport = { restore: async () => identity, login: async () => identity, logout: async () => {}, refresh: async () => identity, get: async () => ({}) };
const profile = { customerId: bookingCustomer, accountId: quoteOwner, firstName: "Fixture", lastName: "Customer", phoneNumber: "+421900123456", preferredLanguage: "sk" as const, createdAt: new Date().toISOString(), updatedAt: new Date().toISOString() };
function retained(journal: BookingRecovery) { const r=journal.load(quoteOwner);assert.ok(r && r.state!=="expired");return r; }
const quote = () => quoteFrom(quoteFixture(),quoteOwner,quoteRequest);
function deferred<T>() { let resolve!: (v: T) => void; const promise = new Promise<T>(r => { resolve = r; }); return { promise,resolve }; }
class Memory { value: string | null = null; getItem() { return this.value; } setItem(_key: string,value: string) { this.value = value; } }
function item(): BookingItem { const b = bookingFrom(bookingFixture()); return { bookingId: b.bookingId, quoteId: b.quoteId, status: b.status, createdAt: b.createdAt, paymentMethod: "CASH", vehicleCategory: b.price.vehicleCategory, currency: "EUR", grossTotal: b.price.grossTotal }; }
function intent(id: string, status = "BOOKING_CREATED") {
  const q = quote(); return intentFrom({ intentId:id, quoteId:q.quoteId, method:"CARD", mode:"GOPAY", environment:"SANDBOX", gwUrl:null,
    amount:q.breakdown.grossTotal, currency:"EUR", status, createdAt:q.createdAt, expiresAt:q.expiresAt, authorizedAt:q.createdAt,
    bookingId:status === "BOOKING_CREATED" ? bookingFixture().bookingId : null, revision:2 }, id,q.quoteId);
}
async function setup(t: { after: (f: () => void) => void }, overrides: Partial<typeof intentApi> = {}, profiles: typeof customerApi = { ...customerApi, get: async () => profile }, memory = new Memory(), bookingOverrides: Partial<typeof bookingApi> = {}) {
  const owner = new WebSession(transport), journal = new BookingRecovery(()=>memory); let posts = 0;
  const api = { ...bookingApi, create: async () => { throw Error("new CARD must use PaymentIntent"); }, list: async () => ({ items: [item()], nextCursor: null }), detail: async () => bookingFrom({...bookingFixture(),paymentMethod:"CARD"}), ...bookingOverrides };
  const intents = {...intentApi, create: async (id:string) => { posts++; return intent(id); }, read: async (_owner: WebSession,id:string) => intent(id), ...overrides};
  const flow = new BookingCreation(owner,journal,api,profiles,Date.now,intents); const off = flow.connect(); t.after(off); await owner.restore();
  return { owner,journal,flow,memory,api,intents,posts:()=>posts };
}

test("CARD intent stores stable metadata before POST, is single flight and only confirms fresh GET", async t => {
  const wait = deferred<ReturnType<typeof intent>>(); let calls = 0;
  const s = await setup(t,{ create: async (id,_quote,key) => { calls++; assert.equal(JSON.parse(s.memory.value!).records[0].idempotencyKey,key); assert.equal(JSON.parse(s.memory.value!).records[0].intentId,id); return wait.promise; } });
  const first = s.flow.create(quote(),()=>true); await s.flow.create(quote(),()=>true);
  while (!calls) await new Promise(r=>setImmediate(r)); wait.resolve(intent(s.flow.snapshot().record!.intentId!)); await first;
  assert.equal(calls,1); assert.equal(s.flow.snapshot().status,"confirmed");
  assert.doesNotMatch(s.memory.value!,/latitude|longitude|Fixture Customer|phoneNumber|grossTotal|18\.45|token/);
});
test("lost acknowledgement is recovered by intent GET, never a second POST", async t => {
  let posts = 0; const s = await setup(t,{ create: async () => { posts++; throw new ApiError(503,"LOST_AFTER_COMMIT"); } });
  await s.flow.create(quote(),()=>true); assert.equal(posts,1); assert.equal(s.flow.snapshot().status,"confirmed");
});
test("reload of uncertain create keeps the original key and does not mutate automatically", async t => {
  let posts = 0; const s = await setup(t,{ create: async () => { posts++; throw new ApiError(0,"NETWORK"); }, read: async () => {throw new ApiError(0,"NETWORK");} });
  await s.flow.create(quote(),()=>true); assert.equal(s.flow.snapshot().status,"uncertain"); const key = s.flow.snapshot().record!.idempotencyKey;
  const restored = new BookingCreation(s.owner,s.journal,s.api,undefined,Date.now,{...s.intents,read:async(_owner,id)=>intent(id)}); const off = restored.connect(); t.after(off);
  assert.equal(restored.snapshot().status,"recovery"); assert.equal(posts,1); assert.equal(restored.snapshot().record!.idempotencyKey,key);
  await restored.recover(); assert.equal(restored.snapshot().status,"confirmed"); assert.equal(posts,1);
});
test("explicit replay keeps key/payload, ignores historical receipt status and GETs current status", async t => {
  let fail = true; const keys: string[] = [];
  const s = await setup(t,{ create: async (id,_q,key) => { keys.push(key); if(fail) throw new ApiError(0,"NETWORK"); return intent(id); },
    read: async () => {throw new ApiError(0,"NETWORK");} },undefined,undefined,{ detail: async () => bookingFrom({ ...bookingFixture(), paymentMethod:"CARD",status: "CANCELLED" }) });
  await s.flow.create(quote(),()=>true); fail = false; await s.flow.replay();
  assert.equal(keys.length,2); assert.equal(keys[0],keys[1]); assert.equal(s.flow.snapshot().booking!.status,"CANCELLED");
});
test("historical CASH discovery keeps bounded ACTIVE/HISTORY pages and never treats no match as absence", async t => {
  let pages = 0; const scopes: string[] = []; const memory=new Memory(), journal=new BookingRecovery(()=>memory);
  journal.save({accountId:quoteOwner,customerId:bookingCustomer,quoteId:quote().quoteId,idempotencyKey:crypto.randomUUID(),paymentMethod:"CASH",createdAt:new Date().toISOString(),state:"pending",digest:"a".repeat(64)});
  const s = await setup(t,{},undefined,memory,{list:async(_o,scope)=>{scopes.push(scope);pages++;return {items:[item()].map(i=>({...i,quoteId:crypto.randomUUID()})),nextCursor:"a".repeat(38)+pages};}});
  await s.flow.recover(); assert.equal(pages,6); assert.deepEqual(scopes,["ACTIVE","ACTIVE","ACTIVE","HISTORY","HISTORY","HISTORY"]); assert.equal(s.flow.snapshot().status,"uncertain"); assert.equal(s.posts(),0);
});

test("known intent with failed first Booking GET stays uncertain and later uses only GET", async t => {
  let fail=true; const s=await setup(t,{},undefined,undefined,{detail:async()=>{if(fail)throw new ApiError(503,"DB");return bookingFrom({...bookingFixture(),paymentMethod:"CARD"});}});
  await s.flow.create(quote(),()=>true);assert.equal(s.flow.snapshot().status,"uncertain");assert.ok(retained(s.journal).bookingId);
  fail=false;await s.flow.recover();assert.equal(s.flow.snapshot().status,"confirmed");assert.equal(s.posts(),1);
});

test("foreign/mismatched booking data never becomes confirmed", async t => {
  const s=await setup(t,{},undefined,undefined,{detail:async()=>bookingFrom({...bookingFixture(),paymentMethod:"CARD",customerId:crypto.randomUUID()})});
  await s.flow.create(quote(),()=>true);assert.equal(s.flow.snapshot().status,"uncertain");assert.equal(s.flow.snapshot().booking,null);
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
  const wait = deferred<ReturnType<typeof intent>>(); let sent = false;
  const s = await setup(t,{ create: async () => { sent = true; return wait.promise; } }); const first = s.flow.create(quote(),()=>true);
  while (!sent) await new Promise(r=>setImmediate(r)); const key = s.flow.snapshot().record!.idempotencyKey;
  s.owner.external("logout"); wait.resolve(intent(retained(s.journal).intentId!)); await first; assert.equal(s.flow.snapshot().record,null); assert.equal(s.flow.snapshot().booking,null);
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
  const wait = deferred<ReturnType<typeof intent>>(); let sent=false;
  const intents = {...intentApi,create:async()=>{sent=true;return wait.promise;}};
  const flow = new BookingCreation(owner,journal,bookingApi,{...customerApi,get:async()=>profile},Date.now,intents); const off=flow.connect();t.after(off);await owner.restore();
  const first=flow.create(quote(),()=>true);while(!sent)await new Promise(r=>setImmediate(r));
  who={...identity,accountId:"99999999-9999-4999-8999-999999999999"};owner.external("changed");await owner.restore();wait.resolve(intent(retained(journal).intentId!));await first;
  assert.equal(flow.snapshot().record,null);assert.equal(flow.snapshot().booking,null);assert.equal(journal.load(who.accountId),null);assert.ok(journal.load(quoteOwner));
});
test("four account slots remain bounded without evicting unresolved keys",()=>{
  const memory=new Memory(), journal=new BookingRecovery(()=>memory);
  for(let i=0;i<4;i++)journal.save({accountId:crypto.randomUUID(),customerId:bookingCustomer,quoteId:quoteFixture().quoteId,idempotencyKey:crypto.randomUUID(),paymentMethod:"CASH",createdAt:new Date().toISOString(),state:"pending",digest:"a".repeat(64)});
  assert.throws(()=>journal.save({accountId:crypto.randomUUID(),customerId:bookingCustomer,quoteId:quoteFixture().quoteId,idempotencyKey:crypto.randomUUID(),paymentMethod:"CASH",createdAt:new Date().toISOString(),state:"pending",digest:"a".repeat(64)}));assert.equal(JSON.parse(memory.value!).records.length,4);
});

test("quote expiry while profile GET refreshes the session prevents a journal entry and financial POST", async t => {
  const started = deferred<void>(), rotated = deferred<typeof identity>();
  let reads = 0, posts = 0, now = Date.now();
  const owner = new WebSession({ ...transport,
    get: async () => { if (++reads === 1) throw new ApiError(401, "EXPIRED"); return profile; },
    refresh: () => { started.resolve(); return rotated.promise; },
  });
  const memory = new Memory(), journal = new BookingRecovery(() => memory);
  const flow = new BookingCreation(owner, journal, bookingApi, customerApi, () => now, {
    ...intentApi, create: async () => { posts++; throw new Error("expired quote was sent"); },
  });
  t.after(flow.connect()); await owner.restore();
  const price = quote(), pending = flow.create(price, () => true);
  await started.promise; now = Date.parse(price.expiresAt); rotated.resolve(identity);
  await pending;
  assert.equal(reads, 2); assert.equal(posts, 0); assert.equal(memory.value, null);
  assert.match(flow.snapshot().message, /platná/);
});
