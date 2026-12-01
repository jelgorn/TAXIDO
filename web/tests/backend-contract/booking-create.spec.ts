import { openRouteOptions } from "../fixtures/route-ui";
import { test, expect, type Page } from "@playwright/test";
import { rideOptionsFixture } from "../fixtures/ride-options.ts";
import { quoteFixture, quoteOwner } from "../fixtures/quote.ts";
import { bookingFixture, bookingCustomer } from "../fixtures/booking.ts";
import { RECOVERY_KEY, RETENTION_MS } from "../../src/features/booking/recovery.ts";
import AxeBuilder from "@axe-core/playwright";
async function fixture(page: Page) {
  const state = { paymentStatus:"AUTHORIZED", paymentMode:"GOPAY", methodFailure:false, gwUrl:null as string|null, intentId:"", ownerExpired:false, refreshOffline:false, refreshGate:null as Promise<void>|null, refreshes:0, intentReads:0, intentStatus:"BOOKING_CREATED", recoverOnReplay:false,cardEnabled:true, method:"CARD" as "CASH"|"CARD", posts: 0, created: false, lose: false, hideReads: false, badDetail: false, missingProfile: false, csrfFailure: false, status: "SEARCHING", keys: [] as string[] };
  await page.addInitScript(()=>localStorage.setItem("taxido.privacy-notice.v1",JSON.stringify({version:1,savedAt:Date.now()})));
  await page.route("**/map-config.json",r=>r.fulfill({json:{enabled:false}}));
  await page.route("**/api/v1/**",async route=>{
    const req = route.request(), path = new URL(req.url()).pathname;
    if(path==="/api/v1/payments/methods" && state.methodFailure)return route.fulfill({status:503,json:{code:"UNAVAILABLE"}});
    if(path==="/api/v1/payments/methods")return route.fulfill({json:{cash:false,card:state.cardEnabled,provider:"GOPAY"}});
    if(path.startsWith("/api/v1/payment-intents")) {
      if(req.method()==="POST") {
        const headers=await req.allHeaders();expect(headers["x-xsrf-token"]).toBe("token");expect(headers.authorization).toBeUndefined();state.posts++;state.keys.push(headers["idempotency-key"]);if(state.recoverOnReplay && state.posts>1){state.lose=false;state.hideReads=false;}
        if(!path.endsWith("/reconcile")) {const body=req.postDataJSON();expect(Object.keys(body).sort()).toEqual(["intentId","quoteId"]);expect(body.quoteId).toBe(quoteFixture().quoteId);state.intentId=body.intentId;}
        else state.intentStatus="BOOKING_CREATED";
        state.created=state.intentStatus==="BOOKING_CREATED";if(state.lose)return route.abort("failed");
      } else {state.intentReads++;if(state.hideReads)return route.fulfill({status:503,json:{code:"FIXTURE_UNAVAILABLE"}});}
      const b=bookingFixture(),q=quoteFixture();
      return route.fulfill({json:{intentId:state.intentId,quoteId:q.quoteId,method:"CARD",mode:"GOPAY",environment:"SANDBOX",gwUrl:state.gwUrl,amount:b.price.grossTotal,currency:"EUR",status:state.intentStatus,createdAt:b.createdAt,expiresAt:q.expiresAt,authorizedAt:state.created || state.intentStatus==="AUTHORIZED"?b.createdAt:null,bookingId:state.created?b.bookingId:null,revision:state.created?3:2}});
    }
    if(path.endsWith("/payment")){const b=bookingFixture();return route.fulfill({json:{paymentId:quoteOwner,bookingId:b.bookingId,method:state.method,mode:state.paymentMode,environment:state.paymentMode==="DEMO"?null:"SANDBOX",status:state.paymentStatus,amount:b.price.grossTotal,currency:"EUR",createdAt:b.createdAt,authorizedAt:b.createdAt,settledAt:["CAPTURED","REFUNDED","DEMO_SUCCEEDED"].includes(state.paymentStatus)?b.createdAt:null}});}
    if(path.endsWith("/csrf")) return route.fulfill({headers:state.csrfFailure?{}:{"set-cookie":"X=token; Path=/; SameSite=Lax"},json:{headerName:"X-XSRF-TOKEN",cookieName:state.csrfFailure?"Missing":"X"}});
    if(path.endsWith("/refresh")){
      state.refreshes++;const offline=state.refreshOffline;await state.refreshGate;
      if(offline)return route.abort("timedout");
      state.ownerExpired=false;return route.fulfill({status:204});
    }
    if(path.endsWith("/me") && path.includes("/auth/")) return state.ownerExpired
      ? route.fulfill({status:401,json:{code:"UNAUTHENTICATED"}})
      : route.fulfill({json:{accountId:quoteOwner,email:"fixture@example.test",roles:["CUSTOMER"]}});
    if(path==="/api/v1/customers/me") return route.fulfill({status:state.missingProfile?404:200,json:state.missingProfile?{code:"CUSTOMER_NOT_FOUND"}:{customerId:bookingCustomer,accountId:quoteOwner,firstName:"Fixture",lastName:"Customer",phoneNumber:"+421900123456",preferredLanguage:"sk",createdAt:new Date().toISOString(),updatedAt:new Date().toISOString()}});
    if(path==="/api/v1/public/ride-options") return route.fulfill({json:rideOptionsFixture()});
    if(path==="/api/v1/quotes") return route.fulfill({status:201,json:quoteFixture()});
    if(path==="/api/v1/bookings" && req.method()==="POST") {
      state.posts++; expect(req.postDataJSON()).toEqual({quoteId:quoteFixture().quoteId,paymentMethod:state.method}); const headers = await req.allHeaders(); expect(headers["x-xsrf-token"]).toBe("token"); expect(headers.authorization).toBeUndefined(); state.keys.push(headers["idempotency-key"]); state.created = true;
      if(state.lose) return route.abort("failed"); return route.fulfill({status:201,json:{...bookingFixture(),paymentMethod:state.method}});
    }
    if(path.startsWith("/api/v1/bookings") && req.method()==="GET") {
      if(state.hideReads) return route.fulfill({status:503,json:{code:"FIXTURE_UNAVAILABLE"}});
      const b = {...bookingFixture(),status:state.status,paymentMethod:state.method};
      if(path==="/api/v1/bookings") return route.fulfill({json:{items:state.created?[{bookingId:b.bookingId,quoteId:b.quoteId,status:b.status,createdAt:b.createdAt,paymentMethod:state.method,...b.price}]:[],nextCursor:null}});
      return route.fulfill({json:state.badDetail?{...b,customerId:"99999999-9999-4999-8999-999999999999"}:b});
    }
    return route.fulfill({status:404,json:{code:"UNEXPECTED_ENDPOINT"}});
  }); return state;
}
async function selection(page: Page) {
  await page.goto("/jazda"); await page.waitForLoadState("networkidle");
  for(const [label,lat,lon] of [["vyzdvihnutia","48.1","17.1"],["cieľa","48.2","17.2"]]) {
    await openRouteOptions(page); await page.getByText(`Zadať súradnice ${label}`,{exact:true}).click(); await page.getByLabel(`Šírka ${label}`,{exact:true}).fill(lat); await page.getByLabel(`Dĺžka ${label}`,{exact:true}).fill(lon); await page.getByRole("button",{name:`Overiť súradnice ${label}`,exact:true}).click();
  }
  await page.getByRole("button",{name:"Zobraziť jazdy"}).click(); await page.getByRole("button",{name:"Vybrať Comfort",exact:true}).click(); await page.getByRole("button",{name:"Pokračovať",exact:false}).click(); await expect(page).toHaveURL(/jazda\/potvrdenie$/);
}
async function accept(page: Page) {
  await selection(page); await page.getByRole("button",{name:"Overiť aktuálnu cenu",exact:true}).click(); await page.getByRole("button",{name:/Odsúhlasiť aktuálnu cenu/}).click();
}
const create = (page: Page) => page.getByRole("button",{name:"Pokračovať k platbe",exact:true});
test("BOOKING FIXTURE separate explicit CARD action, stable key, current GET and mobile accessibility",async({page})=>{
  const s = await fixture(page); await page.setViewportSize({width:390,height:844}); await accept(page); expect(s.posts).toBe(0); await create(page).dblclick(); await expect(page.getByRole("heading",{name:"Objednávka potvrdená"})).toBeVisible(); expect(s.posts).toBe(1); expect(s.keys[0]).toMatch(/^[0-9a-f-]{36}$/);
  expect(await page.evaluate(key=>sessionStorage.getItem(key),RECOVERY_KEY)).not.toMatch(/latitude|longitude|phoneNumber|grossTotal|contact/);
  expect(await page.evaluate(()=>document.documentElement.scrollWidth)).toBeLessThanOrEqual(390); expect((await new AxeBuilder({page}).include(".payment-panel").analyze()).violations).toEqual([]);
  await page.getByRole("button",{name:"Vybrať novú jazdu",exact:true}).click(); await expect(page).toHaveURL(/jazda$/); await page.goto("/jazda/potvrdenie"); await expect(page.getByText("Výber jazdy nie je platný")).toBeVisible(); expect(s.posts).toBe(1);
});
test("BOOKING FIXTURE lost response and reload never invent a new key or silently replay",async({page})=>{
  const s = await fixture(page); s.lose=true;s.hideReads=true; await accept(page); await create(page).click(); await expect(page.getByText("Výsledok objednávky zatiaľ nepoznáme.",{exact:false})).toBeVisible(); const key=s.keys[0];
  await page.reload(); await expect(page.getByText("Výsledok objednávky zatiaľ nepoznáme.",{exact:false})).toBeVisible(); expect(s.posts).toBe(1);
  s.recoverOnReplay=true;s.status="CANCELLED"; await page.getByRole("button",{name:"Zopakovať pôvodný pokus",exact:true}).click(); await expect(page.getByRole("heading",{name:"Objednávka zrušená",exact:true})).toBeVisible(); expect(s.posts).toBe(2); expect(s.keys).toEqual([key,key]);
});
test("BOOKING FIXTURE a valid receipt does not confirm until current detail validates",async({page})=>{
  const s = await fixture(page);s.hideReads=true; await accept(page); await create(page).click(); await expect(page.getByText("Výsledok objednávky zatiaľ nepoznáme.",{exact:false})).toBeVisible(); await page.reload(); await expect(page.getByRole("heading",{name:"Vaša objednávka"})).toBeVisible();
  s.hideReads=false;s.badDetail=true; await page.getByRole("button",{name:"Skontrolovať stav",exact:true}).click(); await expect(page.getByText("Výsledok objednávky zatiaľ nepoznáme.",{exact:false})).toBeVisible(); await expect(page.getByText(bookingFixture().bookingId,{exact:true})).toHaveCount(0); expect(s.posts).toBe(1);
  s.badDetail=false; await page.getByRole("button",{name:"Skontrolovať stav",exact:true}).click(); await expect(page.getByRole("heading",{name:"Objednávka potvrdená"})).toBeVisible(); expect(s.posts).toBe(1);
});
test("BOOKING FIXTURE missing profile does not allocate metadata or POST and uses existing account route",async({page})=>{
  const s=await fixture(page);s.missingProfile=true;await accept(page);await create(page).click();await expect(page.getByText("Doplňte svoje údaje v účte",{exact:false})).toBeVisible();expect(s.posts).toBe(0);expect(await page.evaluate(key=>sessionStorage.getItem(key),RECOVERY_KEY)).toBeNull();await page.getByRole("button",{name:"Doplniť zákaznícky profil v účte",exact:true}).click();await expect(page).toHaveURL(/ucet$/);
});
test("BOOKING FIXTURE durable-storage failure blocks create before POST",async({page})=>{
  const s=await fixture(page);await page.addInitScript(key=>{const original=Storage.prototype.setItem;Storage.prototype.setItem=function(k,v){if(k===key)throw new DOMException("quota","QuotaExceededError");return original.call(this,k,v);};},RECOVERY_KEY);
  await accept(page);await create(page).click();await expect(page.getByText("Objednávku sa nepodarilo bezpečne uložiť.",{exact:false})).toBeVisible();expect(s.posts).toBe(0);
});
test("BOOKING FIXTURE CSRF failure cannot turn saved intent into successful creation",async({page})=>{
  const s=await fixture(page);await accept(page);s.csrfFailure=true;await create(page).click();await expect(page.getByText("Výsledok objednávky zatiaľ nepoznáme.",{exact:false})).toBeVisible();expect(s.posts).toBe(0);await expect(page.getByRole("heading",{name:"Objednávka potvrdená"})).toHaveCount(0);
});
for(const kind of ["expired","corrupt"] as const) test(`BOOKING FIXTURE ${kind} recovery fails closed after reload`,async({page})=>{
  const s=await fixture(page);s.lose=true;s.hideReads=true;await accept(page);await create(page).click();await expect(page.getByText("Výsledok objednávky zatiaľ nepoznáme.",{exact:false})).toBeVisible();
  await page.evaluate(({key,kind,ttl})=>{if(kind==="corrupt")sessionStorage.setItem(key,"{bad");else{const d=JSON.parse(sessionStorage.getItem(key)!);d.records[0].createdAt=new Date(Date.now()-ttl-1).toISOString();sessionStorage.setItem(key,JSON.stringify(d));}},{key:RECOVERY_KEY,kind,ttl:RETENTION_MS});
  await page.reload();await expect(page.getByText(kind==="expired"?"Výsledok staršej objednávky nevieme overiť.":"Údaje objednávky sa nepodarilo obnoviť.",{exact:false})).toBeVisible();await expect(page.getByRole("button",{name:"Zopakovať pôvodný pokus",exact:true})).toHaveCount(0);expect(s.posts).toBe(1);
});
test("BOOKING FIXTURE unresolved recovery blocks a replacement intent across navigation",async({page})=>{
  const s=await fixture(page);s.lose=true;s.hideReads=true;await accept(page);await create(page).click();await expect(page.getByText("Výsledok objednávky zatiaľ nepoznáme.",{exact:false})).toBeVisible();const key=s.keys[0];await page.goto("/");await expect(page.getByRole("button",{name:"Skontrolovať objednávku",exact:true})).toBeVisible();await selection(page);await expect(page.getByRole("button",{name:"Overiť aktuálnu cenu",exact:true})).toHaveCount(0);expect(s.posts).toBe(1);expect(s.keys).toEqual([key]);
});

for(const width of [390,768,1440])test('PAYMENT FIXTURE method choice, durable CARD binding and status at '+width,async({page})=>{
 const s=await fixture(page);s.cardEnabled=true;s.method='CARD';await page.setViewportSize({width,height:900});await accept(page);
 await expect(page.getByRole('radio')).toHaveCount(0);expect(s.posts).toBe(0);
 await page.getByRole('button',{name:'Pokračovať k platbe',exact:true}).click();await expect(page.getByRole('heading',{name:'Objednávka potvrdená'})).toBeVisible();expect(s.posts).toBe(1);
 expect(await page.evaluate(key=>JSON.parse(sessionStorage.getItem(key)!).records[0].paymentMethod,RECOVERY_KEY)).toBe('CARD');
 await page.getByRole('link',{name:'Zobraziť stav objednávky',exact:true}).click();await expect(page.getByText('Suma je rezervovaná na karte.',{exact:true})).toBeVisible();
 expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true);expect((await new AxeBuilder({page}).include('main').analyze()).violations).toEqual([]);
});
test('PAYMENT FIXTURE lost CARD acknowledgement replays original method and key after reload',async({page})=>{
 const s=await fixture(page);s.cardEnabled=true;s.method='CARD';s.lose=true;s.hideReads=true;await accept(page);await expect(page.getByRole('radio')).toHaveCount(0);
 await page.getByRole('button',{name:'Pokračovať k platbe',exact:true}).click();await expect(page.getByText('Výsledok objednávky zatiaľ nepoznáme.',{exact:false})).toBeVisible();const key=s.keys[0];await page.reload();expect(s.posts).toBe(1);
 s.recoverOnReplay=true;await expect(page.getByText("Výsledok objednávky zatiaľ nepoznáme.",{exact:false})).toBeVisible();await page.getByRole('button',{name:'Zopakovať pôvodný pokus',exact:true}).click();await expect(page.getByRole('heading',{name:'Objednávka potvrdená'})).toBeVisible();expect(s.keys).toEqual([key,key]);
});
test('PAYMENT FIXTURE private capability off never offers usable CARD',async({page})=>{
 const s=await fixture(page);s.cardEnabled=false;await accept(page);await expect(page.getByRole('radio')).toHaveCount(0);await expect(create(page)).toHaveCount(0);await expect(page.getByText("Platba kartou momentálne nie je dostupná.",{exact:false})).toBeVisible();expect(s.posts).toBe(0);
 await expect(page.locator("main")).not.toContainText("Hotovosť");await expect(page.getByRole("button",{name:"Hotovosť · nedostupná",exact:true})).toHaveCount(0);expect(s.posts).toBe(0);
});

for(const [status,message] of [["REJECTED","Platba neprešla."],["UNKNOWN","Čakáme na potvrdenie platby."],["EXPIRED","Platba vypršala."]] as const)test('PAYMENT INTENT '+status+' has no Booking or ride history',async({page})=>{
 const s=await fixture(page);s.cardEnabled=true;s.method="CARD";s.intentStatus=status;await accept(page);await expect(page.getByRole("radio")).toHaveCount(0);await page.getByRole("button",{name:"Pokračovať k platbe",exact:true}).click();
 await expect(page.getByText(message,{exact:false})).toBeVisible();await expect(page.getByText("Číslo objednávky",{exact:true})).toHaveCount(0);expect(s.created).toBe(false);expect(s.posts).toBe(1);
 if(status==="UNKNOWN"){await page.getByRole("button",{name:"Overiť výsledok autorizácie",exact:true}).click();await expect(page.getByRole("heading",{name:"Objednávka potvrdená"})).toBeVisible();}
 else await expect(page.getByRole("button",{name:"Vybrať novú jazdu"})).toBeVisible();
});


test("GOPAY CONTRACT pending hosted checkout and forged return parameters cannot confirm a Booking",async({page})=>{
 const s=await fixture(page);s.cardEnabled=true;s.method="CARD";s.intentStatus="PENDING_AUTHORIZATION";s.gwUrl="https://gw.sandbox.gopay.com/gw/v3/checkout?token=contract-test";
 await accept(page);await expect(page.getByRole("radio")).toHaveCount(0);
 await page.getByRole("button",{name:"Pokračovať k platbe",exact:true}).click();
 await expect(page.getByRole("link",{name:"Pokračovať k platbe",exact:true})).toHaveAttribute("href",s.gwUrl);
 await expect(page.getByText("Číslo objednávky",{exact:true})).toHaveCount(0);
 await page.goto("/platba/navrat?id=3000000001&parent_id=42&state=PAID");
 await expect(page).toHaveURL(/\/jazda\/potvrdenie$/);
 await page.getByRole("button",{name:"Skontrolovať stav",exact:true}).click();
 await expect(page.getByRole("heading",{name:"Objednávka potvrdená"})).toHaveCount(0);
 expect(s.created).toBe(false);expect(s.posts).toBe(1);
});

for(const [status,label] of [["AUTHORIZED","Suma je rezervovaná na karte."],["CAPTURED","Platba bola úspešná."],["VOIDED","Rezervácia sumy bola zrušená."],["RECONCILIATION_REQUIRED","Čakáme na potvrdenie platby."],["DEMO_SUCCEEDED","Ukážková platba · bez úhrady"]])test('PAYMENT UI FIXTURE '+status+' is truthful',async({page})=>{
 const s=await fixture(page);s.paymentStatus=status;s.paymentMode=status.startsWith("DEMO")?"DEMO":"GOPAY";
 await accept(page);await create(page).click();await expect(page.getByRole("heading",{name:"Objednávka potvrdená",exact:true})).toBeVisible();
 await expect(page.getByText(label,{exact:true})).toBeVisible();
 if(status!=="CAPTURED")await expect(page.getByText("Platba bola úspešná.",{exact:true})).toHaveCount(0);
 if(status.startsWith("DEMO"))await expect(page.getByText("Demo · bez skutočnej úhrady.",{exact:true})).toBeVisible();
 expect(s.posts).toBe(1);
});
test('PAYMENT UI capability outage retries only the capability read and retains changed price',async({page})=>{
 const s=await fixture(page);s.methodFailure=true;await accept(page);
 await expect(create(page)).toHaveCount(0);await expect(page.getByText("Platba kartou momentálne nie je dostupná.",{exact:false})).toBeVisible();
 await expect(page.getByText("Predchádzajúci odhad",{exact:false})).toBeVisible();s.methodFailure=false;
 await page.getByRole("button",{name:"Skúsiť znova",exact:true}).click();await expect(create(page)).toBeVisible();expect(s.posts).toBe(0);
});

test("payment intent polling recovers an expired owner preflight without another financial POST",async({page})=>{
  const s=await fixture(page);s.intentStatus="PENDING_AUTHORIZATION";
  await page.clock.install();await accept(page);
  await create(page).click();
  await expect(page.getByText("Čakáme na potvrdenie platby.",{exact:false})).toBeVisible();
  await expect.poll(()=>s.intentReads).toBeGreaterThanOrEqual(1);
  const reads=s.intentReads;
  s.ownerExpired=true;s.intentStatus="AUTHORIZED";
  await page.clock.runFor(3001);
  await expect(page.getByText("Suma je rezervovaná na karte.",{exact:false})).toBeVisible();
  expect(s.refreshes).toBe(1);expect(s.posts).toBe(1);expect(s.intentReads).toBeGreaterThan(reads);
  s.intentStatus="BOOKING_CREATED";s.created=true;await page.clock.runFor(3001);
  await expect(page.getByRole("heading",{name:"Objednávka potvrdená"})).toBeVisible();
  expect(s.refreshes).toBe(1);expect(s.posts).toBe(1);
});

for(const online of ["during","after"] as const) test("online "+online+" refresh timeout resumes payment polling in the open checkout",async({page})=>{
  const s=await fixture(page);s.intentStatus="PENDING_AUTHORIZATION";
  await page.clock.install();await accept(page);
  await create(page).click();
  await expect(page.getByText("Čakáme na potvrdenie platby.",{exact:false})).toBeVisible();
  await expect.poll(()=>s.intentReads).toBeGreaterThanOrEqual(1);
  s.ownerExpired=true;s.refreshOffline=true;
  let release!:()=>void;
  if(online==="during")s.refreshGate=new Promise<void>(resolve=>{release=resolve;});
  await page.clock.runFor(3001);await expect.poll(()=>s.refreshes).toBe(1);
  if(online==="after")await expect(page.getByText("Server nie je dostupný. Skúste to znova.",{exact:true})).toBeVisible();
  const reads=s.intentReads;
  s.refreshOffline=false;s.intentStatus="BOOKING_CREATED";s.created=true;
  await page.evaluate(()=>window.dispatchEvent(new Event("online")));
  if(online==="during"){s.refreshGate=null;release();}
  await expect(page.getByRole("heading",{name:"Objednávka potvrdená"})).toBeVisible();
  expect(s.refreshes).toBe(2);expect(s.intentReads).toBeGreaterThan(reads);expect(s.posts).toBe(1);
});

test("an accepted quote that expires while offline cannot create a payment after online recovery",async({page})=>{
  const s=await fixture(page);await page.clock.install();await accept(page);
  await expect(create(page)).toBeVisible();
  s.ownerExpired=true;s.refreshOffline=true;
  await page.evaluate(()=>window.dispatchEvent(new Event("focus")));
  await expect(page.getByText("Server nie je dostupný. Skúste to znova.",{exact:true})).toBeVisible();
  await page.clock.runFor(301000);
  s.refreshOffline=false;
  await page.evaluate(()=>window.dispatchEvent(new Event("online")));
  await expect(page.getByRole("button",{name:"Overiť cenu znova",exact:true})).toBeVisible();
  await expect(create(page)).toHaveCount(0);expect(s.posts).toBe(0);
  expect(await page.evaluate(key=>sessionStorage.getItem(key),RECOVERY_KEY)).toBeNull();
});
