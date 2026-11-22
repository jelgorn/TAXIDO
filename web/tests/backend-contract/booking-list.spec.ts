import { test, expect, type Page } from "@playwright/test";
import AxeBuilder from "@axe-core/playwright";
import { bookingFixture } from "../fixtures/booking.ts";
import { quoteOwner } from "../fixtures/quote.ts";
const id=(i:number)=>"55555555-5555-4555-8555-"+i.toString().padStart(12,"0");
const cursor="A".repeat(39);
function item(i=1,status="SEARCHING") {return {bookingId:id(i),quoteId:id(i+100),status,createdAt:"2026-01-01T00:00:00Z",paymentMethod:"CASH",vehicleCategory:["ECONOMY","BUSINESS","FIRST_CLASS","XX7"][(i-1)%4],currency:"EUR",grossTotal:10+i};}
async function fixture(page:Page) {
  const s={account:quoteOwner,roles:["CUSTOMER"],auth:200,fail:0,reads:[] as string[],posts:0,pending:null as Promise<void>|null,active:[item()],history:[] as ReturnType<typeof item>[],next:null as string|null,second:[] as ReturnType<typeof item>[]};
  await page.addInitScript(()=>localStorage.setItem("taxido.privacy-notice.v1",JSON.stringify({version:1,savedAt:Date.now()})));
  await page.route("**/api/v1/**",async r=>{
    const req=r.request(),u=new URL(req.url());
    if(req.method()==="POST")s.posts++;
    if(u.pathname.endsWith("/csrf"))return r.fulfill({headers:{"set-cookie":"X=token; Path=/; SameSite=Lax"},json:{headerName:"X-XSRF-TOKEN",cookieName:"X"}});
    if(u.pathname.endsWith("/refresh"))return r.fulfill({status:s.auth===200?204:401});
    if(u.pathname.includes("/auth/"))return r.fulfill({status:s.auth,json:s.auth===200?{accountId:s.account,email:"fixture@example.test",roles:s.roles}:{code:"UNAUTHENTICATED"}});
    if(u.pathname==="/api/v1/bookings"){
      expect(req.method()).toBe("GET");expect(u.searchParams.get("limit")).toBe("20");expect(u.searchParams.has("offset")).toBe(false);
      const scope=u.searchParams.get("scope"),items=s.account===quoteOwner?(scope==="ACTIVE"?s.active:s.history):[];
      s.reads.push(u.search);if(s.pending)await s.pending;
      if(s.fail)return r.fulfill({status:s.fail,headers:{"Retry-After":"60"},json:{code:"BOOKINGS_UNAVAILABLE"}});
      return r.fulfill({json:{items:u.searchParams.has("cursor")?s.second:items,nextCursor:u.searchParams.has("cursor")?null:s.next}});
    }
    const i=[...s.active,...s.history].find(i=>u.pathname.endsWith("/"+i.bookingId));
    if(i)return r.fulfill({json:{...bookingFixture(),bookingId:i.bookingId,quoteId:i.quoteId,status:i.status,price:{...bookingFixture().price,vehicleCategory:i.vehicleCategory}}});
    return r.fulfill({status:404,json:{code:"BOOKING_NOT_FOUND"}});
  });return s;
}
const cards=(page:Page)=>page.locator(".customer-bookings .rideitem");
test("empty scopes, read-only refresh, no periodic list polling and no demo receipts",async({page})=>{
  const s=await fixture(page);s.active=[];await page.clock.install();await page.goto("/moje-jazdy");await expect(page.getByText("Momentálne nemáte aktívnu jazdu.")).toBeVisible();const reads=s.reads.length;
  await page.clock.runFor(120000);expect(s.reads.length).toBe(reads);
  await page.getByRole("button",{name:"História jázd",exact:true}).click();await expect(page.getByText("História objednávok je prázdna.")).toBeVisible();await page.getByRole("button",{name:"Obnoviť zoznam",exact:true}).click();await expect(page.getByText("História objednávok je prázdna.")).toBeVisible();expect(s.posts).toBe(0);
  await expect(page.locator("main")).not.toContainText(/Nadchádzajúce|naplánované|účtenky|Martin|BA 123|Zaplatené/);
});
test("20-item page, opaque nextCursor, deduplication, tie timestamps, four categories and mobile accessibility",async({page})=>{
  const s=await fixture(page);s.active=Array.from({length:20},(_,i)=>item(i+1,["SEARCHING","ASSIGNED","ARRIVED","IN_PROGRESS"][i%4]));s.next=cursor;s.second=[item(20),...Array.from({length:5},(_,i)=>item(i+21))];
  await page.setViewportSize({width:390,height:844});await page.goto("/moje-jazdy");await expect(cards(page)).toHaveCount(20);
  for(const category of ["Comfort","Business","First Class","XXL"])await expect(page.locator(".customer-bookings")).toContainText(category);
  await page.getByRole("button",{name:"Načítať ďalšie",exact:true}).dblclick();await expect(cards(page)).toHaveCount(25);expect(s.reads.filter(q=>q.includes("cursor="))).toHaveLength(1);expect(s.reads.at(-1)).toContain("cursor="+cursor);await expect(page.getByRole("button",{name:"Načítať ďalšie",exact:true})).toHaveCount(0);
  expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true);
  expect((await new AxeBuilder({page}).include("main").analyze()).violations).toEqual([]);
});
test("history only supported statuses; refresh replaces moved entries and detail navigation returns fresh membership",async({page})=>{
  const s=await fixture(page);await page.goto("/moje-jazdy");await expect(cards(page)).toHaveCount(1);await page.getByRole("link",{name:"Detail objednávky "+id(1),exact:true}).click();await expect(page.getByRole("heading",{name:"Objednávka prijatá; vodič zatiaľ nepriradený",exact:true})).toBeVisible();
  s.history=[item(1,"CANCELLED"),item(2,"COMPLETED"),item(3,"EXPIRED"),item(4,"ABORTED")];s.active=[];
  await page.getByRole("link",{name:"Späť na moje jazdy"}).click();await expect(page.getByText("Momentálne nemáte aktívnu jazdu.")).toBeVisible();
  await page.getByRole("button",{name:"História jázd",exact:true}).click();await expect(cards(page)).toHaveCount(4);
  await page.reload();await expect(page.getByText("Momentálne nemáte aktívnu jazdu.")).toBeVisible();expect(s.posts).toBe(0);
});
test("503 keeps stale data, Retry-After blocks repeated reads and manual recovery replaces the first page",async({page})=>{
  const s=await fixture(page);await page.clock.install();await page.goto("/moje-jazdy");await expect(cards(page)).toHaveCount(1);s.fail=503;
  await page.getByRole("button",{name:"Obnoviť zoznam"}).click();await expect(page.getByText("Zobrazené jazdy nemusia byť aktuálne.",{exact:false})).toBeVisible();await expect(page.getByText("Jazdy sa nepodarilo načítať.",{exact:false})).toBeVisible();const reads=s.reads.length;
  await page.getByRole("button",{name:"Obnoviť zoznam"}).click();expect(s.reads.length).toBe(reads);await page.clock.runFor(61000);expect(s.reads.length).toBe(reads);
  s.fail=0;s.active=[];await page.getByRole("button",{name:"Obnoviť zoznam"}).click();await expect(page.getByText("Momentálne nemáte aktívnu jazdu.")).toBeVisible();
});
test("late list after tab switch, identity change and cross-tab logout never leaks old items",async({page})=>{
  const s=await fixture(page);let release!:()=>void;s.pending=new Promise<void>(r=>{release=r;});await page.goto("/moje-jazdy");await expect.poll(()=>s.reads.length).toBe(1);
  await page.getByRole("button",{name:"História jázd",exact:true}).click();s.account=id(999);
  await page.evaluate(()=>{const c=new BroadcastChannel("taxido-web-session");c.postMessage("changed");c.close();});s.pending=null;release();
  await expect(page.getByText("História objednávok je prázdna.")).toBeVisible();await expect(cards(page)).toHaveCount(0);
  await page.evaluate(()=>{const c=new BroadcastChannel("taxido-web-session");c.postMessage("logout");c.close();});await expect(page.getByRole("heading",{name:"Prihláste sa a pozrite si svoje jazdy"})).toBeVisible();await expect(cards(page)).toHaveCount(0);expect(s.posts).toBe(0);
});
for(const status of [401,403])test("list "+status+" clears private content",async({page})=>{
  const s=await fixture(page);await page.goto("/moje-jazdy");await expect(cards(page)).toHaveCount(1);s.fail=status;if(status===401)s.auth=401;await page.getByRole("button",{name:"Obnoviť zoznam"}).click();await expect(cards(page)).toHaveCount(0);await expect(page.getByText(status===401?"Platnosť prihlásenia vypršala. Prihláste sa znova.":"Jazdy nie sú dostupné. Prihláste sa znova.")).toBeVisible();
});
test("malformed cursor or out-of-scope status cannot drive pagination",async({page})=>{
  const s=await fixture(page);s.next="invalid";await page.goto("/moje-jazdy");await expect(page.getByText("Jazdy sa nepodarilo načítať.",{exact:false})).toBeVisible();await expect(cards(page)).toHaveCount(0);s.next=null;s.active=[item(1,"WAITING_PAYMENT")];await page.reload();await expect(page.getByText("Jazdy sa nepodarilo načítať.",{exact:false})).toBeVisible();await expect(cards(page)).toHaveCount(0);
});
test("anonymous and DRIVER-only list are gated; numeric demo details remain blocked",async({page})=>{
  const s=await fixture(page);s.roles=["DRIVER"];await page.goto("/moje-jazdy");await expect(page.getByRole("heading",{name:"Prihláste sa a pozrite si svoje jazdy"})).toBeVisible();expect(s.reads.length).toBe(0);
  s.auth=401;await page.reload();await expect(page.getByRole("heading",{name:"Prihláste sa a pozrite si svoje jazdy"})).toBeVisible();
  for(const path of ["/moje-jazdy/1","/moje-jazdy/2","/moje-jazdy/3"]){await page.goto(path);await expect(page.locator("main")).not.toContainText(/Martin|BA 123|účtenka|Nadchádzajúce/);}
});
test("list and detail discovery never resolve or replace an uncertain 04A journal",async({page})=>{
  const s=await fixture(page),key="taxido.booking-recovery.v1";
  const raw=JSON.stringify({version:1,records:[{accountId:quoteOwner,customerId:bookingFixture().customerId,quoteId:item().quoteId,idempotencyKey:crypto.randomUUID(),paymentMethod:"CASH",createdAt:new Date().toISOString(),state:"pending",digest:"0".repeat(64)}]});
  await page.addInitScript(({key,raw})=>sessionStorage.setItem(key,raw),{key,raw});await page.goto("/moje-jazdy");await expect(cards(page)).toHaveCount(1);
  expect(await page.evaluate(k=>sessionStorage.getItem(k),key)).toBe(raw);await page.getByRole("link",{name:"Detail objednávky "+id(1),exact:true}).click();await page.getByText("Údaje objednávky",{exact:true}).click();await expect(page.getByText(id(1),{exact:true})).toBeVisible();
  expect(await page.evaluate(k=>sessionStorage.getItem(k),key)).toBe(raw);expect(s.posts).toBe(0);
});
test("inconsistent list 401 with renewable identity stops after bounded auth recovery",async({page})=>{
  const s=await fixture(page);await page.clock.install();await page.goto("/moje-jazdy");await expect(cards(page)).toHaveCount(1);s.fail=401;
  await page.getByRole("button",{name:"Obnoviť zoznam"}).click();await expect(page.getByText("Pred ďalším načítaním počkajte",{exact:false})).toBeVisible();await expect(cards(page)).toHaveCount(0);
  const reads=s.reads.length;expect(reads).toBeLessThanOrEqual(3);await page.clock.runFor(120000);expect(s.reads.length).toBe(reads);
});
