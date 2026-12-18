import { selectFixtureLocation } from "../fixtures/route-ui";
import { test, expect, type Page } from "@playwright/test";
import { rideOptionsFixture } from "../fixtures/ride-options.ts";
import { quoteFixture, quoteOwner, quoteRequest } from "../fixtures/quote.ts";
import AxeBuilder from "@axe-core/playwright";
import {mkdirSync} from "node:fs";
import {join} from "node:path";
async function fixture(page: Page, logged = false) {
  const state = { logged, account: quoteOwner, quotePosts: 0, status: 201, wrongOwner: false, expired: false, network: false,
    pending: null as Promise<void> | null, price: 24.6, mutations: [] as string[] };
  await page.addInitScript(() => localStorage.setItem("taxido.privacy-notice.v1", JSON.stringify({ version: 1, savedAt: Date.now() })));
  await page.route("**/api/v1/**", async route => {
    const r = route.request(), path = new URL(r.url()).pathname;
    if (r.method() === "POST") state.mutations.push(path);
    if (path.endsWith("/csrf")) return route.fulfill({ headers: { "set-cookie": "TAXIDO_DEV_XSRF_TOKEN=fixture; Path=/; SameSite=Lax" }, json: { headerName: "X-XSRF-TOKEN", cookieName: "TAXIDO_DEV_XSRF_TOKEN" } });
    if (path.endsWith("/me")) return route.fulfill({ status: state.logged ? 200 : 401, json: state.logged ? { accountId: state.account, email: "fixture@example.test", roles: ["CUSTOMER"] } : { code: "UNAUTHENTICATED" } });
    if (path.endsWith("/login")) { state.logged = true; return route.fulfill({ status: 204 }); }
    if (path.endsWith("/refresh")) return route.fulfill({ status: state.logged ? 204 : 401 });
    if (path.endsWith("/register")) return route.fulfill({ status: 202 });
    if (path.endsWith("/verify-email")) return route.fulfill({ status: 204 });
    if (path === "/api/v1/public/ride-options") return route.fulfill({ json: rideOptionsFixture() });
    if (path === "/api/v1/quotes") {
      state.quotePosts++; const headers = await r.allHeaders(); expect(headers["x-xsrf-token"]).toBe("fixture"); expect(headers.authorization).toBeUndefined(); expect(r.postDataJSON()).toEqual({...quoteRequest,labels:[0,1].map(()=>({name:null,formattedAddress:null,placeId:null,source:"GPS"}))});
      if (state.pending) await state.pending;
      if (state.network) return route.abort("failed");
      const q = quoteFixture(quoteRequest, state.wrongOwner ? "99999999-9999-4999-8999-999999999999" : state.account, Date.now(), state.price);
      if (state.expired) { q.createdAt = new Date(Date.now() - 400000).toISOString(); q.expiresAt = new Date(Date.now() - 100000).toISOString(); }
      return route.fulfill({ status: state.status, json: state.status === 201 ? q : { code: "FIXTURE_REJECTED" } });
    }
    return route.fulfill({ status: 404, json: { code: "UNEXPECTED_ENDPOINT" } });
  });
  await page.route("**/map-config.json", route => route.fulfill({ json: { enabled: false } }));
  return state;
}
async function choose(page: Page, logged = false, holdFonts = false) {
  await page.goto("/jazda",{waitUntil:holdFonts?"domcontentloaded":"load"}); if(!holdFonts)await page.waitForLoadState("networkidle");
  for (const [label, lat, lon] of [["cieľa", "48.2", "17.2"], ["vyzdvihnutia", "48.1", "17.1"]]) {
    await selectFixtureLocation(page, label, lat, lon);
  }
  if (!logged) { await page.getByRole("button", { name: "Zobraziť ceny" }).click(); await page.getByRole("textbox", { name: "Emailová adresa" }).fill("fixture@example.test"); await page.getByRole("textbox", { name: "Heslo", exact: true }).fill("FixturePassword123!"); await page.locator(".auth-submit").click(); }
  await page.getByRole("button", { name: "Vybrať Comfort", exact: true }).click();
  await page.getByRole("button", { name: "Pokračovať", exact: false }).click();
  await expect(page).toHaveURL(/jazda\/potvrdenie$/);
}
const calculate = (page: Page) => page.getByRole("button", { name: "Overiť aktuálnu cenu", exact: true });
test("QUOTE FIXTURE explicit owned quote, changed price acceptance, safe route edit and no Booking/payment", async ({ page }) => {
  const state = await fixture(page); await choose(page); expect(state.quotePosts).toBe(0);
  const recap = page.locator(".checkout-summary");
  await expect(recap.getByText("Poloha zariadenia", { exact: true })).toHaveCount(2);
  await expect(recap.getByText("Comfort", { exact: true })).toBeVisible();
  await expect(page.locator("#verified-ride-price")).toHaveText(/11,37\s*€/);
  expect(state.mutations.filter(path => path.endsWith("/ride-options"))).toHaveLength(1);
  await expect(page.getByRole("button", { name: /Odsúhlasiť aktuálnu cenu/ })).toHaveCount(0); await calculate(page).click();
  await expect(page.getByRole("heading", { name: "Cena jazdy sa zmenila." })).toBeVisible();
  await expect(page.getByRole("navigation", { name: "Kroky výberu jazdy", exact: true })).toHaveCount(0);
  await expect(page).toHaveURL(/jazda\/potvrdenie$/); await page.getByRole("button", { name: /Odsúhlasiť aktuálnu cenu/ }).click();
  await expect(page.getByRole("button", { name: /Odsúhlasiť aktuálnu cenu/ })).toHaveCount(0); expect(state.quotePosts).toBe(1);
  expect(state.mutations.some(path => /bookings|payments/.test(path))).toBe(false);
  await expect(page.getByRole("button", { name: "Zrušiť výber" })).toHaveCount(0);
  await page.getByRole("button", { name: "Upraviť trasu" }).click();
  await expect(page).toHaveURL(/jazda$/);
  const pickup = page.getByRole("textbox", { name: "Miesto vyzdvihnutia", exact: true });
  await expect(pickup).toHaveValue("Poloha zariadenia");
  await pickup.clear();
  await expect(pickup).toHaveValue("");
  await expect(page.locator(".ride-offers")).toHaveCount(0);
  expect(state.quotePosts).toBe(1);
});
for (const status of [401, 403, 409, 422, 429, 503]) test(`QUOTE FIXTURE ${status} never becomes accepted or automatically retried`, async ({ page }) => {
  const state = await fixture(page, true); state.status = status; await choose(page, true); await calculate(page).dblclick();
  await expect.poll(() => state.quotePosts).toBe(1); await expect(page.getByText("Overujeme aktuálnu cenu…", { exact: true })).toHaveCount(0);
  await expect(page.locator(".payment-panel > [role=alert]")).toHaveCount(1); await expect(page.getByRole("button", { name: /Odsúhlasiť aktuálnu cenu/ })).toHaveCount(0); expect(state.quotePosts).toBe(1);
});
for (const kind of ["wrongOwner", "expired", "network"] as const) test(`QUOTE FIXTURE ${kind} blocks price and acceptance`, async ({ page }) => {
  const state = await fixture(page, true); state[kind] = true; await choose(page, true); await calculate(page).click();
  await expect.poll(() => state.quotePosts).toBe(1); await expect(page.getByText("Overujeme aktuálnu cenu…", { exact: true })).toHaveCount(0);
  if (kind === "expired") await expect(page.getByText("Ponuka vypršala. Overte cenu znova.", { exact: true })).toBeVisible();
  else await expect(page.locator(".payment-panel > [role=alert]")).toHaveCount(1);
  await expect(page.getByRole("button", { name: /Odsúhlasiť aktuálnu cenu/ })).toHaveCount(0); expect(state.quotePosts).toBe(1);
});
test("QUOTE FIXTURE delayed response after cross-tab account switch is erased", async ({ page }) => {
  const state = await fixture(page, true); await choose(page, true); let release!: () => void; state.pending = new Promise<void>(r => { release = r; });
  await calculate(page).dblclick(); await expect.poll(() => state.quotePosts).toBe(1);
  state.account = "99999999-9999-4999-8999-999999999999";
  await page.evaluate(() => { const channel = new BroadcastChannel("taxido-web-session"); channel.postMessage("changed"); channel.close(); }); release();
  await expect(page.getByText("Výber jazdy nie je platný")).toBeVisible(); expect(state.quotePosts).toBe(1);
});
test("QUOTE FIXTURE direct confirm/reload has no reusable intent or mutation", async ({ page }) => {
  const state = await fixture(page, true); await page.goto("/jazda/potvrdenie"); await expect(page.getByText("Výber jazdy nie je platný")).toBeVisible(); await page.reload(); await expect(page.getByText("Výber jazdy nie je platný")).toBeVisible(); expect(state.quotePosts).toBe(0);
});
test("QUOTE FIXTURE unchanged price still requires explicit acceptance", async ({ page }) => {
  const state = await fixture(page, true); state.price = 11.37; await choose(page, true); await calculate(page).click();
  await expect(page.getByRole("button", { name: /Odsúhlasiť aktuálnu cenu/ })).toBeVisible();
  await expect(page.getByText("Predchádzajúci odhad",{exact:false})).toHaveCount(0);
  await expect(page.getByText("Cenu ste odsúhlasili. Jazda zatiaľ nie je objednaná.")).toHaveCount(0);
  await page.getByRole("button", { name: /Odsúhlasiť aktuálnu cenu/ }).click(); await expect(page.getByRole("button", { name: /Odsúhlasiť aktuálnu cenu/ })).toHaveCount(0);expect(state.quotePosts).toBe(1);expect(state.mutations.some(path=>/bookings|payment-intents/.test(path))).toBe(false);
});
test("QUOTE FIXTURE a lower price shows a negative difference and still requires acceptance", async ({ page }) => {
  const state = await fixture(page, true);
  state.price = 11.37;
  await page.route("**/api/v1/public/ride-options", route => {
    const result = rideOptionsFixture();
    result.categories[0].grossTotal = 18.45;
    return route.fulfill({ json: result });
  });
  await choose(page, true);
  await calculate(page).click();
  await expect(page.locator(".price-change")).toContainText(/[-−]7,08\s*€/);
  await expect(page.getByRole("button", { name: /Odsúhlasiť aktuálnu cenu 11,37/ })).toBeEnabled();
  expect(state.quotePosts).toBe(1);
  expect(state.mutations.some(path => /bookings|payment-intents/.test(path))).toBe(false);
});
test("QUOTE FIXTURE registration and verification return to login without authenticating or creating a quote", async ({ page }) => {
  const state = await fixture(page); await page.goto("/jazda"); await page.waitForLoadState("networkidle");
  for (const [label, lat, lon] of [["cieľa", "48.2", "17.2"], ["vyzdvihnutia", "48.1", "17.1"]]) {
    await selectFixtureLocation(page, label, lat, lon);
  }
  await page.getByRole("button", { name: "Zobraziť ceny" }).click();
  expect(state.mutations.filter(path => path.endsWith("/ride-options"))).toHaveLength(0);
  await page.getByRole("tab", { name: "Registrácia", exact: true }).click();
  await expect(page).toHaveURL(/registracia$/);
  await page.getByRole("tabpanel", { name: "Registrácia", exact: true }).getByRole("textbox", { name: "Emailová adresa" }).fill("fixture@example.test"); await page.getByRole("textbox", { name: "Heslo", exact: true }).fill("FixturePassword123!"); await page.getByRole("textbox", { name: "Potvrdenie hesla", exact: true }).fill("FixturePassword123!"); await page.getByRole("button", { name: "Vytvoriť účet", exact: false }).click();
  await expect(page).toHaveURL(/overenie-emailu$/); await page.getByRole("textbox", { name: "Overovací kód" }).fill("123456"); await page.getByRole("button", { name: "Overiť účet", exact: false }).click(); await expect(page).toHaveURL(/prihlasenie$/);
  expect(state.logged).toBe(false); expect(state.quotePosts).toBe(0);
  await page.getByRole("textbox", { name: "Heslo", exact: true }).fill("FixturePassword123!"); await page.locator(".auth-submit").click();
  await page.getByRole("button", { name: "Vybrať Comfort", exact: true }).click();
  await page.getByRole("button", { name: "Pokračovať", exact: false }).click();
  await expect(page).toHaveURL(/jazda\/potvrdenie$/); expect(state.quotePosts).toBe(0);
});
test("QUOTE FIXTURE mobile quote layout remains accessible within the approved components", async ({ page }) => {
  await fixture(page, true); await page.setViewportSize({ width: 390, height: 844 }); await choose(page, true); await calculate(page).click();
  await expect(page.getByRole("button", { name: /Odsúhlasiť aktuálnu cenu/ })).toBeEnabled();
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390);
  expect((await new AxeBuilder({ page }).include(".checkout-layout").analyze()).violations).toEqual([]);
});

for(const width of [320,375,390,768,1280,1440])test(`QUOTE FIXTURE deterministic overflow audit ${width}px`,async({page},testInfo)=>{
 testInfo.annotations.push({type:"fixture",description:"Synthetic API data; isolated checkout fixture with normal and delayed fonts; no live providers or payments."});
 await page.setViewportSize({width,height:900});
 const samples:unknown[]=[];
 await page.addInitScript(()=>{
  const audit=window as Window & {__overflowFrames?:unknown[]};audit.__overflowFrames=[];
  const check=()=>{if(location.pathname==="/jazda/potvrdenie" && document.documentElement.scrollWidth>innerWidth && audit.__overflowFrames!.length<10)audit.__overflowFrames!.push({width:innerWidth,scrollWidth:document.documentElement.scrollWidth,offenders:[...document.querySelectorAll("main *")].filter(e=>e.getBoundingClientRect().right>innerWidth+.5).map(e=>({tag:e.tagName,class:e.className,text:e.textContent?.slice(0,100),right:e.getBoundingClientRect().right}))});requestAnimationFrame(check);};requestAnimationFrame(check);
 });
 for(const fonts of ["normal","delayed"]){
  for(let iteration=0;iteration<3;iteration++){
   await fixture(page,true);
   let releaseFonts!:()=>void;const fontGate=new Promise<void>(r=>{releaseFonts=r;});
   if(fonts==="delayed")await page.route(/\.(woff2?|ttf)(\?|$)/,async r=>{await fontGate;await r.continue();});
   // Fonts are deliberately released after the quote to exercise fallback-font layout.
   await choose(page,true,fonts==="delayed");await calculate(page).click();
   await expect(page.getByRole("button",{name:/Odsúhlasiť aktuálnu cenu/})).toBeEnabled();
   for(const stage of ["quote","fonts-ready"]){
    if(stage==="fonts-ready"){releaseFonts();await page.evaluate(()=>document.fonts.ready);}
    const sample=await page.evaluate(()=>({width:innerWidth,scrollWidth:document.documentElement.scrollWidth,offenders:[...document.querySelectorAll("main *")].filter(e=>{const r=e.getBoundingClientRect();return r.width>0&&(r.right>innerWidth+.5||r.left<-.5);}).map(e=>({tag:e.tagName,class:e.className,text:e.textContent?.slice(0,100),right:e.getBoundingClientRect().right,width:e.getBoundingClientRect().width,display:getComputedStyle(e).display,overflow:getComputedStyle(e).overflowX}))}));
    samples.push({fonts,iteration,stage,...sample});
    const capture=process.env.TAXIDO_RIDE_DETAIL_CAPTURE_DIR;
    if(capture && [320,390].includes(width) && fonts==="delayed" && iteration===0 && stage==="quote"){
     mkdirSync(capture,{recursive:true});
     await expect(page.getByText("IZOLOVANÝ TESTOVACÍ FIXTURE",{exact:false})).toHaveCount(0);
     await testInfo.attach("screenshot-fixture-metadata",{body:JSON.stringify({synthetic:true,provider:"mock",width,fonts,iteration,stage}),contentType:"application/json"});
     await page.screenshot({path:join(capture,`checkout-fonts-${width}.png`),fullPage:true});
    }
    const frames=await page.evaluate(()=>(window as Window & {__overflowFrames?:unknown[]}).__overflowFrames??[]);
    samples.push(...frames.map(frame=>({fonts,iteration,stage:"frame",...(frame as object)})));
   }
   await page.unroute(/\.(woff2?|ttf)(\?|$)/);
   await page.unroute("**/api/v1/**");await page.unroute("**/map-config.json");
  }
 }
 await testInfo.attach(`overflow-${width}`,{body:JSON.stringify(samples,null,2),contentType:"application/json"});
 expect(samples.filter(s=>(s as {scrollWidth:number}).scrollWidth>width),JSON.stringify(samples)).toEqual([]);
});
