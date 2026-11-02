import { test, expect, type Page } from "@playwright/test";
import { bookingFixture } from "../fixtures/booking.ts";
import { quoteOwner } from "../fixtures/quote.ts";
const id=bookingFixture().bookingId;
async function fixture(page:Page) {
  const state={status:"SEARCHING",reads:0,posts:0,outage:false,denied:0,anonymous:false,lost:false,conflict:false};
  await page.addInitScript(()=>localStorage.setItem("taxido.privacy-notice.v1",JSON.stringify({version:1,savedAt:Date.now()})));
  await page.route("**/api/v1/**",async r=>{
    const path=new URL(r.request().url()).pathname;
    if(path.endsWith("/csrf"))return r.fulfill({headers:{"set-cookie":"X=token; Path=/; SameSite=Lax"},json:{headerName:"X-XSRF-TOKEN",cookieName:"X"}});
    if(path.includes("/auth/"))return r.fulfill({status:state.anonymous?401:200,json:state.anonymous?{code:"UNAUTHENTICATED"}:{accountId:quoteOwner,email:"fixture@example.test",roles:["CUSTOMER"]}});
    if(path.endsWith("/cancel")){state.posts++;expect(r.request().postDataJSON()).toEqual({});expect(r.request().headers()["idempotency-key"]).toBeUndefined();expect(r.request().headers()["x-xsrf-token"]).toBe("token");state.status=state.conflict?"ASSIGNED":"CANCELLED";if(state.lost)return r.abort();if(state.conflict)return r.fulfill({status:409,json:{code:"BOOKING_STATE_CONFLICT"}});}
    else state.reads++;
    if(state.outage)return r.fulfill({status:503,json:{code:"UNAVAILABLE"}});
    if(state.denied)return r.fulfill({status:state.denied,json:{code:"BOOKING_NOT_FOUND"}});
    const b=bookingFixture(), time=new Date().toISOString(),s=state.status;
    return r.fulfill({json:{...b,status:s,...(["ARRIVED","IN_PROGRESS","COMPLETED"].includes(s)?{arrivedAt:time}:{}),...(["IN_PROGRESS","COMPLETED"].includes(s)?{startedAt:time}:{}),...(s==="COMPLETED"?{completedAt:time}:{}),...(s==="ABORTED"?{abortedAt:time}:{})}});
  });return state;
}
test("canonical direct detail, reload without journal, explicit cancel double-click and truthful result",async({page})=>{
  const s=await fixture(page);await page.goto("/moje-jazdy/"+id);await expect(page.getByText("SEARCHING",{exact:true})).toBeVisible();await page.reload();await expect(page.getByText("SEARCHING",{exact:true})).toBeVisible();
  expect(await page.evaluate(()=>sessionStorage.getItem("taxido.booking-recovery.v1"))).toBeNull();
  await expect(page.locator("main")).not.toContainText(/Martin|BA 123|Škoda|TripProgress/);
  await page.getByRole("button",{name:"Zrušiť objednávku",exact:true}).click();expect(s.posts).toBe(0);await page.getByRole("button",{name:"Áno, požiadať o zrušenie"}).dblclick();await expect(page.getByText("CANCELLED",{exact:true})).toBeVisible();expect(s.posts).toBe(1);
});
test("polls authoritative driver lifecycle and stops on completion",async({page})=>{
  const s=await fixture(page);await page.clock.install();await page.goto("/moje-jazdy/"+id);await expect(page.getByText("SEARCHING",{exact:true})).toBeVisible();
  for(const status of ["ASSIGNED","ARRIVED","IN_PROGRESS","COMPLETED"]){s.status=status;await page.clock.runFor(11000);await expect(page.getByText(status,{exact:true})).toBeVisible();}
  const reads=s.reads;await page.clock.runFor(60000);expect(s.reads).toBe(reads);expect(s.posts).toBe(0);
});
for(const status of ["CANCELLED","EXPIRED","ABORTED","WAITING_PAYMENT"])test("terminal or unsupported "+status,async({page})=>{
  const s=await fixture(page);s.status=status;await page.goto("/moje-jazdy/"+id);await expect(page.getByText(status,{exact:true})).toBeVisible();await expect(page.getByRole("button",{name:"Zrušiť objednávku",exact:true})).toHaveCount(0);
});
test("cancel conflict and lost response reconcile by GET without optimistic status",async({page})=>{
  const s=await fixture(page);s.conflict=true;await page.goto("/moje-jazdy/"+id);await expect(page.getByText("SEARCHING",{exact:true})).toBeVisible();await page.getByRole("button",{name:"Zrušiť objednávku",exact:true}).click();await page.getByRole("button",{name:"Áno, požiadať o zrušenie"}).click();await expect(page.getByText("ASSIGNED",{exact:true})).toBeVisible();expect(s.posts).toBe(1);
  s.status="SEARCHING";s.conflict=false;s.lost=true;await page.getByRole("button",{name:"Obnoviť stav",exact:true}).click();await expect(page.getByText("SEARCHING",{exact:true})).toBeVisible();await page.getByRole("button",{name:"Zrušiť objednávku",exact:true}).click();await page.getByRole("button",{name:"Áno, požiadať o zrušenie"}).click();await expect(page.getByText("CANCELLED",{exact:true})).toBeVisible();expect(s.posts).toBe(2);
});
test("outage marks previous result stale and foreign/unknown detail leaks nothing",async({page})=>{
  const s=await fixture(page);await page.goto("/moje-jazdy/"+id);await expect(page.getByText("SEARCHING",{exact:true})).toBeVisible();s.outage=true;await page.getByRole("button",{name:"Obnoviť stav",exact:true}).click();await expect(page.getByText("Zastaraný stav",{exact:false})).toBeVisible();await expect(page.getByRole("button",{name:"Zrušiť objednávku",exact:true})).toHaveCount(0);
  s.outage=false;s.denied=404;await page.reload();await expect(page.getByText("Objednávka nie je dostupná pre túto session.")).toBeVisible();await expect(page.getByText(id,{exact:true})).toHaveCount(0);
});
test("anonymous direct detail stays gated; old active and history remain demo-blocked",async({page})=>{
  const s=await fixture(page);s.anonymous=true;await page.goto("/moje-jazdy/"+id);await expect(page.getByRole("heading",{name:"Objednávka vyžaduje CUSTOMER prihlásenie"})).toBeVisible();expect(s.reads).toBe(0);
  for(const path of ["/aktivna-jazda","/moje-jazdy/1","/moje-jazdy"]){await page.goto(path);await expect(page.locator("main")).not.toContainText(/Martin|BA 123|Škoda/);}
});
test("hidden detail pauses polling and resumes one read when visible",async({page})=>{
  const s=await fixture(page);await page.clock.install();await page.goto("/moje-jazdy/"+id);await expect(page.getByText("SEARCHING",{exact:true})).toBeVisible();
  await page.evaluate(()=>{Object.defineProperty(document,"visibilityState",{configurable:true,value:"hidden"});document.dispatchEvent(new Event("visibilitychange"));});const reads=s.reads;
  await page.clock.runFor(60000);expect(s.reads).toBe(reads);
  s.status="ASSIGNED";await page.evaluate(()=>{Object.defineProperty(document,"visibilityState",{configurable:true,value:"visible"});document.dispatchEvent(new Event("visibilitychange"));});await expect(page.getByText("ASSIGNED",{exact:true})).toBeVisible();
});
