import { expect, type Page } from "@playwright/test";
import { bookingFixture } from "./booking.ts";
import { quoteOwner } from "./quote.ts";
export const id = (i:number)=>"55555555-5555-4555-8555-"+i.toString().padStart(12,"0");
export const item = (i:number)=>({bookingId:id(i),quoteId:id(i+100),status:"SEARCHING",createdAt:"2026-01-01T00:00:00Z",paymentMethod:"CASH",vehicleCategory:"ECONOMY",currency:"EUR",grossTotal:11});
export async function fixture(page:Page, authenticated = true, consent = true) {
  const state={authenticated,items:[] as ReturnType<typeof item>[],nextCursor:null as string|null,fail:0,reads:0,writes:0,pending:null as Promise<void>|null};
  if (consent) await page.addInitScript(()=>localStorage.setItem("taxido.privacy-notice.v1",JSON.stringify({version:1,savedAt:Date.now()})));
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
