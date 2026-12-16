import { expect, type Page } from "@playwright/test";
import { selectFixtureLocation } from "./route-ui";
import { rideOptionsFixture } from "./ride-options.ts";
import { quoteFixture, quoteOwner } from "./quote.ts";
import { bookingFixture, bookingCustomer } from "./booking.ts";
export async function fixture(page: Page, now = Date.now) {
  const state = { paymentStatus:"AUTHORIZED", paymentMode:"GOPAY", methodFailure:false, gwUrl:null as string|null, intentId:"", ownerExpired:false, refreshOffline:false, refreshGate:null as Promise<void>|null, refreshes:0, intentReads:0, intentStatus:"BOOKING_CREATED", checkoutResolved:true, providerState:null as string|null,cardEnabled:true, method:"CARD" as "CASH"|"CARD", posts: 0, created: false, lose: false, hideReads: false, badDetail: false, missingProfile: false, csrfFailure: false, status: "SEARCHING", keys: [] as string[] };
  const control = {
    csrfGate: null as Promise<void> | null, csrfHoldAt: 0, csrfRequests: 0, readGate: null as Promise<void> | null,
    retryAfter: null as string | null, retryStatus:429, intentData401: false, profileData401: false, quoteId: quoteFixture().quoteId,
    quoteNowOffset: 0, quoteLifetime: 300_000, refreshRejected: false,
  };
  const quotes = new Map<string, ReturnType<typeof quoteFixture>>();
  await page.addInitScript(()=>localStorage.setItem("taxido.privacy-notice.v1",JSON.stringify({version:1,savedAt:Date.now()})));
  await page.route("**/map-config.json",r=>r.fulfill({json:{enabled:false}}));
  await page.route("**/api/v1/**",async route=>{
    const req = route.request(), path = new URL(req.url()).pathname;
    if(path==="/api/v1/payments/methods" && state.methodFailure)return route.fulfill({status:503,json:{code:"UNAVAILABLE"}});
    if(path==="/api/v1/payments/methods")return route.fulfill({json:{cash:false,card:state.cardEnabled,provider:"GOPAY"}});
    if(path.startsWith("/api/v1/payment-intents")) {
      if(req.method()==="POST") {
        const headers=await req.allHeaders();expect(headers["x-xsrf-token"]).toBe("token");expect(headers.authorization).toBeUndefined();state.posts++;state.keys.push(headers["idempotency-key"]);
        if(!path.endsWith("/reconcile")) {const body=req.postDataJSON();expect(Object.keys(body).sort()).toEqual(["intentId","quoteId"]);expect(body.quoteId).toBe(control.quoteId);state.intentId=body.intentId;}
        else state.intentStatus="BOOKING_CREATED";
        state.created=state.intentStatus==="BOOKING_CREATED";if(state.lose)return route.abort("failed");
      } else {
        state.intentReads++;
        await control.readGate;
        if (control.intentData401) { control.intentData401 = false; state.ownerExpired = true; return route.fulfill({status:401,json:{code:"UNAUTHENTICATED"}}); }
        if (control.retryAfter !== null) return route.fulfill({status:control.retryStatus,headers:{"retry-after":control.retryAfter},json:{code:"RATE_LIMITED"}});
        if(state.hideReads)return route.fulfill({status:503,json:{code:"FIXTURE_UNAVAILABLE"}});
      }
      const b=bookingFixture(now()),q=quoteFixture(undefined, undefined, now());
      return route.fulfill({json:{intentId:state.intentId,quoteId:control.quoteId,method:"CARD",mode:"GOPAY",environment:"SANDBOX",gwUrl:state.gwUrl,amount:b.price.grossTotal,currency:"EUR",status:state.intentStatus,createdAt:b.createdAt,expiresAt:q.expiresAt,authorizedAt:state.created || state.intentStatus==="AUTHORIZED"?b.createdAt:null,bookingId:state.created?b.bookingId:null,revision:state.created?3:2,
        checkoutResolved:state.checkoutResolved && ["REJECTED","EXPIRED"].includes(state.intentStatus),providerState:state.providerState}});
    }
    if(path.endsWith("/payment")){const b=bookingFixture(now());return route.fulfill({json:{paymentId:quoteOwner,bookingId:b.bookingId,method:state.method,mode:state.paymentMode,environment:state.paymentMode==="DEMO"?null:"SANDBOX",status:state.paymentStatus,amount:b.price.grossTotal,currency:"EUR",createdAt:b.createdAt,authorizedAt:b.createdAt,settledAt:["CAPTURED","REFUNDED","DEMO_SUCCEEDED"].includes(state.paymentStatus)?b.createdAt:null}});}
    if(path.endsWith("/csrf")) {
      if (++control.csrfRequests === control.csrfHoldAt) await control.csrfGate;
      return route.fulfill({headers:state.csrfFailure?{}:{"set-cookie":"X=token; Path=/; SameSite=Lax"},json:{headerName:"X-XSRF-TOKEN",cookieName:state.csrfFailure?"Missing":"X"}});
    }
    if(path.endsWith("/refresh")){
      state.refreshes++;const offline=state.refreshOffline;await state.refreshGate;
      if(offline)return route.abort("timedout");
      if(control.refreshRejected)return route.fulfill({status:401,json:{code:"UNAUTHENTICATED"}});
      state.ownerExpired=false;return route.fulfill({status:204});
    }
    if(path.endsWith("/auth/login")){state.ownerExpired=false;return route.fulfill({status:204});}
    if(path.endsWith("/me") && path.includes("/auth/")) return state.ownerExpired
      ? route.fulfill({status:401,json:{code:"UNAUTHENTICATED"}})
      : route.fulfill({json:{accountId:quoteOwner,email:"fixture@example.test",roles:["CUSTOMER"]}});
    if(path==="/api/v1/customers/me") {
      if (control.profileData401) { control.profileData401 = false; state.ownerExpired = true; return route.fulfill({status:401,json:{code:"UNAUTHENTICATED"}}); }
      return route.fulfill({status:state.missingProfile?404:200,json:state.missingProfile?{code:"CUSTOMER_NOT_FOUND"}:{customerId:bookingCustomer,accountId:quoteOwner,firstName:"Fixture",lastName:"Customer",phoneNumber:"+421900123456",preferredLanguage:"sk",createdAt:new Date(now()).toISOString(),updatedAt:new Date(now()).toISOString()}});
    }
    if(path==="/api/v1/public/ride-options") return route.fulfill({json:rideOptionsFixture(now())});
    if(path==="/api/v1/quotes") {
      const created = now() + control.quoteNowOffset;
      const quote = {...quoteFixture(req.postDataJSON(),undefined,created),
        expiresAt:new Date(created + control.quoteLifetime).toISOString(),quoteId:control.quoteId};
      quotes.set(quote.quoteId, quote);
      return route.fulfill({status:201,json:quote});
    }
    if(path.startsWith("/api/v1/quotes/") && req.method() === "GET") {
      const quote = quotes.get(path.split("/").at(-1)!);
      return route.fulfill(quote ? {json:quote} : {status:404,json:{code:"QUOTE_NOT_FOUND"}});
    }
    if(path==="/api/v1/bookings" && req.method()==="POST") {
      state.posts++; expect(req.postDataJSON()).toEqual({quoteId:quoteFixture().quoteId,paymentMethod:state.method}); const headers = await req.allHeaders(); expect(headers["x-xsrf-token"]).toBe("token"); expect(headers.authorization).toBeUndefined(); state.keys.push(headers["idempotency-key"]); state.created = true;
      if(state.lose) return route.abort("failed"); return route.fulfill({status:201,json:{...bookingFixture(now()),paymentMethod:state.method}});
    }
    if(path.startsWith("/api/v1/bookings") && req.method()==="GET") {
      if(state.hideReads) return route.fulfill({status:503,json:{code:"FIXTURE_UNAVAILABLE"}});
      const base = bookingFixture(now()), time = base.createdAt;
      const b = {...base,quoteId:control.quoteId,status:state.status,paymentMethod:state.method,
        ...(["IN_PROGRESS","COMPLETED"].includes(state.status) ? {arrivedAt:time,startedAt:time} : {}),
        ...(state.status === "COMPLETED" ? {completedAt:time} : {})};
      if(path==="/api/v1/bookings") return route.fulfill({json:{items:state.created?[{bookingId:b.bookingId,quoteId:b.quoteId,status:b.status,createdAt:b.createdAt,paymentMethod:state.method,...b.price}]:[],nextCursor:null}});
      return route.fulfill({json:state.badDetail?{...b,customerId:"99999999-9999-4999-8999-999999999999"}:b});
    }
    return route.fulfill({status:404,json:{code:"UNEXPECTED_ENDPOINT"}});
  }); return Object.assign(state,{control});
}
export async function selection(page: Page, category = "Comfort") {
  await page.goto("/jazda"); await page.waitForLoadState("networkidle");
  for(const [label,lat,lon] of [["vyzdvihnutia","48.1","17.1"],["cieľa","48.2","17.2"]]) {
    await selectFixtureLocation(page, label, lat, lon);
  }
  await page.getByRole("button",{name:"Zobraziť jazdy"}).click(); await page.getByRole("button",{name:`Vybrať ${category}`,exact:true}).click(); await page.getByRole("button",{name:"Pokračovať",exact:false}).click(); await expect(page).toHaveURL(/jazda\/potvrdenie$/);
}
export async function accept(page: Page) {
  await selection(page); await page.getByRole("button",{name:"Overiť aktuálnu cenu",exact:true}).click(); await page.getByRole("button",{name:/Odsúhlasiť aktuálnu cenu/}).click();
}
