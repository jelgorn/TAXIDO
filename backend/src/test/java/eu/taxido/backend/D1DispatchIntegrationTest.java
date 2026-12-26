package eu.taxido.backend;

import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import static eu.taxido.backend.AndroidActiveRideDeviceFixture.*;

/** Real-clock scheduler scenarios; HTTP business setup/commands, read-only SQL assertions. */
class D1DispatchIntegrationTest {
    private void gps(Driver driver,double latitude) throws Exception {
        driver.client().call("PATCH","/drivers/me/presence",Map.of("online",true),200);
        driver.client().call("PUT","/drivers/me/location",Map.of("latitude",latitude,"longitude",17.1235,"accuracyMeters",10,"observedAt",Instant.now()),200);
    }
    private void ride(AndroidActiveRideDeviceFixture f,Driver driver,UUID booking) throws Exception {
        for(String action:List.of("arrive","start","complete")) {
            if(action.equals("arrive")) ArrivalFixture.atPickup(f.env.sql,booking,Instant.now());
            if(action.equals("complete")) ArrivalFixture.atDropoff(f.env.sql,booking,Instant.now());
            driver.client().call("POST","/drivers/me/bookings/"+booking+"/"+action,ArrivalFixture.body(action,null),200);
        }
    }
    private UUID offer(AndroidActiveRideDeviceFixture f,UUID booking,Driver driver) throws Exception {
        await(()->f.count("dispatch_offer","booking_id=? AND driver_id=? AND status='OFFERED'",booking,driver.id())==1);
        return f.env.sql.queryForObject("SELECT id FROM taxido.dispatch_offer WHERE booking_id=? AND driver_id=?",UUID.class,booking,driver.id());
    }
    @Test void schedulerRanksTwoDriversDeclineMovesToBAndOldCompleteCannotReleaseNextRide() throws Exception {
        try(var f=new D1IntegratedDeviceFixture(0,0)) {
            // Give A the shortest road ETA independently of SQL/UUID or geographic ordering.
            f.matrix.beforeResponse=()->{
                var request=f.matrix.requests.getLast();var rows=new ArrayList<Map<String,Object>>();
                for(int i=0;i<request.get("origins").size();i++) {
                    double latitude=request.get("origins").get(i).get("waypoint").get("location").get("latLng").get("latitude").asDouble();
                    rows.add(Map.of("originIndex",i,"destinationIndex",0,"status",Map.of(),"condition","ROUTE_EXISTS","distanceMeters",1000,"duration",latitude<48.125?"60s":"180s"));
                }
                f.matrix.response=f.env.mapper.writeValueAsString(rows);
            };
            gps(f.driver,48.1235);gps(f.other,48.13);
            UUID a=f.book(f.customerA),first=offer(f,a,f.driver);
            f.admin.call("POST","/admin/dispatch/queue/"+a+"/manual-takeover",null,404);
            f.admin.call("POST","/admin/dispatch/offers",Map.of("bookingId",a,"driverId",f.other.id()),404);
            require(f.count("dispatch_offer","booking_id=?",a)==1);
            f.driver.client().call("POST","/drivers/me/offers/"+first+"/decline",null,200);
            UUID second=offer(f,a,f.other);
            f.other.client().call("POST","/drivers/me/offers/"+second+"/accept",null,200);
            require(f.count("dispatch_offer","booking_id=?",a)==2);
            require(f.count("dispatch_offer","booking_id=? AND driver_id=? AND status='DECLINED'",a,f.driver.id())==1);
            require(f.count("dispatch_capacity_reservation","booking_id=? AND status='ACTIVE'",a)==1);
            require(f.customerA.call("GET","/bookings/"+a+"/assignment",null,200).get("driverId").asString().equals(f.other.id().toString()));
            ride(f,f.other,a);
            f.assertCompleted(a,f.customerA);
            // The same driver returns before the next offer, respecting the minimum upload interval.
            Thread.sleep(2100);gps(f.other,48.13);
            // Keep the same driver/vehicle for B; no GPS row is seeded or timestamp adjusted.
            f.driver.client().call("PATCH","/drivers/me/presence",Map.of("online",false),200);
            UUID b=f.book(f.customerB),next=offer(f,b,f.other);
            f.other.client().call("POST","/drivers/me/offers/"+next+"/accept",null,200);
            f.other.client().call("POST","/drivers/me/bookings/"+a+"/complete",null,200);
            require(f.count("dispatch_capacity_reservation","booking_id=? AND status='ACTIVE'",b)==1);
            require(f.count("dispatch_capacity_release_audit","booking_id=?",a)==1);
            require(f.count("dispatch_offer_audit","actor_type='ADMIN'")==0);
            ride(f,f.other,b);
            f.assertCompleted(b,f.customerB);
        }
    }
    @Test void noGpsAndEtaOutageKeepSearchingWithoutCapacityAndRecoveryUsesScheduler() throws Exception {
        try(var f=new D1IntegratedDeviceFixture(0,0)) {
            f.driver.client().call("PATCH","/drivers/me/presence",Map.of("online",true),200);
            UUID noGps=f.book(f.customerA);
            await(()->f.count("automatic_dispatch_state","booking_id=? AND evaluations>0",noGps)==1);
            require(f.count("dispatch_offer","booking_id=?",noGps)==0);
            f.customerA.call("POST","/bookings/"+noGps+"/cancel",null,200);
            f.matrix.status=503;gps(f.driver,48.1235);
            UUID outage=f.book(f.customerA);
            await(()->f.matrix.calls.get()>0);
            require(f.count("dispatch_offer","booking_id=?",outage)==0);
            require(f.count("dispatch_capacity_reservation","booking_id=?",outage)==0);
            require(f.customerA.call("GET","/bookings/"+outage,null,200).get("status").asString().equals("SEARCHING"));
            f.matrix.status=200;
            UUID offered=offer(f,outage,f.driver);
            f.driver.client().call("POST","/drivers/me/offers/"+offered+"/accept",null,200);
            f.finishExternally(outage);f.assertCompleted(outage,f.customerA);
        }
    }
}
