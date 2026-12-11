import { rideStatus } from "../fixtures/route-ui";
import { test, expect, type Page } from "@playwright/test";
import { bookingFixture } from "../fixtures/booking.ts";
import { quoteOwner } from "../fixtures/quote.ts";
import { readFileSync } from "node:fs";
import AxeBuilder from "@axe-core/playwright";
const googleScript=readFileSync(new URL("../fixtures/google-provider.js",import.meta.url),"utf8");
const id=bookingFixture().bookingId;
async function fixture(page:Page) {
  const state={profile:false,assignmentPending:null as Promise<void>|null,account:quoteOwner,driver:quoteOwner,bookingPending:null as Promise<void>|null,gpsTtl:5000,gpsLongitude:0,gpsPending:null as Promise<void>|null,gps:0,gpsMode:"empty",gpsFail:0,assignments:0,assignmentFail:0,assignmentWrong:false,status:"SEARCHING",reads:0,posts:0,historyAge:0,outage:false,denied:0,anonymous:false,canRefresh:false,refreshes:0,lost:false,conflict:false};
  await page.addInitScript(()=>localStorage.setItem("taxido.privacy-notice.v1",JSON.stringify({version:1,savedAt:Date.now()})));
  await page.route("**/api/v1/**",async r=>{
    const path=new URL(r.request().url()).pathname;
    if(path.endsWith("/driver-location")){
      state.gps++;
      if(state.gpsPending)await state.gpsPending;
      if(state.gpsFail===401)state.anonymous=true;
      if(state.gpsFail)return r.fulfill({status:state.gpsFail,headers:{"Retry-After":"60"},json:{code:"RIDE_TRACKING_INACTIVE"}});
      if(state.gpsMode==="empty")return r.fulfill({status:204});
      const now=await page.evaluate(()=>Date.now());
      return r.fulfill({json:{latitude:state.gpsMode==="bad"?null:0,longitude:state.gpsLongitude,accuracyMeters:5,observedAt:new Date(now).toISOString(),expiresAt:new Date(now+state.gpsTtl).toISOString()}});
    }
    if(path.endsWith("/assignment"))state.assignments++;
    if(path.endsWith("/assignment") && state.assignmentPending)await state.assignmentPending;
    if(path.endsWith("/assignment") && state.assignmentFail===-2){await new Promise(resolve=>setTimeout(resolve,16000));return r.abort().catch(()=>{});}
    if(path.endsWith("/assignment") && state.assignmentFail===-1)return r.abort();
    if(path.endsWith("/assignment") && state.assignmentFail===401)state.anonymous=true;
    if(path.endsWith("/assignment") && state.assignmentFail)return r.fulfill({status:state.assignmentFail,headers:{"Retry-After":"60"},json:{code:"FULFILLMENT_NOT_FOUND"}});
    if(path.endsWith("/assignment"))return r.fulfill({json:{bookingId:id,status:state.status,driverId:state.driver,vehicle:{vehicleId:quoteOwner,registrationNumber:state.assignmentWrong?"invalid plate":"TEST04D",brand:"Fixture",model:"Reserved",category:"ECONOMY"}}});
    if(path.endsWith("/csrf"))return r.fulfill({headers:{"set-cookie":"X=token; Path=/; SameSite=Lax"},json:{headerName:"X-XSRF-TOKEN",cookieName:"X"}});
    if(path.endsWith("/refresh") && state.canRefresh){
      expect(r.request().headers()["x-xsrf-token"]).toBe("token");state.refreshes++;state.anonymous=false;
      return r.fulfill({status:204});
    }
    if(path.includes("/auth/"))return r.fulfill({status:state.anonymous?401:200,json:state.anonymous?{code:"UNAUTHENTICATED"}:{accountId:state.account,email:"fixture@example.test",roles:["CUSTOMER"]}});
    if(path.endsWith("/cancel")){state.posts++;expect(r.request().postDataJSON()).toEqual({});expect(r.request().headers()["idempotency-key"]).toBeUndefined();expect(r.request().headers()["x-xsrf-token"]).toBe("token");state.status=state.conflict?"ASSIGNED":"CANCELLED";if(state.lost)return r.abort();if(state.conflict)return r.fulfill({status:409,json:{code:"BOOKING_STATE_CONFLICT"}});}
    else state.reads++;
    if(state.bookingPending)await state.bookingPending;
    if(state.outage)return r.fulfill({status:503,json:{code:"UNAVAILABLE"}});
    if(state.denied)return r.fulfill({status:state.denied,json:{code:"BOOKING_NOT_FOUND"}});
    const date=Date.now()-state.historyAge*86_400_000;
    const b=bookingFixture(date), time=new Date(date).toISOString(),s=state.status;
    return r.fulfill({json:{...b,status:s,...(state.profile?{driver:{driverId:state.driver,displayName:"Priradený testovací profil",profileImageReference:null,ratingAverage:null,ratingCount:0},vehicle:{vehicleId:quoteOwner,registrationNumber:"TEST04D",brand:"Fixture",model:"Reserved",color:null,category:"ECONOMY"}}:{}),...(["ARRIVED","IN_PROGRESS","COMPLETED"].includes(s)?{arrivedAt:time}:{}),...(["IN_PROGRESS","COMPLETED"].includes(s)?{startedAt:time}:{}),...(s==="COMPLETED"?{completedAt:time,...(state.historyAge?{routeGeometry:{provider:"synthetic",encodedPolyline:"????"}}:{})}:{}),...(s==="ABORTED"?{abortedAt:time}:{})}});
  });return state;
}
test("canonical direct detail, reload without journal, explicit cancel double-click and truthful result",async({page})=>{
  const s=await fixture(page);await page.goto("/moje-jazdy/"+id);await expect(page.getByRole("heading",{name:"Objednávka prijatá; vodič zatiaľ nepriradený",exact:true})).toBeVisible();await page.reload();await expect(page.getByRole("heading",{name:"Objednávka prijatá; vodič zatiaľ nepriradený",exact:true})).toBeVisible();
  expect(await page.evaluate(()=>sessionStorage.getItem("taxido.booking-recovery.v1"))).toBeNull();
  await expect(page.locator("main")).not.toContainText(/Martin|BA 123|Škoda|TripProgress/);
  await page.getByRole("button",{name:"Zrušiť objednávku",exact:true}).click();expect(s.posts).toBe(0);await page.getByRole("button",{name:"Áno, požiadať o zrušenie"}).dblclick();await expect(page.getByRole("heading",{name:"Objednávka zrušená",exact:true})).toBeVisible();expect(s.posts).toBe(1);
});
test("polls authoritative driver lifecycle and stops on completion",async({page})=>{
  const s=await fixture(page);await page.clock.install();await page.goto("/moje-jazdy/"+id);await expect(page.getByRole("heading",{name:"Objednávka prijatá; vodič zatiaľ nepriradený",exact:true})).toBeVisible();
  for(const status of ["ASSIGNED","ARRIVED","IN_PROGRESS","COMPLETED"]){s.status=status;await page.clock.runFor(11000);await expect(rideStatus(page,status)).toBeVisible();await expect(page.getByRole("button",{name:"Obnoviť stav",exact:true})).toBeEnabled();}
  const reads=s.reads;await page.clock.runFor(60000);expect(s.reads).toBe(reads);expect(s.posts).toBe(0);
});
test("unchanged polling keeps cancel confirmation until an assigned snapshot",async({page})=>{
  const s = await fixture(page); await page.clock.install(); await page.goto("/moje-jazdy/"+id);
  await page.getByRole("button",{name:"Zrušiť objednávku",exact:true}).click();
  const confirmation = page.getByRole("group",{name:"Potvrdenie storna"});
  const yes = confirmation.getByRole("button",{name:"Áno, požiadať o zrušenie"});
  let release!: () => void;
  s.bookingPending = new Promise<void>(resolve => { release = resolve; });
  await page.clock.runFor(10_500);
  await expect(confirmation).toBeVisible(); await expect(yes).toBeDisabled();
  s.bookingPending = null; release();
  await expect(yes).toBeEnabled();
  s.status = "ASSIGNED"; await page.clock.runFor(10_500);
  await expect(rideStatus(page,"ASSIGNED")).toBeVisible();
  await expect(confirmation).toHaveCount(0); expect(s.posts).toBe(0);
});
test("unchanged assigned snapshot keeps the verified vehicle during another assignment read",async({page})=>{
  const s = await fixture(page); s.status = "ASSIGNED";
  await page.goto("/moje-jazdy/"+id);
  const vehicle = page.getByText("TEST04D",{exact:true});
  await expect(vehicle).toBeVisible();
  let release!: () => void;
  s.assignmentPending = new Promise<void>(resolve => { release = resolve; });
  const refresh = page.getByRole("button",{name:"Obnoviť stav",exact:true});
  await refresh.click();
  await expect.poll(() => s.assignments).toBe(2);
  await expect(vehicle).toBeVisible();
  s.assignmentPending = null; release();
  await expect(refresh).toBeEnabled(); await expect(vehicle).toBeVisible();
});
for(const status of ["CANCELLED","EXPIRED","ABORTED","WAITING_PAYMENT"])test("terminal or unsupported "+status,async({page})=>{
  const s=await fixture(page);s.status=status;await page.goto("/moje-jazdy/"+id);await expect(rideStatus(page,status)).toBeVisible();await expect(page.getByRole("button",{name:"Zrušiť objednávku",exact:true})).toHaveCount(0);
});
test("cancel conflict and lost response reconcile by GET without optimistic status",async({page})=>{
  const s=await fixture(page);s.conflict=true;await page.goto("/moje-jazdy/"+id);await expect(page.getByRole("heading",{name:"Objednávka prijatá; vodič zatiaľ nepriradený",exact:true})).toBeVisible();await page.getByRole("button",{name:"Zrušiť objednávku",exact:true}).click();await page.getByRole("button",{name:"Áno, požiadať o zrušenie"}).click();await expect(page.getByRole("heading",{name:"Vodič bol priradený",exact:true})).toBeVisible();expect(s.posts).toBe(1);
  s.status="SEARCHING";s.conflict=false;s.lost=true;await page.getByRole("button",{name:"Obnoviť stav",exact:true}).click();await expect(page.getByRole("heading",{name:"Objednávka prijatá; vodič zatiaľ nepriradený",exact:true})).toBeVisible();await page.getByRole("button",{name:"Zrušiť objednávku",exact:true}).click();await page.getByRole("button",{name:"Áno, požiadať o zrušenie"}).click();await expect(page.getByRole("heading",{name:"Objednávka zrušená",exact:true})).toBeVisible();expect(s.posts).toBe(2);
});
test("outage marks previous result stale and foreign/unknown detail leaks nothing",async({page})=>{
  const s=await fixture(page);await page.goto("/moje-jazdy/"+id);await expect(page.getByRole("heading",{name:"Objednávka prijatá; vodič zatiaľ nepriradený",exact:true})).toBeVisible();s.outage=true;await page.getByRole("button",{name:"Obnoviť stav",exact:true}).click();await expect(page.getByText("Zobrazený stav nemusí byť aktuálny.",{exact:false})).toBeVisible();await expect(page.getByRole("button",{name:"Zrušiť objednávku",exact:true})).toHaveCount(0);
  s.outage=false;s.denied=404;await page.reload();await expect(page.getByText("Táto jazda nie je dostupná.")).toBeVisible();await expect(page.getByText(id,{exact:true})).toHaveCount(0);
});
test("anonymous direct detail stays gated; old active and history remain demo-blocked",async({page})=>{
  const s=await fixture(page);s.anonymous=true;await page.goto("/moje-jazdy/"+id);await expect(page.getByRole("heading",{name:"Prihláste sa na zobrazenie jazdy"})).toBeVisible();expect(s.reads).toBe(0);
  for(const path of ["/aktivna-jazda","/moje-jazdy/1","/moje-jazdy"]){await page.goto(path);await expect(page.locator("main")).not.toContainText(/Martin|BA 123|Škoda/);}
});
test("hidden detail pauses polling and resumes one read when visible",async({page})=>{
  const s=await fixture(page);await page.clock.install();await page.goto("/moje-jazdy/"+id);await expect(page.getByRole("heading",{name:"Objednávka prijatá; vodič zatiaľ nepriradený",exact:true})).toBeVisible();
  await expect(page.getByText("Platbu sa nepodarilo načítať.",{exact:true})).toBeVisible();
  await page.evaluate(()=>{Object.defineProperty(document,"visibilityState",{configurable:true,value:"hidden"});document.dispatchEvent(new Event("visibilitychange"));});const reads=s.reads;
  await page.clock.runFor(60000);expect(s.reads).toBe(reads);
  s.status="ASSIGNED";await page.evaluate(()=>{Object.defineProperty(document,"visibilityState",{configurable:true,value:"visible"});document.dispatchEvent(new Event("visibilitychange"));});await expect(page.getByRole("heading",{name:"Vodič bol priradený",exact:true})).toBeVisible();
});
test("assignment becomes visible only in supported states and disappears at completion",async({page})=>{
  const s=await fixture(page);await page.clock.install();await page.goto("/moje-jazdy/"+id);await expect(page.getByRole("heading",{name:"Objednávka prijatá; vodič zatiaľ nepriradený",exact:true})).toBeVisible();await expect(page.getByText("TEST04D",{exact:true})).toHaveCount(0);
  for(const status of ["ASSIGNED","ARRIVED","IN_PROGRESS"]){s.status=status;await page.clock.runFor(11000);await expect(page.getByText("TEST04D",{exact:true})).toBeVisible();await expect(rideStatus(page,status)).toBeVisible();await expect(page.getByRole("button",{name:"Obnoviť stav",exact:true})).toBeEnabled();}
  s.status="COMPLETED";await page.clock.runFor(11000);await expect(page.getByRole("heading",{name:"Jazda dokončená",exact:true})).toBeVisible();await expect(page.getByText("TEST04D",{exact:true})).toHaveCount(0);
});
for(const error of [401,403,404,429,503,-1,-2])test("assignment "+error+" never displays a stale vehicle",async({page})=>{
  const s=await fixture(page);s.status="ASSIGNED";s.assignmentFail=error;await page.goto("/moje-jazdy/"+id);await expect(page.getByText("TEST04D",{exact:true})).toHaveCount(0);
  if(error===-2){await expect(page.getByRole("heading",{name:"Vodič bol priradený",exact:true})).toBeVisible();await page.waitForFunction(()=>[...document.querySelectorAll("button")].some(b=>b.textContent==="Obnoviť stav" && !b.disabled));}
  if(error===401)await expect(page.getByRole("heading",{name:"Prihláste sa na zobrazenie jazdy"})).toBeVisible();else await expect(page.getByText(error===403?"Táto jazda nie je dostupná.":"Údaje o priradenom vozidle zatiaľ nie sú dostupné.")).toBeVisible();
});
test("invalid assignment and cross-tab logout cannot expose vehicle identification",async({page})=>{
  const s=await fixture(page);s.status="ASSIGNED";s.assignmentWrong=true;await page.goto("/moje-jazdy/"+id);await expect(page.getByText("Údaje o priradenom vozidle zatiaľ nie sú dostupné.")).toBeVisible();
  await page.evaluate(()=>{const c=new BroadcastChannel("taxido-web-session");c.postMessage("logout");c.close();});await expect(page.getByText("TEST04D",{exact:true})).toHaveCount(0);
});
test("assignment Retry-After delays the existing timer without adding a second interval",async({page})=>{
  const s=await fixture(page);s.status="ASSIGNED";s.assignmentFail=429;await page.clock.install();await page.goto("/moje-jazdy/"+id);await expect(page.getByText("Údaje o priradenom vozidle zatiaľ nie sú dostupné.")).toBeVisible();await expect(page.getByRole("button",{name:"Obnoviť stav",exact:true})).toBeEnabled();
  const before=s.assignments;await page.clock.runFor(59000);expect(s.assignments).toBe(before);await page.clock.runFor(11000);await expect.poll(()=>s.assignments).toBe(before+1);
});
test("logout immediately erases a previously displayed reserved vehicle",async({page})=>{
  const s=await fixture(page);s.status="ASSIGNED";await page.goto("/moje-jazdy/"+id);await expect(page.getByText("TEST04D",{exact:true})).toBeVisible();
  await page.evaluate(()=>{const c=new BroadcastChannel("taxido-web-session");c.postMessage("logout");c.close();});await expect(page.getByText("TEST04D",{exact:true})).toHaveCount(0);
});
test("explicit text tracking, 204, expiry without HTTP, opt-out and zero map/provider requests",async({page})=>{
  const s=await fixture(page);s.status="ASSIGNED";let maps=0;page.on("request",r=>{if(/googleapis|gstatic/.test(new URL(r.url()).hostname))maps++;});
  await page.clock.install();await page.goto("/moje-jazdy/"+id);await expect(page.getByText("TEST04D",{exact:true})).toBeVisible();expect(s.gps).toBe(0);
  await page.getByRole("button",{name:"Sledovať vodiča",exact:true}).click();await expect(page.getByText("Aktuálna poloha vodiča nie je dostupná.",{exact:true})).toBeVisible();await expect(page.getByRole("button",{name:"Obnoviť stav",exact:true})).toBeEnabled();expect(s.gps).toBe(1);
  s.gpsMode="valid";await page.clock.runFor(21000);await expect(page.getByRole("heading",{name:"Poloha vodiča",exact:true})).toBeVisible();const count=s.gps;
  await page.clock.runFor(6000);await expect(page.getByRole("heading",{name:"Poloha vodiča",exact:true})).toHaveCount(0);expect(s.gps).toBe(count);
  await page.getByRole("button",{name:"Vypnúť sledovanie",exact:true}).click();await expect(page.locator('[aria-label="Sledovanie vodiča"]')).toHaveCount(0);expect(maps).toBe(0);
});
test("204 and invalid data never become a displayed position; hidden and logout clear tracking",async({page})=>{
  const s=await fixture(page);s.status="ASSIGNED";s.gpsMode="bad";await page.goto("/moje-jazdy/"+id);await expect(page.getByText("TEST04D",{exact:true})).toBeVisible();await page.getByRole("button",{name:"Sledovať vodiča",exact:true}).click();await expect(page.getByRole("button",{name:"Obnoviť stav",exact:true})).toBeEnabled();await expect(page.getByRole("heading",{name:"Poloha vodiča",exact:true})).toHaveCount(0);
  await page.evaluate(()=>{Object.defineProperty(document,"visibilityState",{configurable:true,value:"hidden"});document.dispatchEvent(new Event("visibilitychange"));});await expect(page.locator('[aria-label="Sledovanie vodiča"] time')).toHaveCount(0);
  await page.evaluate(()=>{const c=new BroadcastChannel("taxido-web-session");c.postMessage("logout");c.close();});await expect(page.locator('[aria-label="Sledovanie vodiča"]')).toHaveCount(0);
});
for(const code of [401,403,404,409,429,503])test("GPS error "+code+" is private and never claims driver disconnection",async({page})=>{
  const s=await fixture(page);s.status="ASSIGNED";s.gpsFail=code;await page.goto("/moje-jazdy/"+id);await expect(page.getByText("TEST04D",{exact:true})).toBeVisible();await page.getByRole("button",{name:"Sledovať vodiča",exact:true}).click();if(code===401)await expect(page.getByRole("heading",{name:"Prihláste sa na zobrazenie jazdy"})).toBeVisible();else await expect(page.getByRole("button",{name:"Obnoviť stav",exact:true})).toBeEnabled();await expect(page.getByRole("heading",{name:"Poloha vodiča",exact:true})).toHaveCount(0);
});
test("late GPS cannot cross account switch during HTTP",async({page})=>{
  const s=await fixture(page);s.status="ASSIGNED";s.gpsMode="valid";await page.goto("/moje-jazdy/"+id);await expect(page.getByText("TEST04D",{exact:true})).toBeVisible();
  let release!:()=>void;s.gpsPending=new Promise<void>(r=>{release=r;});await page.getByRole("button",{name:"Sledovať vodiča",exact:true}).click();await expect.poll(()=>s.gps).toBe(1);
  s.account="99999999-9999-4999-8999-999999999999";s.denied=404;await page.evaluate(()=>{const c=new BroadcastChannel("taxido-web-session");c.postMessage("changed");c.close();});s.gpsPending=null;release();
  await expect(page.getByText("Táto jazda nie je dostupná.")).toBeVisible();await expect(page.locator('[aria-label="Sledovanie vodiča"]')).toHaveCount(0);
});
test("GPS transport deadline removes pending private state without a mutation retry",async({page})=>{
  const s=await fixture(page);s.status="ASSIGNED";let release!:()=>void;
  await page.goto("/moje-jazdy/"+id);await expect(page.getByText("TEST04D",{exact:true})).toBeVisible();s.gpsPending=new Promise<void>(r=>{release=r;});
  await page.getByRole("button",{name:"Sledovať vodiča",exact:true}).click();await expect.poll(()=>s.gps).toBe(1);
  // The existing native transport deadline is 15s; wait for actual settlement, not a longer configured timeout.
  await page.waitForFunction(()=>[...document.querySelectorAll("button")].some(b=>b.textContent==="Obnoviť stav" && !b.disabled));
  await expect(page.getByRole("heading",{name:"Poloha vodiča",exact:true})).toHaveCount(0);expect(s.gps).toBe(1);s.gpsPending=null;release();
});
test("changing Booking URL during GPS HTTP discards the former Booking response",async({page})=>{
  const s=await fixture(page);s.status="ASSIGNED";s.gpsMode="valid";let release!:()=>void;
  await page.goto("/moje-jazdy/"+id);await expect(page.getByText("TEST04D",{exact:true})).toBeVisible();s.gpsPending=new Promise<void>(r=>{release=r;});
  await page.getByRole("button",{name:"Sledovať vodiča",exact:true}).click();await expect.poll(()=>s.gps).toBe(1);
  const other="77777777-7777-4777-8777-777777777777";await page.route("**/api/v1/bookings/"+other,r=>r.fulfill({json:{...bookingFixture(),bookingId:other}}));
  await page.goto("/moje-jazdy/"+other);s.gpsPending=null;release();await expect(page.getByRole("heading",{name:"Objednávka prijatá; vodič zatiaľ nepriradený",exact:true})).toBeVisible();await expect(page.locator('[aria-label="Sledovanie vodiča"]')).toHaveCount(0);
});
test("a displayed GPS sample disappears immediately on cross-tab logout",async({page})=>{
  const s=await fixture(page);s.status="ASSIGNED";s.gpsMode="valid";await page.goto("/moje-jazdy/"+id);await expect(page.getByText("TEST04D",{exact:true})).toBeVisible();
  await page.getByRole("button",{name:"Sledovať vodiča",exact:true}).click();await expect(page.getByRole("heading",{name:"Poloha vodiča",exact:true})).toBeVisible();
  await page.evaluate(()=>{const c=new BroadcastChannel("taxido-web-session");c.postMessage("logout");c.close();});
  await expect(page.getByRole("heading",{name:"Prihláste sa na zobrazenie jazdy"})).toBeVisible();await expect(page.locator('[aria-label="Sledovanie vodiča"]')).toHaveCount(0);
});

async function trackingProvider(page:Page,mode="on") {
 const provider={configs:0,bootstrap:0};
 await page.addInitScript(mode=>{(window as unknown as {__routeGoogleFailure:string}).__routeGoogleFailure=mode;},mode);
 await page.route("**/map-config.json",r=>{provider.configs++;return r.fulfill({json:{enabled:mode!=="off",provider:"google",browserApiKey:"synthetic-browser-key-for-tests",mapId:mode==="invalid"?"":"1234567890abcdef",language:"sk",region:"SK"}});});
 await page.route("https://maps.googleapis.com/maps/api/js?*",r=>{provider.bootstrap++;return mode==="network" || mode==="quota"?r.abort():r.fulfill({contentType:"text/javascript",body:googleScript});});
 return provider;
}
async function mapState(page:Page) {
 return page.evaluate(()=>{
  const c=(window as unknown as {__routeGoogle:{maps:number;listeners:number;libraries:string[];bounds:number;centers:unknown[];markers:{map:unknown;position:unknown;title:string}[]}}).__routeGoogle;
  if(!c)return {maps:0,listeners:0,libraries:[],bounds:0,centers:0,driver:0,stops:0};
  return {maps:c.maps,listeners:c.listeners,libraries:c.libraries,bounds:c.bounds,centers:c.centers.length,driver:c.markers.filter(m=>m.map && m.position && m.title==="Posledná overená poloha vodiča").length,stops:c.markers.filter(m=>m.map && m.position && m.title!=="Posledná overená poloha vodiča").length};
 });
}
test("completed trip from a year ago opens the permitted route without tracking",async({page})=>{
 const state=await fixture(page);state.status="COMPLETED";state.historyAge=365;
 const provider=await trackingProvider(page);
 await page.goto("/moje-jazdy/"+id);
 await expect(rideStatus(page,"COMPLETED")).toBeVisible();
 expect(provider.bootstrap).toBe(0);
 await page.getByRole("button",{name:"Zobraziť mapu jazdy",exact:true}).click();
 await expect.poll(async()=>(await mapState(page)).stops).toBe(2);
 await expect(page.getByText("Plánovaná trasa · zdroj synthetic",{exact:true})).toBeVisible();
 expect(provider.bootstrap).toBe(1);
 expect(state.gps).toBe(0);
});
async function openTracking(page:Page) {
 await page.goto("/moje-jazdy/"+id);await expect(page.getByText("TEST04D",{exact:true})).toBeVisible();
 await page.getByRole("button",{name:"Sledovať vodiča",exact:true}).click();await expect(page.getByRole("button",{name:"Obnoviť stav",exact:true})).toBeEnabled();
 await page.getByRole("button",{name:"Zobraziť vodiča na mape",exact:true}).click();
}
for(const width of [390,768,1440])test("TRACK MAP explicit open, stable owner through 60 cycles, resize and keyboard at "+width,async({page})=>{
 const s=await fixture(page);s.status="ASSIGNED";s.gpsMode="valid";s.gpsTtl=45000;
 const provider=await trackingProvider(page);await page.setViewportSize({width,height:900});await page.clock.install();
 await page.goto("/moje-jazdy/"+id);await expect(page.getByText("TEST04D",{exact:true})).toBeVisible();expect(provider.configs).toBe(0);expect(s.gps).toBe(0);
 await page.getByRole("button",{name:"Sledovať vodiča",exact:true}).click();await expect(page.getByRole("button",{name:"Obnoviť stav",exact:true})).toBeEnabled();const reads=s.gps;
 expect(provider.configs).toBe(0);await page.getByRole("button",{name:"Zobraziť vodiča na mape",exact:true}).click();
 await expect.poll(async()=>(await mapState(page)).driver).toBe(1);expect(s.gps).toBe(reads);
 const initial=await mapState(page);expect(initial.maps).toBe(1);expect(initial.stops).toBe(2);expect(initial.libraries.sort()).toEqual(["maps","marker"].sort());
 for(let i=0;i<60;i++){
  if(i===20)s.status="ARRIVED";if(i===40)s.status="IN_PROGRESS";
  await page.clock.runFor(10000);await expect(page.getByRole("button",{name:"Obnoviť stav",exact:true})).toBeEnabled();
 }
 expect(s.gps-reads).toBe(30);const after=await mapState(page);expect(after.maps).toBe(1);expect(after.driver).toBe(1);expect(after.bounds).toBe(initial.bounds);expect(after.centers).toBe(initial.centers);
 await expect(page.getByRole("heading",{name:"Jazda prebieha",exact:true})).toBeVisible();
 await page.setViewportSize({width:width===390?768:390,height:800});expect((await mapState(page)).maps).toBe(1);
 await page.getByRole("button",{name:"Vycentrovať vodiča",exact:true}).focus();await page.keyboard.press("Enter");expect((await mapState(page)).centers).toBe(initial.centers+1);
 expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true);expect((await new AxeBuilder({page}).include("main").analyze()).violations).toEqual([]);
 await page.getByRole("button",{name:"Zavrieť mapu",exact:true}).click();expect((await mapState(page)).listeners).toBe(0);expect((await mapState(page)).driver).toBe(0);
 await page.getByRole("button",{name:"Zobraziť vodiča na mape",exact:true}).click();await expect.poll(async()=>(await mapState(page)).maps).toBe(2);
 await page.getByRole("button",{name:"Vypnúť sledovanie",exact:true}).click();await expect(page.locator('[aria-label="Mapa sledovania vodiča"]')).toHaveCount(0);expect((await mapState(page)).listeners).toBe(0);expect(s.posts).toBe(0);
});
test("TRACK MAP pending Booking hides marker without remount; changed assignment, 204, expiry and hidden foreground",async({page})=>{
 const s=await fixture(page);s.status="ASSIGNED";s.gpsMode="valid";s.gpsTtl=45000;await trackingProvider(page);await page.clock.install();await openTracking(page);
 await expect.poll(async()=>(await mapState(page)).driver).toBe(1);
 let release!:()=>void;s.bookingPending=new Promise<void>(r=>{release=r;});await page.getByRole("button",{name:"Obnoviť stav",exact:true}).click();
 await expect.poll(async()=>(await mapState(page)).driver).toBe(0);expect((await mapState(page)).maps).toBe(1);s.bookingPending=null;release();
 await expect(page.getByRole("button",{name:"Obnoviť stav",exact:true})).toBeEnabled();await expect.poll(async()=>(await mapState(page)).driver).toBe(1);
 s.driver="99999999-9999-4999-8999-999999999999";const gps=s.gps;await page.getByRole("button",{name:"Obnoviť stav",exact:true}).click();await expect(page.getByRole("button",{name:"Obnoviť stav",exact:true})).toBeEnabled();expect((await mapState(page)).driver).toBe(0);expect(s.gps).toBe(gps);
 async function nextGps(){const before=s.gps;for(let i=0;i<3 && s.gps===before;i++){await page.clock.runFor(10000);await expect(page.getByRole("button",{name:"Obnoviť stav",exact:true})).toBeEnabled();}expect(s.gps).toBe(before+1);}
 s.gpsLongitude=1;await nextGps();await expect.poll(async()=>(await mapState(page)).driver).toBe(1);
 expect(await page.evaluate(()=>(window as unknown as {__routeGoogle:{markers:{map:unknown;title:string;position:{lng:number}|null}[]}}).__routeGoogle.markers.some(m=>m.map && m.title==="Posledná overená poloha vodiča" && m.position?.lng===1))).toBe(true);
 s.gpsMode="empty";await nextGps();await expect.poll(async()=>(await mapState(page)).driver).toBe(0);
 s.gpsMode="valid";s.gpsTtl=5000;await nextGps();await expect.poll(async()=>(await mapState(page)).driver).toBe(1);const beforeExpiry=s.gps;await page.clock.runFor(5000);expect((await mapState(page)).driver).toBe(0);expect(s.gps).toBe(beforeExpiry);
 await page.evaluate(()=>{Object.defineProperty(document,"visibilityState",{configurable:true,value:"hidden"});document.dispatchEvent(new Event("visibilitychange"));});const hiddenReads=s.gps;await page.clock.runFor(60000);expect(s.gps).toBe(hiddenReads);expect((await mapState(page)).driver).toBe(0);
 await page.evaluate(()=>{Object.defineProperty(document,"visibilityState",{configurable:true,value:"visible"});document.dispatchEvent(new Event("visibilitychange"));});await expect(page.getByRole("button",{name:"Obnoviť stav",exact:true})).toBeEnabled();expect((await mapState(page)).maps).toBe(1);
});
for(const status of ["COMPLETED","ABORTED","CANCELLED"])test("TRACK MAP terminal "+status+" disposes map without GPS read",async({page})=>{
 const s=await fixture(page);s.status="ASSIGNED";s.gpsMode="valid";s.gpsTtl=45000;await trackingProvider(page);await page.clock.install();await openTracking(page);await expect.poll(async()=>(await mapState(page)).driver).toBe(1);
 const gps=s.gps;s.status=status;await page.clock.runFor(11000);await expect(rideStatus(page,status)).toBeVisible();await expect(page.locator('[aria-label="Mapa sledovania vodiča"]')).toHaveCount(0);expect(s.gps).toBe(gps);expect((await mapState(page)).listeners).toBe(0);expect((await mapState(page)).driver).toBe(0);
});
for(const mode of ["off","invalid","network","quota","map","map-id","timeout","auth"])test("TRACK MAP provider "+mode+" preserves text and Booking state",async({page})=>{
 const s=await fixture(page);s.status="ASSIGNED";s.gpsMode="valid";s.gpsTtl=45000;await trackingProvider(page,mode);await page.clock.install();await openTracking(page);
 if(mode==="auth"){await expect.poll(async()=>(await mapState(page)).driver).toBe(1);await page.evaluate(()=>(window as unknown as {gm_authFailure:()=>void}).gm_authFailure());}
 if(mode==="timeout")await expect.poll(async()=>(await mapState(page)).maps).toBe(1);
 if(["timeout","network","quota"].includes(mode)){await expect.poll(()=>s.gps).toBe(1);await page.clock.runFor(16000);}
 await expect(page.locator(".driver-tracking-map")).toContainText(mode==="off"?"nie je nakonfigurovaná":/nepodarilo|nie sú dostupné/);
 await expect(page.getByRole("heading",{name:"Vodič bol priradený",exact:true})).toBeVisible();expect(s.posts).toBe(0);await expect(page.getByRole("heading",{name:"Poloha vodiča",exact:true})).toBeVisible();
});
for(const change of ["logout","changed"])test("TRACK MAP "+change+" clears provider and cannot accept late GPS",async({page})=>{
 const s=await fixture(page);s.status="ASSIGNED";s.gpsMode="valid";s.gpsTtl=45000;await trackingProvider(page);await page.clock.install();await openTracking(page);await expect.poll(async()=>(await mapState(page)).driver).toBe(1);
 let release!:()=>void;s.gpsPending=new Promise<void>(r=>{release=r;});await page.clock.runFor(21000);await expect.poll(()=>s.gps).toBe(2);
 if(change==="changed"){s.account="99999999-9999-4999-8999-999999999999";s.denied=404;}
 await page.evaluate(change=>{const c=new BroadcastChannel("taxido-web-session");c.postMessage(change);c.close();},change);s.gpsPending=null;release();
 await expect(page.locator('[aria-label="Mapa sledovania vodiča"]')).toHaveCount(0);expect((await mapState(page)).driver).toBe(0);expect((await mapState(page)).listeners).toBe(0);
});

test("new driver snapshot waits for matching assignment and disappears on failed revalidation",async({page})=>{
 const s=await fixture(page);s.profile=true;s.status="ASSIGNED";
 let release!:()=>void;s.assignmentPending=new Promise<void>(resolve=>{release=resolve;});
 await page.goto("/moje-jazdy/"+id);
 await expect(page.getByRole("heading",{name:"Vodič bol priradený",exact:true})).toBeVisible();
 await expect(page.getByRole("heading",{name:"Priradený testovací profil",exact:true})).toHaveCount(0);
 s.assignmentPending=null;release();
 await expect(page.getByRole("heading",{name:"Priradený testovací profil",exact:true})).toBeVisible();
 await expect(page.getByRole("button",{name:"Obnoviť stav",exact:true})).toBeEnabled();
 s.assignmentWrong=true;await page.getByRole("button",{name:"Obnoviť stav",exact:true}).click();
 await expect(page.getByText("Zobrazený stav nemusí byť aktuálny.")).toBeVisible();
 await expect(page.getByRole("heading",{name:"Priradený testovací profil",exact:true})).toHaveCount(0);
 await expect(page.getByText("TEST04D",{exact:true})).toHaveCount(0);
});

test("detail timer survives owner-preflight 401 and loads the next snapshots without focus",async({page})=>{
  const s=await fixture(page);await page.clock.install();await page.goto("/moje-jazdy/"+id);
  await expect(rideStatus(page,"SEARCHING")).toBeVisible();
  await expect(page.getByRole("button",{name:"Obnoviť stav",exact:true})).toBeEnabled();
  s.status="ASSIGNED";s.anonymous=true;s.canRefresh=true;
  await page.clock.runFor(10001);await expect(rideStatus(page,"ASSIGNED")).toBeVisible();
  await expect(page.getByText("TEST04D",{exact:true})).toBeVisible();
  await expect(page.getByRole("button",{name:"Obnoviť stav",exact:true})).toBeEnabled();
  s.status="ARRIVED";await page.clock.runFor(10001);await expect(rideStatus(page,"ARRIVED")).toBeVisible();
  expect(s.refreshes).toBe(1);expect(s.posts).toBe(0);
});
