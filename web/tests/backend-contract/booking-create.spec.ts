import { readFileSync } from "node:fs";
import { test, expect, type Page } from "@playwright/test";
import { quoteFixture } from "../fixtures/quote.ts";
import { bookingFixture } from "../fixtures/booking.ts";
import { RECOVERY_KEY, RETENTION_MS } from "../../src/features/booking/recovery.ts";
import AxeBuilder from "@axe-core/playwright";
import { fixture, accept } from "../fixtures/booking-create.ts";
for (const mapEnabled of [false, true]) {
  for (const googleRoute of [false, true]) {
    for (const colorScheme of ["light", "dark"] as const) {
      test(`Checkout route metrics attribution fits with ${mapEnabled ? "enabled" : "disabled"} map, ${googleRoute ? "Google" : "synthetic"} metrics and ${colorScheme} theme`, async ({ page, baseURL }) => {
        await page.emulateMedia({ colorScheme });
        const remoteRequests: string[] = [];
        const origin = new URL(baseURL!).origin;
        await page.route(url => url.origin !== origin, route => {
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
        await expect(page.locator("body")).toHaveCSS("background-color",
          colorScheme === "dark" ? "rgb(17, 17, 17)" : "rgb(250, 250, 250)");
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

const verifying = (page: Page) => page.getByRole("heading", { name: "Overujeme platbu", exact: true });
const searching = (page: Page) => page.getByRole("heading", { name: "Hľadáme vodiča", exact: true });
const detailUrl = /\/moje-jazdy\/[0-9a-f-]{36}$/;
const create = (page: Page) => page.getByRole("button",{name:"Pokračovať k platbe",exact:true});
async function focusAndOnline(page: Page) {
  const verified=page.waitForResponse(response=>response.url().endsWith("/api/v1/web/auth/me") && response.ok());
  await page.evaluate(()=>{for(const event of ["focus","online","focus","online"])window.dispatchEvent(new Event(event));});
  await (await verified).finished();
  await page.evaluate(()=>new Promise<void>(resolve=>requestAnimationFrame(()=>resolve())));
}
test("BOOKING FIXTURE separate explicit CARD action, stable key, current GET and mobile accessibility",async({page})=>{
  const s = await fixture(page); await page.setViewportSize({width:390,height:844}); await accept(page); expect(s.posts).toBe(0); await create(page).dblclick(); await expect(searching(page)).toBeVisible(); expect(s.posts).toBe(1); expect(s.keys[0]).toMatch(/^[0-9a-f-]{36}$/);
  expect(await page.evaluate(key=>sessionStorage.getItem(key),RECOVERY_KEY)).not.toMatch(/latitude|longitude|phoneNumber|grossTotal|contact/);
  expect(await page.evaluate(()=>document.documentElement.scrollWidth)).toBeLessThanOrEqual(390); expect((await new AxeBuilder({page}).include(".payment-panel").analyze()).violations).toEqual([]);
  await expect(page).toHaveURL(detailUrl); await expect.poll(() => page.evaluate(key=>JSON.parse(sessionStorage.getItem(key)!).records.length,RECOVERY_KEY)).toBe(0); await page.goto("/jazda/potvrdenie"); await expect(page.getByText("Výber jazdy nie je platný")).toBeVisible(); expect(s.posts).toBe(1);
});
test("BOOKING FIXTURE lost response and reload recover through GET without a replay",async({page})=>{
  const s=await fixture(page); s.lose=true; s.hideReads=true;
  await page.clock.install(); await accept(page); await create(page).click(); await expect(verifying(page)).toBeVisible();
  await expect.poll(()=>s.intentReads).toBe(1);
  const key=s.keys[0];
  s.hideReads=false;s.status="CANCELLED";
  await page.reload();
  await expect(page).toHaveURL(detailUrl);
  await expect(page.getByRole("heading",{name:"Objednávka zrušená",exact:true})).toBeVisible();
  expect(s.posts).toBe(1); expect(s.keys).toEqual([key]);
});
test("BOOKING FIXTURE a valid receipt does not confirm until current detail validates",async({page})=>{
  const s=await fixture(page);s.badDetail=true;
  await page.clock.install();await accept(page);await create(page).click();
  await expect(verifying(page)).toBeVisible(); await expect.poll(()=>s.intentReads).toBeGreaterThanOrEqual(1);
  await expect(page).toHaveURL(/jazda\/potvrdenie$/);
  await expect(page.getByText(bookingFixture().bookingId,{exact:true})).toHaveCount(0);
  s.badDetail=false;
  await page.clock.runFor(12_100);
  await expect(page).toHaveURL(detailUrl); await expect(searching(page)).toBeVisible();
  expect(s.posts).toBe(1);
});
test("BOOKING FIXTURE missing profile does not allocate metadata or POST and uses existing account route",async({page})=>{
  const s=await fixture(page);s.missingProfile=true;await accept(page);await create(page).click();await expect(page.getByText("Doplňte svoje údaje v účte",{exact:false})).toBeVisible();expect(s.posts).toBe(0);expect(await page.evaluate(key=>sessionStorage.getItem(key),RECOVERY_KEY)).toBeNull();await page.getByRole("button",{name:"Doplniť zákaznícky profil v účte",exact:true}).click();await expect(page).toHaveURL(/ucet$/);
});
test("BOOKING FIXTURE durable-storage failure blocks create before POST",async({page})=>{
  const s=await fixture(page);await page.addInitScript(key=>{const original=Storage.prototype.setItem;Storage.prototype.setItem=function(k,v){if(k===key)throw new DOMException("quota","QuotaExceededError");return original.call(this,k,v);};},RECOVERY_KEY);
  await accept(page);await create(page).click();await expect(page.getByRole("heading",{name:"Výsledok platby sa nedá overiť"})).toBeVisible();expect(s.posts).toBe(0);
});
test("BOOKING FIXTURE CSRF failure leaves no pending record and permits explicit retry",async({page})=>{
  const s=await fixture(page);await accept(page);s.csrfFailure=true;await create(page).click();
  await expect(page.getByText("Objednávka sa neodoslala.",{exact:false})).toBeVisible();
  expect(s.posts).toBe(0);expect(s.intentReads).toBe(0);
  expect(await page.evaluate(key=>sessionStorage.getItem(key),RECOVERY_KEY)).toBeNull();
  s.csrfFailure=false;await create(page).click();
  await expect(searching(page)).toBeVisible();expect(s.posts).toBe(1);
});
for(const kind of ["expired","corrupt"] as const) test(`BOOKING FIXTURE ${kind} recovery fails closed after reload`,async({page})=>{
  const s=await fixture(page);s.lose=true;s.hideReads=true;await accept(page);await create(page).click();await expect(verifying(page)).toBeVisible();
  await page.evaluate(({key,kind,ttl})=>{if(kind==="corrupt")sessionStorage.setItem(key,"{bad");else{const d=JSON.parse(sessionStorage.getItem(key)!);d.records[0].createdAt=new Date(Date.now()-ttl-1).toISOString();sessionStorage.setItem(key,JSON.stringify(d));}},{key:RECOVERY_KEY,kind,ttl:RETENTION_MS});
  await page.reload();await expect(page.getByRole("heading",{name:"Výsledok platby sa nedá overiť"})).toBeVisible();await expect(page.getByRole("button",{name:"Zopakovať pôvodný pokus",exact:true})).toHaveCount(0);expect(s.posts).toBe(1);
});
test("BOOKING FIXTURE unresolved recovery blocks a replacement intent across navigation",async({page})=>{
  const s=await fixture(page);s.lose=true;s.hideReads=true;await accept(page);await create(page).click();await expect(verifying(page)).toBeVisible();const key=s.keys[0];await page.goto("/");await expect(page.getByRole("button",{name:"Zobraziť priebeh platby",exact:true})).toBeVisible();
  for (const url of ["/jazda", "/jazda/vyber"]) {
    await page.goto(url);
    await expect(page.getByRole("button",{name:"Zobraziť priebeh platby",exact:true})).toBeVisible();
    await expect(page.getByRole("textbox",{name:"Miesto vyzdvihnutia"})).toHaveCount(0);
    await expect(page.getByRole("button",{name:/Vybrať Economy|Overiť aktuálnu cenu/})).toHaveCount(0);
  }
  await page.getByRole("button",{name:"Zobraziť priebeh platby"}).click();
  await expect(verifying(page)).toBeVisible();
  expect(s.posts).toBe(1);expect(s.keys).toEqual([key]);
});

for(const width of [390,768,1440])test('PAYMENT FIXTURE method choice, durable CARD binding and status at '+width,async({page})=>{
 const s=await fixture(page);s.cardEnabled=true;s.method='CARD';await page.setViewportSize({width,height:900});await accept(page);
 await expect(page.getByRole('radio', { name: 'Platba kartou' })).toBeChecked();expect(s.posts).toBe(0);
 await page.getByRole('button',{name:'Pokračovať k platbe',exact:true}).click();await expect(searching(page)).toBeVisible();expect(s.posts).toBe(1);
 await expect(page).toHaveURL(detailUrl);await expect(page.getByRole("group",{name:"Stav platby"}).getByRole("status")).toHaveText("SANDBOX · Suma je rezervovaná na karte.");
 expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true);expect((await new AxeBuilder({page}).include('main').analyze()).violations).toEqual([]);
});
test('PAYMENT FIXTURE lost CARD acknowledgement retains the original method and key until GET recovers it',async({page})=>{
 const s=await fixture(page);s.lose=true;s.hideReads=true;
 await page.clock.install();await accept(page);await expect(page.getByRole('radio',{name:'Platba kartou'})).toBeChecked();
 await create(page).click();await expect(verifying(page)).toBeVisible();await expect.poll(()=>s.intentReads).toBe(1);
 const pending=await page.evaluate(key=>JSON.parse(sessionStorage.getItem(key)!).records[0], RECOVERY_KEY);
 expect(pending.paymentMethod).toBe('CARD');expect(pending.idempotencyKey).toBe(s.keys[0]);
 s.hideReads=false;await page.reload();await expect(searching(page)).toBeVisible();expect(s.keys).toEqual([pending.idempotencyKey]);
});
test('PAYMENT FIXTURE private capability off never offers usable CARD',async({page})=>{
 const s=await fixture(page);s.cardEnabled=false;await accept(page);const card=page.getByRole('radio', { name: 'Platba kartou' });await expect(card).toBeDisabled();await expect(card).not.toBeChecked();await expect(create(page)).toHaveCount(0);await expect(page.getByText("Platba kartou momentálne nie je dostupná.",{exact:false})).toBeVisible();expect(s.posts).toBe(0);
 await expect(page.locator("main")).not.toContainText("Hotovosť");await expect(page.getByRole("button",{name:"Hotovosť · nedostupná",exact:true})).toHaveCount(0);expect(s.posts).toBe(0);
});

for(const [status,message] of [["REJECTED","Platba sa nepodarila."],["UNKNOWN","Overujeme platbu"],["EXPIRED","Platnosť platby vypršala."]] as const)test('PAYMENT INTENT '+status+' has no Booking before server confirmation',async({page})=>{
 const s=await fixture(page);s.intentStatus=status;await page.clock.install();await accept(page);await expect(page.getByRole("radio")).toBeChecked();await create(page).click();
 await expect(page.getByText(message,{exact:true})).toBeVisible();
 await expect(page.getByText("Číslo objednávky",{exact:true})).toHaveCount(0);
 expect(s.created).toBe(false);expect(s.posts).toBe(1);
 if(status==="UNKNOWN"){
   await expect(page.getByRole("button",{name:"Overiť výsledok autorizácie"})).toHaveCount(0);
   s.intentStatus="BOOKING_CREATED";s.created=true;await page.clock.runFor(3_100);
   await expect(searching(page)).toBeVisible();expect(s.posts).toBe(1);
 } else await expect(page.getByRole("button",{name:/Odsúhlasiť aktuálnu cenu/})).toBeVisible();
});
test("GOPAY CONTRACT opens the validated gateway automatically and ignores forged return data",async({page})=>{
 const s=await fixture(page);s.intentStatus="PENDING_AUTHORIZATION";s.gwUrl="https://gw.sandbox.gopay.com/gw/v3/checkout?token=contract-test";
 await page.route(s.gwUrl,r=>r.fulfill({contentType:"text/html",body:"<title>GoPay fixture</title>"}));
 await accept(page);await expect(page.getByRole("radio")).toBeChecked(); await create(page).click();
 await expect(page).toHaveTitle("GoPay fixture");
 await page.goto("/platba/navrat?id=3000000001&parent_id=42&state=PAID");
 await expect(page).toHaveURL(/\/jazda\/potvrdenie$/);
 await expect(verifying(page)).toBeVisible();
 await expect(page.getByRole("link",{name:"Pokračovať v platbe"})).toHaveAttribute("href",s.gwUrl);
 expect(s.created).toBe(false);expect(s.posts).toBe(1);
});

for(const [status,label] of [["AUTHORIZED","Suma je rezervovaná na karte."],["CAPTURED","Platba bola zaúčtovaná."],["VOIDED","Rezervácia sumy bola zrušená."],["REFUNDED","Platba bola vrátená."],["RECONCILIATION_REQUIRED","Stav platby sa ešte overuje."],["UNSETTLED","Čakáme na potvrdenie platby."],["DEMO_SUCCEEDED","Ukážková platba · bez úhrady"],["UNKNOWN","Výsledok platby je zatiaľ neznámy."],["DEMO_REJECTED","Ukážková platba bola zamietnutá."],["DEMO_AUTHORIZED","Ukážková autorizácia · bez úhrady"]])test('PAYMENT UI FIXTURE '+status+' is truthful',async({page})=>{
 const s=await fixture(page);s.paymentStatus=status;s.paymentMode=status.startsWith("DEMO") || status==="UNKNOWN"?"DEMO":"GOPAY";
 await accept(page);await create(page).click();
 await expect(page.getByRole("heading",{level:1})).toHaveText(status==="AUTHORIZED"?"Hľadáme vodiča":"Objednávka prijatá; vodič zatiaľ nepriradený");
 const payment = page.getByRole("group",{name:"Stav platby"}).getByRole("status");
 await expect(payment).toHaveText((s.paymentMode==="DEMO" ? "DEMO · " : "SANDBOX · ") + label);
 if(status!=="CAPTURED")await expect(payment).not.toContainText("Platba bola zaúčtovaná.");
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
  await expect(verifying(page)).toBeVisible();
  await expect.poll(()=>s.intentReads).toBeGreaterThanOrEqual(1);
  const activeRead = () => page.evaluate(key=>JSON.parse(sessionStorage.getItem(key)!).records[0]?.readAttempt,RECOVERY_KEY);
  await expect.poll(activeRead).toBeUndefined();
  const reads=s.intentReads;
  s.ownerExpired=true;s.intentStatus="AUTHORIZED";
  await page.clock.runFor(3001);
  await expect.poll(()=>s.refreshes).toBe(1);expect(s.posts).toBe(1);
  await expect.poll(()=>s.intentReads).toBeGreaterThan(reads);
  await expect.poll(activeRead).toBeUndefined();
  s.intentStatus="BOOKING_CREATED";s.created=true;await page.clock.runFor(3001);
  await expect(searching(page)).toBeVisible();
  expect(s.refreshes).toBe(1);expect(s.posts).toBe(1);
});

test("payment data 401 and Retry-After preserve one read schedule through online and focus",async({page})=>{
  const s = await fixture(page); s.intentStatus = "PENDING_AUTHORIZATION";
  s.control.intentData401 = true; s.control.retryAfter = "120";
  await page.clock.install(); await accept(page); await create(page).click();
  await expect(verifying(page)).toBeVisible();
  const cooldown = () => page.evaluate(key=>JSON.parse(sessionStorage.getItem(key)!).records[0]?.retryAfterUntil ?? 0,RECOVERY_KEY);
  await expect.poll(cooldown).toBeGreaterThan(0);
  expect(s.intentReads).toBe(2); expect(s.refreshes).toBe(1);
  await focusAndOnline(page); await expect(page.getByRole("button",{name:"Skontrolovať stav",exact:true})).toHaveCount(0);
  const before=await page.evaluate(()=>Date.now());
  await page.clock.fastForward((await cooldown())-before-1000);
  expect(s.intentReads).toBe(2);
  s.control.retryAfter = null; s.intentStatus = "BOOKING_CREATED"; s.created = true;
  await page.clock.runFor(1_100);
  await expect(searching(page)).toBeVisible();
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
  await expect(verifying(page)).toBeVisible();
  const readJournal=()=>page.evaluate(key=>JSON.parse(sessionStorage.getItem(key)!).records[0],RECOVERY_KEY);
  await expect.poll(async()=>(await readJournal()).retryAfterUntil ?? 0).toBeGreaterThan(now+118_000);
  const record=await readJournal();
  expect(record.retryAfterUntil).toBeGreaterThan(now+118_000);
  expect(s.intentReads).toBe(1);
  for(let reload=0;reload<2;reload++){
    await page.clock.fastForward(10_000);await page.reload();
    await expect(page.getByRole("button",{name:"Skontrolovať stav",exact:true})).toHaveCount(0);
    await focusAndOnline(page);
    expect(await readJournal()).toEqual(record);expect(s.intentReads).toBe(1);
  }
  const before=await page.evaluate(()=>Date.now());
  await page.clock.fastForward(record.retryAfterUntil-before-1_000);
  expect(s.intentReads).toBe(1);
  s.control.retryAfter=null;s.intentStatus="BOOKING_CREATED";s.created=true;
  await page.clock.runFor(1_250);
  await expect(searching(page)).toBeVisible();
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
  await expect(page.getByRole("heading",{name:"Výsledok platby sa nedá overiť"})).toBeVisible();
  const readJournal=()=>page.evaluate(key=>JSON.parse(sessionStorage.getItem(key)!).records[0],RECOVERY_KEY);
  const record=await readJournal();
  expect(s.intentReads).toBe(1);
  expect(s.posts).toBe(1); // The only POST is the user's original checkout.
  for(let reload=0;reload<2;reload++){
    await page.clock.fastForward(10_000);await page.reload();
    await focusAndOnline(page);
    await page.clock.runFor(1_000);
    expect(s.intentReads).toBe(1);
    await expect(page.getByRole("heading",{name:"Výsledok platby sa nedá overiť"})).toBeVisible();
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
  await expect(page.getByRole("heading",{name:"Výsledok platby sa nedá overiť"})).toBeVisible();
  s.control.readGate=null;release();
  await focusAndOnline(page);await page.clock.fastForward(901_000);
  expect(s.intentReads).toBe(1);expect(s.posts).toBe(1);
  expect(await page.evaluate(key=>JSON.parse(sessionStorage.getItem(key)!).records[0],RECOVERY_KEY)).toEqual(before);
});

test("terminal payment restores checkout only after server confirms financial resolution",async({page})=>{
  const s=await fixture(page);s.intentStatus="REJECTED";s.checkoutResolved=false;
  await page.clock.install();await accept(page);await create(page).click();
  await expect(verifying(page)).toBeVisible();await expect(create(page)).toHaveCount(0);
  await expect.poll(()=>s.intentReads).toBe(1);
  await page.clock.runFor(12_100);
  await expect(page.getByText("Overenie trvá dlhšie.",{exact:true})).toBeVisible();
  expect(s.posts).toBe(1);
  s.checkoutResolved=true;s.providerState="CANCELED";
  await page.clock.runFor(3_100);
  await expect(page.getByText("Platba nebola dokončená.",{exact:true})).toBeVisible();
  await expect(page.getByRole("button",{name:/Odsúhlasiť aktuálnu cenu/})).toBeVisible();
  await expect(create(page)).toHaveCount(0);
  await expect(page.locator(".checkout-summary")).toContainText("Economy");
  expect(s.posts).toBe(1);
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
  await expect(searching(page)).toBeVisible();
  expect(s.posts).toBe(1);
});

test("a popup with cloned recovery reads the original intent and never sends another POST",async({page})=>{
  const s=await fixture(page);s.lose=true;s.hideReads=true;
  await accept(page);await create(page).click();await expect(verifying(page)).toBeVisible();
  await expect.poll(()=>s.intentReads).toBe(1);
  const popup=page.waitForEvent("popup");
  await page.evaluate(()=>window.open("about:blank","_blank"));const other=await popup;
  const second=await fixture(other);second.intentId=s.intentId;second.created=true;
  await other.goto("/jazda/potvrdenie");
  await expect(other).toHaveURL(detailUrl);await expect(searching(other)).toBeVisible();
  expect(second.intentReads).toBe(1);expect(s.posts+second.posts).toBe(1);
  const original=await page.evaluate(key=>JSON.parse(sessionStorage.getItem(key)!).records[0],RECOVERY_KEY);
  expect(original.idempotencyKey).toBe(s.keys[0]);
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
  await expect(searching(page)).toHaveCount(0);
  expect(s.intentReads).toBe(1); expect(s.posts).toBe(1);
  const record = await page.evaluate(key => JSON.parse(sessionStorage.getItem(key)!).records[0], RECOVERY_KEY);
  expect(record.idempotencyKey).toBe(s.keys[0]);
});

for(const online of ["during","after"] as const) test("online "+online+" refresh timeout resumes payment polling in the open checkout",async({page})=>{
  const s=await fixture(page);s.intentStatus="PENDING_AUTHORIZATION";
  await page.clock.install();await accept(page);
  await create(page).click();
  await expect(verifying(page)).toBeVisible();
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
  await expect(searching(page)).toBeVisible();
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
