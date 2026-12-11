import { openRouteOptions, selectFixtureLocation } from "../fixtures/route-ui";
import { test, expect, type Page } from "@playwright/test";
import { readFileSync } from "node:fs";
import { rideOptionsFixture } from "../fixtures/ride-options.ts";
import AxeBuilder from "@axe-core/playwright";
const script = readFileSync(new URL("../fixtures/google-provider.js", import.meta.url), "utf8");
const account = "11111111-1111-4111-8111-111111111111";
async function fixture(page: Page, enabled = false) {
  const state = { enabled, invalid: false, bootstrapFailure: false, bootstrap: 0, configs: 0, external: [] as string[], mutations: [] as string[], account, logged: true };
  await page.addInitScript(() => localStorage.setItem("taxido.privacy-notice.v1", JSON.stringify({ version: 1, savedAt: Date.now() })));
  await page.route("**/*", async route => {
    const req = route.request(), url = new URL(req.url());
    if (url.hostname === "maps.googleapis.com" && url.pathname === "/maps/api/js") { state.bootstrap++; return state.bootstrapFailure ? route.abort("failed") : route.fulfill({ contentType: "text/javascript", body: script }); }
    if (url.origin !== "http://127.0.0.1:3001") { state.external.push(url.origin + url.pathname); return route.abort("blockedbyclient"); }
    if (url.pathname === "/map-config.json") { state.configs++; return route.fulfill({ json: { enabled: state.enabled, provider: "google", browserApiKey: "synthetic-browser-key-for-tests", mapId: state.invalid ? "" : "1234567890abcdef", language: "sk", region: "SK" } }); }
    if (url.pathname.startsWith("/api/v1/")) {
      if (["POST", "PATCH"].includes(req.method())) state.mutations.push(url.pathname);
      if (url.pathname.endsWith("/csrf")) return route.fulfill({ json: { headerName: "X-XSRF-TOKEN", cookieName: "X" }, headers: { "Set-Cookie": "X=csrf; Path=/" } });
      if (url.pathname === "/api/v1/web/auth/me") return route.fulfill({ status: state.logged ? 200 : 401, json: state.logged ? { accountId: state.account, email: "route@example.test", roles: ["CUSTOMER"] } : { code: "ANONYMOUS" } });
      if (url.pathname.endsWith("/refresh")) return route.fulfill({ status: state.logged ? 204 : 401 });
      return route.fulfill({ status: 404, json: { code: "UNEXPECTED_ENDPOINT" } });
    }
    return route.continue();
  });
  return state;
}
const pickup = (page: Page) => page.getByRole("textbox", { name: "Miesto vyzdvihnutia", exact: true });
const dest = (page: Page) => page.getByRole("textbox", { name: "Cieľ cesty", exact: true });
async function broadcast(page: Page, kind: string) { await page.evaluate(kind => { const channel = new BroadcastChannel("taxido-web-session"); channel.postMessage(kind); channel.close(); }, kind); }
for (const mapEnabled of [false, true]) {
  for (const googleRoute of [false, true]) {
    test(`route metrics attribution with map ${mapEnabled ? "enabled" : "disabled"} and ${googleRoute ? "Google" : "synthetic"} metrics`, async ({ page }) => {
      const state = await fixture(page, mapEnabled);
      await page.route("**/api/v1/public/ride-options", route => {
        const options = rideOptionsFixture();
        if (googleRoute) Object.assign(options.route, { provider: "google_test", encodedPolyline: "????" });
        return route.fulfill({ json: options });
      });
      await page.goto("/jazda");
      await selectFixtureLocation(page, "vyzdvihnutia", "48.1", "17.1");
      await selectFixtureLocation(page, "cieľa", "48.2", "17.2");
      await page.getByRole("button", { name: "Zobraziť jazdy" }).click();
      const metrics = page.locator(".route-recap-meta");
      await expect(metrics).toContainText("4,87 km");
      await expect(metrics).toContainText("14,1 min");
      const attribution = metrics.getByRole("img", { name: "Google Maps", exact: true });
      if (googleRoute) {
        await expect(attribution).toBeVisible();
        await expect.poll(() => attribution.evaluate((image: HTMLImageElement) => image.naturalWidth)).toBe(196);
      } else {
        await expect(attribution).toHaveCount(0);
      }
      if (mapEnabled) await expect(page.getByText("GOOGLE API FIXTURE — bez geografického podkladu")).toBeVisible();
      else await expect(page.locator("#route-map")).toContainText("Google mapa je vypnutá");
      expect(state.bootstrap).toBe(mapEnabled ? 1 : 0);
      expect(state.external).toEqual([]);
    });
  }
}
test("ROUTE disabled provider, text-only rejection, GPS 0,0, full swap and no fabricated offer", async ({ page }) => {
  const state = await fixture(page); await page.goto("/jazda"); await expect(page.getByText("Google mapa je vypnutá", { exact: false }).first()).toBeVisible();
  await expect(pickup(page)).toHaveValue(""); await expect(dest(page)).toHaveValue("");
  await pickup(page).fill("Hodžovo námestie"); await dest(page).fill("Eurovea"); await expect(page.getByRole("button", { name: "Zobraziť jazdy" })).toBeDisabled(); await expect(page).toHaveURL(/jazda$/);
  await selectFixtureLocation(page, "vyzdvihnutia", "0", "0"); await selectFixtureLocation(page, "cieľa", "0", "1");
  await page.getByRole("button", { name: "Vymeniť miesto vyzdvihnutia a cieľ" }).click();
  await expect(pickup(page)).toHaveValue("Poloha zariadenia");
  await page.getByRole("button", { name: "Zobraziť jazdy" }).click(); await expect(page).toHaveURL(/jazda\/vyber$/);
  await expect(page.locator(".vehicle-amount")).toHaveText(Array(4).fill("Cena nie je dostupná"));
  await expect(page.locator(".ride-layout")).not.toContainText(/\d+[,.]\d+\s*(€|km)|\d+\s*min/);
  await expect(page.getByRole("button", { name: "Overenie ceny" }).last()).toBeDisabled();
  await page.goBack(); await expect(page).toHaveURL(/jazda$/);
  await openRouteOptions(page); await expect(page.getByText("Poloha vyzdvihnutia je potvrdená", { exact: false })).toBeVisible();
  await pickup(page).fill("new text"); await openRouteOptions(page); await expect(page.getByText("Poloha vyzdvihnutia nie je potvrdená", { exact: false })).toBeVisible();
  expect(state.bootstrap).toBe(0); expect(state.external).toEqual([]); expect(state.mutations.filter(path => /quotes|bookings/.test(path))).toEqual([]);
});
test("ROUTE invalid GPS readings and same-point rejection; reload clears in-memory coordinates", async ({ page }) => {
  const state = await fixture(page); await page.goto("/jazda");
  await selectFixtureLocation(page, "vyzdvihnutia", "90.1", "0"); await expect(page.getByText("Poloha nie je dostatočne presná", { exact: false })).toBeVisible();
  await selectFixtureLocation(page, "vyzdvihnutia", "-91", "17"); await expect(page.getByText("Poloha nie je dostatočne presná", { exact: false })).toBeVisible();
  await selectFixtureLocation(page, "vyzdvihnutia", "48.1000", "17.00"); await selectFixtureLocation(page, "cieľa", "48.1", "17");
  await expect(page.getByRole("button", { name: "Zobraziť jazdy" })).toBeDisabled();
  expect(await page.evaluate(() => [...Object.keys(localStorage), ...Object.keys(sessionStorage)])).toEqual(["taxido.privacy-notice.v1"]);
  await page.reload(); await expect(pickup(page)).toHaveValue(""); expect(state.external).toEqual([]);
});
test("ROUTE lazy Google Places New, verified address selection, markers and listener/widget cleanup", async ({ page }) => {
  const state = await fixture(page, true); await page.goto("/"); expect(state.bootstrap).toBe(0); expect(state.configs).toBe(0);
  await page.goto("/jazda");
  const input = page.locator("gmp-basic-place-autocomplete").first().getByRole("textbox", { name: "Miesto vyzdvihnutia", exact: true });
  await input.fill("opaque-id"); await input.press("Enter"); await expect(page.locator("gmp-place-address")).toHaveText("Hodžovo námestie, Bratislava");
  await selectFixtureLocation(page, "cieľa", "48.2", "17.2");
  const calls = await page.evaluate(() => { const c = (window as unknown as { __routeGoogle: { maps: number; fields: unknown[]; markers: { map: unknown }[]; bounds: number } }).__routeGoogle; return { maps: c.maps, fields: c.fields, active: c.markers.filter(m => m.map).length, bounds: c.bounds }; });
  expect(calls.maps).toBe(1); expect(calls.active).toBe(2); expect(calls.fields).toEqual([]);
  await expect(page.getByRole("button", { name: "Zobraziť jazdy" })).toBeDisabled();
  expect(await page.evaluate(() => (window as unknown as { __routeGoogle: { details: string[] } }).__routeGoogle.details)).toEqual(["opaque-id"]);
  await broadcast(page, "logout"); await expect(pickup(page)).toHaveValue("");
  expect(await page.evaluate(() => { const c = (window as unknown as { __routeGoogle: { markers: { map: unknown }[]; centers: unknown[] } }).__routeGoogle; return { active: c.markers.filter(m => m.map).length, center: c.centers.at(-1) }; })).toEqual({ active: 0, center: { lat: 48.1486, lng: 17.1077 } });
  await page.getByRole("link", { name: "TAXIDO – úvod", exact: true }).click(); await expect(page).toHaveURL("/");
  expect(await page.evaluate(() => { const c = (window as unknown as { __routeGoogle: { listeners: number; markers: { map: unknown }[]; widgetsRemoved: number } }).__routeGoogle; return { listeners: c.listeners, active: c.markers.filter(m => m.map).length, removed: c.widgetsRemoved }; })).toEqual({ listeners: 0, active: 0, removed: 4 });
  expect(state.bootstrap).toBe(1); expect(state.external).toEqual([]); expect(state.mutations.filter(path => /quotes|bookings/.test(path))).toEqual([]);
  expect(await page.evaluate(() => (window as Window & { gm_authFailure?: () => void }).gm_authFailure === undefined)).toBe(true);
});
test("ROUTE stale and double Places selections after text edit, swap and navigation are ignored", async ({ page }) => {
  const state = await fixture(page, true); await page.goto("/jazda");
  await selectFixtureLocation(page, "cieľa", "48.2", "17.2");
  for (const action of ["edit", "swap", "navigate", "logout"]) {
    const count = () => page.evaluate(() => (window as unknown as { __routeGoogle: { details: string[] } }).__routeGoogle.details.length);
    await page.locator("gmp-basic-place-autocomplete").first().waitFor();
    const before = await count();

    const input = page.locator("gmp-basic-place-autocomplete").first().getByRole("textbox", { name: "Miesto vyzdvihnutia", exact: true }); await input.fill("slow"); await input.press("Enter"); await expect(page.getByText("Načítavame miesto…")).toBeVisible();
    await page.locator("gmp-basic-place-autocomplete").first().evaluate(widget => { const event = new Event("gmp-select"); Object.assign(event, { place: { id: "slow" } }); widget.dispatchEvent(event); });
    expect(await count()).toBe(before + 1);
    if (action === "edit") await input.fill("User text");
    else if (action === "swap") await page.getByRole("button", { name: "Vymeniť miesto vyzdvihnutia a cieľ" }).click();
    else if (action === "navigate") { await page.getByRole("link", { name: "TAXIDO – úvod", exact: true }).click(); await expect(page).toHaveURL("/"); }
    else { state.logged = false; await broadcast(page, "logout"); await expect(pickup(page)).toHaveValue(""); }
    await page.evaluate(() => window.dispatchEvent(new Event("resolve-route-place")));
    if (action === "navigate") { await page.goBack(); await expect(page).toHaveURL(/jazda$/); }
    await expect(page.locator("gmp-place-details-compact")).toHaveCount(0);
  }
  expect(state.external).toEqual([]);
});
test("ROUTE landing text remains unverified; direct selection/confirmation cannot bypass route or pricing", async ({ page }) => {
  const state = await fixture(page); await page.goto("/");
  await page.getByRole("textbox", { name: "Miesto vyzdvihnutia", exact: true }).fill("Hodžovo námestie");
  await page.getByRole("textbox", { name: "Cieľ cesty", exact: true }).fill("Eurovea");
  await page.getByRole("button", { name: "Vybrať jazdu", exact: true }).click(); await expect(page).toHaveURL(/jazda$/);
  await expect(pickup(page)).toHaveValue("Hodžovo námestie"); await openRouteOptions(page); await expect(page.getByText("Poloha vyzdvihnutia nie je potvrdená", { exact: false })).toBeVisible();
  await page.goto("/jazda/vyber"); await expect(pickup(page)).toHaveValue(""); await expect(page.locator(".vehicle-amount")).toHaveCount(0);
  await page.goto("/jazda/potvrdenie"); await expect(page.locator("main")).toContainText("Výber jazdy nie je platný");
  await expect(page.getByRole("button", { name: "Potvrdiť objednávku", exact: false })).toHaveCount(0);
  expect(state.external).toEqual([]); expect(state.mutations.filter(path => /quotes|bookings/.test(path))).toEqual([]);
});
test("ROUTE provider auth/quota/widget errors preserve unrelated GPS selections", async ({ page }) => {
  const state = await fixture(page, true); await page.goto("/jazda"); await selectFixtureLocation(page, "cieľa", "48.2", "17.2");

  const input = page.locator("gmp-basic-place-autocomplete").first().getByRole("textbox", { name: "Miesto vyzdvihnutia", exact: true }); await input.fill("quota"); await input.press("Enter");
  await expect(page.getByText("Miesto sa nepodarilo načítať", { exact: false })).toBeVisible();
  await page.locator("gmp-basic-place-autocomplete").first().evaluate(widget => widget.dispatchEvent(new Event("gmp-error")));
  await expect(input).toBeEnabled(); await openRouteOptions(page); await expect(page.getByText("Poloha cieľa je potvrdená", { exact: false })).toBeVisible();
  await page.evaluate(() => (window as Window & { gm_authFailure?: () => void }).gm_authFailure?.());
  await expect(page.getByText("Google mapa nie je dostupná", { exact: false }).first()).toBeVisible();
  await openRouteOptions(page); await expect(page.getByText("Poloha cieľa je potvrdená", { exact: false })).toBeVisible(); expect(state.external).toEqual([]);
});
test("ROUTE invalid config never loads provider; keyboard GPS alternative and mobile accessibility", async ({ page }) => {
  const state = await fixture(page, true); state.invalid = true; await page.setViewportSize({ width: 390, height: 844 }); await page.goto("/jazda");
  await expect(page.getByText("Google mapa nie je dostupná", { exact: false }).first()).toBeVisible(); expect(state.bootstrap).toBe(0);
  await openRouteOptions(page);
  await expect(page.getByText(/Zadať súradnice|Overiť súradnice|Šírka vyzdvihnutia/)).toHaveCount(0);
  await selectFixtureLocation(page, "vyzdvihnutia", "0", "0", true);
  await openRouteOptions(page); await expect(page.getByText("Poloha vyzdvihnutia je potvrdená", { exact: false })).toBeVisible();
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
  expect((await new AxeBuilder({ page }).withTags(["wcag2a", "wcag2aa"]).analyze()).violations.filter(v => v.impact === "critical")).toEqual([]); expect(state.external).toEqual([]);
});
test("ROUTE explicit one-shot GPS success, denied/timeout/inaccurate cases and stale result", async ({ page }) => {
  const state = await fixture(page);
  await page.addInitScript(() => {
    const task = window as Window & { __gpsSuccess?: PositionCallback; __gpsError?: PositionErrorCallback; __gpsCalls?: number };
    task.__gpsCalls = 0;
    Object.defineProperty(navigator, "geolocation", { value: { getCurrentPosition: (success: PositionCallback, error: PositionErrorCallback) => { task.__gpsCalls!++; task.__gpsSuccess = success; task.__gpsError = error; }, watchPosition: () => { throw Error("Forbidden tracking"); } } });
  });
  await page.goto("/jazda"); expect(await page.evaluate(() => (window as Window & { __gpsCalls?: number }).__gpsCalls)).toBe(0);
  await openRouteOptions(page);
  const button = page.getByRole("button", { name: "Použiť polohu zariadenia ako vyzdvihnutie", exact: true });
  await button.click(); await page.evaluate(() => (window as unknown as { __gpsSuccess: (v: unknown) => void }).__gpsSuccess({ coords: { latitude: 48.123456789, longitude: 17.1, accuracy: 10 } }));
  await expect(pickup(page)).toHaveValue("Poloha zariadenia");
  for (const code of [1, 3, 2]) { await button.click(); await page.evaluate(code => (window as unknown as { __gpsError: (v: unknown) => void }).__gpsError({ code }), code); await expect(button).toBeEnabled(); }
  await openRouteOptions(page); await expect(page.getByText("Poloha vyzdvihnutia je potvrdená", { exact: false })).toBeVisible();
  await button.click(); await page.evaluate(() => (window as unknown as { __gpsSuccess: (v: unknown) => void }).__gpsSuccess({ coords: { latitude: 49, longitude: 18, accuracy: 500 } }));
  await openRouteOptions(page); await expect(page.getByText("Poloha nie je dostatočne presná", { exact: false })).toBeVisible();
  await button.click(); await pickup(page).fill("Edited while GPS pending"); await page.evaluate(() => (window as unknown as { __gpsSuccess: (v: unknown) => void }).__gpsSuccess({ coords: { latitude: 49, longitude: 18, accuracy: 10 } }));
  await expect(pickup(page)).toHaveValue("Edited while GPS pending"); await openRouteOptions(page); await expect(page.getByText("Poloha vyzdvihnutia nie je potvrdená", { exact: false })).toBeVisible(); expect(state.external).toEqual([]);
});
test("ROUTE account switch and cross-tab logout erase account-bound route", async ({ page }) => {
  const state = await fixture(page); await page.goto("/jazda"); await selectFixtureLocation(page, "vyzdvihnutia", "48.1", "17.1"); await selectFixtureLocation(page, "cieľa", "48.2", "17.2");
  state.account = "22222222-2222-4222-8222-222222222222"; await broadcast(page, "changed"); await expect(pickup(page)).toHaveValue(""); await expect(dest(page)).toHaveValue("");
  await selectFixtureLocation(page, "vyzdvihnutia", "49", "18"); state.logged = false; await broadcast(page, "logout"); await expect(pickup(page)).toHaveValue("");
  expect(state.external).toEqual([]); expect(state.mutations.filter(path => /quotes|bookings/.test(path))).toEqual([]);
});
for (const failure of ["network", "map", "map-id", "places", "widget"]) test(`ROUTE ${failure} provider failure leaves GPS usable`, async ({ page }) => {
  const state = await fixture(page, true); state.bootstrapFailure = failure === "network";
  const errors: string[] = []; page.on("pageerror", error => errors.push(error.message));
  if (failure === "map") await page.setViewportSize({ width: 390, height: 844 });
  await page.addInitScript(failure => { (window as Window & { __routeGoogleFailure?: string }).__routeGoogleFailure = failure; }, failure);
  await page.goto("/jazda");
  const message = failure === "map" ? "Mapu sa nepodarilo zobraziť" : failure === "map-id" ? "Značky mapy nie sú dostupné" : failure === "widget" ? "Vyhľadávanie nie je dostupné" : failure === "places" ? "Vyhľadávanie adries nie je dostupné" : "Google mapa nie je dostupná";
  await expect(page.getByText(message, { exact: false }).first()).toBeVisible();
  if (failure === "map") {
    await expect(page.getByRole("status").filter({ hasText: "Mapu sa nepodarilo zobraziť" }))
      .toHaveText("Mapu sa nepodarilo zobraziť. Vyhľadajte adresu alebo použite polohu zariadenia.");
    await expect(page.getByRole("textbox", { name: /súradnic|šírka|dĺžka/i })).toHaveCount(0);
    const mapBox = await page.locator(".real-route-map").boundingBox(), feedback = await page.locator(".map-feedback").boundingBox();
    expect(feedback!.y + feedback!.height).toBeLessThanOrEqual(mapBox!.y + mapBox!.height);
  }
  await selectFixtureLocation(page, "vyzdvihnutia", "48.1", "17.1"); await openRouteOptions(page); await expect(page.getByText("Poloha vyzdvihnutia je potvrdená", { exact: false })).toBeVisible();
  expect(errors).toEqual([]); expect(state.external).toEqual([]);
});

for(const width of [390,768,1440])test("MAP selection, drag, keyboard center, clear and cleanup at "+width,async({page})=>{
 const state=await fixture(page,true);await page.setViewportSize({width,height:900});await page.goto("/jazda");
 await expect(page.getByRole("button",{name:"Nástup na mape",exact:true})).toBeVisible();
 async function clickPoint(lat:number,lng:number){await page.evaluate(({lat,lng})=>{
  const c=(window as unknown as {__routeGoogle:{instances:{emit:(name:string,event:unknown)=>void}[]}}).__routeGoogle;
  c.instances[0].emit("click",{latLng:{lat:()=>lat,lng:()=>lng}});
 },{lat,lng});}
 await clickPoint(48.1,17.1);await expect(page.getByText("Bod vybraný na mape", { exact: true }).first()).toBeVisible();
 await page.getByRole("button",{name:"Cieľ na mape",exact:true}).click();await clickPoint(48.2,17.2);
 await expect(page.getByText("Bod vybraný na mape", { exact: true })).toHaveCount(2);
 await page.evaluate(()=>{
  const c=(window as unknown as {__routeGoogle:{markers:{map:unknown;position:{lat:number;lng:number};dispatchEvent:(e:Event)=>void}[]}}).__routeGoogle;
  const m=c.markers.filter(m=>m.map)[0];m.position={lat:48.3,lng:17.3};m.dispatchEvent(new Event("gmp-dragend"));
 });
 await openRouteOptions(page); await expect(page.getByText("Poloha vyzdvihnutia je potvrdená",{exact:false})).toBeVisible();
 await page.getByRole("button",{name:"Použiť stred mapy",exact:true}).focus();await page.keyboard.press("Enter");
 await openRouteOptions(page); await page.getByRole("button",{name:"Odstrániť cieľ",exact:true}).click();await expect(dest(page)).toHaveValue("");

 const input=page.locator("gmp-basic-place-autocomplete").nth(1).getByRole("textbox",{name:"Cieľ cesty",exact:true});await input.fill("destination-id");await input.press("Enter");
 await expect(page.locator("gmp-place-address")).toHaveText("Hodžovo námestie, Bratislava");
 await expect(page.getByRole("button", { name: "Zobraziť jazdy" })).toBeDisabled();
 await selectFixtureLocation(page, "cieľa", "48.2", "17.2");
 expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true);
 expect((await new AxeBuilder({page}).include("main").analyze()).violations).toEqual([]);
 expect(state.mutations.filter(p=>/quotes|bookings|ride-options/.test(p))).toEqual([]);
 await page.route("**/api/v1/public/ride-options",route=>route.fulfill({json:rideOptionsFixture()}));
 await page.getByRole("button",{name:"Zobraziť jazdy",exact:false}).click();
 for(const name of ["Comfort","Business","First Class","XXL"])await expect(page.getByRole("button",{name:"Vybrať "+name,exact:true})).toBeEnabled();
 await page.getByRole("button",{name:"Vybrať Comfort",exact:true}).click();
 await expect(page.getByRole("button",{name:"Pokračovať",exact:false})).toBeEnabled();
 expect(state.mutations.filter(p=>p.includes("bookings"))).toEqual([]);
 await page.getByRole("link",{name:"TAXIDO – úvod",exact:true}).click();await expect(page).toHaveURL("/");
 expect(await page.evaluate(()=>(window as unknown as {__routeGoogle:{listeners:number}}).__routeGoogle.listeners)).toBe(0);
});

test("MAP selection invalidates pending Places; timeout cannot publish a late location",async({page})=>{
 await fixture(page,true);await page.clock.install();await page.goto("/jazda");

 const input=page.locator("gmp-basic-place-autocomplete").first().getByRole("textbox",{name:"Miesto vyzdvihnutia",exact:true});await input.fill("slow");await input.press("Enter");
 await page.clock.runFor(10001);await expect(page.getByText("Načítanie miesta trvalo príliš dlho.",{exact:false})).toBeVisible();
 await page.getByRole("button",{name:"Cieľ na mape",exact:true}).click();
 await page.evaluate(()=>window.dispatchEvent(new Event("resolve-route-place")));
 await expect(pickup(page)).toHaveValue("");await expect(dest(page)).toHaveValue("");
});

test("MAP draws only the current server route, disposes it on edits and never requests browser routing", async ({ page }) => {
  const state = await fixture(page, true); let computations = 0;
  await page.route("**/api/v1/public/ride-options", route => {
    computations++;
    const result = rideOptionsFixture();
    result.route = { ...result.route, provider: "google_test", encodedPolyline: "_pqdH_zjgB_pR_pR" };
    return route.fulfill({ json: result });
  });
  await page.goto("/jazda"); await expect(page.locator("gmp-basic-place-autocomplete")).toHaveCount(2);
  await selectFixtureLocation(page, "vyzdvihnutia", "48.1", "17.1"); await selectFixtureLocation(page, "cieľa", "48.2", "17.2");
  await page.getByRole("button", { name: "Zobraziť jazdy", exact: false }).click();
  await expect(page.getByRole("button", { name: "Vybrať Comfort", exact: true })).toBeEnabled();
  const activeLines = () => page.evaluate(() => (window as unknown as { __routeGoogle: { polylines: { map: unknown }[] } }).__routeGoogle.polylines.filter(line => line.map).length);
  expect(await activeLines()).toBe(1); expect(computations).toBe(1);
  await page.getByRole("button", { name: "Upraviť trasu", exact: false }).click();
  await dest(page).fill("Nový neoverený cieľ");
  expect(await activeLines()).toBe(0); expect(computations).toBe(1);
  await openRouteOptions(page); await expect(page.getByText("Poloha cieľa nie je potvrdená", { exact: false })).toBeVisible();
  expect(state.bootstrap).toBe(1); expect(state.external).toEqual([]);
});

for (const width of [390,768,1024,1280,1440]) test("UX compact task layout and one explicit estimate at "+width,async({page})=>{
 const state=await fixture(page,true);await page.setViewportSize({width,height:1000});
 let prices=0;await page.route("**/api/v1/public/ride-options",r=>{prices++;return r.fulfill({json:rideOptionsFixture()});});
 await page.goto("/jazda");await expect(page.getByRole("button",{name:"Zobraziť jazdy"})).toBeDisabled();
 await expect(page.getByText("Zadať súradnice vyzdvihnutia",{exact:true})).toHaveCount(0);
 await selectFixtureLocation(page,"vyzdvihnutia","48.1","17.1");await selectFixtureLocation(page,"cieľa","48.2","17.2");
 await page.locator(".route-advanced>summary").click();
 const form=await page.locator(".ride-panel").boundingBox(),map=await page.locator(".ride-map").boundingBox();
 expect(await page.evaluate(()=>document.documentElement.scrollWidth)).toBeLessThanOrEqual(width);
 if(width>=1024){expect(map!.width).toBeGreaterThan(form!.width);expect(form!.width).toBeGreaterThanOrEqual(400);expect(form!.width).toBeLessThanOrEqual(480);}
 else expect(map!.y).toBeGreaterThan(form!.y+form!.height-1);
 await page.getByRole("button",{name:"Zobraziť jazdy"}).click();
 await expect(page.locator(".vehicle-option:enabled")).toHaveCount(4);expect(prices).toBe(1);
 await expect(page.getByRole("button",{name:"Zväčšiť mapu",exact:true})).toBeVisible();
 await page.getByRole("button",{name:"Vybrať Comfort",exact:true}).press("Enter");
 await expect(page.locator(".vehicle-option[aria-pressed=true]")).toHaveCount(1);
 await page.getByRole("button",{name:"Výber jazdy",exact:false}).first().click();expect(prices).toBe(1);
 expect(await page.evaluate(()=>document.documentElement.scrollWidth)).toBeLessThanOrEqual(width);
 expect(state.mutations.filter(p=>/quotes|bookings|payment-intents/.test(p))).toEqual([]);
});

test("UX expanded map stages a point, Escape cancels and confirmation changes the draft once",async({page})=>{
 await fixture(page,true);await page.setViewportSize({width:390,height:844});await page.goto("/jazda");
 await selectFixtureLocation(page,"vyzdvihnutia","48.1","17.1");await selectFixtureLocation(page,"cieľa","48.2","17.2");
 await page.locator(".route-advanced>summary").click();
 await page.getByRole("button",{name:"Nástup na mape",exact:true}).click();
 const open=page.getByRole("button",{name:"Zväčšiť mapu",exact:true});await open.click();
 const dialog=page.getByRole("dialog",{name:"Výber miesta na mape"});
 await expect(dialog).toBeVisible();await expect(dialog.getByRole("button",{name:"Potvrdiť bod"})).toBeDisabled();
 await dialog.getByRole("button",{name:"Použiť stred mapy",exact:true}).click();
 await expect(page.getByText("Poloha zariadenia", { exact: true })).toHaveCount(2);
 await page.keyboard.press("Escape");await expect(dialog).toHaveCount(0);await expect(open).toBeFocused();
 await open.click();await page.getByRole("button",{name:"Použiť stred mapy",exact:true}).click();
 await page.getByRole("button",{name:"Potvrdiť bod",exact:true}).click();
 await expect(page.getByText("Bod vybraný na mape", { exact: true })).toBeVisible();
 await expect(page.getByRole("dialog")).toHaveCount(0);await expect(open).toBeFocused();
});

test('UX02 category map is read-only, expanded view preserves route and editor re-enables selection',async({page})=>{
 await fixture(page,true);await page.setViewportSize({width:390,height:844});let requests=0;
 await page.route("**/api/v1/public/ride-options",r=>{requests++;return r.fulfill({json:rideOptionsFixture()});});
 await page.goto("/jazda");await selectFixtureLocation(page,"vyzdvihnutia","48.1","17.1");await selectFixtureLocation(page,"cieľa","48.2","17.2");
 await page.getByRole("button",{name:"Zobraziť jazdy"}).click();await expect(page.locator(".vehicle-option:enabled")).toHaveCount(4);
 await expect(page.getByRole("group",{name:"Výber bodu na mape",exact:true})).toHaveCount(0);
 await page.evaluate(()=>{const c=(window as unknown as {__routeGoogle:{instances:{emit:(name:string,event:unknown)=>void}[]}}).__routeGoogle;c.instances[0].emit("click",{latLng:{lat:()=>49,lng:()=>18}});});
 await expect(page.locator(".vehicle-option:enabled")).toHaveCount(4);expect(requests).toBe(1);
 const mapCount=await page.evaluate(()=>(window as unknown as {__routeGoogle:{maps:number}}).__routeGoogle.maps);
 await page.getByRole("button",{name:"Zväčšiť mapu",exact:true}).click();await expect(page.getByRole("dialog",{name:"Mapa trasy",exact:true})).toBeVisible();
 await expect(page.getByRole("button",{name:"Potvrdiť bod",exact:true})).toHaveCount(0);await page.keyboard.press("Escape");
 expect(await page.evaluate(()=>(window as unknown as {__routeGoogle:{maps:number}}).__routeGoogle.maps)).toBe(mapCount);
 await page.getByRole("button",{name:"Upraviť trasu",exact:false}).click();await expect(page.getByRole("button",{name:"Nástup na mape",exact:true})).toBeVisible();
 expect(await page.evaluate(()=>(window as unknown as {__routeGoogle:{maps:number}}).__routeGoogle.maps)).toBe(mapCount+1);
});

test("ROUTE anonymous draft survives focus and stays in memory", async ({ page }) => {
  const state = await fixture(page); state.logged = false;
  const bootstrap = page.waitForResponse(r => r.url().endsWith("/web/auth/refresh"));
  await page.goto("/jazda"); await bootstrap;
  await selectFixtureLocation(page, "vyzdvihnutia", "48.1", "17.1");
  await dest(page).fill("Rozpracovaný cieľ");
  const verification = page.waitForResponse(r => r.url().endsWith("/web/auth/refresh"));
  await page.evaluate(() => window.dispatchEvent(new Event("focus")));
  expect((await verification).status()).toBe(401);
  await expect(dest(page)).toHaveValue("Rozpracovaný cieľ");
  await openRouteOptions(page);
  await expect(page.getByText("Poloha vyzdvihnutia je potvrdená", { exact: false })).toBeVisible();
  expect(await page.evaluate(() => [...Object.keys(localStorage), ...Object.keys(sessionStorage)])).toEqual(["taxido.privacy-notice.v1"]);
  expect(state.mutations.filter(path => /quotes|bookings|payment-intents/.test(path))).toEqual([]);
});
