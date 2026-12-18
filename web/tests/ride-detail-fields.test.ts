import {test} from "node:test";
import assert from "node:assert/strict";
import {bookingFrom,bookingPageFrom} from "../src/lib/api/bookings.ts";
import {stopLabel,rideDetailsFrom,placeLabelFrom} from "../src/lib/api/ride-detail-fields.ts";
import {bookingFixture} from "./fixtures/booking.ts";
import {routeLabels,emptyRoute,routeReducer} from "../src/features/route/draft.ts";
import {requestQuote,quoteFrom} from "../src/lib/api/quotes.ts";
import {spring} from "../src/lib/api/client.ts";
import {quoteFixture,quoteRequest,quoteOwner} from "./fixtures/quote.ts";
import {PendingRide} from "../src/features/route/pending-ride.ts";
import {WebSession} from "../src/lib/api/session.ts";
import {rideOptionsFixture} from "./fixtures/ride-options.ts";

test("persisted labels survive detail/list validation and missing addresses are explicit",()=>{
 const b=bookingFixture();const labels=b.stops.map(s=>({...s,name:null,formattedAddress:"Hodžovo námestie",placeId:null,source:"MAP",verification:"UNVERIFIED"}));
 assert.equal(stopLabel(bookingFrom({...b,stops:labels}).stops[0]),"Hodžovo námestie");
 const item={bookingId:b.bookingId,quoteId:b.quoteId,status:b.status,createdAt:b.createdAt,paymentMethod:b.paymentMethod,...b.price,stops:labels};
 assert.equal(stopLabel(bookingPageFrom({items:[item],nextCursor:null}).items[0].stops?.[0]),"Hodžovo námestie");
 assert.equal(stopLabel(bookingFrom(b).stops[0]),`${b.stops[0].latitude}, ${b.stops[0].longitude}`);
 assert.equal(placeLabelFrom({source:null,verification:null}).source,"UNKNOWN");
 assert.throws(()=>placeLabelFrom({formattedAddress:"bad\naddress"}));assert.throws(()=>placeLabelFrom({verification:"VERIFIED"}));
 const draft=routeReducer(emptyRoute(),{type:"select",field:"pickup",point:{latitude:48,longitude:17},source:"map",revision:0});
 assert.equal(routeLabels(draft)[0].formattedAddress,null);
});
test("unavailable stops keep their positions and the booking keeps its financial facts",()=>{
 const b=bookingFixture();
 const stops=b.stops.map(({position,kind})=>({position,kind,latitude:null,longitude:null}));
 const detail=bookingFrom({...b,stops});
 assert.equal(detail.price.grossTotal,b.price.grossTotal);
 assert.equal(detail.bookingId,b.bookingId);
 assert.equal(stopLabel(detail.stops[0]),"Miesto nástupu");
 assert.throws(()=>bookingFrom({...b,stops:[{...stops[0],latitude:48},stops[1]]}));
 assert.throws(()=>bookingFrom({...b,stops:[stops[0],b.stops[1]]}));
 const partial=bookingFrom({...b,stops:[{...stops[0],source:"PLACES"},b.stops[1]]});
 assert.equal(partial.stops[0].latitude,null);
 assert.equal(partial.stops[1].latitude,b.stops[1].latitude);
});
test("completed booking keeps its confirmed places and price without planned geometry",()=>{
 const b=bookingFixture(),time=b.createdAt;
 const returned={...b,status:"COMPLETED",arrivedAt:time,startedAt:time,completedAt:time};
 const routeGeometry={provider:"fixture_google_routes",encodedPolyline:"_p~iF~ps|U_ulLnnqC_mqNvxq`@"};
 const {routeGeometry:withGeometry,...detail}=bookingFrom({...returned,routeGeometry});
 assert.deepEqual(withGeometry,routeGeometry);
 assert.deepEqual(bookingFrom(returned),detail);
});
test("driver data requires a paired actual vehicle, real rating aggregates and an owner image path",()=>{
 const id=bookingFixture().bookingId;
 const d={driver:{driverId:id,displayName:"Vodič",profileImageReference:`/api/v1/bookings/${id}/driver-image`,ratingAverage:null,ratingCount:0},vehicle:{vehicleId:id,brand:"Škoda",model:"Octavia",color:null,registrationNumber:"BA123AB",category:"ECONOMY"}};
 assert.equal(rideDetailsFrom(d,id,"ECONOMY","COMPLETED").driver?.ratingCount,0);
 for(const bad of [{...d,vehicle:null},{...d,driver:{...d.driver,profileImageReference:"https://example.com/photo"}},{...d,driver:{...d.driver,ratingAverage:4.92}},{...d,rating:6}])assert.throws(()=>rideDetailsFrom(bad,id,"ECONOMY","COMPLETED"));
 assert.throws(()=>rideDetailsFrom(d,id,"ECONOMY","SEARCHING"));
});
test("ABORTED detail retains the historical driver and vehicle without permitting a rating",()=>{
 const b=bookingFixture(),id=b.bookingId;
 const snapshot={driver:{driverId:id,displayName:"Historické meno",profileImageReference:`/api/v1/bookings/${id}/driver-image`,ratingAverage:null,ratingCount:0},vehicle:{vehicleId:id,brand:"Škoda",model:"Octavia",color:null,registrationNumber:"BA123AB",category:"ECONOMY"}};
 for(const arrived of [false,true]) {
  const detail={...b,...snapshot,status:"ABORTED",abortedAt:b.createdAt,...(arrived?{arrivedAt:b.createdAt}:{})};
  assert.deepEqual(bookingFrom(detail).driver,snapshot.driver);
  assert.deepEqual(bookingFrom(detail).vehicle,snapshot.vehicle);
  for(const patch of [{vehicle:undefined},{driver:undefined},{rating:5},{vehicle:{...snapshot.vehicle,category:"BUSINESS"}},{driver:{...snapshot.driver,profileImageReference:"https://example.test/image"}}])assert.throws(()=>bookingFrom({...detail,...patch}));
 }
 for(const status of ["SEARCHING","CANCELLED","EXPIRED"])assert.throws(()=>bookingFrom({...b,...snapshot,status}));
 assert.equal(bookingFrom({...b,status:"ABORTED",abortedAt:b.createdAt}).driver,undefined);
});
test("quote sends descriptive labels separately from authoritative route and price",async t=>{
 const labels=[{name:"Nástup",formattedAddress:"Adresa nástupu",placeId:"fixture",source:"PLACES"},{name:null,formattedAddress:null,placeId:null,source:"MAP"}];
 const original=spring.ownedMutation;t.after(()=>{spring.ownedMutation=original;});
 spring.ownedMutation=async(path,body)=>{assert.equal(path,"/api/v1/quotes");assert.deepEqual(body,{...quoteRequest,labels});return {json:async()=>({...quoteFixture(),placesPositions:[0]})} as Response;};
 await requestQuote({...quoteRequest,labels,...{grossTotal:0}},quoteOwner,()=>true,new AbortController().signal);
});
test("login handoff preserves a detached copy of place labels until the owned quote",async t=>{
 const identity={accountId:quoteOwner,email:"fixture@example.test",roles:["CUSTOMER" as const]};
 const owner=new WebSession({restore:async()=>null,login:async()=>identity,logout:async()=>{},refresh:async()=>identity,get:async()=>({})});await owner.restore();
 const labels=[{name:"Pôvodný názov",formattedAddress:"Adresa",placeId:"fixture",source:"PLACES"},{name:null,formattedAddress:null,placeId:null,source:"MAP"}];
 let calls=0;const ride=new PendingRide(owner,async request=>{calls++;assert.equal(request.labels?.[0].name,"Pôvodný názov");return quoteFrom({...quoteFixture(),placesPositions:[0]},quoteOwner,request);});t.after(()=>ride.clear());
 const estimate=rideOptionsFixture();ride.start({...quoteRequest,labels},1,estimate.categories[0],estimate);labels[0].name="Neskoršia zmena";
 await ride.login("fixture","password");await ride.calculate();assert.equal(calls,1);assert.equal(ride.snapshot().status,"quoted");
});

test("all route sources and swap preserve only selected descriptive identities",()=>{
 let draft=routeReducer(emptyRoute(),{type:"select",field:"pickup",point:{latitude:48,longitude:17},source:"places",revision:0,placeId:"fixture"});
 for(const source of ["map","gps"] as const){
  const selected=routeReducer(draft,{type:"select",field:"pickup",point:{latitude:48.1,longitude:17.1},source,revision:draft.revision});
  assert.deepEqual(routeLabels(selected)[0],{name:null,formattedAddress:null,placeId:null,source:source.toUpperCase()});
 }
 draft=routeReducer(draft,{type:"select",field:"dest",point:{latitude:49,longitude:18},source:"gps",revision:draft.revision});
 const labels=routeLabels(draft),swapped=routeReducer(draft,{type:"swap"});
 assert.deepEqual(routeLabels(swapped),[labels[1],labels[0]]);
 assert.deepEqual(swapped.pickup.coordinates,draft.dest.coordinates);assert.deepEqual(swapped.dest.coordinates,draft.pickup.coordinates);
 const edited=routeReducer(swapped,{type:"text",field:"dest",value:"Nový text"});
 assert.deepEqual(routeLabels(edited)[1],{name:null,formattedAddress:null,placeId:null,source:"UNKNOWN"});assert.equal(edited.dest.coordinates,null);
});
