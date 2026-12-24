import { test, expect } from "@playwright/test";
import AxeBuilder from "@axe-core/playwright";

import { fixture, id, item } from "../fixtures/production-pages.ts";
test("landing blocks unverified text without geocoding or a price request",async({page})=>{
  const state=await fixture(page,false);await page.route("**/map-config.json",r=>r.fulfill({json:{enabled:false}}));await page.goto("/");
  await expect(page.getByRole("main").getByRole("button",{name:"Objednať jazdu"}).first()).toBeVisible();
  await expect(page.getByLabel("Miesto vyzdvihnutia",{exact:true})).toHaveCount(0);
  await page.getByRole("banner").getByRole("button",{name:"Objednať jazdu",exact:true}).click();await expect(page).toHaveURL("/jazda");
  await expect(page.locator(".demo-route")).toHaveCount(0);
  await expect(page.locator(".route-form-panel datalist")).toHaveCount(0);
  await page.getByLabel("Miesto vyzdvihnutia",{exact:true}).fill("<script>neoverené miesto</script>");
  await page.getByLabel("Cieľ cesty",{exact:true}).fill("Iný neoverený cieľ");
  await expect(page.locator(".route-form-panel").getByRole("button",{name:"Zobraziť ceny",exact:true})).toBeDisabled();
  await expect(page).toHaveURL("/jazda");
  await expect(page.getByLabel("Miesto vyzdvihnutia",{exact:true})).toHaveValue("<script>neoverené miesto</script>");
  await expect(page.getByLabel("Cieľ cesty",{exact:true})).toHaveValue("Iný neoverený cieľ");
  await expect(page.getByRole("button",{name:"Zobraziť ceny",exact:true})).toBeDisabled();
  await expect(page).toHaveURL("/jazda");expect(state.writes).toBe(0);
  await expect(page.locator(".route-map-empty").getByRole("status")).toHaveText("Mapa je vypnutá. Vyhľadávanie adries nie je dostupné.");
});

test("active route has real empty, single-detail and multiple-choice states and no mutations",async({page})=>{
  const state=await fixture(page);await page.setViewportSize({width:375,height:900});await page.goto("/aktivna-jazda");
  await expect(page.getByText("Momentálne nemáte aktívnu jazdu.",{exact:true})).toBeVisible();
  await expect(page.getByRole("button",{name:"História jázd",exact:true})).toHaveCount(0);
  state.items=[item(1)];await page.getByRole("button",{name:"Obnoviť zoznam",exact:true}).click();
  await expect(page).toHaveURL(new RegExp("/moje-jazdy/"+id(1)+"$"));
  await expect(page.getByRole("heading",{name:"Objednávka prijatá; vodič zatiaľ nepriradený",exact:true})).toBeVisible();
  state.items=[item(1),item(2)];await page.goto("/aktivna-jazda");
  await expect(page.locator(".customer-bookings .rideitem")).toHaveCount(2);await expect(page).toHaveURL(/aktivna-jazda$/);
  expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true);
  await page.getByRole("link",{name:"Detail objednávky "+id(2),exact:true}).click();
  await expect(page).toHaveURL(new RegExp("/moje-jazdy/"+id(2)+"$"));expect(state.writes).toBe(0);
});

test("a partial page, outage and late post-logout response cannot select a booking",async({page})=>{
  const state=await fixture(page);state.items=[item(1)];state.nextCursor="A".repeat(39);
  await page.goto("/aktivna-jazda");await expect(page.getByRole("button",{name:"Načítať ďalšie",exact:true})).toBeVisible();
  await expect(page).toHaveURL(/aktivna-jazda$/);state.fail=503;await page.getByRole("button",{name:"Obnoviť zoznam",exact:true}).click();
  await expect(page.getByText("Jazdy sa nepodarilo načítať.",{exact:false})).toBeVisible();await expect(page).toHaveURL(/aktivna-jazda$/);
  state.fail=0;state.nextCursor=null;let release!:()=>void;state.pending=new Promise<void>(r=>{release=r;});
  await page.reload();await expect.poll(()=>state.reads).toBe(3);
  state.authenticated=false;await page.evaluate(()=>{const c=new BroadcastChannel("taxido-web-session");c.postMessage("logout");c.close();});
  state.pending=null;release();await expect(page.getByRole("heading",{name:"Prihláste sa a pozrite si svoje jazdy"})).toBeVisible();
  await expect(page.locator(".customer-bookings .rideitem")).toHaveCount(0);await expect(page).toHaveURL(/aktivna-jazda$/);expect(state.writes).toBe(0);
});

const publicPaths=["/","/jazda","/jazda/vyber","/jazda/potvrdenie","/prihlasenie","/registracia","/overenie-emailu","/obnova-hesla","/nove-heslo","/pre-vodicov","/pomoc","/pravne","/pravne/sukromie","/pravne/cookies","/ucet","/aktivna-jazda","/moje-jazdy"];
for(const width of [375,1440])test("production public pages, navigation targets, no fictional results and accessibility at "+width,async({page})=>{
  test.setTimeout(120000);await fixture(page,false);await page.setViewportSize({width,height:900});
  for(const path of publicPaths) {
    await page.goto(path);await expect(page.locator("h1").first()).toBeVisible();
    await expect(page.locator("body")).not.toContainText(/Martin K\.|BA 123 XY|100 hodnotení|7,50 €|Ukážka registrácie je dokončená|Správa sa neodoslala|iba v ukážkovom režime|Nevytvára skutočné objednávky|Dnes 14:32/);
    expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth),path).toBe(true);
    for(const href of await page.locator("a[href]").evaluateAll(nodes=>nodes.map(n=>n.getAttribute("href")!))) {
      const url=new URL(href,page.url());
      if(url.origin===new URL(page.url()).origin) {
        expect([...publicPaths,"/moje-jazdy"],href).toContain(url.pathname);
        if(url.hash)expect(await page.evaluate(hash=>!!document.getElementById(decodeURIComponent(hash.slice(1))),url.hash),href).toBe(true);
      }
    }
    if (path === "/ucet") {
      const signIn = page.getByRole("main").getByRole("button", { name: "Prihlásenie", exact: true });
      await expect(signIn).toBeEnabled();
      await expect(signIn).toHaveCSS("background-color", "rgb(17, 17, 17)");
    }
    expect((await new AxeBuilder({page}).include("main").analyze()).violations,path).toEqual([]);
  }
});

for (const dark of [false, true]) test(`account sign-in keeps contrast through session loading in ${dark ? "dark" : "light"}`, async ({page}) => {
  await fixture(page, false);
  let release!: () => void;
  const pending = new Promise<void>(resolve => { release = resolve; });
  await page.route("**/api/v1/web/auth/me", async route => {
    await pending;
    await route.fulfill({ status: 401, json: { code: "UNAUTHENTICATED" } });
  });
  await page.goto("/ucet");
  const signIn = page.getByRole("main").getByRole("button", { name: "Prihlásenie", exact: true });
  await expect(signIn).toBeDisabled();
  await page.evaluate(dark => document.documentElement.classList.toggle("dark", dark), dark);
  await signIn.evaluate(button => {
    const samples: { color: string; background: string; disabled: boolean }[] = [];
    Object.assign(button, { samples });
    const sample = () => {
      const style = getComputedStyle(button);
      samples.push({color: style.color, background: style.backgroundColor, disabled: button.hasAttribute("disabled")});
      if (samples.length < 24 || samples.every(row => row.disabled)) requestAnimationFrame(sample);
    };
    sample();
  });
  release();
  await expect(signIn).toBeEnabled();
  await expect.poll(() => signIn.evaluate(button => {
    const {samples} = button as HTMLButtonElement & { samples: { disabled: boolean }[] };
    return samples.length >= 24 && samples.some(row => !row.disabled);
  })).toBe(true);
  const samples = await signIn.evaluate(button => (button as HTMLButtonElement & {
    samples: { color: string; background: string; disabled: boolean }[];
  }).samples);
  expect(samples.some(row => row.disabled)).toBe(true);
  expect(samples.some(row => !row.disabled)).toBe(true);
  for (const row of samples) {
    expect([row.color, row.background]).toEqual(row.disabled
      ? dark ? ["rgb(163, 163, 163)", "rgb(38, 38, 38)"] : ["rgb(82, 82, 82)", "rgb(229, 229, 229)"]
      : dark ? ["rgb(17, 17, 17)", "rgb(255, 210, 0)"] : ["rgb(255, 255, 255)", "rgb(17, 17, 17)"]);
  }
});

test("public CTAs navigate truthfully and no support/recruitment submit action collects personal data",async({page})=>{
  const state=await fixture(page,false);await page.goto("/pre-vodicov");
  await page.getByRole("link",{name:"Ako sa stať vodičom",exact:false}).click();
  await expect(page.locator("#driver-registration")).toContainText("Žiadosť o registráciu vodiča");
  await expect(page.locator("#driver-registration").getByRole("link",{name:"Vytvoriť účet",exact:false})).toHaveAttribute("href","/registracia");
  await expect(page.locator('a[href^="mailto:"]',{hasText:"Poslať žiadosť"})).toHaveCount(0);
  await expect(page.locator("main form, main input, main textarea, main select")).toHaveCount(0);
  await page.goto("/pomoc");await expect(page.locator("main form, main textarea, main select")).toHaveCount(0);
  for(const name of ["Napísať podpore","Nahlásiť problém"]) await expect(page.getByRole("main").getByRole("link",{name,exact:false})).toHaveAttribute("href",/^mailto:podpora@example\.invalid\?subject=/);
  await page.getByLabel("Vyhľadať v častých otázkach").fill("účtenku");await expect(page.locator("main details")).toHaveCount(1);
  await page.getByRole("button",{name:"Zobraziť vlastné jazdy",exact:false}).click();await expect(page).toHaveURL(/moje-jazdy$/);
  await page.goto("/pravne");await page.getByRole("button",{name:"Ochrana osobných údajov",exact:true}).click();await expect(page).toHaveURL(/pravne\/sukromie$/);
  await page.getByRole("button",{name:"Cookies",exact:true}).click();await expect(page).toHaveURL(/pravne\/cookies$/);
  await expect(page.locator("main")).toContainText("taxido.booking-recovery.v1");
  await page.getByRole("button",{name:"Otvoriť cookie banner",exact:false}).click();await expect(page.locator(".cookie-notice")).toBeVisible();
  await page.getByRole("button",{name:"Rozumiem, pokračovať",exact:false}).click();
  await page.getByRole("link",{name:"Aktívna jazda",exact:true}).click();await expect(page).toHaveURL(/aktivna-jazda$/);
  await expect(page.getByRole("heading",{name:"Prihláste sa a pozrite si svoje jazdy"})).toBeVisible();expect(state.writes).toBe(0);
  expect((await page.goto("/moje-jazdy/1"))!.status()).toBe(404);
});

for(const width of [390,768])test('UX02 mobile navigation keyboard disclosure at '+width,async({page})=>{
 await fixture(page);await page.setViewportSize({width,height:844});await page.goto("/jazda");
 const toggle=page.getByRole("button",{name:"Otvoriť navigáciu",exact:true});await expect(toggle).toHaveAttribute("aria-expanded","false");
 await expect(page.locator("header nav")).not.toBeVisible();await toggle.press("Enter");await expect(page.locator("header nav")).toBeVisible();
 for(const link of await page.locator("header nav a").all()){const box=await link.boundingBox();expect(box!.height).toBeGreaterThanOrEqual(44);expect(box!.x+box!.width).toBeLessThanOrEqual(width);}
 await page.keyboard.press("Escape");await expect(toggle).toBeFocused();await toggle.click();await page.locator("header nav").getByRole("link",{name:"Moje jazdy",exact:true}).click();
 await expect(page).toHaveURL(/moje-jazdy$/);await expect(page.locator("header nav")).not.toBeVisible();
 expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true);
});
