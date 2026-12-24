import {test,expect} from "@playwright/test";
import AxeBuilder from "@axe-core/playwright";
import {bookingFixture} from "../fixtures/booking.ts";
import {quoteOwner} from "../fixtures/quote.ts";

for(const width of [390,1280])test(`customer persisted route, historical driver and rating at ${width}px`,async({page})=>{
 await page.setViewportSize({width,height:900});
 const b=bookingFixture(),id=b.bookingId;let rating:number|undefined;let posts=0;
 const time=new Date().toISOString();
 const detail=()=>({...b,status:"COMPLETED",arrivedAt:time,startedAt:time,completedAt:time,rating,
  stops:b.stops.map((s,i)=>({...s,name:i?"Eurovea":"Prezidentský palác",formattedAddress:i?"Pribinova 8, Bratislava":"Hodžovo námestie, Bratislava",placeId:`fixture-${i}`,source:"PLACES",verification:"UNVERIFIED"})),
  driver:{driverId:quoteOwner,displayName:"Overený testovací vodič",profileImageReference:null,ratingAverage:rating??null,ratingCount:rating?1:0},
  vehicle:{vehicleId:quoteOwner,brand:"Škoda",model:"Octavia",color:"Biela",registrationNumber:"BA123AB",category:"ECONOMY"}});
 await page.addInitScript(()=>localStorage.setItem("taxido.privacy-notice.v1",JSON.stringify({version:1,savedAt:Date.now()})));
 await page.route("**/api/v1/**",async r=>{
  const path=new URL(r.request().url()).pathname;
  if(path.endsWith("/csrf"))return r.fulfill({headers:{"set-cookie":"X=token; Path=/; SameSite=Lax"},json:{headerName:"X-XSRF-TOKEN",cookieName:"X"}});
  if(path.includes("/auth/"))return r.fulfill({json:{accountId:quoteOwner,email:"fixture@example.test",roles:["CUSTOMER"]}});
  if(path.endsWith("/rating")){expect(r.request().method()).toBe("POST");expect(r.request().postDataJSON()).toEqual({stars:4});expect(r.request().headers()["x-xsrf-token"]).toBe("token");rating=4;posts++;return r.fulfill({json:detail()});}
  if(path==="/api/v1/bookings")return r.fulfill({json:{items:new URL(r.request().url()).searchParams.get("scope")==="HISTORY"?[{bookingId:id,quoteId:b.quoteId,status:"COMPLETED",createdAt:b.createdAt,vehicleCategory:b.price.vehicleCategory,currency:"EUR",grossTotal:b.price.grossTotal,stops:detail().stops.map(s=>({position:s.position,kind:s.kind,name:s.name,formattedAddress:s.formattedAddress}))}]:[],nextCursor:null}});
  if(path.endsWith("/payment"))return r.fulfill({json:{paymentId:"77777777-7777-4777-8777-777777777777",bookingId:id,mode:"GOPAY",environment:"SANDBOX",status:"AUTHORIZED",amount:b.price.grossTotal,currency:"EUR",createdAt:b.createdAt,authorizedAt:b.createdAt,settledAt:null}});
  return r.fulfill({json:detail()});
 });
 await page.goto(`/moje-jazdy/${id}`);
 await expect(page.getByRole("heading",{name:"Overený testovací vodič"})).toBeVisible();
 await expect(page.getByText("Prezidentský palác",{exact:true})).toBeVisible();
 await expect(page.getByText("Eurovea",{exact:true})).toBeVisible();
 await expect(page.getByText("BA123AB",{exact:true})).toBeVisible();
 await expect(page.getByText("Zatiaľ bez hodnotení",{exact:true})).toBeVisible();
 await page.getByRole("radio",{name:"4 z 5 hviezdičiek",exact:true}).click();
 expect(posts).toBe(0);await page.getByRole("button",{name:"Odoslať hodnotenie",exact:true}).click();
 await expect(page.getByText("Vaše hodnotenie: 4 / 5",{exact:true})).toBeVisible();expect(posts).toBe(1);
 await page.reload();await expect(page.getByText("Vaše hodnotenie: 4 / 5",{exact:true})).toBeVisible();
 expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true);
 expect((await new AxeBuilder({page}).include("main").analyze()).violations).toEqual([]);
 const targets=await page.locator(".ride-detail button.btn").evaluateAll(nodes=>nodes.map(n=>({w:n.getBoundingClientRect().width,h:n.getBoundingClientRect().height})));
 expect(targets.every(t=>t.w>=44 && t.h>=44)).toBe(true);
 await page.getByRole("link",{name:"Späť na moje jazdy"}).click();
 await page.getByRole("button",{name:"História jázd",exact:true}).click();
 await expect(page.locator(".ride-card-route")).toHaveText("Prezidentský palác → Eurovea");
 await page.getByRole("link",{name:`Detail objednávky ${id}`,exact:true}).click();
 await expect(page.getByText("Vaše hodnotenie: 4 / 5",{exact:true})).toBeVisible();
});

test("ABORTED detail displays its historical participants without active tracking or rating",async({page})=>{
 const b=bookingFixture(),id=b.bookingId;
 const detail={...b,status:"ABORTED",abortedAt:new Date().toISOString(),
  driver:{driverId:quoteOwner,displayName:"Historický vodič",profileImageReference:null,ratingAverage:null,ratingCount:0},
  vehicle:{vehicleId:quoteOwner,brand:"Škoda",model:"Octavia",color:"Biela",registrationNumber:"BA123AB",category:"ECONOMY"}};
 await page.addInitScript(()=>localStorage.setItem("taxido.privacy-notice.v1",JSON.stringify({version:1,savedAt:Date.now()})));
 await page.route("**/api/v1/**",async r=>{
  const path=new URL(r.request().url()).pathname;
  if(path.includes("/auth/"))return r.fulfill({json:{accountId:quoteOwner,email:"fixture@example.test",roles:["CUSTOMER"]}});
  if(path.endsWith("/assignment") || path.endsWith("/driver-location") || path.endsWith("/rating"))throw new Error(`Unexpected terminal ride request: ${path}`);
  if(path.endsWith("/payment"))return r.fulfill({json:{paymentId:"77777777-7777-4777-8777-777777777777",bookingId:id,mode:"GOPAY",environment:"SANDBOX",status:"AUTHORIZED",amount:b.price.grossTotal,currency:"EUR",createdAt:b.createdAt,authorizedAt:b.createdAt,settledAt:null}});
  return r.fulfill({json:detail});
 });
 await page.goto(`/moje-jazdy/${id}`);
 await expect(page.getByRole("heading",{name:"Historický vodič"})).toBeVisible();
 await expect(page.getByText("BA123AB",{exact:true})).toBeVisible();
 await expect(page.getByRole("radio")).toHaveCount(0);
 await expect(page.getByRole("button",{name:"Sledovať vodiča",exact:true})).toHaveCount(0);
 await page.reload();
 await expect(page.getByRole("heading",{name:"Historický vodič"})).toBeVisible();
});
