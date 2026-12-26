import { test } from "node:test";
import assert from "node:assert/strict";
import { BookingCreation } from "../src/features/booking/create-booking.ts";
import { BookingRecovery, RECOVERY_KEY, RETENTION_MS } from "../src/features/booking/recovery.ts";
import { WebSession } from "../src/lib/api/session.ts";
import { ApiError, SpringClient } from "../src/lib/api/client.ts";
import { bookingFrom, bookingApi } from "../src/lib/api/bookings.ts";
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
const reached = (flow: BookingCreation, status: string) => new Promise<void>(resolve => {
  const check = () => { if (flow.snapshot().status === status) { off(); resolve(); } };
  const off = flow.subscribe(check); queueMicrotask(check);
});
const settle = () => new Promise<void>(resolve => setImmediate(resolve));
function recoveryView(t: { after: (f: () => void) => void }) {
  const browser = new EventTarget();
  const document = Object.assign(new EventTarget(), { visibilityState: "visible" });
  const stopWatching: (() => void)[] = [];
  Object.defineProperties(globalThis, {
    window: { configurable: true, value: browser },
    document: { configurable: true, value: document },
  });
  t.after(() => {
    stopWatching.forEach(stop => stop());
    Reflect.deleteProperty(globalThis,"window");
    Reflect.deleteProperty(globalThis,"document");
  });
  return {
    watch(flow: BookingCreation) { const stop = flow.watchRecovery(); stopWatching.push(stop); return stop; },
    signal() { browser.dispatchEvent(new Event("online")); browser.dispatchEvent(new Event("focus")); },
    show(visible: boolean) { document.visibilityState = visible ? "visible" : "hidden"; document.dispatchEvent(new Event("visibilitychange")); },
  };
}
class Memory { value: string | null = null; getItem() { return this.value; } setItem(_key: string,value: string) { this.value = value; } }
function intent(id: string, status = "BOOKING_CREATED") {
  const q = quote(); return intentFrom({ intentId:id, quoteId:q.quoteId, method:"CARD", mode:"GOPAY", environment:"SANDBOX", gwUrl:null,
    amount:q.breakdown.grossTotal, currency:"EUR", status, createdAt:q.createdAt, expiresAt:q.expiresAt, authorizedAt:q.createdAt,
    bookingId:status === "BOOKING_CREATED" ? bookingFixture().bookingId : null, revision:2,
    checkoutResolved:["REJECTED","EXPIRED"].includes(status) }, id,q.quoteId);
}
async function setup(t: { after: (f: () => void) => void }, overrides: Partial<typeof intentApi> = {}, profiles: typeof customerApi = { ...customerApi, get: async () => profile }, memory = new Memory(), bookingOverrides: Partial<typeof bookingApi> = {}, preflight?: () => Promise<void>) {
  const owner = new WebSession(transport), journal = new BookingRecovery(()=>memory); let posts = 0;
  const detail:typeof bookingApi.detail = (owner,id,account,current,signal,guard)=>{
    const read=()=>bookingOverrides.detail?.(owner,id,account,current,signal) ?? Promise.resolve(bookingFrom(bookingFixture()));
    return guard ? guard(read) : read();
  };
  const api = { ...bookingApi, ...bookingOverrides, detail };
  const create: typeof intentApi.create = async (id,q,key,account,current,signal,beforeSend) => {
    if (preflight) await preflight();
    if (!current()) throw new ApiError(0,"SESSION_CHANGED");
    beforeSend?.();
    if (overrides.create) return overrides.create(id,q,key,account,current,signal);
    posts++; return intent(id);
  };
  const read:typeof intentApi.read = (owner,id,q,account,current,signal,guard)=>{
    const load=()=>overrides.read?.(owner,id,q,account,current,signal) ?? Promise.resolve(intent(id));
    return guard ? guard(load) : load();
  };
  const intents = {...intentApi, ...overrides, read, create};
  const flow = new BookingCreation(owner,journal,api,profiles,Date.now,intents); const off = flow.connect(); t.after(off); await owner.restore();
  return { owner,journal,flow,memory,api,intents,posts:()=>posts };
}

test("CARD intent stores stable metadata before POST, is single flight and only confirms fresh GET", async t => {
  const wait = deferred<ReturnType<typeof intent>>(); let calls = 0;
  const s = await setup(t,{ create: async (id,_quote,key) => { calls++; assert.equal(JSON.parse(s.memory.value!).records[0].idempotencyKey,key); assert.equal(JSON.parse(s.memory.value!).records[0].intentId,id); return wait.promise; } });
  const first = s.flow.create(quote(),()=>true); await s.flow.create(quote(),()=>true);
  while (!calls) await new Promise(r=>setImmediate(r)); wait.resolve(intent(retained(s.journal).intentId!)); await first;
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
    read: async () => {throw new ApiError(0,"NETWORK");} },undefined,undefined,{ detail: async () => bookingFrom({ ...bookingFixture(), status: "CANCELLED" }) });
  await s.flow.create(quote(),()=>true); fail = false; await s.flow.replay();
  assert.equal(keys.length,2); assert.equal(keys[0],keys[1]); assert.equal(s.flow.snapshot().booking!.status,"CANCELLED");
});
test("known intent with failed first Booking GET stays uncertain and later uses only GET", async t => {
  let fail=true; const s=await setup(t,{},undefined,undefined,{detail:async()=>{if(fail)throw new ApiError(503,"DB");return bookingFrom(bookingFixture());}});
  await s.flow.create(quote(),()=>true);assert.equal(s.flow.snapshot().status,"uncertain");assert.ok(retained(s.journal).bookingId);
  fail=false;await s.flow.recover();assert.equal(s.flow.snapshot().status,"confirmed");assert.equal(s.posts(),1);
});

test("foreign/mismatched booking data never becomes confirmed", async t => {
  const s=await setup(t,{},undefined,undefined,{detail:async()=>bookingFrom({...bookingFixture(),customerId:crypto.randomUUID()})});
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
  while (!sent) await new Promise(r=>setImmediate(r)); const key = retained(s.journal).idempotencyKey;
  s.owner.external("logout"); wait.resolve(intent(retained(s.journal).intentId!)); await first; assert.equal(s.flow.snapshot().record,null); assert.equal(s.flow.snapshot().booking,null);
  await s.owner.login("one","password"); assert.equal(s.flow.snapshot().record!.idempotencyKey,key); assert.equal(s.flow.snapshot().status,"recovery");
});
test("bounded recovery schema isolates accounts, purges expired identifiers and blocks corrupt records", () => {
  const memory = new Memory(); let now = Date.now(); const journal = new BookingRecovery(()=>memory,()=>now);
  const r = { accountId: quoteOwner, customerId: bookingCustomer, quoteId: quoteFixture().quoteId, idempotencyKey: crypto.randomUUID(), intentId: crypto.randomUUID(), createdAt: new Date(now).toISOString(), state: "pending" as const, digest: "a".repeat(64) };
  journal.save(r); assert.equal(journal.load(crypto.randomUUID()),null); assert.equal(journal.load(quoteOwner)!.state,"pending");
  assert.throws(()=>journal.save({ ...r,idempotencyKey:crypto.randomUUID() })); now += RETENTION_MS+1;
  assert.equal(journal.load(quoteOwner)!.state,"expired"); assert.doesNotMatch(memory.value!,new RegExp(r.quoteId));
  assert.throws(()=>journal.save(r)); memory.setItem(RECOVERY_KEY,'{"version":1,"records":[{"phoneNumber":"forbidden"}]}'); assert.throws(()=>journal.load(quoteOwner)); assert.equal(memory.value,'{"version":1,"blocked":true}');
});
test("an account switch cannot inherit an old receipt or lose the newer account's pending key",async t=>{
  let who = identity; const owner = new WebSession({...transport,restore:async()=>who}); const memory = new Memory(), journal = new BookingRecovery(()=>memory);
  const wait = deferred<ReturnType<typeof intent>>(); let sent=false;
  const intents: typeof intentApi = {...intentApi,create:async(id,_quote,_key,account,_current,_signal,beforeSend)=>{
    beforeSend?.(); sent=true; return account === quoteOwner ? wait.promise : intent(id,"AUTHORIZED");
  }};
  const flow = new BookingCreation(owner,journal,bookingApi,{...customerApi,get:async(_owner,account)=>({...profile,accountId:account})},Date.now,intents); const off=flow.connect();t.after(off);await owner.restore();
  const first=flow.create(quote(),()=>true);while(!sent)await new Promise(r=>setImmediate(r));
  const old = retained(journal);
  who={...identity,accountId:"99999999-9999-4999-8999-999999999999"};owner.external("changed");await owner.restore();
  assert.equal(flow.snapshot().record,null); assert.equal(journal.load(who.accountId),null);
  await flow.create(quoteFrom(quoteFixture(quoteRequest,who.accountId),who.accountId,quoteRequest),()=>true);
  const newer = journal.load(who.accountId);
  assert.ok(newer && newer.state === "pending"); assert.notEqual(newer.idempotencyKey,old.idempotencyKey);
  wait.resolve(intent(old.intentId!)); await first;
  assert.deepEqual(flow.snapshot().record,newer); assert.equal(flow.snapshot().booking,null);
  assert.deepEqual(journal.load(who.accountId),newer); assert.deepEqual(journal.load(quoteOwner),old);
});

for (const failure of [new DOMException("deadline","TimeoutError"),new DOMException("cancelled","AbortError")]) {
  test(failure.name+" after the transport boundary keeps the original durable key",async t=>{
    let posts = 0, reads = 0, key: string | undefined;
    const s = await setup(t,{
      create: async (_id,_quote,original) => { posts++; key=original; throw failure; },
      read: async () => { reads++; throw new ApiError(404,"NOT_FOUND"); },
    });
    await s.flow.create(quote(),()=>true);
    await s.flow.create(quote(),()=>true);
    assert.equal(s.flow.snapshot().status,"uncertain");
    assert.equal(s.flow.snapshot().record?.idempotencyKey,key);
    assert.equal(retained(s.journal).idempotencyKey,key);
    assert.equal(posts,1); assert.equal(reads,1);
  });
}
test("four account slots remain bounded without evicting unresolved keys",()=>{
  const memory=new Memory(), journal=new BookingRecovery(()=>memory);
  for(let i=0;i<4;i++)journal.save({accountId:crypto.randomUUID(),customerId:bookingCustomer,quoteId:quoteFixture().quoteId,idempotencyKey:crypto.randomUUID(),intentId:crypto.randomUUID(),createdAt:new Date().toISOString(),state:"pending",digest:"a".repeat(64)});
  assert.throws(()=>journal.save({accountId:crypto.randomUUID(),customerId:bookingCustomer,quoteId:quoteFixture().quoteId,idempotencyKey:crypto.randomUUID(),intentId:crypto.randomUUID(),createdAt:new Date().toISOString(),state:"pending",digest:"a".repeat(64)}));assert.equal(JSON.parse(memory.value!).records.length,4);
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
  assert.match(flow.snapshot().message, /overiť znova/);
});
test("quote expiry during the final create preflight leaves checkout reusable", async t => {
  const started = deferred<void>(), release = deferred<void>();
  let accepted = true, holds = true, posts = 0, reads = 0;
  const s = await setup(t, {
    create: async id => { posts++; return intent(id); },
    read: async () => { reads++; throw new ApiError(404,"NOT_FOUND"); },
  }, undefined, undefined, undefined, async () => { if (holds) { started.resolve(); await release.promise; } });
  const first = s.flow.create(quote(), () => accepted);
  await started.promise; accepted = false; release.resolve(); await first;
  assert.equal(posts,0); assert.equal(reads,0); assert.equal(s.journal.load(quoteOwner),null);
  assert.equal(s.flow.snapshot().status,"idle");
  holds = false; accepted = true; await s.flow.create(quote(), () => accepted);
  assert.equal(posts,1); assert.equal(s.flow.snapshot().status,"confirmed");
});

test("manual payment recovery cannot bypass the Retry-After from an authoritative read", async t => {
  t.mock.timers.enable({apis:["Date"],now:Date.now()});
  let reads = 0;
  const s = await setup(t, {
    create: async id => intent(id,"AUTHORIZED"),
    read: async (_owner,id) => { if (++reads !== 1) return intent(id); const error = new ApiError(429,"RATE_LIMITED"); error.retryAfterMs = 120_000; throw error; },
  });
  await s.flow.create(quote(), () => true); await s.flow.recover();
  t.mock.timers.tick(119999); await s.flow.recover(); assert.equal(reads,1);
  t.mock.timers.tick(1); await s.flow.recover(); assert.equal(reads,2);
  assert.equal(s.flow.snapshot().status,"confirmed");
});

test("payment reads back off to a cap on rate_limit, 5xx and network errors, then reset on success", async t => {
  t.mock.timers.enable({apis:["Date","setTimeout"],now:Date.now()});
  const statuses = [429,503,0,503,503,503,200,503,200];
  let reads = 0;
  const s = await setup(t, {
    create: async id => intent(id,"AUTHORIZED"),
    read: async (_owner,id) => {
      const status = statuses[reads++];
      if (status !== 200) throw new ApiError(status,"FIXTURE_UNAVAILABLE");
      return intent(id,reads === statuses.length ? "BOOKING_CREATED" : "AUTHORIZED");
    },
  });
  const view = recoveryView(t); view.watch(s.flow);
  const completed = new Promise<void>(resolve => {
    const off = s.flow.subscribe(() => { if (s.flow.snapshot().status === "confirmed") { off(); resolve(); } });
  });
  await s.flow.create(quote(), () => true);
  t.mock.timers.tick(1); await settle(); assert.equal(reads,1);
  for (const [index,delay] of [6_000,12_000,24_000,48_000,60_000,60_000,3_000,6_000].entries()) {
    t.mock.timers.tick(delay-1); view.signal(); await settle(); assert.equal(reads,index+1);
    t.mock.timers.tick(1); await settle(); assert.equal(reads,index+2);
  }
  await completed;
  t.mock.timers.tick(60_000); view.signal(); await settle(); assert.equal(reads,statuses.length);
});

test("hidden and unmounted payment views abort automatic reads and a later visit continues them without a click", async t => {
  t.mock.timers.enable({apis:["Date","setTimeout"],now:Date.now()});
  const pending = deferred<ReturnType<typeof intent>>();
  let reads = 0, signal: AbortSignal | undefined;
  const s = await setup(t, {
    create: async id => intent(id,"AUTHORIZED"),
    read: async (_owner,id,_quote,_account,_current,requestSignal) => {
      signal = requestSignal;
      return ++reads === 1 ? pending.promise : intent(id);
    },
  });
  const view = recoveryView(t), unmount = view.watch(s.flow);
  await s.flow.create(quote(), () => true);
  const record = retained(s.journal);
  t.mock.timers.tick(1); await settle(); assert.equal(reads,1);
  view.show(false); assert.ok(signal?.aborted);
  view.show(true); view.signal(); t.mock.timers.tick(3_000); await settle(); assert.equal(reads,1);
  unmount(); pending.resolve(intent(record.intentId!)); await settle();
  assert.equal(s.flow.snapshot().status,"authorized");
  t.mock.timers.tick(15 * 60_000); await settle(); assert.equal(reads,1);
  const reopened = new BookingCreation(s.owner,s.journal,s.api,undefined,Date.now,s.intents);
  t.after(reopened.connect()); view.watch(reopened);
  view.signal(); t.mock.timers.tick(1); await reached(reopened,"confirmed"); assert.equal(reads,2);
});

test("Retry-After accepts seconds and HTTP-date and leaves invalid values to fallback", async t => {
  const now = new Date("2026-12-01T10:00:00Z");
  t.mock.timers.enable({apis:["Date"],now});
  for (const [header,expected] of [["120",120_000], [new Date(now.getTime()+120_000).toUTCString(),120_000], ["invalid",undefined], [undefined,undefined]] as const) {
    const client = new SpringClient({cookie:() => "", fetch:async () => Response.json({code:"RATE_LIMITED"}, {
      status:429, headers:header ? {"Retry-After":header} : undefined,
    })});
    await assert.rejects(client.get("/api/v1/payment-intents/"+crypto.randomUUID()), error => error instanceof ApiError && error.retryAfterMs === expected);
  }
});

test("durable server cooldown survives repeated reloads",async t=>{
  t.mock.timers.enable({apis:["Date","setTimeout"],now:Date.now()});
  let reads=0;
  const s=await setup(t,{
    create:async id=>intent(id,"AUTHORIZED"),
    read:async(_owner,id)=>{
      if(++reads!==1)return intent(id,"AUTHORIZED");
      const error=new ApiError(429,"RATE_LIMITED");error.retryAfterMs=120_000;throw error;
    },
  });
  const view=recoveryView(t);
  await s.flow.create(quote(),()=>true);
  const old=retained(s.journal), deadline=Date.now()+120_000;
  await s.flow.recover();
  for(let reload=0;reload<2;reload++){
    const reopened=new BookingCreation(s.owner,s.journal,s.api,undefined,Date.now,s.intents);
    const disconnect=reopened.connect(),unmount=view.watch(reopened);
    t.mock.timers.tick(10_000);view.signal();await reopened.recover();await settle();
    assert.equal(reads,1);
    unmount();disconnect();
  }
  const reopened=new BookingCreation(s.owner,s.journal,s.api,undefined,Date.now,s.intents);
  t.after(reopened.connect());view.watch(reopened);
  t.mock.timers.tick(deadline-Date.now()-1);await settle();assert.equal(reads,1);
  t.mock.timers.tick(1);await settle();assert.equal(reads,2);
  assert.equal(reopened.snapshot().record?.idempotencyKey,old.idempotencyKey);
});

test("journal keeps the longer server deadline and isolates attempts and accounts",async t=>{
  const s=await setup(t,{create:async id=>intent(id,"REJECTED")});
  await s.flow.create(quote(),()=>true);
  const old=retained(s.journal), now=Date.now();
  assert.equal(old.retryAfterUntil,undefined);
  s.journal.save({...old,retryAfterUntil:now+120_000});
  assert.equal(s.journal.save({...old,retryAfterUntil:now+10_000}).retryAfterUntil,now+120_000);
  assert.equal(s.journal.save(old).retryAfterUntil,now+120_000);
  const foreign={...old,accountId:crypto.randomUUID(),idempotencyKey:crypto.randomUUID()};
  s.journal.save(foreign);
  assert.equal(s.journal.load(foreign.accountId)?.state,"pending");
  assert.equal(s.journal.save(foreign).retryAfterUntil,undefined);
  assert.equal(s.flow.finish(),true);
  await s.flow.create(quote(),()=>true);
  assert.notEqual(retained(s.journal).idempotencyKey,old.idempotencyKey);
  assert.equal(retained(s.journal).retryAfterUntil,undefined);
  assert.throws(()=>s.journal.finish(old),{code:"BOOKING_RECOVERY_BLOCKED"});
  assert.equal(s.journal.load(foreign.accountId)?.state,"pending");
});

test("durable cooldown is honoured past the fast window, then checks continue once a minute",async t=>{
  t.mock.timers.enable({apis:["Date","setTimeout"],now:Date.now()});
  let reads=0;
  const s=await setup(t,{create:async id=>intent(id,"AUTHORIZED"),read:async(_owner,id)=>{reads++;return intent(id,"AUTHORIZED");}});
  await s.flow.create(quote(),()=>true);
  const record=retained(s.journal);
  s.journal.save({...record,retryAfterUntil:Date.now()+1_000_000});
  const reopened=new BookingCreation(s.owner,s.journal,s.api,undefined,Date.now,s.intents);
  t.after(reopened.connect());
  const view=recoveryView(t);view.watch(reopened);
  await reopened.recover();view.signal();t.mock.timers.tick(999_999);await settle();
  assert.equal(reads,0);
  t.mock.timers.tick(1);await settle();assert.equal(reads,1);
  t.mock.timers.tick(59_999);view.signal();await settle();assert.equal(reads,1);
  t.mock.timers.tick(1);await settle();assert.equal(reads,2);
  assert.equal(reopened.snapshot().status,"authorized");
});

test("unwritable recovery journal stops reads on this page and a reload resumes them carefully",async t=>{
  t.mock.timers.enable({apis:["Date","setTimeout"],now:Date.now()});
  const memory=new Memory();let reads=0;
  const s=await setup(t,{
    create:async id=>intent(id,"AUTHORIZED"),
    read:async()=>{reads++;const error=new ApiError(429,"RATE_LIMITED");error.retryAfterMs=120_000;throw error;},
  },undefined,memory);
  await s.flow.create(quote(),()=>true);
  const write=memory.setItem.bind(memory);
  memory.setItem=(key,value)=>{
    if(JSON.parse(value).records[0].retryAfterUntil)throw new Error("storage unavailable");
    write(key,value);
  };
  await s.flow.recover();
  assert.equal(s.flow.snapshot().status,"blocked");
  const reopened=new BookingCreation(s.owner,s.journal,s.api,undefined,Date.now,s.intents);
  t.after(reopened.connect());
  const view=recoveryView(t);view.watch(reopened);
  assert.equal(reopened.snapshot().status,"recovery");
  view.signal();t.mock.timers.tick(5_999);await settle();assert.equal(reads,1);
  memory.setItem=write;
  t.mock.timers.tick(1);await settle();assert.equal(reads,2);
  assert.ok(retained(s.journal).retryAfterUntil);
  t.mock.timers.tick(119_999);view.signal();await settle();assert.equal(reads,2);
});

test("DBR-01 rejects the GET when a write-ahead marker cannot be saved",async t=>{
  let reads=0;
  const s=await setup(t,{create:async id=>intent(id,"AUTHORIZED"),read:async(_owner,id)=>{reads++;return intent(id,"AUTHORIZED");}});
  await s.flow.create(quote(),()=>true);
  const write=s.memory.setItem.bind(s.memory);
  s.memory.setItem=()=>{throw new Error("storage unavailable");};
  await s.flow.recover();
  assert.equal(reads,0);assert.equal(s.flow.snapshot().status,"blocked");
  assert.equal(retained(s.journal).readAttempt,undefined);
  s.memory.setItem=write;
  const reopened=new BookingCreation(s.owner,s.journal,s.api,undefined,Date.now,s.intents);
  t.after(reopened.connect());
  await reopened.recover();
  assert.equal(reads,1);assert.equal(reopened.snapshot().status,"authorized");
  assert.equal(retained(s.journal).readAttempt,undefined);
});

for(const boundary of ["in flight","HTTP response not written","network response lost"] as const) {
  test("PAY-002 a read with a lost answer is repeated after reload: "+boundary,async t=>{
    t.mock.timers.enable({apis:["Date","setTimeout"],now:Date.now()});
    const started=deferred<void>(), respond=deferred<void>();
    let reads=0, posts=0;
    const s=await setup(t,{
      create:async id=>{posts++;return intent(id,"AUTHORIZED");},
      read:async(_owner,id)=>{
        if(++reads>1)return intent(id);
        started.resolve(); await respond.promise;
        if(boundary!=="HTTP response not written")throw new ApiError(0,"NETWORK_UNAVAILABLE");
        throw new ApiError(503,"TEMPORARY");
      },
    });
    await s.flow.create(quote(),()=>true);
    const first=s.flow.recover();await started.promise;
    const record=retained(s.journal);
    assert.ok(record.readAttempt);
    const write=s.memory.setItem.bind(s.memory);
    if(boundary==="HTTP response not written")s.memory.setItem=()=>{throw new Error("storage unavailable");};
    if(boundary!=="in flight"){respond.resolve();await first;}
    s.memory.setItem=write;
    assert.equal(!!retained(s.journal).readAttempt,boundary!=="network response lost");
    const view=recoveryView(t);
    const reopened=new BookingCreation(s.owner,s.journal,s.api,undefined,Date.now,s.intents);
    t.after(reopened.connect());view.watch(reopened);
    assert.equal(reopened.snapshot().status,"recovery");
    if(boundary!=="network response lost"){t.mock.timers.tick(5_999);view.signal();await settle();assert.equal(reads,1);}
    t.mock.timers.tick(1);await reached(reopened,"confirmed");
    assert.equal(reads,2);
    // The late answer of the replaced read cannot touch the newer record.
    const settled=retained(s.journal);
    if(boundary==="in flight"){respond.resolve();await first;}
    assert.deepEqual(retained(s.journal),settled);
    assert.equal(settled.readAttempt,undefined);
    assert.equal(settled.idempotencyKey,record.idempotencyKey);
    assert.equal(posts,1);
  });
}

test("PAY-002 hiding the page during a read does not stop later checks",async t=>{
  t.mock.timers.enable({apis:["Date","setTimeout"],now:Date.now()});
  let reads=0;
  const s=await setup(t,{
    create:async id=>intent(id,"AUTHORIZED"),
    read:(_owner,id,_quote,_account,_current,signal)=>++reads>1 ? Promise.resolve(intent(id))
      : new Promise((_resolve,reject)=>signal.addEventListener("abort",()=>reject(new ApiError(0,"NETWORK_UNAVAILABLE")))),
  });
  const view=recoveryView(t);view.watch(s.flow);
  await s.flow.create(quote(),()=>true);
  t.mock.timers.tick(1);await settle();assert.equal(reads,1);
  view.show(false);await settle();
  assert.equal(s.flow.snapshot().status,"authorized");
  assert.equal(retained(s.journal).readAttempt,undefined);
  view.show(true);t.mock.timers.tick(3_000);await reached(s.flow,"confirmed");
  assert.equal(reads,2);
});

for(const code of ["PAYMENT_RECOVERY_REQUIRED","GOPAY_ADMISSION_DENIED"]) {
  test("a refused checkout "+code+" keeps no phantom payment and allows a later attempt",async t=>{
    let posts=0,reads=0;
    const s=await setup(t,{
      create:async id=>{if(++posts===1)throw new ApiError(409,code);return intent(id);},
      read:async()=>{reads++;throw new ApiError(404,"INTENT_NOT_FOUND");},
    });
    await s.flow.create(quote(),()=>true);
    assert.equal(s.flow.snapshot().status,"idle");assert.notEqual(s.flow.snapshot().message,"");
    assert.equal(s.journal.load(quoteOwner),null);assert.equal(reads,0);
    await s.flow.create(quote(),()=>true);
    assert.equal(s.flow.snapshot().status,"confirmed");assert.equal(posts,2);
  });
}
test("an order the server never received is released once no request can be on its way",async t=>{
  t.mock.timers.enable({apis:["Date"],now:Date.now()});
  let posts=0,online=false;
  const s=await setup(t,{
    create:async()=>{posts++;throw new ApiError(0,"NETWORK_UNAVAILABLE");},
    read:async()=>{throw online?new ApiError(404,"INTENT_NOT_FOUND"):new ApiError(0,"NETWORK_UNAVAILABLE");},
  });
  await s.flow.create(quote(),()=>true);
  t.mock.timers.tick(600_000);await s.flow.recover();
  assert.equal(s.flow.snapshot().status,"uncertain");
  online=true;await s.flow.recover();
  assert.equal(s.flow.snapshot().status,"idle");assert.match(s.flow.snapshot().message,/nebola rezervovaná/);
  assert.equal(s.journal.load(quoteOwner),null);assert.equal(posts,1);
});
test("any other conflict still keeps the original key",async t=>{
  const s=await setup(t,{create:async()=>{throw new ApiError(409,"IDEMPOTENCY_CONFLICT");},read:async()=>{throw new ApiError(404,"INTENT_NOT_FOUND");}});
  await s.flow.create(quote(),()=>true);
  assert.equal(s.flow.snapshot().status,"uncertain");assert.ok(retained(s.journal).idempotencyKey);
});

test("DBR-01 resolves only the matching account and read marker",async t=>{
  const s=await setup(t,{create:async id=>intent(id,"AUTHORIZED")});
  await s.flow.create(quote(),()=>true);
  const record=retained(s.journal);
  const first=s.journal.beginRead(record);
  s.journal.completeRead(first);
  assert.equal(retained(s.journal).readAttempt,undefined);
  const next=s.journal.beginRead(record);
  const other={...record,accountId:crypto.randomUUID()};
  s.journal.save(other);
  const foreign=s.journal.beginRead(other);
  s.journal.save(record);
  s.journal.completeRead(first,120_000);
  s.journal.completeRead({...next,accountId:other.accountId},120_000);
  assert.deepEqual(s.journal.load(record.accountId),next);
  assert.deepEqual(s.journal.load(other.accountId),foreign);
  s.journal.completeRead(next,120_000);
  assert.equal(retained(s.journal).readAttempt,undefined);
  assert.ok(retained(s.journal).retryAfterUntil);
  assert.deepEqual(s.journal.load(other.accountId),foreign);
});

test("DBR-01 a transient read failure while saving the outcome keeps the key and a reload repeats the read",async t=>{
  const memory=new Memory();let reads=0;
  const get=memory.getItem.bind(memory);
  const s=await setup(t,{
    create:async id=>intent(id,"AUTHORIZED"),
    read:async()=>{
      if(++reads===1)memory.getItem=()=>{memory.getItem=get;throw new Error("storage read failed");};
      const error=new ApiError(429,"RATE_LIMITED");error.retryAfterMs=120_000;throw error;
    },
  },undefined,memory);
  await s.flow.create(quote(),()=>true);
  const record=retained(s.journal);
  await s.flow.recover();
  assert.equal(s.flow.snapshot().status,"blocked");
  assert.ok(retained(s.journal).readAttempt);
  assert.equal(retained(s.journal).idempotencyKey,record.idempotencyKey);
  const reopened=new BookingCreation(s.owner,s.journal,s.api,undefined,Date.now,s.intents);
  t.after(reopened.connect());
  await reopened.recover();
  assert.equal(reopened.snapshot().status,"uncertain");assert.equal(reads,2);
  assert.equal(retained(s.journal).idempotencyKey,record.idempotencyKey);
});

for(const [result,failure] of [["REJECTED",503],["REJECTED",0],["REJECTED",429],["EXPIRED",0],["BOOKING_CREATED",503]] as const) {
  test(result+" stays terminal across manual failure "+failure+" and remount",async t=>{
    t.mock.timers.enable({apis:["Date","setTimeout"],now:Date.now()});
    let reads=0,posts=0;
    const s=await setup(t,{
      create:async id=>{posts++;return intent(id,result);},
      read:async()=>{reads++;const error=new ApiError(failure,"FIXTURE_FAILURE");if(failure===429)error.retryAfterMs=120_000;throw error;},
    });
    const view=recoveryView(t),unmount=view.watch(s.flow);
    await s.flow.create(quote(),()=>true);
    const terminal=s.flow.snapshot().status, key=retained(s.journal).idempotencyKey;
    await s.flow.recover();
    assert.equal(s.flow.snapshot().status,terminal);
    assert.equal(s.flow.snapshot().record?.idempotencyKey,key);
    await s.flow.replay(); t.mock.timers.tick(120_000); view.signal(); await settle();
    assert.equal(reads,1); assert.equal(posts,1);
    unmount();
    const reopened=new BookingCreation(s.owner,s.journal,s.api,undefined,Date.now,s.intents);
    t.after(reopened.connect());view.watch(reopened);
    view.signal();t.mock.timers.tick(30_000);await settle();
    assert.equal(reopened.snapshot().status,terminal);
    if(result==="BOOKING_CREATED") {
      assert.equal(reads,2);
      assert.equal(reopened.finish(),false);
      assert.equal(retained(s.journal).idempotencyKey,key);
    } else {
      assert.equal(reads,1);
      assert.equal(reopened.finish(),true);
      assert.equal(s.journal.load(quoteOwner),null);
    }
  });
}

test("a late manual failure after finishing a terminal attempt leaves the newer attempt intact",async t=>{
  const started=deferred<void>(),fail=deferred<void>();let posts=0;
  const s=await setup(t,{
    create:async id=>intent(id,++posts===1?"REJECTED":"AUTHORIZED"),
    read:async()=>{started.resolve();await fail.promise;const e=new ApiError(429,"RATE_LIMITED");e.retryAfterMs=120_000;throw e;},
  });
  await s.flow.create(quote(),()=>true);
  const older=retained(s.journal);
  const reading=s.flow.recover();await started.promise;
  assert.ok(retained(s.journal).readAttempt);
  assert.equal(s.flow.snapshot().status,"rejected");
  assert.equal(s.flow.finish(),true);
  await s.flow.create(quote(),()=>true);
  const newer=retained(s.journal);
  assert.notEqual(older.idempotencyKey,newer.idempotencyKey);
  const active=s.journal.beginRead(newer);
  fail.resolve();await reading;
  assert.deepEqual(retained(s.journal),active);
  assert.equal(s.flow.snapshot().status,"authorized");
  assert.equal(newer.retryAfterUntil,undefined);
  assert.equal(posts,2);
});

test("quote expiry at the durable write prevents transport and retains the exact key",async t=>{
  const price=quote(), memory=new Memory();
  let now=Date.parse(price.expiresAt)-1, posts=0, reads=0;
  const journal=new BookingRecovery(()=>memory,()=>now);
  const original=memory.setItem.bind(memory);
  memory.setItem=(key,value)=>{original(key,value);now=Date.parse(price.expiresAt);};
  const owner=new WebSession(transport);
  const client=new SpringClient({cookie:()=>"X=fixture",fetch:async path=>{
    if(String(path).endsWith("/me"))return Response.json(identity);
    if(String(path).endsWith("/csrf"))return Response.json({headerName:"X-XSRF-TOKEN",cookieName:"X"});
    posts++;return Response.json({code:"UNEXPECTED"});
  }});
  const flow=new BookingCreation(owner,journal,bookingApi,{...customerApi,get:async()=>profile},()=>now,{
    ...intentApi,
    create:async(id,quoteId,key,account,current,signal,beforeSend)=>{
      await client.ownedMutation("/api/v1/payment-intents",{intentId:id,quoteId},200,"POST",account,current,signal,key,beforeSend);
      throw new ApiError(0,"UNEXPECTED");
    },
    read:async(_owner,id)=>{reads++;assert.equal(id,retained(journal).intentId);throw new ApiError(404,"NOT_FOUND");},
  });
  t.after(flow.connect());await owner.restore();await flow.create(price,()=>true);
  assert.equal(posts,0);assert.equal(reads,1);
  assert.equal(flow.snapshot().record?.idempotencyKey,retained(journal).idempotencyKey);
});
