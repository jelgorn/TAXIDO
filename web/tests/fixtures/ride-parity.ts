import {expect,test,type Page} from "@playwright/test";
import {bookingFixture} from "./booking.ts";
import {quoteOwner} from "./quote.ts";
export async function rideParityFixture(page:Page,scenario="driver-vehicle",now=Date.now()){
 const origin=new URL(test.info().project.use.baseURL!).origin;
 const b=bookingFixture(now),time=new Date(now).toISOString();
 const state={scenario,ratingCount:scenario==="no-ratings"?0:2,rating:scenario==="saved-rating"?4:undefined as number|undefined,posts:0,fail:0,lost:false,readFailure:false,pending:null as Promise<void>|null};
 const detail=()=>({...b,status:state.scenario==="active"?"ASSIGNED":"COMPLETED",...(state.scenario==="active"?{}:{arrivedAt:time,startedAt:time,completedAt:time}),rating:state.rating,
  stops:b.stops.map((s,i)=>({...s,...(state.scenario==="legacy"
   ? {latitude:null,longitude:null}
   : {name:i?"Testovací cieľ":"Testovací nástup",formattedAddress:i?"Adresa testovacieho cieľa":"Adresa testovacieho nástupu",source:"PLACES",verification:"UNVERIFIED"})})),
  ...(state.scenario==="legacy"?{}:{driver:{driverId:quoteOwner,displayName:"Testovací vodič",profileImageReference:null,ratingAverage:state.ratingCount===0?null:4.5,ratingCount:state.ratingCount},vehicle:{vehicleId:quoteOwner,brand:"Testovacia značka",model:"Testovací model",color:"Biela",registrationNumber:"TEST003",category:"ECONOMY"}})});
 await page.addInitScript(()=>localStorage.setItem("taxido.privacy-notice.v1",JSON.stringify({version:1,savedAt:Date.now()})));
 await page.route("**/*",async r=>{
  const u=new URL(r.request().url()),path=u.pathname;
  if(u.origin!==origin)return r.abort("blockedbyclient");
  if(path==="/map-config.json")return r.fulfill({json:{enabled:false}});
  if(!path.startsWith("/api/v1/"))return r.continue();
  if(path.endsWith("/csrf"))return r.fulfill({headers:{"set-cookie":"X=token; Path=/; SameSite=Lax"},json:{headerName:"X-XSRF-TOKEN",cookieName:"X"}});
  if(path.includes("/auth/"))return r.fulfill({json:{accountId:quoteOwner,email:"fixture@example.test",roles:["CUSTOMER"]}});
  if(path.endsWith("/rating")){
   state.posts++;expect(r.request().method()).toBe("POST");expect(r.request().headers()["x-xsrf-token"]).toBe("token");
   const stars=r.request().postDataJSON().stars;expect(Number.isInteger(stars)&&stars>=1&&stars<=5).toBe(true);
   if(state.pending)await state.pending;
   if(state.fail)return r.fulfill({status:state.fail,json:{code:"FIXTURE_RATING_REJECTED"}});
   state.rating=stars;if(state.lost)return r.abort("failed");return r.fulfill({json:detail()});
  }
  if(path==="/api/v1/bookings")return r.fulfill({json:{items:[{bookingId:b.bookingId,quoteId:b.quoteId,status:u.searchParams.get("scope")==="HISTORY"?"COMPLETED":"ASSIGNED",createdAt:b.createdAt,vehicleCategory:b.price.vehicleCategory,currency:"EUR",grossTotal:b.price.grossTotal,stops:detail().stops.map((s,i)=>({position:s.position,kind:s.kind,name:i?"Testovací cieľ":"Testovací nástup",formattedAddress:null}))}],nextCursor:null}});
  if(path.endsWith("/assignment"))return r.fulfill({json:{bookingId:b.bookingId,status:"ASSIGNED",driverId:quoteOwner,vehicle:detail().vehicle}});
  if(path.endsWith("/payment"))return r.fulfill({json:{paymentId:"77777777-7777-4777-8777-777777777777",bookingId:b.bookingId,mode:"GOPAY",environment:"SANDBOX",status:"AUTHORIZED",amount:b.price.grossTotal,currency:"EUR",createdAt:b.createdAt,authorizedAt:b.createdAt,settledAt:null}});
  if(path===`/api/v1/bookings/${b.bookingId}`)return r.fulfill({status:state.readFailure?503:200,json:state.readFailure?{code:"FIXTURE_OUTAGE"}:detail()});
  return r.fulfill({status:404,json:{code:"FIXTURE_NOT_FOUND"}});
 });
 return {state,id:b.bookingId};
}
