import { test, expect, type Page } from "@playwright/test";
import AxeBuilder from "@axe-core/playwright";
import { bookingFixture } from "../fixtures/booking.ts";
import { quoteOwner } from "../fixtures/quote.ts";
const id=(i:number)=>"55555555-5555-4555-8555-"+i.toString().padStart(12,"0");
const cursor="A".repeat(39);
function item(i=1,status="SEARCHING") {return {bookingId:id(i),quoteId:id(i+100),status,createdAt:"2026-01-01T00:00:00Z",vehicleCategory:["ECONOMY","BUSINESS","FIRST_CLASS","XX7"][(i-1)%4],currency:"EUR",grossTotal:10+i};}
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
  for(const category of ["Economy","Business","First Class","XXL"])await expect(page.locator(".customer-bookings")).toContainText(category);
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
  const s=await fixture(page);await page.goto("/moje-jazdy");await expect(cards(page)).toHaveCount(1);s.fail=status;if(status===401)s.auth=401;await page.getByRole("button",{name:"Obnoviť zoznam"}).click();await expect(cards(page)).toHaveCount(0);await expect(page.getByText(status===401?"Platnosť prihlásenia vypršala.":"Jazdy nie sú dostupné. Prihláste sa znova.")).toBeVisible();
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
  const s=await fixture(page),key="taxido.booking-recovery.v2";
  const raw=JSON.stringify({version:1,records:[{accountId:quoteOwner,customerId:bookingFixture().customerId,quoteId:item().quoteId,idempotencyKey:crypto.randomUUID(),intentId:crypto.randomUUID(),createdAt:new Date().toISOString(),state:"pending",digest:"0".repeat(64)}]});
  await page.addInitScript(({key,raw})=>sessionStorage.setItem(key,raw),{key,raw});await page.goto("/moje-jazdy");await expect(cards(page)).toHaveCount(1);
  expect(await page.evaluate(k=>sessionStorage.getItem(k),key)).toBe(raw);await page.getByRole("link",{name:"Detail objednávky "+id(1),exact:true}).click();await expect(page.getByRole("heading",{name:"Objednávka prijatá; vodič zatiaľ nepriradený",exact:true})).toBeVisible();await expect(page).toHaveURL(new RegExp("/moje-jazdy/"+id(1)+"$"));
  expect(await page.evaluate(k=>sessionStorage.getItem(k),key)).toBe(raw);expect(s.posts).toBe(0);
});
test("inconsistent list 401 with renewable identity stops after bounded auth recovery",async({page})=>{
  const s=await fixture(page);await page.clock.install();await page.goto("/moje-jazdy");await expect(cards(page)).toHaveCount(1);s.fail=401;
  await page.getByRole("button",{name:"Obnoviť zoznam"}).click();await expect(page.getByText("Platnosť prihlásenia vypršala.")).toBeVisible();await expect(cards(page)).toHaveCount(0);
  const reads=s.reads.length;expect(reads).toBe(3);expect(s.posts).toBe(1);await page.clock.runFor(120000);expect(s.reads.length).toBe(reads);
});

for(const stage of ["owner","resource","mixed","post-rotation-csrf","post-rotation-me"] as const) test("two tabs recover concurrent "+stage+" 401s with one cookie rotation",async({page,context})=>{
  const peer=await context.newPage();
  const origin="http://127.0.0.1:3001";
  await context.addCookies([
    {name:"TEST_ACCESS",value:"1",url:origin,httpOnly:true,sameSite:"Lax"},
    {name:"TEST_REFRESH",value:"1",url:origin,httpOnly:true,sameSite:"Lax"},
  ]);
  await context.addInitScript(()=>{
    localStorage.setItem("taxido.privacy-notice.v1",JSON.stringify({version:1,savedAt:Date.now()}));
    Object.defineProperty(document,"visibilityState",{configurable:true,value:"visible"});
  });
  let expiredAccess=0, rejected=0, preflightFailures=0, rotations=0, reads=0;
  let rotator: typeof page | undefined, postRotationFaults=0;
  let release!:()=>void;
  const both=new Promise<void>(resolve=>{release=resolve;});
  await context.route("**/api/v1/**",async route=>{
    const req=route.request(), path=new URL(req.url()).pathname;
    const cookies=(await req.allHeaders()).cookie ?? "";
    const old = expiredAccess > 0 && cookies.split("; ").includes("TEST_ACCESS="+expiredAccess);
    const reject = async () => {
      if(++rejected===2)release();
      await both;
      return route.fulfill({status:401,json:{code:"UNAUTHENTICATED"}});
    };
    if(path.endsWith("/me")){
      if(stage==="post-rotation-me" && route.request().frame().page()===rotator && postRotationFaults===0){
        postRotationFaults++;return route.abort("failed");
      }
      if(old && (stage==="owner" || stage==="mixed" && preflightFailures===0)){
        preflightFailures++;
        return reject();
      }
      return route.fulfill({json:{accountId:quoteOwner,email:"fixture@example.test",roles:["CUSTOMER"]}});
    }
    if(path.endsWith("/csrf")){
      if(stage==="post-rotation-csrf" && route.request().frame().page()===rotator && postRotationFaults===0){
        postRotationFaults++;return route.abort("failed");
      }
      return route.fulfill({headers:{"set-cookie":"X=token; Path=/; SameSite=Lax"},json:{headerName:"X-XSRF-TOKEN",cookieName:"X"}});
    }
    if(path.endsWith("/refresh")){
      rotations++;
      rotator ??= route.request().frame().page();
      expect(cookies).toContain("TEST_REFRESH="+rotations);
      expect(req.headers()["x-xsrf-token"]).toBe("token");
      // Playwright's browser context supplies the rotated cookie jar to both tabs.
      await context.addCookies([
        {name:"TEST_ACCESS",value:String(rotations+1),url:origin,httpOnly:true,sameSite:"Lax"},
        {name:"TEST_REFRESH",value:String(rotations+1),url:origin,httpOnly:true,sameSite:"Lax"},
      ]);
      return route.fulfill({status:204});
    }
    expect(req.method()).toBe("GET");
    expect(path).toBe("/api/v1/bookings");
    if(old)return reject();
    if(expiredAccess)expect(cookies).toContain("TEST_ACCESS="+(rotations+1));
    reads++;
    return route.fulfill({json:{items:[item(expiredAccess?expiredAccess+1:1)],nextCursor:null}});
  });
  await Promise.all([page.goto("/moje-jazdy"),peer.goto("/moje-jazdy")]);
  for(const tab of [page,peer])await expect(tab.getByRole("link",{name:"Detail objednávky "+id(1)})).toBeVisible();
  expiredAccess=1;
  // Dispatch both actions without bringing either tab to the foreground.
  await Promise.all([page,peer].map(tab=>tab.getByRole("button",{name:"Obnoviť zoznam",exact:true}).dispatchEvent("click")));
  if(stage==="post-rotation-csrf" || stage==="post-rotation-me"){
    await expect.poll(()=>postRotationFaults).toBe(1);
    const follower=rotator===page?peer:page;
    await expect(follower.getByRole("link",{name:"Detail objednávky "+id(2)})).toBeVisible();
    expect(rejected).toBe(2);expect(rotations).toBe(1);expect(reads).toBe(3);
    await expect(rotator!.getByText("Server nie je dostupný. Skúste to znova.",{exact:true})).toBeVisible();
    return;
  }
  for(const tab of [page,peer])await expect(tab.getByRole("link",{name:"Detail objednávky "+id(2)})).toBeVisible();
  expect(rejected).toBeGreaterThanOrEqual(2);expect(rotations).toBe(1);expect(reads).toBe(4);
  if(stage==="resource"){
    expiredAccess=2;
    await page.getByRole("button",{name:"Obnoviť zoznam",exact:true}).dispatchEvent("click");
    await expect(page.getByRole("link",{name:"Detail objednávky "+id(3)})).toBeVisible();
    expect(rotations).toBe(2);expect(reads).toBe(5);
  }
});

test("browser without Web Locks retries at most once and still hides private list after denial",async({page})=>{
  await page.addInitScript(()=>Object.defineProperty(navigator,"locks",{value:undefined}));
  const s=await fixture(page);
  await page.goto("/moje-jazdy");await expect(cards(page)).toHaveCount(1);
  s.fail=401;
  await page.getByRole("button",{name:"Obnoviť zoznam",exact:true}).click();
  await expect(page.getByText("Platnosť prihlásenia vypršala.")).toBeVisible();
  expect(s.posts).toBe(1);expect(s.reads).toHaveLength(3);await expect(cards(page)).toHaveCount(0);
  expect(await page.evaluate(()=>localStorage.getItem("taxido.web-refresh-revision.v1"))).toBeNull();
});
