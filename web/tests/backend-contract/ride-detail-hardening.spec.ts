import {test,expect} from "@playwright/test";
import {mkdirSync} from "node:fs";
import {join} from "node:path";
import {bookingFixture} from "../fixtures/booking.ts";
import {quoteOwner} from "../fixtures/quote.ts";
import AxeBuilder from "@axe-core/playwright";

// Explicit API fixtures; these are never inserted into a live database or production UI.
for(const width of [320,375,390,768,1280,1440])test(`RIDE DETAIL isolated visual and layout fixtures ${width}px`,async({page},testInfo)=>{
 testInfo.annotations.push({type:"fixture",description:"Synthetic API data; isolated browser fixture; no live providers or production accounts."});
 test.setTimeout(90000);await page.setViewportSize({width,height:900});
 const b=bookingFixture(),id=b.bookingId,time=new Date().toISOString();
 let scenario="completed";
 const detail=()=>{
  const status=scenario==="no-driver"?"SEARCHING":scenario==="active"?"ASSIGNED":"COMPLETED";
  return {...b,status,...(status==="COMPLETED"?{arrivedAt:time,startedAt:time,completedAt:time}:{}),
   stops:b.stops.map((s,i)=>({...s,...(scenario==="no-address"?{}:{name:i?"Testovací cieľ":"Testovací nástup",formattedAddress:i?"Testovacia adresa cieľa":"Testovacia adresa nástupu",placeId:`fixture-${i}`,source:"PLACES",verification:"UNVERIFIED"})})),
   ...(scenario==="no-driver"?{}:{driver:{driverId:quoteOwner,displayName:"Testovací vodič",profileImageReference:null,ratingAverage:null,ratingCount:0},vehicle:{vehicleId:quoteOwner,brand:"Testovacia značka",model:"Testovacie vozidlo",color:"Biela",registrationNumber:"TEST001",category:"ECONOMY"}})};
 };
 await page.addInitScript(()=>localStorage.setItem("taxido.privacy-notice.v1",JSON.stringify({version:1,savedAt:Date.now()})));
 const external:string[]=[];
 await page.route("**/*",async r=>{
  const u=new URL(r.request().url()),path=u.pathname;
  if(u.origin!=="http://127.0.0.1:3001"){external.push(u.origin+path);return r.abort("blockedbyclient");}
  if(path==="/map-config.json")return r.fulfill({json:{enabled:false}});
  if(!path.startsWith("/api/v1/"))return r.continue();
  expect(r.request().method()).toBe("GET");
  if(path.endsWith("/csrf"))return r.fulfill({headers:{"set-cookie":"X=token; Path=/; SameSite=Lax"},json:{headerName:"X-XSRF-TOKEN",cookieName:"X"}});
  if(path.includes("/auth/"))return r.fulfill({json:{accountId:quoteOwner,email:"fixture@example.test",roles:["CUSTOMER"]}});
  if(path==="/api/v1/bookings"){
   const d=detail(),status=u.searchParams.get("scope")==="HISTORY"?"COMPLETED":"ASSIGNED";
   return r.fulfill({json:{items:[{bookingId:id,quoteId:b.quoteId,status,createdAt:b.createdAt,vehicleCategory:b.price.vehicleCategory,currency:"EUR",grossTotal:b.price.grossTotal,stops:d.stops.map(s=>({position:s.position,kind:s.kind,name:"Testovacie miesto "+s.position,formattedAddress:"Testovacia adresa"}))}],nextCursor:null}});
  }
  if(path.endsWith("/payment"))return r.fulfill({json:{paymentId:"77777777-7777-4777-8777-777777777777",bookingId:id,mode:"GOPAY",environment:"SANDBOX",status:"AUTHORIZED",amount:b.price.grossTotal,currency:"EUR",createdAt:b.createdAt,authorizedAt:b.createdAt,settledAt:null}});
  if(path.endsWith("/assignment"))return r.fulfill({json:{bookingId:id,status:"ASSIGNED",driverId:quoteOwner,vehicle:detail().vehicle}});
  if(path===`/api/v1/bookings/${id}`)return r.fulfill({json:detail()});
  return r.fulfill({status:404,json:{code:"FIXTURE_NOT_FOUND"}});
 });
 for(const name of ["my-rides","history","completed","active","no-driver","available-profile-vehicle","no-address"]){
  scenario=name;
  await page.goto(name==="my-rides"||name==="history"?"/moje-jazdy":`/moje-jazdy/${id}`);
  if(name==="history")await page.getByRole("button",{name:"História jázd",exact:true}).click();
  if(name==="my-rides"||name==="history")await expect(page.locator(".rideitem")).toHaveCount(1);
  else{
   if(name==="no-driver"){
    await expect(page.getByRole("heading",{name:"Hľadáme vodiča",exact:true})).toBeVisible();
    await expect(page.locator(".ride-people")).toHaveCount(0);
   }else{
    await expect(page.getByRole("button",{name:"Obnoviť stav",exact:true})).toBeEnabled();
    await expect(page.getByRole("heading",{name:"Testovací vodič",exact:true})).toBeVisible();
   }
   if(name==="no-address")await expect(page.locator(".ride-stop-list span")).toHaveText(b.stops.map(stop=>`${stop.latitude}, ${stop.longitude}`));
  }
  await page.evaluate(()=>document.fonts.ready);
  const overflow=await page.evaluate(()=>({width:innerWidth,scrollWidth:document.documentElement.scrollWidth,offenders:[...document.querySelectorAll("main *")].filter(e=>e.getBoundingClientRect().right>innerWidth+.5).map(e=>({tag:e.tagName,class:e.className,right:e.getBoundingClientRect().right}))}));
  expect(overflow.scrollWidth,`${name}: ${JSON.stringify(overflow)}`).toBeLessThanOrEqual(width);
  const links=await page.locator(".ride-detail > a.textbtn").evaluateAll(nodes=>nodes.map(n=>({text:n.textContent,width:n.getBoundingClientRect().width,height:n.getBoundingClientRect().height})));
  expect(links.filter(link=>link.width<44||link.height<44),`${name} touch targets`).toEqual([]);
  expect((await new AxeBuilder({page}).include("main").analyze()).violations,`${name} accessibility`).toEqual([]);
  const capture=process.env.TAXIDO_RIDE_DETAIL_CAPTURE_DIR;
  if(capture && [390,1440].includes(width)){
   mkdirSync(capture,{recursive:true});
   await expect(page.getByText("IZOLOVANÝ TESTOVACÍ FIXTURE",{exact:false})).toHaveCount(0);
   await testInfo.attach("screenshot-fixture-metadata",{body:JSON.stringify({synthetic:true,provider:"mock",scenario:name,width}),contentType:"application/json"});
   await page.screenshot({path:join(capture,`${name}-${width}.png`),fullPage:true});
  }
 }
 expect(external).toEqual([]);
});
