import { openRouteMap, rideStatus, selectFixtureLocation } from "../fixtures/route-ui";
import { test, expect, type Page, type PlaywrightWorkerArgs } from "@playwright/test";
import { readFileSync, writeFileSync } from "node:fs";
import { RECOVERY_KEY } from "../../src/features/booking/recovery.ts";
const googleScript = readFileSync(new URL("../fixtures/google-provider.js", import.meta.url),"utf8");
const fixture = JSON.parse(readFileSync(process.env.TAXIDO_NEXT_AUTH_READY!,"utf8")) as { publicRides: boolean; control: string; controlKey: string; password: string; accounts: Record<string,string> };
if (!fixture.publicRides || fixture.control !== "http://127.0.0.1:18161") throw new Error("Isolated real Spring/PostgreSQL fixture required");
type State = { payment_intent:number;payment_intent_event:number;providerCreates:number;providerCaptures:number; booking: number; booking_stop: number; booking_transition_audit: number; booking_creation_idempotency: number; pricing_quote: number; createPosts: number; detailGets: number; listGets: number; lostAcknowledgements: number; snapshotParity: boolean; distinctQuotes: number; postgresVersion: string };
async function control(action = "state"): Promise<State> {
  const r = await fetch(fixture.control+"/booking-"+action,{ method: "POST",headers: { "X-Fixture-Key":fixture.controlKey } }); if(!r.ok) throw new Error("Private booking control failed: "+action); return r.json() as Promise<State>;
}
async function pricing(action: string) {
  const r = await fetch(fixture.control+"/pricing-"+action,{ method:"POST",headers:{"X-Fixture-Key":fixture.controlKey} }); if(!r.ok) throw new Error("Private pricing control failed"); return r.json() as Promise<{ fixtureTime: string }>;
}
// Driver GPS goes through the real mobile bearer login and location endpoint.
async function trackUpload(playwright: PlaywrightWorkerArgs["playwright"], bookingId: string, longitude = 0) {
  const login = await playwright.request.newContext({baseURL:"http://127.0.0.1:18160/api/v1/"});
  const reply = await login.post("auth/login",{data:{email:"driver@next-auth.example.test",password:fixture.password}}); expect(reply.status()).toBe(200);
  const {accessToken} = await reply.json(); await login.dispose();
  const driver = await playwright.request.newContext({baseURL:"http://127.0.0.1:18160/api/v1/",extraHTTPHeaders:{Authorization:"Bearer "+accessToken}});
  try { await control("clock-follow"); expect((await driver.put("drivers/me/bookings/"+bookingId+"/location",{data:{latitude:0,longitude,accuracyMeters:5,observedAt:new Date().toISOString()}})).status()).toBe(200); }
  finally { await driver.dispose(); }
}
async function login(page: Page, name = "one") {
  await page.goto("/prihlasenie"); await page.getByLabel("Emailová adresa").fill(`${name}@next-auth.example.test`); await page.getByRole("textbox",{name:"Heslo",exact:true}).fill(fixture.password); await page.locator(".auth-submit").click(); await expect(page).toHaveURL(/ucet$/); await page.waitForLoadState("networkidle");
}
async function profile(page: Page) {
  if((await page.request.get("/api/v1/customers/me")).status()===200) return;
  await expect(page.locator(".accountgrid").getByRole("status")).toContainText("Profil ešte nemáte");
  await page.getByLabel("Meno",{exact:true}).fill("Fixture"); await page.getByLabel("Priezvisko").fill("Customer"); await page.getByRole("button",{name:"Kontaktné údaje",exact:true}).click(); await page.getByLabel("Telefónne číslo").fill("+421900123456");
  const saved = page.waitForResponse(r=>r.url().endsWith("/api/v1/customers/me") && r.request().method()==="POST"); await page.getByRole("button",{name:"Uložiť zmeny",exact:false}).click(); expect((await saved).status()).toBe(201); await expect(page.locator(".accountgrid").getByRole("status")).toContainText("potvrdený serverom");
}
async function acceptedQuote(page: Page) {
  await page.goto("/jazda"); await page.waitForLoadState("networkidle");
  for (const [label,lat,lon] of [["cieľa","48.2","17.2"],["vyzdvihnutia","48.1","17.1"]]) {
    await selectFixtureLocation(page, label, lat, lon);
  }
  await page.getByRole("button",{name:"Vybrať Economy",exact:true}).click(); await page.getByRole("button",{name:"Pokračovať",exact:false}).click(); await expect(page).toHaveURL(/jazda\/potvrdenie$/);
  const response = page.waitForResponse(r=>new URL(r.url()).pathname==="/api/v1/quotes" && r.request().method()==="POST"); await page.getByRole("button",{name:"Overiť aktuálnu cenu",exact:true}).click(); const reply = await response; expect(reply.status()).toBe(201); const quote = await reply.json();
  await page.getByRole("button",{name:/Odsúhlasiť aktuálnu cenu/}).click(); await expect(payButton(page)).toBeEnabled(); return quote;
}
async function record(page: Page) { return page.evaluate(key=>JSON.parse(sessionStorage.getItem(key)!).records[0],RECOVERY_KEY) as Promise<{ accountId:string; quoteId:string; intentId:string; idempotencyKey:string; bookingId?:string }>; }
const payButton = (page: Page) => page.getByRole("button",{name:"Pokračovať k platbe",exact:true});
const verifying = (page: Page) => page.getByRole("heading",{name:"Overujeme rezerváciu platby",exact:true});
const searching = (page: Page) => page.getByRole("heading",{name:"Hľadáme vodiča",exact:true});
const payment = (page: Page) => page.getByRole("group",{name:"Stav platby"}).getByRole("status");
const detailUrl = /\/moje-jazdy\/[0-9a-f-]{36}$/;
const bookingIdFrom = (page: Page) => new URL(page.url()).pathname.split("/").at(-1)!;
async function create(page: Page, status = 200) {
  const response = page.waitForResponse(r=>new URL(r.url()).pathname==="/api/v1/payment-intents" && r.request().method()==="POST");
  await payButton(page).dblclick(); const reply = await response; expect(reply.status()).toBe(status); return reply;
}
async function confirmed(page: Page) {
  await expect(page).toHaveURL(detailUrl,{timeout:20000}); await expect(searching(page)).toBeVisible(); await expect(payment(page)).toHaveText("SANDBOX · Suma rezervovaná.");
}
async function rawPost(page: Page, path: string, body: unknown, key: string) {
  return page.evaluate(async ({path,body,key})=>{
    const metadata = await (await fetch("/api/v1/web/auth/csrf")).json();
    const csrf = decodeURIComponent(document.cookie.split("; ").find(c=>c.startsWith(metadata.cookieName+"="))!.split("=").slice(1).join("="));
    const r = await fetch(path,{method:"POST",credentials:"same-origin",headers:{"Content-Type":"application/json","X-XSRF-TOKEN":csrf,"Idempotency-Key":key},body:JSON.stringify(body)}); return {status:r.status,body:await r.json()};
  },{path,body,key});
}
const rawIntent = (page: Page, quoteId: string, key: string, intentId: string = crypto.randomUUID()) => rawPost(page,"/api/v1/payment-intents",{intentId,quoteId},key);
test.beforeEach(async ({page})=>{
  const state = await pricing("reset-time"); await control("reset"); await page.clock.install({time:new Date(state.fixtureTime)});
  await page.addInitScript(()=>localStorage.setItem("taxido.privacy-notice.v1",JSON.stringify({version:1,savedAt:Date.now()})));
});
test("REAL active entry discovers zero, one and multiple owned bookings without automatic mutations",async({page})=>{
  await login(page);await profile(page);await page.goto("/aktivna-jazda");
  await expect(page.getByText("Momentálne nemáte aktívnu jazdu.",{exact:true})).toBeVisible();
  const first=await directBooking(page);await page.getByRole("button",{name:"Obnoviť zoznam",exact:true}).click();
  await expect(page).toHaveURL(new RegExp("/moje-jazdy/"+first.bookingId+"$"));
  await expect(searching(page)).toBeVisible();
  const second=await directBooking(page);const mutations:string[]=[];
  page.on("request",request=>{if(request.method()==="POST" && /^\/api\/v1\/(bookings|payment-intents)/.test(new URL(request.url()).pathname))mutations.push(new URL(request.url()).pathname);});
  await page.goto("/aktivna-jazda");await expect(page.locator(".customer-bookings .rideitem")).toHaveCount(2);
  await expect(page).toHaveURL(/aktivna-jazda$/);
  await page.getByRole("link",{name:"Detail objednávky "+first.bookingId,exact:true}).click();
  await expect(page).toHaveURL(new RegExp("/moje-jazdy/"+first.bookingId+"$"));expect(mutations).toEqual([]);
  for(const receipt of [first,second]) {
    await page.goto("/moje-jazdy/"+receipt.bookingId);await expect(searching(page)).toBeVisible();
    await page.getByRole("button",{name:"Zrušiť objednávku",exact:true}).click();
    await page.getByRole("button",{name:"Áno, požiadať o zrušenie",exact:true}).click();
    await expect(page.getByRole("heading",{name:"Objednávka zrušená",exact:true})).toBeVisible();
  }
});

test("REAL public pages expose honest support/recruitment/legal states through HTTPS",async({page})=>{
  for(const path of ["/","/pre-vodicov","/pomoc","/pravne","/pravne/sukromie","/pravne/cookies"]) {
    await page.goto(path);await expect(page.locator("h1").first()).toBeVisible();
    await expect(page.locator("body")).not.toContainText(/Martin K\.|BA 123 XY|7,50 €|Nevytvára skutočné objednávky|Náhľad beží v MagicPath/);
    if(["/pre-vodicov","/pomoc"].includes(path)) {
      await expect(page.locator("main form")).toHaveCount(0);
      await expect(page.getByRole("heading",{name:path==="/pomoc"?"Napíšte nám email.":"Žiadosť o registráciu vodiča"})).toBeVisible();
    }
  }
});

test("REAL CUSTOMER quote → explicit acceptance → one CARD Booking after double-click and first current GET",async({page})=>{
  await login(page); await profile(page); const before = await control(); const q = await acceptedQuote(page); expect((await control()).booking).toBe(before.booking);
  const reply = await create(page); const intent = await reply.json(); const saved = await record(page), headers = await reply.request().allHeaders();
  expect(await page.evaluate(key=>sessionStorage.getItem(key),RECOVERY_KEY)).not.toMatch(/latitude|longitude|phoneNumber|contact|grossTotal|18\.45/);
  expect(reply.request().postDataJSON()).toEqual({intentId:saved.intentId,quoteId:q.quoteId}); expect(headers["idempotency-key"]).toBe(saved.idempotencyKey); expect(headers["x-xsrf-token"]).toBeTruthy(); expect(headers.authorization).toBeUndefined(); expect(headers.cookie).toContain("__Host-TAXIDO_SESSION");
  expect(intent).toMatchObject({intentId:saved.intentId,quoteId:q.quoteId,mode:"GOPAY",environment:"SANDBOX",currency:q.currency,amount:q.breakdown.grossTotal});
  await confirmed(page); const bookingId = bookingIdFrom(page);
  await expect(page.locator("main")).not.toContainText("Aktívne hľadáme vodiča");
  const charge = await (await page.request.get("/api/v1/bookings/"+bookingId+"/payment")).json(); expect(charge).toMatchObject({bookingId,mode:"GOPAY",status:"AUTHORIZED",amount:q.breakdown.grossTotal,currency:q.currency});
  const after = await control(); expect(after.postgresVersion).toMatch(/^17\./); expect(after.booking-before.booking).toBe(1); expect(after.createPosts-before.createPosts).toBe(1); expect(after.payment_intent-before.payment_intent).toBe(1); expect(after.providerCreates-before.providerCreates).toBe(1); expect(after.booking_stop-before.booking_stop).toBe(2); expect(after.pricing_quote-before.pricing_quote).toBe(1); expect(after.detailGets).toBeGreaterThan(before.detailGets); expect(after.snapshotParity).toBe(true); expect(after.distinctQuotes).toBe(after.booking);
  await expect.poll(()=>page.evaluate(key=>JSON.parse(sessionStorage.getItem(key)!).records.length,RECOVERY_KEY)).toBe(0);
  await page.reload(); await expect(searching(page)).toBeVisible();
  await page.getByRole("button",{name:"Zrušiť objednávku",exact:true}).click();
  const cancelled=page.waitForResponse(r=>r.url().endsWith("/"+bookingId+"/cancel") && r.request().method()==="POST");
  await page.getByRole("button",{name:"Áno, požiadať o zrušenie"}).dblclick();expect((await cancelled).status()).toBe(200);
  await expect(page.getByRole("heading",{name:"Objednávka zrušená",exact:true})).toBeVisible();expect((await page.request.get("/api/v1/bookings/"+bookingId)).status()).toBe(200);
  await expect(payment(page)).toHaveText("SANDBOX · Rezervácia sumy bola zrušená.",{timeout:30000});
  await page.getByRole("link",{name:"Späť na moje jazdy"}).click();await expect(page.getByText("Momentálne nemáte aktívnu jazdu.")).toBeVisible();
  await page.getByRole("button",{name:"História jázd",exact:true}).click();await expect(page.getByRole("link",{name:"Detail objednávky "+bookingId,exact:true})).toBeVisible();
});
test("REAL response lost after commit recovers from the payment intent and current GET, without mutation replay",async({page})=>{
  await login(page); await profile(page); await acceptedQuote(page); const before = await control("lose"); await create(page,503);
  await confirmed(page); const after = await control(); expect(after.booking-before.booking).toBe(1); expect(after.createPosts-before.createPosts).toBe(1); expect(after.lostAcknowledgements-before.lostAcknowledgements).toBe(1); expect(after.providerCreates-before.providerCreates).toBe(1); expect(after.detailGets).toBeGreaterThan(before.detailGets);
});
test("REAL uncertain POST survives quote expiry and reload with the same key, then recovers only via GET",async({page})=>{
  test.setTimeout(150000);
  await login(page); await profile(page); await acceptedQuote(page); const before = await control("lose-hidden"); await create(page,503); await expect(verifying(page)).toBeVisible(); const saved = await record(page);
  await expect.poll(async()=>(await control()).booking-before.booking).toBe(1);
  await page.clock.fastForward(301000); await pricing("expire-quotes"); await page.reload(); await expect(verifying(page)).toBeVisible(); await expect(page.getByText("Platbu zatiaľ neopakujte.",{exact:false})).toBeVisible(); expect((await record(page)).idempotencyKey).toBe(saved.idempotencyKey); await expect(payButton(page)).toHaveCount(0); expect((await control()).createPosts-before.createPosts).toBe(1);
  await control("read-on"); await expect(page).toHaveURL(detailUrl,{timeout:70000}); await confirmed(page); const after = await control(); expect(after.createPosts-before.createPosts).toBe(1); expect(after.booking-before.booking).toBe(1); expect(after.providerCreates-before.providerCreates).toBe(1);
});
test("REAL identical replay returns the original intent; GET shows CANCELLED; changed payload is 409",async({page})=>{
  test.setTimeout(150000);
  await login(page); await profile(page); await acceptedQuote(page); const before = await control("lose-hidden"); await create(page,503); await expect(verifying(page)).toBeVisible(); const original = await record(page); await expect.poll(async()=>(await control()).booking-before.booking).toBe(1); await control("cancel-latest");
  const replay = await rawIntent(page,original.quoteId,original.idempotencyKey,original.intentId); expect(replay.status).toBe(200); expect(replay.body).toMatchObject({intentId:original.intentId,quoteId:original.quoteId,status:"BOOKING_CREATED"});
  await control("read-on"); await expect(page).toHaveURL(new RegExp("/moje-jazdy/"+replay.body.bookingId+"$"),{timeout:70000});
  await expect(page.getByRole("heading",{name:"Objednávka zrušená",exact:true})).toBeVisible(); expect((await control()).booking-before.booking).toBe(1); expect((await control()).createPosts-before.createPosts).toBe(2);
  const conflict = await rawIntent(page,crypto.randomUUID(),original.idempotencyKey,original.intentId); expect(conflict.status).toBe(409); expect(conflict.body.code).toBe("IDEMPOTENCY_CONFLICT"); const after = await control(); expect(after.booking-before.booking).toBe(1); expect(after.providerCreates-before.providerCreates).toBe(1); expect(after.snapshotParity).toBe(true);
});
test("REAL missing CustomerProfile uses existing account flow and cannot create until a fresh quote is accepted",async({page})=>{
  await login(page,"profile-two"); expect((await page.request.get("/api/v1/customers/me")).status()).toBe(404); await acceptedQuote(page); const before = await control();
  await payButton(page).click(); await expect(page.getByText("Doplňte svoje údaje v účte",{exact:false})).toBeVisible(); expect((await control()).createPosts).toBe(before.createPosts);
  await page.getByRole("button",{name:"Doplniť zákaznícky profil v účte",exact:true}).click(); await expect(page).toHaveURL(/ucet$/); await profile(page); await acceptedQuote(page); await create(page); await confirmed(page); expect((await control()).booking-before.booking).toBe(1);
});
test("REAL account switch/cross-tab logout hides recovery; foreign intent and detail are 404 and original owner keeps the key",async({page,context})=>{
  test.setTimeout(150000);
  await login(page); await profile(page); await acceptedQuote(page); const before = await control("lose-hidden"); await create(page,503); await expect(verifying(page)).toBeVisible(); const saved = await record(page);
  await expect.poll(async()=>(await control()).booking-before.booking).toBe(1);
  const id = (await rawIntent(page,saved.quoteId,saved.idempotencyKey,saved.intentId)).body.bookingId as string; expect(id).toMatch(/^[0-9a-f-]{36}$/);
  const other = await context.newPage(); await login(other,"two"); await expect(page.getByText("Výber jazdy nie je platný")).toBeVisible(); await control("read-on");
  expect((await page.request.get("/api/v1/bookings/"+id)).status()).toBe(404); expect((await page.request.get("/api/v1/payment-intents/"+saved.intentId)).status()).toBe(404); await expect(page.getByText(id,{exact:true})).toHaveCount(0);
  await other.getByRole("button",{name:"Odhlásenie",exact:true}).click(); await other.getByRole("button",{name:"Odhlásiť sa",exact:false}).click(); await expect(page.getByText("Výber jazdy nie je platný")).toBeVisible();
  await control("read-off"); await login(other,"one"); await expect(verifying(page)).toBeVisible(); expect((await record(page)).idempotencyKey).toBe(saved.idempotencyKey);
  await control("read-on"); await expect(page).toHaveURL(new RegExp("/moje-jazdy/"+id+"$"),{timeout:70000}); await expect(searching(page)).toBeVisible();
  expect((await control()).booking-before.booking).toBe(1); await other.close();
});
test("REAL expired quote, CSRF and DRIVER-only mutations are rejected without a Booking",async({page})=>{
  await login(page); await profile(page); const q = await acceptedQuote(page), before = await control(); await page.clock.fastForward(301000); await pricing("expire-quotes"); await expect(payButton(page)).toHaveCount(0);
  expect((await rawIntent(page,q.quoteId,crypto.randomUUID())).body.code).toBe("QUOTE_EXPIRED"); expect((await page.request.post("/api/v1/payment-intents",{headers:{"Idempotency-Key":crypto.randomUUID()},data:{intentId:crypto.randomUUID(),quoteId:q.quoteId}})).status()).toBe(403);
  await login(page,"driver"); expect((await rawIntent(page,q.quoteId,crypto.randomUUID())).status).toBe(403); expect((await page.request.get("/api/v1/bookings?scope=ACTIVE")).status()).toBe(403);
  const after = await control(); expect(after.booking).toBe(before.booking); expect(after.payment_intent).toBe(before.payment_intent); expect(after.providerCreates).toBe(before.providerCreates);
});
test("REAL disabled CUSTOMER cannot pass profile/ownership preflight or create",async({page})=>{
  await login(page,"outage"); await profile(page); await acceptedQuote(page); const before = await control("disable-outage"); await payButton(page).click(); await expect(page.getByText("Výber jazdy nie je platný")).toBeVisible(); const after = await control(); expect(after.booking).toBe(before.booking); expect(after.payment_intent).toBe(before.payment_intent);
});


async function directBooking(page:Page) {
  const quoteId = await page.evaluate(async()=>{
    const meta=await(await fetch("/api/v1/web/auth/csrf")).json(),csrf=decodeURIComponent(document.cookie.split("; ").find(c=>c.startsWith(meta.cookieName+"="))!.split("=").slice(1).join("="));
    const headers={"Content-Type":"application/json","X-XSRF-TOKEN":csrf};
    const q=await fetch("/api/v1/quotes",{method:"POST",headers,body:JSON.stringify({pickup:{latitude:48.1,longitude:17.1},dropoff:{latitude:48.2,longitude:17.2},stops:[],serviceType:"TAXI",vehicleCategory:"ECONOMY"})});
    if(q.status!==201)throw new Error("Lifecycle fixture quote failed");const quote=await q.json();
    return quote.quoteId as string;
  });
  const intentId = crypto.randomUUID();
  const result = await rawIntent(page,quoteId,crypto.randomUUID(),intentId);
  if(result.status!==200) throw new Error("Lifecycle fixture payment intent failed: "+result.status+" "+result.body.code);
  let bookingId = "";
  await expect.poll(async()=>{
    const intent = await (await page.request.get("/api/v1/payment-intents/"+intentId)).json();
    bookingId = intent.bookingId ?? ""; return intent.status;
  },{timeout:15000}).toBe("BOOKING_CREATED");
  return {bookingId,quoteId,intentId};
}
test("REAL driver transactional lifecycle reaches customer polling without demo data",async({page})=>{
  test.skip(process.env.TAXIDO_NEXT_BOOKING_LIFECYCLE!=="yes","Explicit isolated lifecycle fixture required");
  await login(page);await profile(page);const receipt=await directBooking(page);await page.goto("/moje-jazdy/"+receipt.bookingId);await expect(searching(page)).toBeVisible();
  expect((await page.request.get("/api/v1/bookings/"+receipt.bookingId+"/assignment")).status()).toBe(404);
  await control("life-offer");await control("life-accept");await page.clock.runFor(11000);await expect(page.getByRole("heading",{name:"Vodič bol priradený",exact:true})).toBeVisible();
  await expect(page.getByText("TEST04B",{exact:true})).toBeVisible();
  const assignmentReply=await page.request.get("/api/v1/bookings/"+receipt.bookingId+"/assignment");expect(assignmentReply.status()).toBe(200);expect(assignmentReply.headers()["cache-control"]).toContain("no-store");
  const meter=await control() as State & {sqlExecutions:number;httpOperations:number};
  for(let cycle=0;cycle<60;cycle++) {const reply=page.waitForResponse(r=>r.url().endsWith("/assignment") && r.status()===200);await page.clock.runFor(10000);await reply;await expect(page.getByText("TEST04B",{exact:true})).toBeVisible();}
  const measured=await control() as State & {sqlExecutions:number;httpOperations:number};
  console.log("ASSIGNMENT_10_MIN_MEASUREMENT "+JSON.stringify({cycles:60,http:measured.httpOperations-meter.httpOperations,sql:measured.sqlExecutions-meter.sqlExecutions}));
  expect(measured.httpOperations-meter.httpOperations).toBe(240);expect(measured.sqlExecutions-meter.sqlExecutions).toBeGreaterThan(0);
  const foreignContext=await page.context().browser()!.newContext({ignoreHTTPSErrors:true});
  try {const foreign=await foreignContext.newPage();await login(foreign,"two");expect((await foreign.request.get("/api/v1/bookings/"+receipt.bookingId+"/assignment")).status()).toBe(404);}finally{await foreignContext.close();}
  await page.getByRole("button",{name:"Obnoviť stav",exact:true}).click();await expect(page.getByRole("button",{name:"Zrušiť objednávku",exact:true})).toHaveCount(0);
  const rejected=await page.evaluate(async id=>{const m=await(await fetch("/api/v1/web/auth/csrf")).json(),csrf=decodeURIComponent(document.cookie.split("; ").find(c=>c.startsWith(m.cookieName+"="))!.split("=").slice(1).join("="));return (await fetch("/api/v1/bookings/"+id+"/cancel",{method:"POST",headers:{"X-XSRF-TOKEN":csrf,"Content-Type":"application/json"},body:"{}"})).status;},receipt.bookingId);expect(rejected).toBe(409);
  for(const [action,status] of [["arrive","ARRIVED"],["start","IN_PROGRESS"],["complete","COMPLETED"]]){await control("life-"+action);await page.clock.runFor(11000);await expect(rideStatus(page,status)).toBeVisible();if(status!=="COMPLETED")await expect(page.getByText("TEST04B",{exact:true})).toBeVisible();}
  await expect(payment(page)).toHaveText("SANDBOX · Platba úspešná.",{timeout:30000});
  const before=await control();await page.clock.runFor(60000);expect((await control()).detailGets).toBe(before.detailGets);
  // The completed ride keeps its participants; the live assignment itself is gone.
  await expect(page.getByText("TEST04B",{exact:true})).toBeVisible();expect((await page.request.get("/api/v1/bookings/"+receipt.bookingId+"/assignment")).status()).toBe(404);
  await page.getByRole("link",{name:"Späť na moje jazdy"}).click();await expect(page.getByRole("region",{name:"Aktuálne jazdy",exact:true})).toBeVisible();
  await expect(page.getByRole("link",{name:"Detail objednávky "+receipt.bookingId,exact:true})).toHaveCount(0);
  await page.getByRole("button",{name:"História jázd",exact:true}).click();await expect(page.getByRole("link",{name:"Detail objednávky "+receipt.bookingId,exact:true})).toBeVisible();
});
test("REAL concurrent ASSIGN and customer CANCEL reconcile to the single server winner",async({page})=>{
  test.skip(process.env.TAXIDO_NEXT_BOOKING_LIFECYCLE!=="yes","Explicit isolated lifecycle fixture required");
  await login(page);await profile(page);const receipt=await directBooking(page);await page.goto("/moje-jazdy/"+receipt.bookingId);await expect(searching(page)).toBeVisible();
  await control("life-offer");await page.getByRole("button",{name:"Zrušiť objednávku",exact:true}).click();
  await Promise.all([control("life-accept"),page.getByRole("button",{name:"Áno, požiadať o zrušenie"}).click()]);
  let winner="";await expect.poll(async()=>(winner=(await (await page.request.get("/api/v1/bookings/"+receipt.bookingId)).json()).status)).toMatch(/^(CANCELLED|ASSIGNED)$/);
  await page.reload();await expect(rideStatus(page,winner)).toBeVisible();
});


test("REAL direct detail clears on account switch and cross-tab logout without a recovery journal",async({page,context})=>{
  test.skip(process.env.TAXIDO_NEXT_BOOKING_LIFECYCLE!=="yes","Explicit isolated lifecycle fixture required");
  await login(page);await profile(page);const id=(await directBooking(page)).bookingId;
  await page.goto("/moje-jazdy/"+id);await expect(searching(page)).toBeVisible();expect(await page.evaluate(key=>sessionStorage.getItem(key),RECOVERY_KEY)).toBeNull();
  const other=await context.newPage();await login(other,"two");await expect(searching(page)).toHaveCount(0);await expect(page.locator(".driver-search")).toHaveCount(0);expect((await page.request.get("/api/v1/bookings/"+id)).status()).toBe(404);
  await other.getByRole("button",{name:"Odhlásenie",exact:true}).click();await other.getByRole("button",{name:"Odhlásiť sa",exact:false}).click();await expect(page.getByRole("heading",{name:"Prihláste sa na zobrazenie jazdy"})).toBeVisible();await other.close();
});
test("REAL I26 customer 204/200, real driver PUT, newer sample, expiry privacy and measured tracking load",async({page,browser,playwright})=>{
  test.skip(process.env.TAXIDO_NEXT_BOOKING_LIFECYCLE!=="yes","Isolated real lifecycle fixture required");
  await page.route("**/map-config.json",r=>r.fulfill({json:{enabled:true,provider:"google",browserApiKey:"synthetic-browser-key-for-tests",mapId:"1234567890abcdef",language:"sk",region:"SK"}}));
  await page.route("https://maps.googleapis.com/maps/api/js?*",r=>r.fulfill({contentType:"text/javascript",body:googleScript}));
  const mapStats=()=>page.evaluate(()=>{const c=(window as unknown as {__routeGoogle:{maps:number;libraries:string[];markers:{map:unknown;position:unknown;title:string}[]}}).__routeGoogle;return {maps:c?.maps??0,libraries:c?.libraries??[],driver:c?.markers.filter(m=>m.map && m.position && m.title==="Posledná overená poloha vodiča").length??0};});
  let gpsGets=0;page.on("request",r=>{if(r.method()==="GET" && new URL(r.url()).pathname.endsWith("/driver-location"))gpsGets++;});
  await control("life-release");await login(page);await profile(page);const receipt=await directBooking(page);
  await control("life-offer");await control("life-accept");await page.clock.setSystemTime(new Date());await page.goto("/moje-jazdy/"+receipt.bookingId);
  await expect(page.getByText("TEST04B",{exact:true})).toBeVisible();await page.getByRole("button",{name:"Sledovať vodiča",exact:true}).click();await expect(page.getByRole("button",{name:"Obnoviť stav",exact:true})).toBeEnabled();
  await expect(page.getByText("Aktuálna poloha vodiča nie je dostupná.",{exact:true})).toBeVisible();
  await page.getByRole("button",{name:"Zobraziť vodiča na mape",exact:true}).click();await expect.poll(async()=>(await mapStats()).maps).toBe(1);
  const initialGps=gpsGets;expect((await mapStats()).driver).toBe(0);
  const start=await control() as State & {httpOperations:number;sqlExecutions:number};
  for(let i=0;i<60;i++){const done=page.waitForResponse(r=>r.url().endsWith("/assignment") && r.status()===200);await page.clock.runFor(10000);await done;await expect(page.getByRole("button",{name:"Obnoviť stav",exact:true})).toBeEnabled();}
  const end=await control() as State & {httpOperations:number;sqlExecutions:number};
  console.log("TRACKING_10_MIN_204 "+JSON.stringify({cycles:60,http:end.httpOperations-start.httpOperations,sql:end.sqlExecutions-start.sqlExecutions}));
  expect((await mapStats()).maps).toBe(1);expect((await mapStats()).driver).toBe(0);expect((await mapStats()).libraries.sort()).toEqual(["maps","marker"].sort());expect(gpsGets-initialGps).toBe(30);
  console.log("TRACKING_MAP_FIXTURE_60_CYCLES "+JSON.stringify({initializations:1,remounts:0,gpsGets:gpsGets-initialGps}));
  expect(end.httpOperations-start.httpOperations).toBe(300);expect(end.sqlExecutions-start.sqlExecutions).toBeGreaterThan(0);
  await page.getByRole("button",{name:"Zavrieť mapu",exact:true}).click();await page.getByRole("button",{name:"Zobraziť vodiča na mape",exact:true}).click();await expect.poll(async()=>(await mapStats()).maps).toBe(2);
  const hiddenStart=await control() as State & {httpOperations:number;sqlExecutions:number}, hiddenGps=gpsGets;
  await page.evaluate(()=>{Object.defineProperty(document,"visibilityState",{configurable:true,value:"hidden"});document.dispatchEvent(new Event("visibilitychange"));});await page.clock.runFor(60000);
  const hiddenEnd=await control() as State & {httpOperations:number;sqlExecutions:number};expect(hiddenEnd.httpOperations-hiddenStart.httpOperations).toBe(0);expect(hiddenEnd.sqlExecutions-hiddenStart.sqlExecutions).toBe(0);expect(gpsGets).toBe(hiddenGps);expect((await mapStats()).maps).toBe(2);
  console.log("TRACKING_MAP_FIXTURE_HIDDEN "+JSON.stringify({seconds:60,http:0,sql:0,gpsGets:0,initializations:2}));
  await page.evaluate(()=>{Object.defineProperty(document,"visibilityState",{configurable:true,value:"visible"});document.dispatchEvent(new Event("visibilitychange"));});await expect(page.getByRole("button",{name:"Obnoviť stav",exact:true})).toBeEnabled();expect((await mapStats()).maps).toBe(2);
  await trackUpload(playwright,receipt.bookingId);await page.clock.setSystemTime(new Date());await page.reload();await expect(page.getByText("TEST04B",{exact:true})).toBeVisible();
  await page.getByRole("button",{name:"Sledovať vodiča",exact:true}).click();await expect(page.getByRole("heading",{name:"Poloha vodiča",exact:true})).toBeVisible();
  await page.getByRole("button",{name:"Zobraziť vodiča na mape",exact:true}).click();await expect.poll(async()=>(await mapStats()).driver).toBe(1);
  await expect(page.getByRole("button",{name:"Obnoviť stav",exact:true})).toBeEnabled();
  const meter200=await control() as State & {httpOperations:number;sqlExecutions:number};
  expect((await page.request.get("/api/v1/web/auth/me")).status()).toBe(200);expect((await page.request.get("/api/v1/bookings/"+receipt.bookingId+"/driver-location")).status()).toBe(200);
  const after200=await control() as State & {httpOperations:number;sqlExecutions:number};
  console.log("TRACKING_SINGLE_200 "+JSON.stringify({http:after200.httpOperations-meter200.httpOperations,sql:after200.sqlExecutions-meter200.sqlExecutions}));
  const first=await page.locator('[aria-label="Sledovanie vodiča"] time').getAttribute("datetime");
  const outsider=await browser.newContext({ignoreHTTPSErrors:true});
  try{const p=await outsider.newPage();await login(p,"two");expect((await p.request.get("/api/v1/bookings/"+receipt.bookingId+"/driver-location")).status()).toBe(404);}finally{await outsider.close();}
  // Real server upload policy requires ten seconds between distinct accepted samples.
  await new Promise(resolve=>setTimeout(resolve,10100));await trackUpload(playwright,receipt.bookingId,0.001);
  const nextSample=page.waitForResponse(r=>r.url().endsWith("/driver-location") && r.status()===200);
  await page.clock.runFor(21000);const newer=await (await nextSample).json();expect(typeof newer.longitude==="number" && newer.longitude!==0).toBe(true);await expect.poll(()=>page.locator('[aria-label="Sledovanie vodiča"] time').getAttribute("datetime")).not.toBe(first);
  await control("life-arrive");await page.clock.runFor(11000);await expect(page.getByRole("heading",{name:"Vodič dorazil",exact:true})).toBeVisible();
  await control("life-start");await page.clock.runFor(11000);await expect(page.getByRole("heading",{name:"Jazda prebieha",exact:true})).toBeVisible();
  await control("life-complete");await page.clock.runFor(11000);await expect(page.getByRole("heading",{name:"Jazda dokončená",exact:true})).toBeVisible();await expect(page.locator('[aria-label="Sledovanie vodiča"]')).toHaveCount(0);
  expect((await mapStats()).maps).toBe(1);expect((await mapStats()).driver).toBe(0);
  expect((await page.request.get("/api/v1/bookings/"+receipt.bookingId+"/driver-location")).status()).toBe(409);
});
test("REAL PostgreSQL GPS sample expires server-side and customer 204 contains no body",async({page,playwright})=>{
  test.skip(process.env.TAXIDO_NEXT_BOOKING_LIFECYCLE!=="yes","Isolated real lifecycle fixture required");
  await control("life-release");await login(page);await profile(page);const receipt=await directBooking(page);await control("life-offer");await control("life-accept");await trackUpload(playwright,receipt.bookingId);
  const path="/api/v1/bookings/"+receipt.bookingId+"/driver-location";expect((await page.request.get(path)).status()).toBe(200);
  await new Promise(resolve=>setTimeout(resolve,46000));const expired=await page.request.get(path);expect(expired.status()).toBe(204);expect((await expired.body()).length).toBe(0);
});

test("REAL map-selected coordinates through SDK fixture reach Spring quote and explicit CARD Booking",async({page})=>{
 await page.route("**/map-config.json",r=>r.fulfill({json:{enabled:true,provider:"google",browserApiKey:"synthetic-browser-key-for-tests",mapId:"1234567890abcdef",language:"sk",region:"SK"}}));
 await page.route("https://maps.googleapis.com/maps/api/js?*",r=>r.fulfill({contentType:"text/javascript",body:googleScript}));
 await login(page);await profile(page);const before=await control();await page.goto("/jazda");
 await openRouteMap(page,"pickup");
 async function pick(lat:number,lng:number){await page.evaluate(({lat,lng})=>{
  (window as unknown as {__routeGoogle:{instances:{emit:(n:string,e:unknown)=>void}[]}}).__routeGoogle.instances[0].emit("click",{latLng:{lat:()=>lat,lng:()=>lng}});
 },{lat,lng});}
 await pick(48.1,17.1);await page.getByRole("button",{name:"Potvrdiť miesto nástupu",exact:true}).click();
 await openRouteMap(page,"dest");await pick(48.2,17.2);
 await page.getByRole("button",{name:"Potvrdiť cieľ",exact:true}).click();
 await page.getByRole("button",{name:"Vybrať Economy",exact:true}).click();
 await page.getByRole("button",{name:"Pokračovať",exact:false}).click();
 await page.getByRole("button",{name:"Overiť aktuálnu cenu",exact:true}).click();
 await page.getByRole("button",{name:/Odsúhlasiť aktuálnu cenu/}).click();
 expect((await control()).booking).toBe(before.booking);
 await create(page);await confirmed(page);
 expect((await control()).booking-before.booking).toBe(1);
});

test("REAL CARD stays unpaid after completion until capture is verified, then persists through history and a new session",async({page,browser})=>{
  test.skip(process.env.TAXIDO_NEXT_BOOKING_LIFECYCLE!=="yes","Explicit isolated lifecycle fixture required");
  test.setTimeout(180000);
  await control("life-release");await login(page);await profile(page);await acceptedQuote(page);
  await create(page);await confirmed(page);const id=bookingIdFrom(page);
  await control("capture-hold");const before=await control();
  for(const action of ["offer","accept","arrive","start","complete"])await control("life-"+action);
  await expect.poll(async()=>(await control()).providerCaptures-before.providerCaptures).toBe(1);
  await page.reload();await expect(page.getByRole("heading",{name:"Jazda dokončená",exact:true})).toBeVisible();
  await expect(payment(page)).not.toContainText("Platba úspešná.");
  await control("capture-release");
  await expect.poll(async()=>(await (await page.request.get("/api/v1/bookings/"+id+"/payment")).json()).status,{timeout:120000}).toBe("CAPTURED");
  await page.reload();await expect(payment(page)).toHaveText("SANDBOX · Platba úspešná.");
  const fresh=await browser.newContext({ignoreHTTPSErrors:true});
  try{const p=await fresh.newPage();await login(p);await p.goto("/moje-jazdy/"+id);await expect(payment(p)).toHaveText("SANDBOX · Platba úspešná.");await p.goto("/moje-jazdy");await p.getByRole("button",{name:"História jázd",exact:true}).click();await expect(p.getByRole("link",{name:"Detail objednávky "+id,exact:true})).toBeVisible();}finally{await fresh.close();}
});

test("REAL cancelled provider authorization creates no Booking and returns to the accepted ride",async({page})=>{
  await login(page);await profile(page);await acceptedQuote(page);const before=await control("provider-cancel");
  await create(page);await expect(page.getByText("Platba nebola dokončená.",{exact:true})).toBeVisible({timeout:20000});
  await expect(page.getByText("Číslo objednávky",{exact:true})).toHaveCount(0);
  const after=await control();expect(after.booking).toBe(before.booking);expect(after.payment_intent-before.payment_intent).toBe(1);expect(after.providerCreates-before.providerCreates).toBe(1);
});
test("REAL uncertain provider result survives reload without a Booking or a second authorization",async({page})=>{
  test.setTimeout(180000);
  await login(page);await profile(page);await acceptedQuote(page);const before=await control("provider-lose-create");
  await create(page);await expect(verifying(page)).toBeVisible();const saved=await record(page);
  await expect.poll(async()=>(await control()).providerCreates-before.providerCreates).toBe(1);
  await page.reload();await expect(verifying(page)).toBeVisible();
  // The restored journal keeps reading the same intent on its own.
  for(let read=0;read<2;read++)await page.waitForResponse(r=>r.url().endsWith("/api/v1/payment-intents/"+saved.intentId) && r.request().method()==="GET",{timeout:70000});
  await expect(verifying(page)).toBeVisible();await expect(payButton(page)).toHaveCount(0);
  expect((await (await page.request.get("/api/v1/payment-intents/"+saved.intentId)).json()).status).toBe("UNKNOWN");
  const after=await control();expect(after.booking).toBe(before.booking);expect(after.createPosts-before.createPosts).toBe(1);expect(after.providerCreates-before.providerCreates).toBe(1);
  expect((await record(page)).idempotencyKey).toBe(saved.idempotencyKey);
});

test('REAL AUTOMATIC CARD customer ride uses the dispatch worker, DRIVER HTTP and verified capture',async({page,browser,playwright},testInfo)=>{
 test.skip(process.env.TAXIDO_NEXT_AUTOMATIC_RIDE!=='yes','Explicit isolated automatic HTTPS gate required');
 type RideEvidence={id:string;status:string;payment_method:string;payment_status:string;completed_at:string|null;settled_at:string|null;offers:number;system_offers:number;admin_offers:number;settlements:number};
 async function evidence():Promise<{matrixCalls:number;postgresVersion:string;rides:RideEvidence[]}>{
  const r=await fetch(fixture.control+'/booking-auto-state',{method:'POST',headers:{'X-Fixture-Key':fixture.controlKey}});expect(r.status).toBe(200);return r.json();
 }
 async function actor(email:string){
  const api=await playwright.request.newContext({baseURL:'http://127.0.0.1:18160/api/v1/'});
  const reply=await api.post('auth/login',{data:{email,password:fixture.password}});expect(reply.status()).toBe(200);
  const {accessToken}=await reply.json();await api.dispose();
  return playwright.request.newContext({baseURL:'http://127.0.0.1:18160/api/v1/',extraHTTPHeaders:{Authorization:'Bearer '+accessToken}});
 }
 const driver=await actor('driver@next-auth.example.test');
 try{
  expect((await driver.patch('drivers/me/presence',{data:{online:false}})).status()).toBe(200);
  await login(page);await profile(page);const quote=await acceptedQuote(page);
  await create(page);await confirmed(page);const bookingId=bookingIdFrom(page);
  expect((await evidence()).rides.find(r=>r.id===bookingId)?.offers).toBe(0);
  expect((await driver.patch('drivers/me/presence',{data:{online:true}})).status()).toBe(200);
  expect((await driver.put('drivers/me/location',{data:{latitude:48.1,longitude:17.1,accuracyMeters:5,observedAt:new Date().toISOString()}})).status()).toBe(200);
  let offerId='';
  await expect.poll(async()=>{
   const reply=await driver.get('drivers/me/offers');expect(reply.status()).toBe(200);
   const offer=(await reply.json()).items.find((o:{bookingId:string;actionable:boolean})=>o.bookingId===bookingId && o.actionable);offerId=offer?.offerId??'';return !!offer;
  },{timeout:15000}).toBe(true);
  const offered=(await evidence()).rides.find(r=>r.id===bookingId)!;expect(offered.system_offers).toBe(1);expect(offered.admin_offers).toBe(0);expect(offered.status).toBe('SEARCHING');
  expect((await driver.post('drivers/me/offers/'+offerId+'/accept')).status()).toBe(200);
  // Replay models a lost ACCEPT acknowledgement; it must preserve the same assignment.
  expect((await driver.post('drivers/me/offers/'+offerId+'/accept')).status()).toBe(200);
  await page.clock.runFor(11000);await expect(page.getByRole("heading",{name:"Vodič bol priradený",exact:true})).toBeVisible();await expect(page.getByText('AUTO05C',{exact:true})).toBeVisible();
  expect((await driver.put('drivers/me/bookings/'+bookingId+'/location',{data:{latitude:48.1001,longitude:17.1001,accuracyMeters:5,observedAt:new Date().toISOString()}})).status()).toBe(200);
  await page.getByRole('button',{name:'Sledovať vodiča',exact:true}).click();await expect(page.getByRole('heading',{name:'Poloha vodiča',exact:true})).toBeVisible();
  for(const [command,status] of [['arrive','ARRIVED'],['start','IN_PROGRESS'],['complete','COMPLETED']]){
   expect((await driver.post('drivers/me/bookings/'+bookingId+'/'+command)).status()).toBe(200);
   await page.getByRole('button',{name:'Obnoviť stav',exact:true}).click();await expect(rideStatus(page,status)).toBeVisible();
  }
  expect((await driver.post('admin/bookings/'+bookingId+'/refund',{data:{approvalReference:'BROWSER_GATE_DENIED'},headers:{'Idempotency-Key':crypto.randomUUID()}})).status()).toBe(403);
  await expect(payment(page)).toHaveText('SANDBOX · Platba úspešná.',{timeout:30000});
  await page.reload();await expect(payment(page)).toHaveText('SANDBOX · Platba úspešná.');
  const detail=await (await page.request.get('/api/v1/bookings/'+bookingId)).json();expect(detail.price).toMatchObject({tariffVersionId:quote.tariff.id,vehicleCategory:quote.tariff.vehicleCategory,currency:quote.currency,netTotal:quote.breakdown.netTotal,vatTotal:quote.breakdown.vatTotal,grossTotal:quote.breakdown.grossTotal});
  const fresh=await browser.newContext({ignoreHTTPSErrors:true});
  try{
   const p=await fresh.newPage();await login(p);await p.goto('/moje-jazdy');await p.getByRole('button',{name:'História jázd',exact:true}).click();
   await p.getByRole('link',{name:'Detail objednávky '+bookingId,exact:true}).click();await expect(p.getByRole('heading',{name:'Jazda dokončená',exact:true})).toBeVisible();await expect(payment(p)).toHaveText('SANDBOX · Platba úspešná.');
  }finally{await fresh.close();}
  const proof=await evidence(),ride=proof.rides.find(r=>r.id===bookingId)!;expect(proof.matrixCalls).toBeGreaterThan(0);expect(ride).toMatchObject({status:'COMPLETED',payment_method:'CARD',payment_status:'CAPTURED',offers:1,system_offers:1,admin_offers:0});expect(ride.completed_at).toBeTruthy();expect(ride.settled_at).toBeTruthy();
  const evidencePath=testInfo.outputPath('automatic-ride-evidence.json');writeFileSync(evidencePath,JSON.stringify({postgresVersion:proof.postgresVersion,matrixCalls:proof.matrixCalls,ride},null,2));
  await testInfo.attach('REAL_SPRING_E2E_SIMULATED_GOOGLE_MATRIX',{path:evidencePath,contentType:'application/json'});
 }finally{await driver.dispose();}
});

// Runs last: its seeded bookings are dated ahead of the wall clock.
test("REAL PostgreSQL discovery across independent browser contexts, owner scopes and tied keyset pages without local recovery",async({page,browser})=>{
  test.skip(process.env.TAXIDO_NEXT_BOOKING_LIFECYCLE!=="yes","Explicit isolated discovery fixture required");
  await login(page);await profile(page);
  const before=await control();await control("list-seed");const after=await control();
  expect(after.booking-before.booking).toBe(42);expect(after.snapshotParity).toBe(true);
  const active=await(await page.request.get("/api/v1/bookings?scope=ACTIVE&limit=50")).json(),history=await(await page.request.get("/api/v1/bookings?scope=HISTORY&limit=50")).json();
  expect(active.items.length).toBeGreaterThan(20);expect(history.items.length).toBeGreaterThan(20);
  expect(new Set(active.items.slice(0,21).map((i:{createdAt:string})=>i.createdAt)).size).toBe(1);
  const first=await(await page.request.get("/api/v1/bookings?scope=ACTIVE&limit=20")).json();
  expect(first.items).toHaveLength(20);expect(first.nextCursor).toBeTruthy();
  const second=await(await page.request.get("/api/v1/bookings?scope=ACTIVE&limit=20&cursor="+encodeURIComponent(first.nextCursor))).json();
  expect(new Set([...first.items,...second.items].map((i:{bookingId:string})=>i.bookingId)).size).toBe(active.items.length);
  const independent=await browser.newContext({ignoreHTTPSErrors:true});
  try {
    const fresh=await independent.newPage();await fresh.addInitScript(()=>localStorage.setItem("taxido.privacy-notice.v1",JSON.stringify({version:1,savedAt:Date.now()})));
    await login(fresh);expect(await fresh.evaluate(()=>sessionStorage.getItem("taxido.booking-recovery.v2"))).toBeNull();
    await fresh.goto("/moje-jazdy");await expect(fresh.locator(".customer-bookings .rideitem")).toHaveCount(20);
    await fresh.getByRole("button",{name:"Načítať ďalšie",exact:true}).click();await expect(fresh.locator(".customer-bookings .rideitem")).toHaveCount(active.items.length);
    const id=active.items[0].bookingId;
    await fresh.getByRole("link",{name:"Detail objednávky "+id,exact:true}).click();await expect(fresh).toHaveURL(new RegExp("/moje-jazdy/"+id+"$"));await expect(searching(fresh)).toBeVisible();await fresh.reload();await expect(searching(fresh)).toBeVisible();
    await fresh.goto("/moje-jazdy");await expect(fresh.locator(".customer-bookings .rideitem")).toHaveCount(20);
    await fresh.getByRole("button",{name:"História jázd",exact:true}).click();await expect(fresh.locator(".customer-bookings .rideitem")).toHaveCount(20);
    await fresh.getByRole("button",{name:"Načítať ďalšie",exact:true}).click();await expect(fresh.locator(".customer-bookings .rideitem")).toHaveCount(history.items.length);
    await fresh.reload();await expect(fresh.getByRole("region",{name:"Aktuálne jazdy",exact:true})).toBeVisible();await expect(fresh.locator(".customer-bookings .rideitem")).toHaveCount(20);
    await login(fresh,"two");await fresh.goto("/moje-jazdy");await expect(fresh.getByText("Momentálne nemáte aktívnu jazdu.")).toBeVisible();await fresh.getByRole("button",{name:"História jázd",exact:true}).click();await expect(fresh.getByText("História objednávok je prázdna.")).toBeVisible();
    expect((await fresh.request.get("/api/v1/bookings/"+id)).status()).toBe(404);
    await login(fresh);await fresh.goto("/moje-jazdy");await expect(fresh.locator(".customer-bookings .rideitem")).toHaveCount(20);
    const other=await independent.newPage();await login(other);await other.getByRole("button",{name:"Odhlásenie",exact:true}).click();await other.getByRole("button",{name:"Odhlásiť sa",exact:false}).click();
    await expect(fresh.getByRole("heading",{name:"Prihláste sa a pozrite si svoje jazdy"})).toBeVisible();await expect(fresh.locator(".customer-bookings .rideitem")).toHaveCount(0);await other.close();
  } finally {await independent.close();}
  const end=await control();expect(end.booking).toBe(after.booking);expect(end.createPosts).toBe(after.createPosts);
});
