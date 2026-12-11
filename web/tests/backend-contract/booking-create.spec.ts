import { readFileSync } from "node:fs";
import { selectFixtureLocation } from "../fixtures/route-ui";
import { test, expect, type Page } from "@playwright/test";
import { rideOptionsFixture } from "../fixtures/ride-options.ts";
import { quoteFixture, quoteOwner } from "../fixtures/quote.ts";
import { bookingFixture, bookingCustomer } from "../fixtures/booking.ts";
import { RECOVERY_KEY, RETENTION_MS } from "../../src/features/booking/recovery.ts";
import AxeBuilder from "@axe-core/playwright";
async function fixture(page: Page) {
  const state = { paymentStatus:"AUTHORIZED", paymentMode:"GOPAY", methodFailure:false, gwUrl:null as string|null, intentId:"", ownerExpired:false, refreshOffline:false, refreshGate:null as Promise<void>|null, refreshes:0, intentReads:0, intentStatus:"BOOKING_CREATED", recoverOnReplay:false,cardEnabled:true, method:"CARD" as "CASH"|"CARD", posts: 0, created: false, lose: false, hideReads: false, badDetail: false, missingProfile: false, csrfFailure: false, status: "SEARCHING", keys: [] as string[] };
  const control = {
    csrfGate: null as Promise<void> | null, csrfHoldAt: 0, csrfRequests: 0, readGate: null as Promise<void> | null,
    retryAfter: null as string | null, retryStatus:429, intentData401: false, profileData401: false, quoteId: quoteFixture().quoteId,
    quoteNowOffset: 0,
  };
  await page.addInitScript(()=>localStorage.setItem("taxido.privacy-notice.v1",JSON.stringify({version:1,savedAt:Date.now()})));
  await page.route("**/map-config.json",r=>r.fulfill({json:{enabled:false}}));
  await page.route("**/api/v1/**",async route=>{
    const req = route.request(), path = new URL(req.url()).pathname;
    if(path==="/api/v1/payments/methods" && state.methodFailure)return route.fulfill({status:503,json:{code:"UNAVAILABLE"}});
    if(path==="/api/v1/payments/methods")return route.fulfill({json:{cash:false,card:state.cardEnabled,provider:"GOPAY"}});
    if(path.startsWith("/api/v1/payment-intents")) {
      if(req.method()==="POST") {
        const headers=await req.allHeaders();expect(headers["x-xsrf-token"]).toBe("token");expect(headers.authorization).toBeUndefined();state.posts++;state.keys.push(headers["idempotency-key"]);if(state.recoverOnReplay && state.posts>1){state.lose=false;state.hideReads=false;}
        if(!path.endsWith("/reconcile")) {const body=req.postDataJSON();expect(Object.keys(body).sort()).toEqual(["intentId","quoteId"]);expect(body.quoteId).toBe(control.quoteId);state.intentId=body.intentId;}
        else state.intentStatus="BOOKING_CREATED";
        state.created=state.intentStatus==="BOOKING_CREATED";if(state.lose)return route.abort("failed");
      } else {
        state.intentReads++;
        await control.readGate;
        if (control.intentData401) { control.intentData401 = false; state.ownerExpired = true; return route.fulfill({status:401,json:{code:"UNAUTHENTICATED"}}); }
        if (control.retryAfter !== null) return route.fulfill({status:control.retryStatus,headers:{"retry-after":control.retryAfter},json:{code:"RATE_LIMITED"}});
        if(state.hideReads)return route.fulfill({status:503,json:{code:"FIXTURE_UNAVAILABLE"}});
      }
      const b=bookingFixture(),q=quoteFixture();
      return route.fulfill({json:{intentId:state.intentId,quoteId:control.quoteId,method:"CARD",mode:"GOPAY",environment:"SANDBOX",gwUrl:state.gwUrl,amount:b.price.grossTotal,currency:"EUR",status:state.intentStatus,createdAt:b.createdAt,expiresAt:q.expiresAt,authorizedAt:state.created || state.intentStatus==="AUTHORIZED"?b.createdAt:null,bookingId:state.created?b.bookingId:null,revision:state.created?3:2}});
    }
    if(path.endsWith("/payment")){const b=bookingFixture();return route.fulfill({json:{paymentId:quoteOwner,bookingId:b.bookingId,method:state.method,mode:state.paymentMode,environment:state.paymentMode==="DEMO"?null:"SANDBOX",status:state.paymentStatus,amount:b.price.grossTotal,currency:"EUR",createdAt:b.createdAt,authorizedAt:b.createdAt,settledAt:["CAPTURED","REFUNDED","DEMO_SUCCEEDED"].includes(state.paymentStatus)?b.createdAt:null}});}
    if(path.endsWith("/csrf")) {
      if (++control.csrfRequests === control.csrfHoldAt) await control.csrfGate;
      return route.fulfill({headers:state.csrfFailure?{}:{"set-cookie":"X=token; Path=/; SameSite=Lax"},json:{headerName:"X-XSRF-TOKEN",cookieName:state.csrfFailure?"Missing":"X"}});
    }
    if(path.endsWith("/refresh")){
      state.refreshes++;const offline=state.refreshOffline;await state.refreshGate;
      if(offline)return route.abort("timedout");
      state.ownerExpired=false;return route.fulfill({status:204});
    }
    if(path.endsWith("/me") && path.includes("/auth/")) return state.ownerExpired
      ? route.fulfill({status:401,json:{code:"UNAUTHENTICATED"}})
      : route.fulfill({json:{accountId:quoteOwner,email:"fixture@example.test",roles:["CUSTOMER"]}});
    if(path==="/api/v1/customers/me") {
      if (control.profileData401) { control.profileData401 = false; state.ownerExpired = true; return route.fulfill({status:401,json:{code:"UNAUTHENTICATED"}}); }
      return route.fulfill({status:state.missingProfile?404:200,json:state.missingProfile?{code:"CUSTOMER_NOT_FOUND"}:{customerId:bookingCustomer,accountId:quoteOwner,firstName:"Fixture",lastName:"Customer",phoneNumber:"+421900123456",preferredLanguage:"sk",createdAt:new Date().toISOString(),updatedAt:new Date().toISOString()}});
    }
    if(path==="/api/v1/public/ride-options") return route.fulfill({json:rideOptionsFixture()});
    if(path==="/api/v1/quotes") return route.fulfill({status:201,json:{...quoteFixture(undefined,undefined,Date.now()+control.quoteNowOffset),quoteId:control.quoteId}});
    if(path==="/api/v1/bookings" && req.method()==="POST") {
      state.posts++; expect(req.postDataJSON()).toEqual({quoteId:quoteFixture().quoteId,paymentMethod:state.method}); const headers = await req.allHeaders(); expect(headers["x-xsrf-token"]).toBe("token"); expect(headers.authorization).toBeUndefined(); state.keys.push(headers["idempotency-key"]); state.created = true;
      if(state.lose) return route.abort("failed"); return route.fulfill({status:201,json:{...bookingFixture(),paymentMethod:state.method}});
    }
    if(path.startsWith("/api/v1/bookings") && req.method()==="GET") {
      if(state.hideReads) return route.fulfill({status:503,json:{code:"FIXTURE_UNAVAILABLE"}});
      const b = {...bookingFixture(),quoteId:control.quoteId,status:state.status,paymentMethod:state.method};
      if(path==="/api/v1/bookings") return route.fulfill({json:{items:state.created?[{bookingId:b.bookingId,quoteId:b.quoteId,status:b.status,createdAt:b.createdAt,paymentMethod:state.method,...b.price}]:[],nextCursor:null}});
      return route.fulfill({json:state.badDetail?{...b,customerId:"99999999-9999-4999-8999-999999999999"}:b});
    }
    return route.fulfill({status:404,json:{code:"UNEXPECTED_ENDPOINT"}});
  }); return Object.assign(state,{control});
}
async function selection(page: Page) {
  await page.goto("/jazda"); await page.waitForLoadState("networkidle");
  for(const [label,lat,lon] of [["vyzdvihnutia","48.1","17.1"],["cieľa","48.2","17.2"]]) {
    await selectFixtureLocation(page, label, lat, lon);
  }
  await page.getByRole("button",{name:"Zobraziť jazdy"}).click(); await page.getByRole("button",{name:"Vybrať Comfort",exact:true}).click(); await page.getByRole("button",{name:"Pokračovať",exact:false}).click(); await expect(page).toHaveURL(/jazda\/potvrdenie$/);
}
async function accept(page: Page) {
  await selection(page); await page.getByRole("button",{name:"Overiť aktuálnu cenu",exact:true}).click(); await page.getByRole("button",{name:/Odsúhlasiť aktuálnu cenu/}).click();
}
for (const mapEnabled of [false, true]) {
  for (const googleRoute of [false, true]) {
    for (const colorScheme of ["light", "dark"] as const) {
      test(`Checkout route metrics attribution fits with ${mapEnabled ? "enabled" : "disabled"} map, ${googleRoute ? "Google" : "synthetic"} metrics and ${colorScheme} theme`, async ({ page }) => {
        await page.emulateMedia({ colorScheme });
        const remoteRequests: string[] = [];
        await page.route(url => url.origin !== "http://127.0.0.1:3001", route => {
          remoteRequests.push(new URL(route.request().url()).origin);
          return route.abort("blockedbyclient");
        });
        await fixture(page);
        await page.route("**/map-config.json", route => route.fulfill({ json: mapEnabled
          ? { enabled: true, provider: "google", browserApiKey: "synthetic-browser-key-for-tests", mapId: "1234567890abcdef", language: "sk", region: "SK" }
          : { enabled: false } }));
        const googleScript = readFileSync(new URL("../fixtures/google-provider.js", import.meta.url), "utf8");
        let mapBootstraps = 0;
        await page.route("https://maps.googleapis.com/maps/api/js?*", route => {
          mapBootstraps++;
          return route.fulfill({ contentType: "text/javascript", body: googleScript });
        });
        await page.route("**/api/v1/quotes", route => {
          const quote = quoteFixture(route.request().postDataJSON());
          Object.assign(quote.route, { distanceMeters: 96783, durationSeconds: 7740,
            ...(googleRoute ? { provider: "google_test", encodedPolyline: "????" } : {}) });
          return route.fulfill({ status: 201, json: quote });
        });
        await page.setViewportSize({ width: 320, height: 844 });
        await accept(page);
        await page.evaluate(scheme => document.documentElement.classList.toggle("dark", scheme === "dark"), colorScheme);
        await expect(page.locator("html")).toHaveCSS("--background", colorScheme === "dark"
          ? /^(?:lab\(2\.75\d*% 0 0\)|oklch\(0\.145 0 0\))$/
          : /^(?:lab\(100% 0 0\)|oklch\(1 0 0\))$/);
        expect(mapBootstraps).toBe(mapEnabled ? 1 : 0);
        const metrics = page.locator(".checkout-distance");
        await expect(metrics).toContainText("96,783 km");
        await expect(metrics).toContainText("129 min");
        const logo = metrics.getByRole("img", { name: "Google Maps", exact: true });
        if (googleRoute) {
          await expect(logo).toBeVisible();
          await expect.poll(() => logo.evaluate((image: HTMLImageElement) => image.naturalWidth)).toBe(196);
        } else {
          await expect(logo).toHaveCount(0);
        }
        for (const width of [320, 360, 390, 1280]) {
          await test.step(`${width} px`, async () => {
            await page.setViewportSize({ width, height: 844 });
            expect.soft(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(width);
            if (googleRoute) {
              const bounds = await logo.evaluate(image => {
                const rect = image.getBoundingClientRect();
                const row = image.parentElement!.getBoundingClientRect();
                const css = getComputedStyle(image);
                return { fits: rect.left >= row.left && rect.right <= row.right && rect.top >= row.top && rect.bottom <= row.bottom,
                  width: css.width, height: css.height, outerWidth: rect.width, outerHeight: rect.height,
                  padding: [css.paddingTop, css.paddingRight, css.paddingBottom, css.paddingLeft] };
              });
              expect.soft(bounds).toEqual({ fits: true, width: "98px", height: "18px", outerWidth: 118, outerHeight: 33,
                padding: ["10px", "10px", "5px", "10px"] });
            }
          });
        }
        expect(remoteRequests).toEqual([]);
      });
    }
  }
}

const create = (page: Page) => page.getByRole("button",{name:"Pokračovať k platbe",exact:true});
async function focusAndOnline(page: Page) {
  const verified=page.waitForResponse(response=>response.url().endsWith("/api/v1/web/auth/me") && response.ok());
  await page.evaluate(()=>{for(const event of ["focus","online","focus","online"])window.dispatchEvent(new Event(event));});
  await (await verified).finished();
  await page.evaluate(()=>new Promise<void>(resolve=>requestAnimationFrame(()=>resolve())));
}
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
test("BOOKING FIXTURE CSRF failure leaves no pending record and permits explicit retry",async({page})=>{
  const s=await fixture(page);await accept(page);s.csrfFailure=true;await create(page).click();
  await expect(page.getByText("Objednávka sa neodoslala.",{exact:false})).toBeVisible();
  expect(s.posts).toBe(0);expect(s.intentReads).toBe(0);
  expect(await page.evaluate(key=>sessionStorage.getItem(key),RECOVERY_KEY)).toBeNull();
  s.csrfFailure=false;await create(page).click();
  await expect(page.getByRole("heading",{name:"Objednávka potvrdená"})).toBeVisible();expect(s.posts).toBe(1);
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

test("payment data 401 and Retry-After preserve one read schedule through online and focus",async({page})=>{
  const s = await fixture(page); s.intentStatus = "PENDING_AUTHORIZATION";
  s.control.intentData401 = true; s.control.retryAfter = "120";
  await page.clock.install(); await accept(page); await create(page).click();
  await expect(page.getByText("Výsledok objednávky zatiaľ nepoznáme.",{exact:false})).toBeVisible();
  expect(s.intentReads).toBe(2); expect(s.refreshes).toBe(1);
  await focusAndOnline(page); await page.getByRole("button",{name:"Skontrolovať stav",exact:true}).click();
  await page.clock.fastForward(119_000);
  expect(s.intentReads).toBe(2);
  s.control.retryAfter = null; s.intentStatus = "BOOKING_CREATED"; s.created = true;
  await page.clock.runFor(1_100);
  await expect(page.getByRole("heading",{name:"Objednávka potvrdená"})).toBeVisible();
  await page.clock.fastForward(30_000);
  expect(s.intentReads).toBe(3); expect(s.posts).toBe(1);
});

for(const status of [429,503] as const) test("payment "+status+" Retry-After survives repeated document reload",async({page})=>{
  const s=await fixture(page);s.intentStatus="PENDING_AUTHORIZATION";
  await page.clock.install();await accept(page);
  const now=await page.evaluate(()=>Date.now());
  s.control.retryStatus=status;
  s.control.retryAfter=status===429?"120":new Date(now+120_000).toUTCString();
  await create(page).click();
  await expect(page.getByText("Výsledok objednávky zatiaľ nepoznáme.",{exact:false})).toBeVisible();
  const readJournal=()=>page.evaluate(key=>JSON.parse(sessionStorage.getItem(key)!).records[0],RECOVERY_KEY);
  const record=await readJournal();
  expect(record.retryAfterUntil).toBeGreaterThan(now+118_000);
  expect(s.intentReads).toBe(1);
  for(let reload=0;reload<2;reload++){
    await page.clock.fastForward(10_000);await page.reload();
    await page.getByRole("button",{name:"Skontrolovať stav",exact:true}).click();
    await focusAndOnline(page);
    expect(await readJournal()).toEqual(record);expect(s.intentReads).toBe(1);
  }
  const before=await page.evaluate(()=>Date.now());
  await page.clock.fastForward(record.retryAfterUntil-before-1_000);
  expect(s.intentReads).toBe(1);
  s.control.retryAfter=null;s.intentStatus="BOOKING_CREATED";s.created=true;
  await page.clock.runFor(1_250);
  await expect(page.getByRole("heading",{name:"Objednávka potvrdená"})).toBeVisible();
  expect(s.intentReads).toBe(2);expect(s.posts).toBe(1);
});

for(const status of [429,503] as const) test("DBR-01 "+status+" failed deadline write stays paused across reloads",async({page})=>{
  const s=await fixture(page);s.intentStatus="PENDING_AUTHORIZATION";
  await page.addInitScript(key=>{
    const write=Storage.prototype.setItem;
    Storage.prototype.setItem=function(name,value){
      if(name===key && Reflect.get(window,"failNextDeadline") && JSON.parse(value).records?.some((record:{retryAfterUntil?:number})=>record.retryAfterUntil)){
        Reflect.set(window,"failNextDeadline",false);
        throw new DOMException("controlled write failure","QuotaExceededError");
      }
      return write.call(this,name,value);
    };
  },RECOVERY_KEY);
  await page.clock.install();await accept(page);
  s.control.retryStatus=status;
  const now=await page.evaluate(()=>Date.now());
  s.control.retryAfter=status===429?"120":new Date(now+120_000).toUTCString();
  await page.evaluate(()=>Reflect.set(window,"failNextDeadline",true));
  await create(page).click();
  await expect(page.getByText("Pred ďalším pokusom kontaktujte podporu.",{exact:false})).toBeVisible();
  const readJournal=()=>page.evaluate(key=>JSON.parse(sessionStorage.getItem(key)!).records[0],RECOVERY_KEY);
  const record=await readJournal();
  expect(s.intentReads).toBe(1);
  expect(s.posts).toBe(1); // The only POST is the user's original checkout.
  for(let reload=0;reload<2;reload++){
    await page.clock.fastForward(10_000);await page.reload();
    await focusAndOnline(page);
    await page.clock.runFor(1_000);
    expect(s.intentReads).toBe(1);
    await expect(page.getByText("Obnova objednávky je pozastavená.",{exact:false})).toBeVisible();
    await expect(page.getByRole("button",{name:"Skontrolovať stav",exact:true})).toHaveCount(0);
    await expect(page.getByRole("button",{name:"Zopakovať pôvodný pokus",exact:true})).toHaveCount(0);
    expect(await readJournal()).toEqual(record);
    expect(s.posts).toBe(1);
  }
});

test("DBR-01 reload during a protected GET pauses recovery with its original key",async({page})=>{
  const s=await fixture(page);s.intentStatus="PENDING_AUTHORIZATION";
  await page.clock.install();await accept(page);
  let release!:()=>void;
  s.control.readGate=new Promise<void>(resolve=>{release=resolve;});
  await create(page).click();await expect.poll(()=>s.intentReads).toBe(1);
  const before=await page.evaluate(key=>JSON.parse(sessionStorage.getItem(key)!).records[0],RECOVERY_KEY);
  expect(before.readAttempt).toMatch(/^[a-f0-9-]{36}$/);
  await page.reload();
  await expect(page.getByText("Obnova objednávky je pozastavená.",{exact:false})).toBeVisible();
  s.control.readGate=null;release();
  await focusAndOnline(page);await page.clock.fastForward(901_000);
  expect(s.intentReads).toBe(1);expect(s.posts).toBe(1);
  expect(await page.evaluate(key=>JSON.parse(sessionStorage.getItem(key)!).records[0],RECOVERY_KEY)).toEqual(before);
});

test("terminal payment keeps next checkout available after a failed manual check and reload",async({page})=>{
  const s=await fixture(page);s.intentStatus="REJECTED";
  await page.clock.install();await accept(page);await create(page).click();
  const rejection=page.getByText("Platba neprešla.",{exact:false});
  await expect(rejection).toBeVisible();
  s.hideReads=true;
  await page.getByRole("button",{name:"Skontrolovať stav",exact:true}).click();
  await expect(page.getByText("Aktuálny stav sa nepodarilo overiť.",{exact:true})).toBeVisible();
  await expect(rejection).toBeVisible();
  await expect(page.getByRole("button",{name:"Vybrať novú jazdu",exact:true})).toBeVisible();
  await expect(page.getByRole("button",{name:"Zopakovať pôvodný pokus",exact:true})).toHaveCount(0);
  expect(s.intentReads).toBe(1);
  await page.reload();await expect(rejection).toBeVisible();
  await focusAndOnline(page);
  await page.clock.fastForward(60_000);
  expect(s.intentReads).toBe(1);expect(s.posts).toBe(1);
  await page.getByRole("button",{name:"Vybrať novú jazdu",exact:true}).click();
  await expect(page).toHaveURL(/jazda$/);
});

test("after profile session recovery, quote expiry at final CSRF leaves checkout reusable",async({page})=>{
  const s = await fixture(page);
  await page.clock.install(); await accept(page);
  let release!: () => void, rotate!: () => void;
  s.control.profileData401 = true;
  s.refreshGate = new Promise<void>(resolve => { rotate = resolve; });
  await create(page).click(); await expect.poll(() => s.refreshes).toBe(1);
  const csrfRequests = s.control.csrfRequests;
  s.control.csrfHoldAt = csrfRequests + 2; // The refresh reads CSRF once more before the create preflight.
  s.control.csrfGate = new Promise<void>(resolve => { release = resolve; });
  s.refreshGate = null; rotate();
  await expect.poll(() => s.control.csrfRequests).toBe(s.control.csrfHoldAt);
  await page.clock.fastForward(301_000);
  s.control.csrfGate = null; release();
  await expect(page.getByText("Objednávka sa neodoslala.",{exact:false})).toBeVisible();
  expect(s.posts).toBe(0); expect(s.intentReads).toBe(0);
  expect(await page.evaluate(key=>sessionStorage.getItem(key),RECOVERY_KEY)).toBeNull();
  s.control.quoteId = "77777777-7777-4777-8777-777777777777";
  s.control.quoteNowOffset = 301_000;
  await page.getByRole("button",{name:"Overiť cenu znova",exact:true}).click();
  await page.getByRole("button",{name:/Odsúhlasiť aktuálnu cenu/}).click();
  await create(page).click();
  await expect(page.getByRole("heading",{name:"Objednávka potvrdená"})).toBeVisible();
  expect(s.posts).toBe(1);
});

test("a popup with cloned pending keeps the original key when its explicit replay never passes CSRF",async({page})=>{
  const s = await fixture(page); s.lose = true; s.hideReads = true;
  await accept(page); await create(page).click();
  await expect(page.getByText("Výsledok objednávky zatiaľ nepoznáme.",{exact:false})).toBeVisible();
  const popup = page.waitForEvent("popup");
  await page.evaluate(() => { window.open("about:blank","_blank"); });
  const other = await popup;
  const second = await fixture(other); second.intentId = s.intentId; second.hideReads = true; second.csrfFailure = true;
  await other.goto("/jazda/potvrdenie");
  await expect(other.getByText("Výsledok objednávky zatiaľ nepoznáme.",{exact:false})).toBeVisible();
  await other.getByRole("button",{name:"Zopakovať pôvodný pokus",exact:true}).click();
  await expect(other.getByText("Výsledok objednávky zatiaľ nepoznáme.",{exact:false})).toBeVisible();
  const keyOf = (tab: Page) => tab.evaluate(key => JSON.parse(sessionStorage.getItem(key)!).records[0].idempotencyKey,RECOVERY_KEY);
  expect(await keyOf(other)).toBe(s.keys[0]); expect(await keyOf(page)).toBe(s.keys[0]);
  expect(second.posts).toBe(0);
  second.hideReads = false; second.created = true;
  await other.getByRole("button",{name:"Skontrolovať stav",exact:true}).click();
  await expect(other.getByRole("heading",{name:"Objednávka potvrdená"})).toBeVisible();
  expect(s.posts + second.posts).toBe(1);
});

test("cross-tab logout aborts an in-flight payment GET and its late response cannot restore checkout",async({page})=>{
  const s = await fixture(page); s.intentStatus = "PENDING_AUTHORIZATION";
  await page.clock.install(); await accept(page);
  let release!: () => void;
  s.control.readGate = new Promise<void>(resolve => { release = resolve; });
  await create(page).click(); await expect.poll(() => s.intentReads).toBe(1);
  await page.evaluate(() => { const bus = new BroadcastChannel("taxido-web-session"); bus.postMessage("logout"); bus.close(); });
  await expect(page.getByRole("heading",{name:"Výber jazdy nie je platný"})).toBeVisible();
  s.intentStatus = "BOOKING_CREATED"; s.created = true; release();
  await page.clock.fastForward(30_000);
  await expect(page.getByRole("heading",{name:"Objednávka potvrdená"})).toHaveCount(0);
  expect(s.intentReads).toBe(1); expect(s.posts).toBe(1);
  const record = await page.evaluate(key => JSON.parse(sessionStorage.getItem(key)!).records[0], RECOVERY_KEY);
  expect(record.idempotencyKey).toBe(s.keys[0]);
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
