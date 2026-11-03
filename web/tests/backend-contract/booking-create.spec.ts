import { test, expect, type Page } from "@playwright/test";
import { rideOptionsFixture } from "../fixtures/ride-options.ts";
import { quoteFixture, quoteOwner } from "../fixtures/quote.ts";
import { bookingFixture, bookingCustomer } from "../fixtures/booking.ts";
import { RECOVERY_KEY, RETENTION_MS } from "../../src/features/booking/recovery.ts";
import AxeBuilder from "@axe-core/playwright";
async function fixture(page: Page) {
  const state = { intentId:"", intentStatus:"BOOKING_CREATED", demo:false, method:"CASH" as "CASH"|"CARD", posts: 0, created: false, lose: false, hideReads: false, badDetail: false, missingProfile: false, csrfFailure: false, status: "SEARCHING", keys: [] as string[] };
  await page.addInitScript(()=>localStorage.setItem("taxido.privacy-notice.v1",JSON.stringify({version:1,savedAt:Date.now()})));
  await page.route("**/map-config.json",r=>r.fulfill({json:{enabled:false}}));
  await page.route("**/api/v1/**",async route=>{
    const req = route.request(), path = new URL(req.url()).pathname;
    if(path==="/api/v1/payments/methods")return route.fulfill({json:{demoCard:state.demo}});
    if(path.startsWith("/api/v1/payment-intents")) {
      if(req.method()==="POST") {
        const headers=await req.allHeaders();expect(headers["x-xsrf-token"]).toBe("token");expect(headers.authorization).toBeUndefined();state.posts++;state.keys.push(headers["idempotency-key"]);
        if(!path.endsWith("/reconcile")) {const body=req.postDataJSON();expect(Object.keys(body).sort()).toEqual(["intentId","quoteId"]);expect(body.quoteId).toBe(quoteFixture().quoteId);state.intentId=body.intentId;}
        else state.intentStatus="BOOKING_CREATED";
        state.created=state.intentStatus==="BOOKING_CREATED";if(state.lose)return route.abort("failed");
      } else if(state.hideReads)return route.fulfill({status:503,json:{code:"FIXTURE_UNAVAILABLE"}});
      const b=bookingFixture(),q=quoteFixture();
      return route.fulfill({json:{intentId:state.intentId,quoteId:q.quoteId,method:"CARD",mode:"DEMO",amount:b.price.grossTotal,currency:"EUR",status:state.intentStatus,createdAt:b.createdAt,expiresAt:q.expiresAt,authorizedAt:state.created?b.createdAt:null,bookingId:state.created?b.bookingId:null,revision:state.created?3:2}});
    }
    if(path.endsWith("/payment")){const b=bookingFixture();return route.fulfill({json:{paymentId:state.demo?quoteOwner:null,bookingId:b.bookingId,method:state.method,mode:state.demo?"DEMO":"NONE",status:state.demo?(state.method==="CARD"?"DEMO_AUTHORIZED":"UNSETTLED"):"UNRECORDED",amount:b.price.grossTotal,currency:"EUR",createdAt:b.createdAt,authorizedAt:state.method==="CARD"?b.createdAt:null,settledAt:null}});}
    if(path.endsWith("/csrf")) return route.fulfill({headers:state.csrfFailure?{}:{"set-cookie":"X=token; Path=/; SameSite=Lax"},json:{headerName:"X-XSRF-TOKEN",cookieName:state.csrfFailure?"Missing":"X"}});
    if(path.endsWith("/me") && path.includes("/auth/")) return route.fulfill({json:{accountId:quoteOwner,email:"fixture@example.test",roles:["CUSTOMER"]}});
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
    await page.getByText(`Zadať súradnice ${label}`,{exact:true}).click(); await page.getByLabel(`Šírka ${label}`,{exact:true}).fill(lat); await page.getByLabel(`Dĺžka ${label}`,{exact:true}).fill(lon); await page.getByRole("button",{name:`Overiť súradnice ${label}`,exact:true}).click();
  }
  await page.getByRole("button",{name:"Vybrať jazdu"}).click(); await page.getByRole("button",{name:"Vypočítať cenu",exact:true}).click(); await page.getByRole("button",{name:"Vybrať Comfort",exact:true}).click(); await page.getByRole("button",{name:"Pokračovať k ponuke",exact:false}).click(); await expect(page).toHaveURL(/jazda\/potvrdenie$/);
}
async function accept(page: Page) {
  await selection(page); await page.getByRole("button",{name:"Overiť aktuálnu cenu",exact:true}).click(); await page.getByRole("button",{name:/Odsúhlasiť aktuálnu cenu/}).click();
}
const create = (page: Page) => page.getByRole("button",{name:"Vytvoriť objednávku · CASH",exact:true});
test("BOOKING FIXTURE separate explicit CASH action, stable key, current GET and mobile accessibility",async({page})=>{
  const s = await fixture(page); await page.setViewportSize({width:390,height:844}); await accept(page); expect(s.posts).toBe(0); await create(page).dblclick(); await expect(page.getByRole("heading",{name:"Objednávka overená serverom"})).toBeVisible(); expect(s.posts).toBe(1); expect(s.keys[0]).toMatch(/^[0-9a-f-]{36}$/);
  expect(await page.evaluate(key=>sessionStorage.getItem(key),RECOVERY_KEY)).not.toMatch(/latitude|longitude|phoneNumber|grossTotal|contact/);
  expect(await page.evaluate(()=>document.documentElement.scrollWidth)).toBeLessThanOrEqual(390); expect((await new AxeBuilder({page}).include(".payment-panel").analyze()).violations).toEqual([]);
  await page.getByRole("button",{name:"Začať nový samostatný výber jazdy",exact:true}).click(); await expect(page).toHaveURL(/jazda$/); await page.goto("/jazda/potvrdenie"); await expect(page.getByText("Výber jazdy nie je platný")).toBeVisible(); expect(s.posts).toBe(1);
});
test("BOOKING FIXTURE lost response and reload never invent a new key or silently replay",async({page})=>{
  const s = await fixture(page); s.lose=true;s.hideReads=true; await accept(page); await create(page).click(); await expect(page.getByText("Výsledok objednávky zostáva neistý.",{exact:false})).toBeVisible(); const key=s.keys[0];
  await page.reload(); await expect(page.getByText("Predchádzajúci pokus môže byť dokončený.",{exact:false})).toBeVisible(); expect(s.posts).toBe(1);
  s.lose=false;s.hideReads=false;s.status="CANCELLED"; await page.getByRole("button",{name:"Zopakovať pôvodné potvrdenie CASH",exact:true}).click(); await expect(page.getByText("CANCELLED",{exact:true})).toBeVisible(); expect(s.posts).toBe(2); expect(s.keys).toEqual([key,key]);
});
test("BOOKING FIXTURE a valid receipt does not confirm until current detail validates",async({page})=>{
  const s = await fixture(page);s.hideReads=true; await accept(page); await create(page).click(); await expect(page.getByText("Výsledok objednávky zostáva neistý.",{exact:false})).toBeVisible(); await page.reload(); await expect(page.getByRole("heading",{name:"Overenie výsledku objednávky"})).toBeVisible();
  s.hideReads=false;s.badDetail=true; await page.getByRole("button",{name:"Overiť aktuálny stav cez GET",exact:true}).click(); await expect(page.getByText("Výsledok objednávky zostáva neistý.",{exact:false})).toBeVisible(); await expect(page.getByText(bookingFixture().bookingId,{exact:true})).toHaveCount(0); expect(s.posts).toBe(1);
  s.badDetail=false; await page.getByRole("button",{name:"Overiť aktuálny stav cez GET",exact:true}).click(); await expect(page.getByRole("heading",{name:"Objednávka overená serverom"})).toBeVisible(); expect(s.posts).toBe(1);
});
test("BOOKING FIXTURE missing profile does not allocate metadata or POST and uses existing account route",async({page})=>{
  const s=await fixture(page);s.missingProfile=true;await accept(page);await create(page).click();await expect(page.getByText("Najprv doplňte platný zákaznícky profil",{exact:false})).toBeVisible();expect(s.posts).toBe(0);expect(await page.evaluate(key=>sessionStorage.getItem(key),RECOVERY_KEY)).toBeNull();await page.getByRole("button",{name:"Doplniť zákaznícky profil v účte",exact:true}).click();await expect(page).toHaveURL(/ucet$/);
});
test("BOOKING FIXTURE durable-storage failure blocks create before POST",async({page})=>{
  const s=await fixture(page);await page.addInitScript(key=>{const original=Storage.prototype.setItem;Storage.prototype.setItem=function(k,v){if(k===key)throw new DOMException("quota","QuotaExceededError");return original.call(this,k,v);};},RECOVERY_KEY);
  await accept(page);await create(page).click();await expect(page.getByText("Kľúč sa nepodarilo bezpečne uložiť.",{exact:false})).toBeVisible();expect(s.posts).toBe(0);
});
test("BOOKING FIXTURE CSRF failure cannot turn saved intent into successful creation",async({page})=>{
  const s=await fixture(page);await accept(page);s.csrfFailure=true;await create(page).click();await expect(page.getByText("Výsledok objednávky zostáva neistý.",{exact:false})).toBeVisible();expect(s.posts).toBe(0);await expect(page.getByRole("heading",{name:"Objednávka overená serverom"})).toHaveCount(0);
});
for(const kind of ["expired","corrupt"] as const) test(`BOOKING FIXTURE ${kind} recovery fails closed after reload`,async({page})=>{
  const s=await fixture(page);s.lose=true;s.hideReads=true;await accept(page);await create(page).click();await expect(page.getByText("Výsledok objednávky zostáva neistý.",{exact:false})).toBeVisible();
  await page.evaluate(({key,kind,ttl})=>{if(kind==="corrupt")sessionStorage.setItem(key,"{bad");else{const d=JSON.parse(sessionStorage.getItem(key)!);d.records[0].createdAt=new Date(Date.now()-ttl-1).toISOString();sessionStorage.setItem(key,JSON.stringify(d));}},{key:RECOVERY_KEY,kind,ttl:RETENTION_MS});
  await page.reload();await expect(page.getByText(kind==="expired"?"Recovery údaje vypršali.":"Recovery úložisko nie je bezpečne dostupné",{exact:false})).toBeVisible();await expect(page.getByRole("button",{name:"Zopakovať pôvodné potvrdenie CASH",exact:true})).toHaveCount(0);expect(s.posts).toBe(1);
});
test("BOOKING FIXTURE unresolved recovery blocks a replacement intent across navigation",async({page})=>{
  const s=await fixture(page);s.lose=true;s.hideReads=true;await accept(page);await create(page).click();await expect(page.getByText("Výsledok objednávky zostáva neistý.",{exact:false})).toBeVisible();const key=s.keys[0];await page.goto("/");await expect(page.getByRole("button",{name:"Otvoriť overenie objednávky",exact:true})).toBeVisible();await selection(page);await expect(page.getByRole("button",{name:"Overiť aktuálnu cenu",exact:true})).toHaveCount(0);expect(s.posts).toBe(1);expect(s.keys).toEqual([key]);
});

for(const width of [390,768,1440])test('PAYMENT FIXTURE method choice, durable CARD binding and status at '+width,async({page})=>{
 const s=await fixture(page);s.demo=true;s.method='CARD';await page.setViewportSize({width,height:900});await accept(page);
 await page.getByRole('radio',{name:/Kartou \(DEMO\)/}).check();await page.getByRole('radio',{name:'Hotovosť',exact:true}).check();await page.getByRole('radio',{name:/Kartou \(DEMO\)/}).check();expect(s.posts).toBe(0);
 await page.getByRole('button',{name:'Vytvoriť objednávku · CARD (DEMO)',exact:true}).click();await expect(page.getByRole('heading',{name:'Objednávka overená serverom'})).toBeVisible();expect(s.posts).toBe(1);
 expect(await page.evaluate(key=>JSON.parse(sessionStorage.getItem(key)!).records[0].paymentMethod,RECOVERY_KEY)).toBe('CARD');
 await page.getByRole('link',{name:'Zobraziť stav objednávky',exact:true}).click();await expect(page.getByText('Demo autorizácia karty',{exact:true})).toBeVisible();
 expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true);expect((await new AxeBuilder({page}).include('main').analyze()).violations).toEqual([]);
});
test('PAYMENT FIXTURE lost CARD acknowledgement replays original method and key after reload',async({page})=>{
 const s=await fixture(page);s.demo=true;s.method='CARD';s.lose=true;s.hideReads=true;await accept(page);await page.getByRole('radio',{name:/Kartou \(DEMO\)/}).check();
 await page.getByRole('button',{name:'Vytvoriť objednávku · CARD (DEMO)',exact:true}).click();await expect(page.getByText('Výsledok objednávky zostáva neistý.',{exact:false})).toBeVisible();const key=s.keys[0];await page.reload();expect(s.posts).toBe(1);
 s.lose=false;s.hideReads=false;await page.getByRole('button',{name:'Zopakovať pôvodné potvrdenie CARD',exact:true}).click();await expect(page.getByRole('heading',{name:'Objednávka overená serverom'})).toBeVisible();expect(s.keys).toEqual([key,key]);
});
test('PAYMENT FIXTURE private capability off never offers usable CARD',async({page})=>{
 await fixture(page);await accept(page);await expect(page.getByRole('radio',{name:/Kartou/})).toHaveCount(0);await expect(create(page)).toBeVisible();
});

for(const [status,message] of [["REJECTED","Demo autorizácia bola zamietnutá."],["UNKNOWN","Overujeme výsledok demo autorizácie."],["EXPIRED","Platobný zámer vypršal."]] as const)test('PAYMENT INTENT '+status+' has no Booking or ride history',async({page})=>{
 const s=await fixture(page);s.demo=true;s.method="CARD";s.intentStatus=status;await accept(page);await page.getByRole("radio",{name:/Kartou \(DEMO\)/}).check();await page.getByRole("button",{name:"Vytvoriť objednávku · CARD (DEMO)",exact:true}).click();
 await expect(page.getByText(message,{exact:false})).toBeVisible();await expect(page.getByText("Booking ID",{exact:true})).toHaveCount(0);expect(s.created).toBe(false);expect(s.posts).toBe(1);
 if(status==="UNKNOWN"){await page.getByRole("button",{name:"Overiť výsledok autorizácie",exact:true}).click();await expect(page.getByRole("heading",{name:"Objednávka overená serverom"})).toBeVisible();}
 else await expect(page.getByRole("button",{name:"Začať nový samostatný výber jazdy"})).toBeVisible();
});
