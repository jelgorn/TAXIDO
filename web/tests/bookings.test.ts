import { test } from "node:test";
import assert from "node:assert/strict";
import { bookingFrom, bookingPageFrom, bookingStatuses, priceDigest, quotePrice } from "../src/lib/api/bookings.ts";
import { quoteFrom } from "../src/lib/api/quotes.ts";
import { SpringClient } from "../src/lib/api/client.ts";
import { bookingFixture } from "./fixtures/booking.ts";
import { quoteFixture, quoteOwner, quoteRequest } from "./fixtures/quote.ts";
for (const status of bookingStatuses) test(`BookingView validates ${status} and projects away contacts`, () => {
  const fixture = bookingFixture(), now = fixture.createdAt;
  const d = { ...fixture, status, ...(["ARRIVED","IN_PROGRESS","COMPLETED"].includes(status)?{arrivedAt:now}:{}),
    ...(["IN_PROGRESS","COMPLETED"].includes(status)?{startedAt:now}:{}), ...(status==="COMPLETED"?{completedAt:now}:{}), ...(status==="ABORTED"?{abortedAt:now}:{}) };
  const result = bookingFrom(d); assert.equal(result.status,status); assert.equal("contact" in result,false); assert.equal(result.stops.length,2);
});
for (const field of ["bookingId","customerId","quoteId","status","paymentMethod","createdAt","price","stops"]) test(`BookingView rejects missing ${field}`, () => {
  const d: Record<string,unknown> = bookingFixture(); delete d[field]; assert.throws(() => bookingFrom(d));
});
test("BookingView rejects invalid prices, stops, timestamps, lifecycle data and invalid currency/payment", () => {
  const d = bookingFixture();
  for (const change of [
    { paymentMethod: "WIRE" }, { status: "ARRIVED" }, { status: "COMPLETED" }, { status: "ABORTED" }, { arrivedAt: "invalid" }, { completedAt: d.createdAt }, { abortedAt: d.createdAt }, { startedAt: d.createdAt },
    { price: { ...d.price, currency: "USD" } }, { price: { ...d.price, grossTotal: 0 } }, { price: { ...d.price, vatTotal: 100 } },
    { stops: [{ ...d.stops[0], position: 1 },d.stops[1]] }, { stops: [{ ...d.stops[0], latitude: Infinity },d.stops[1]] },
    { stops: [d.stops[0],{ ...d.stops[1], latitude: d.stops[0].latitude, longitude: d.stops[0].longitude }] },
  ]) assert.throws(() => bookingFrom({ ...d, ...change }));
});
test("BookingListPage validates exact cursor/cardinality/schema without inferring absence", () => {
  const b = bookingFrom(bookingFixture()); const item = { bookingId: b.bookingId, quoteId: b.quoteId, status: b.status, createdAt: b.createdAt, paymentMethod: b.paymentMethod, ...b.price };
  assert.equal(bookingPageFrom({ items: [item], nextCursor: "a".repeat(39) }).items[0].quoteId,b.quoteId);
  for (const d of [{ items: [], nextCursor: "bad" }, { items: [item,item], nextCursor: null }, { items: [], nextCursor: "a".repeat(39) }, { items: [{ ...item, quoteId: "x" }], nextCursor: null }, { items: [], nextCursor: undefined }]) assert.throws(() => bookingPageFrom(d));
});
test("financial digest binds the accepted quote/category/currency/cents without contacts or coordinates", async () => {
  const q = quoteFrom(quoteFixture(),quoteOwner,quoteRequest), b = bookingFrom(bookingFixture());
  const expected = await priceDigest(q.quoteId,quotePrice(q)); assert.equal(await priceDigest(b.quoteId,b.price),expected);
  assert.notEqual(await priceDigest(b.quoteId,{ ...b.price, grossTotal: 24.6 }),expected); assert.equal(expected.length,64);
});
test("owned Booking mutation adds one validated Idempotency-Key while retaining cookie/CSRF guards", async () => {
  const calls: RequestInit[] = [], key = crypto.randomUUID();
  const client = new SpringClient({ cookie: () => "XSRF=token", fetch: async (path,init) => {
    calls.push(init!); const p = String(path);
    if (p.endsWith("/me")) return Response.json({ accountId: quoteOwner, email: "fixture@example.test", roles: ["CUSTOMER"] });
    if (p.endsWith("/csrf")) return Response.json({ headerName: "X-XSRF-TOKEN", cookieName: "XSRF" });
    return Response.json(bookingFixture(),{ status: 201 });
  } });
  await client.ownedMutation("/api/v1/bookings",{ quoteId: quoteFixture().quoteId, paymentMethod: "CASH" },201,"POST",quoteOwner,()=>true,new AbortController().signal,key);
  const post = calls.at(-1)!; assert.equal(post.credentials,"same-origin"); assert.equal(post.redirect,"error");
  assert.deepEqual(post.headers,{ Accept: "application/json", "X-XSRF-TOKEN": "token", "Content-Type": "application/json", "Idempotency-Key": key });
  const before = calls.length;
  for (const invalid of ["bad", "a\r\nHeader: injected", "a".repeat(129)]) await assert.rejects(client.mutate("/api/v1/bookings",{},201,"POST",{ idempotencyKey: invalid }));
  await assert.rejects(client.mutate("/api/v1/quotes",{},201,"POST",{ idempotencyKey: key })); assert.equal(calls.length,before);
});

test("idempotency headers are accepted only for Booking or exact intent mutation paths",async()=>{
  const calls: {path:string;init:RequestInit|undefined}[]=[];
  const client=new SpringClient({cookie:()=>"X=token",fetch:async(input,init)=>{const path=String(input);calls.push({path,init});return new Response(JSON.stringify(path.endsWith("/csrf")?{headerName:"X-XSRF-TOKEN",cookieName:"X"}:{}),{status:200});}});
  const key=crypto.randomUUID();
  for(const path of ["/api/v1/payment-intents",`/api/v1/payment-intents/${crypto.randomUUID()}/reconcile`]){await client.mutate(path,{},200,"POST",{idempotencyKey:key});assert.equal((calls.at(-1)!.init!.headers as Record<string,string>)["Idempotency-Key"],key);}
  const count=calls.length;for(const path of ["/api/v1/payment-intents/foreign/reconcile","/api/v1/payment-intents/cleanup","/api/v1/admin/demo-payment-intents/cleanup"]){await assert.rejects(client.mutate(path,{},200,"POST",{idempotencyKey:key}));}assert.equal(calls.length,count);
});
