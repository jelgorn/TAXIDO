import { readFileSync } from "node:fs";
import { expect, type Page } from "@playwright/test";
import { bookingFixture } from "./booking.ts";
import { quoteOwner } from "./quote.ts";
const id = bookingFixture().bookingId;
export async function fixture(page:Page, now = Date.now) {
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
    if(path.endsWith("/payment") && state.status === "WAITING_PAYMENT") {
      const b = bookingFixture(now() - state.historyAge * 86_400_000);
      return r.fulfill({json:{paymentId:quoteOwner,bookingId:b.bookingId,method:"CARD",
        mode:"GOPAY",environment:"SANDBOX",status:"UNSETTLED",
        amount:b.price.grossTotal,currency:"EUR",createdAt:b.createdAt,authorizedAt:null,settledAt:null}});
    }
    if(path.endsWith("/cancel")){state.posts++;expect(r.request().postDataJSON()).toEqual({});expect(r.request().headers()["idempotency-key"]).toBeUndefined();expect(r.request().headers()["x-xsrf-token"]).toBe("token");state.status=state.conflict?"ASSIGNED":"CANCELLED";if(state.lost)return r.abort();if(state.conflict)return r.fulfill({status:409,json:{code:"BOOKING_STATE_CONFLICT"}});}
    else state.reads++;
    if(state.bookingPending)await state.bookingPending;
    if(state.outage)return r.fulfill({status:503,json:{code:"UNAVAILABLE"}});
    if(state.denied)return r.fulfill({status:state.denied,json:{code:"BOOKING_NOT_FOUND"}});
    const date=now()-state.historyAge*86_400_000;
    const b=bookingFixture(date), time=new Date(date).toISOString(),s=state.status;
    return r.fulfill({json:{...b,status:s,...(s==="WAITING_PAYMENT"?{paymentMethod:"CARD"}:{}),...(state.profile?{driver:{driverId:state.driver,displayName:"Priradený testovací profil",profileImageReference:null,ratingAverage:null,ratingCount:0},vehicle:{vehicleId:quoteOwner,registrationNumber:"TEST04D",brand:"Fixture",model:"Reserved",color:null,category:"ECONOMY"}}:{}),...(["ARRIVED","IN_PROGRESS","COMPLETED"].includes(s)?{arrivedAt:time}:{}),...(["IN_PROGRESS","COMPLETED"].includes(s)?{startedAt:time}:{}),...(s==="COMPLETED"?{completedAt:time,...(state.historyAge?{routeGeometry:{provider:"synthetic",encodedPolyline:"????"}}:{})}:{}),...(s==="ABORTED"?{abortedAt:time}:{})}});
  });return state;
}

const googleScript = readFileSync(new URL("./google-provider.js", import.meta.url), "utf8");
export async function trackingProvider(page:Page,mode="on") {
 const provider={configs:0,bootstrap:0};
 await page.addInitScript(mode=>{(window as unknown as {__routeGoogleFailure:string}).__routeGoogleFailure=mode;},mode);
 await page.route("**/map-config.json",r=>{provider.configs++;return r.fulfill({json:{enabled:mode!=="off",provider:"google",browserApiKey:"synthetic-browser-key-for-tests",mapId:mode==="invalid"?"":"1234567890abcdef",language:"sk",region:"SK"}});});
 await page.route("https://maps.googleapis.com/maps/api/js?*",r=>{provider.bootstrap++;return mode==="network" || mode==="quota"?r.abort():r.fulfill({contentType:"text/javascript",body:googleScript});});
 return provider;
}
