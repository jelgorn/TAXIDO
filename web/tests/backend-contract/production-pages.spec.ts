import { test, expect, type Page } from "@playwright/test";
import AxeBuilder from "@axe-core/playwright";
import { bookingFixture } from "../fixtures/booking.ts";
import { quoteOwner } from "../fixtures/quote.ts";

const id = (i:number)=>"55555555-5555-4555-8555-"+i.toString().padStart(12,"0");
const item = (i:number)=>({bookingId:id(i),quoteId:id(i+100),status:"SEARCHING",createdAt:"2026-01-01T00:00:00Z",paymentMethod:"CASH",vehicleCategory:"ECONOMY",currency:"EUR",grossTotal:11});
async function fixture(page:Page, authenticated = true) {
  const state={authenticated,items:[] as ReturnType<typeof item>[],nextCursor:null as string|null,fail:0,reads:0,writes:0,pending:null as Promise<void>|null};
  await page.addInitScript(()=>localStorage.setItem("taxido.privacy-notice.v1",JSON.stringify({version:1,savedAt:Date.now()})));
  await page.route("**/api/v1/**",async route=>{
    const request=route.request(), path=new URL(request.url()).pathname;
    if(request.method()!=="GET" && !path.includes("/auth/"))state.writes++;
    if(path.endsWith("/csrf"))return route.fulfill({headers:{"set-cookie":"X=token; Path=/; SameSite=Lax"},json:{headerName:"X-XSRF-TOKEN",cookieName:"X"}});
    if(path.endsWith("/refresh"))return route.fulfill({status:state.authenticated?204:401});
    if(path.includes("/auth/"))return route.fulfill({status:state.authenticated?200:401,json:state.authenticated?{accountId:quoteOwner,email:"fixture@example.test",roles:["CUSTOMER"]}:{code:"UNAUTHENTICATED"}});
    if(path==="/api/v1/bookings") {
      expect(request.method()).toBe("GET");expect(new URL(request.url()).searchParams.get("scope")).toBe("ACTIVE");state.reads++;
      if(state.pending)await state.pending;
      return state.fail?route.fulfill({status:state.fail,json:{code:"BOOKINGS_UNAVAILABLE"}}):route.fulfill({json:{items:state.items,nextCursor:state.nextCursor}});
    }
    const found=state.items.find(i=>path==="/api/v1/bookings/"+i.bookingId);
    if(found)return route.fulfill({json:{...bookingFixture(),bookingId:found.bookingId,quoteId:found.quoteId}});
    return route.fulfill({status:404,json:{code:"NOT_FOUND"}});
  });return state;
}

test("landing transfers unverified text into the real builder without geocoding or a price request",async({page})=>{
  const state=await fixture(page,false);await page.goto("/");
  await expect(page.locator(".demo-route")).toHaveCount(0);
  await expect(page.locator(".booking datalist")).toHaveCount(0);
  await page.getByLabel("Miesto vyzdvihnutia",{exact:true}).fill("<script>neoverené miesto</script>");
  await page.getByLabel("Cieľ cesty",{exact:true}).fill("Iný neoverený cieľ");
  await page.locator(".booking").getByRole("button",{name:"Vybrať jazdu",exact:false}).click();
  await expect(page).toHaveURL(/\/jazda$/);
  await expect(page.getByLabel("Miesto vyzdvihnutia",{exact:true})).toHaveValue("<script>neoverené miesto</script>");
  await expect(page.getByLabel("Cieľ cesty",{exact:true})).toHaveValue("Iný neoverený cieľ");
  await expect(page.getByRole("button",{name:"Zobraziť jazdy",exact:false})).toBeDisabled();
  await expect(page).toHaveURL(/\/jazda$/);expect(state.writes).toBe(0);
  await expect(page.getByText("Použite súradnice alebo polohu zariadenia.",{exact:false}).first()).toBeVisible();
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
    expect((await new AxeBuilder({page}).include("main").analyze()).violations,path).toEqual([]);
  }
});

test("public CTAs navigate truthfully and no support/recruitment submit action collects personal data",async({page})=>{
  const state=await fixture(page,false);await page.goto("/pre-vodicov");
  await page.getByRole("link",{name:"Informácie o spolupráci",exact:false}).click();
  await expect(page.locator("#driver-registration")).toContainText("Odosielanie záujmu zatiaľ nie je dostupné.");
  await expect(page.locator("main form, main input, main textarea, main select")).toHaveCount(0);
  await page.goto("/pomoc");await expect(page.locator("main form, main textarea, main select")).toHaveCount(0);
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
