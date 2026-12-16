import { selectFixtureLocation } from "../fixtures/route-ui";
import { test, expect, type Page } from "@playwright/test";
import { rideOptionsFixture } from "../fixtures/ride-options.ts";
import AxeBuilder from "@axe-core/playwright";
import { fixture } from "../fixtures/route.ts";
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
      await expect(metrics).toContainText("14 min jazdy");
      const attribution = metrics.getByRole("img", { name: "Google Maps", exact: true });
      if (googleRoute) {
        await expect(attribution).toBeVisible();
        await expect.poll(() => attribution.evaluate((image: HTMLImageElement) => image.naturalWidth)).toBe(196);
      } else {
        await expect(attribution).toHaveCount(0);
      }
      if (mapEnabled) await expect(page.getByText("GOOGLE API FIXTURE — bez geografického podkladu")).toBeVisible();
      else await expect(page.locator("#route-map")).toContainText("Mapa je vypnutá");
      expect(state.bootstrap).toBe(mapEnabled ? 1 : 0);
      expect(state.external).toEqual([]);
    });
  }
}
test("ROUTE disabled provider, text-only rejection, GPS 0,0, full swap and no fabricated offer", async ({ page }) => {
  const state = await fixture(page); await page.goto("/jazda"); await expect(page.getByText("Mapa je vypnutá", { exact: false }).first()).toBeVisible();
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
  await expect(page.getByText("Poloha vyzdvihnutia je potvrdená", { exact: false })).toBeVisible();
  await pickup(page).fill("new text"); await expect(page.getByText("Poloha vyzdvihnutia nie je potvrdená", { exact: false })).toBeVisible();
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
  await expect(pickup(page)).toHaveValue("Hodžovo námestie"); await expect(page.getByText("Poloha vyzdvihnutia nie je potvrdená", { exact: false })).toBeVisible();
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
  await expect(input).toBeEnabled(); await expect(page.getByText("Poloha cieľa je potvrdená", { exact: false })).toBeVisible();
  await page.evaluate(() => (window as Window & { gm_authFailure?: () => void }).gm_authFailure?.());
  await expect(page.getByText("Mapa momentálne nie je dostupná", { exact: false }).first()).toBeVisible();
  await expect(page.getByText("Poloha cieľa je potvrdená", { exact: false })).toBeVisible(); expect(state.external).toEqual([]);
});
test("ROUTE invalid config never loads provider; keyboard GPS alternative and mobile accessibility", async ({ page }) => {
  const state = await fixture(page, true); state.invalid = true; await page.setViewportSize({ width: 390, height: 844 }); await page.goto("/jazda");
  await expect(page.getByText("Mapa momentálne nie je dostupná", { exact: false }).first()).toBeVisible(); expect(state.bootstrap).toBe(0);
  await expect(page.getByText(/Zadať súradnice|Overiť súradnice|Šírka vyzdvihnutia/)).toHaveCount(0);
  await selectFixtureLocation(page, "vyzdvihnutia", "0", "0", true);
  await expect(page.getByText("Poloha vyzdvihnutia je potvrdená", { exact: false })).toBeVisible();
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
  const button = page.getByRole("button", { name: "Moja poloha – nástup", exact: true });
  await button.click(); await page.evaluate(() => (window as unknown as { __gpsSuccess: (v: unknown) => void }).__gpsSuccess({ coords: { latitude: 48.123456789, longitude: 17.1, accuracy: 10 } }));
  await expect(pickup(page)).toHaveValue("Poloha zariadenia");
  for (const [code, message] of [[1, "Prístup k polohe ste nepovolili"], [3, "Zistenie polohy trvalo príliš dlho"], [2, "Poloha zariadenia nie je dostupná"]] as const) {
    await button.click();
    await page.evaluate(code => (window as unknown as { __gpsError: (v: unknown) => void }).__gpsError({ code }), code);
    await expect(button).toBeEnabled();
    await expect(page.locator(".point-feedback")).toContainText(message);
  }
  await expect(page.getByText("Poloha vyzdvihnutia je potvrdená", { exact: false })).toBeVisible();
  await button.click(); await page.evaluate(() => (window as unknown as { __gpsSuccess: (v: unknown) => void }).__gpsSuccess({ coords: { latitude: 49, longitude: 18, accuracy: 500 } }));
  await expect(page.getByText("Poloha nie je dostatočne presná", { exact: false })).toBeVisible();
  await button.click(); await pickup(page).fill("Edited while GPS pending"); await page.evaluate(() => (window as unknown as { __gpsSuccess: (v: unknown) => void }).__gpsSuccess({ coords: { latitude: 49, longitude: 18, accuracy: 10 } }));
  await expect(pickup(page)).toHaveValue("Edited while GPS pending"); await expect(page.getByText("Poloha vyzdvihnutia nie je potvrdená", { exact: false })).toBeVisible(); expect(state.external).toEqual([]);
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
  const message = failure === "map" ? "Mapu sa nepodarilo zobraziť" : failure === "widget" ? "Vyhľadávanie nie je dostupné" : failure === "places" ? "Vyhľadávanie adries nie je dostupné" : "Mapa momentálne nie je dostupná";
  await expect(page.getByText(message, { exact: false }).first()).toBeVisible();
  if (failure === "map") {
    await expect(page.getByRole("status").filter({ hasText: "Mapu sa nepodarilo zobraziť" }))
      .toHaveText("Mapu sa nepodarilo zobraziť. Použite polohu zariadenia.");
    await expect(page.getByRole("textbox", { name: /súradnic|šírka|dĺžka/i })).toHaveCount(0);
    const mapBox = await page.locator(".real-route-map").boundingBox(), feedback = await page.locator(".map-feedback").boundingBox();
    expect(feedback!.y + feedback!.height).toBeLessThanOrEqual(mapBox!.y + mapBox!.height);
  }
  await selectFixtureLocation(page, "vyzdvihnutia", "48.1", "17.1"); await expect(page.getByText("Poloha vyzdvihnutia je potvrdená", { exact: false })).toBeVisible();
  expect(errors).toEqual([]); expect(state.external).toEqual([]);
});

for(const width of [390,768,1440])test("MAP selection, drag, keyboard center, clear and cleanup at "+width,async({page})=>{
 const state=await fixture(page,true);await page.setViewportSize({width,height:900});await page.goto("/jazda");
 await expect(page.getByRole("button",{name:"Nástup na mape",exact:true})).toBeVisible();
 async function clickPoint(lat:number,lng:number){await page.evaluate(({lat,lng})=>{
  const c=(window as unknown as {__routeGoogle:{instances:{emit:(name:string,event:unknown)=>void}[]}}).__routeGoogle;
  c.instances[0].emit("click",{latLng:{lat:()=>lat,lng:()=>lng}});
 },{lat,lng});}
 const openPickup=page.getByRole("button",{name:"Nástup na mape",exact:true});
 await openPickup.click();await clickPoint(48.1,17.1);
 await page.getByRole("button",{name:"Potvrdiť miesto nástupu",exact:true}).click();
 await expect(page.getByText("Bod vybraný na mape", { exact: true }).first()).toBeVisible();
 await page.getByRole("button",{name:"Cieľ na mape",exact:true}).click();await clickPoint(48.2,17.2);
 await page.getByRole("button",{name:"Potvrdiť cieľ",exact:true}).click();
 await expect(page.getByText("Bod vybraný na mape", { exact: true })).toHaveCount(2);
 await openPickup.click();
 await page.evaluate(()=>{
  const c=(window as unknown as {__routeGoogle:{markers:{map:unknown;position:{lat:number;lng:number};dispatchEvent:(e:Event)=>void}[]}}).__routeGoogle;
  const m=c.markers.filter(m=>m.map)[0];m.position={lat:48.3,lng:17.3};m.dispatchEvent(new Event("gmp-dragend"));
 });
 await page.getByRole("button",{name:"Potvrdiť miesto nástupu",exact:true}).click();
 await expect(page.getByText("Poloha vyzdvihnutia je potvrdená",{exact:false})).toBeVisible();
 await page.getByRole("button",{name:"Cieľ na mape",exact:true}).click();
 await page.getByRole("button",{name:"Použiť stred mapy",exact:true}).press("Enter");
 await page.getByRole("button",{name:"Potvrdiť cieľ",exact:true}).press("Enter");
 await page.getByRole("button",{name:"Odstrániť cieľ",exact:true}).click();await expect(dest(page)).toHaveValue("");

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
 await page.keyboard.press("Escape");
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
  const overlays = await page.evaluate(() => {
    const calls = (window as unknown as { __routeGoogle: {
      polylines: { map: unknown; options: google.maps.PolylineOptions }[];
      markers: (HTMLElement & { map: unknown; firstElementChild: Element & { options: google.maps.marker.PinElementOptions } })[];
    } }).__routeGoogle;
    const color = (value: string | null | undefined) => value?.replace(/^#(.)(.)(.)$/, "#$1$1$2$2$3$3");
    const lines = calls.polylines.filter(line => line.map).map(line => color(line.options.strokeColor));
    const pins = calls.markers.filter(item => item.map).map(item => {
      const { glyphText, background, glyphColor, borderColor } = item.firstElementChild.options;
      return { glyphText, background: color(background), glyphColor: color(glyphColor), borderColor: color(borderColor) };
    });
    return { lines, pins };
  });
  expect(overlays).toEqual({
    lines: ["#111111"],
    pins: [
      { glyphText: "A", background: "#111111", glyphColor: "#ffffff", borderColor: "#ffffff" },
      { glyphText: "B", background: "#ffffff", glyphColor: "#111111", borderColor: "#111111" },
    ],
  });
  await page.getByRole("button", { name: "Upraviť trasu", exact: false }).click();
  await dest(page).fill("Nový neoverený cieľ");
  expect(await activeLines()).toBe(0); expect(computations).toBe(1);
  await expect(page.getByText("Potvrďte cieľ cesty.", { exact: true })).toBeVisible();
  expect(state.bootstrap).toBe(1); expect(state.external).toEqual([]);
});

for (const width of [320,375,390,430,768,1024,1280,1440,1920]) test("UX compact task layout and one explicit estimate at "+width,async({page})=>{
 const state=await fixture(page,true);await page.setViewportSize({width,height:1000});
 let prices=0;await page.route("**/api/v1/public/ride-options",r=>{prices++;return r.fulfill({json:rideOptionsFixture()});});
 await page.goto("/jazda");await expect(page.getByRole("button",{name:"Zobraziť jazdy"})).toBeDisabled();
 await expect(page.getByText("Zadať súradnice vyzdvihnutia",{exact:true})).toHaveCount(0);
 await selectFixtureLocation(page,"vyzdvihnutia","48.1","17.1");await selectFixtureLocation(page,"cieľa","48.2","17.2");
 const form=await page.locator(".ride-panel").boundingBox(),map=await page.locator(".ride-map").boundingBox();
 expect(await page.evaluate(()=>document.documentElement.scrollWidth)).toBeLessThanOrEqual(width);
 if(width>=1024){expect(map!.width).toBeGreaterThan(form!.width);expect(form!.width).toBeGreaterThanOrEqual(400);expect(form!.width).toBeLessThanOrEqual(480);}
 else expect(map!.y).toBeGreaterThan(form!.y+form!.height-1);
 await page.getByRole("button",{name:"Zobraziť jazdy"}).click();
 await expect(page.locator(".vehicle-option:enabled")).toHaveCount(4);expect(prices).toBe(1);
 await expect(page.getByRole("button",{name:"Zväčšiť mapu",exact:true})).toBeVisible();
 const dark=[390,768,1440].includes(width);
 await page.evaluate(dark=>document.documentElement.classList.toggle("dark",dark),dark);
 const cards=page.locator(".vehicle-option:enabled");
 const surface=dark?"rgb(28, 28, 28)":"rgb(255, 255, 255)";
 const hoverSurface=dark?"rgb(48, 48, 48)":"rgb(229, 229, 229)";
 await page.mouse.move(0,0);
 for(const card of await cards.all()){
   await expect(card).toHaveCSS("background-color",surface);
   const dimensions=await card.boundingBox();
   await card.hover();
   await expect(card).toHaveCSS("background-color",hoverSurface);
   await card.press("Enter");
   await expect(card).toHaveAttribute("aria-pressed","true");
   await expect(page.locator(".vehicle-option[aria-pressed=true]")).toHaveCount(1);
   await expect(card).toHaveCSS("background-color",hoverSurface);
   await expect(card).toHaveCSS("border-top-color",dark?"rgb(255, 210, 0)":"rgb(17, 17, 17)");
   const mark=card.locator(".selection-dot");
   await expect(mark).toHaveText("✓");
   await expect(mark).toHaveCSS("background-color","rgb(255, 210, 0)");
   await expect(mark).toHaveCSS("color","rgb(17, 17, 17)");
   await page.mouse.move(0,0);
   await expect(card).toHaveCSS("background-color",surface);
   const selected=await card.boundingBox();
   expect([selected!.width,selected!.height]).toEqual([dimensions!.width,dimensions!.height]);
   await page.mouse.move(0,0);
 }
 await page.getByRole("button",{name:"Výber jazdy",exact:false}).first().click();expect(prices).toBe(1);
 expect(await page.evaluate(()=>document.documentElement.scrollWidth)).toBeLessThanOrEqual(width);
 expect(state.mutations.filter(p=>/quotes|bookings|payment-intents/.test(p))).toEqual([]);
});

test("UX expanded map stages a point, Escape cancels and confirmation changes the draft once",async({page})=>{
 await fixture(page,true);await page.setViewportSize({width:390,height:844});await page.goto("/jazda");
 await selectFixtureLocation(page,"vyzdvihnutia","48.1","17.1");await selectFixtureLocation(page,"cieľa","48.2","17.2");
 const open=page.getByRole("button",{name:"Nástup na mape",exact:true});await open.click();
 const dialog=page.getByRole("dialog",{name:"Vyberte miesto nástupu"});
 await expect(dialog).toBeVisible();await expect(dialog.getByRole("button",{name:"Potvrdiť miesto nástupu"})).toBeDisabled();
 await expect(dialog.getByRole("button",{name:"Zrušiť výber"})).toBeFocused();
 await dialog.getByRole("button",{name:"Použiť stred mapy",exact:true}).click();
 await expect(page.getByText("Poloha zariadenia", { exact: true })).toHaveCount(2);
 await page.keyboard.press("Escape");await expect(dialog).toHaveCount(0);await expect(open).toBeFocused();
 await open.click();await page.getByRole("button",{name:"Použiť stred mapy",exact:true}).click();
 await page.getByRole("button",{name:"Potvrdiť miesto nástupu",exact:true}).click();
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
 await expect(page.getByRole("button",{name:/Potvrdiť (miesto nástupu|cieľ)/})).toHaveCount(0);await page.keyboard.press("Escape");
 await expect(page.getByRole("button",{name:"Zväčšiť mapu",exact:true})).toBeFocused();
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
  await expect(page.getByText("Poloha vyzdvihnutia je potvrdená", { exact: false })).toBeVisible();
  expect(await page.evaluate(() => [...Object.keys(localStorage), ...Object.keys(sessionStorage)])).toEqual(["taxido.privacy-notice.v1"]);
  expect(state.mutations.filter(path => /quotes|bookings|payment-intents/.test(path))).toEqual([]);
});
