package eu.taxido.backend;

import java.time.Instant;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

/** Bounded server capacity measurement: real REST provisioning, V27/PostgreSQL17, no business SQL inserts. */
class RideTrackingLiveIntegrationTest {
    @Test void twentyConcurrentAcceptedRidesUseBoundedSqlAndNoTrackingProviderCalls() throws Exception {
        try(var f=new AndroidRideTrackingFixture(0,0)) {
            var drivers=new ArrayList<AndroidActiveRideDeviceFixture.Driver>();drivers.add(f.driver);drivers.add(f.other);
            // Isolated fixture provisioning only: do not turn a 20-account load setup into an identity rate-limit test.
            f.env.sql.update("DELETE FROM taxido.identity_rate_limit");
            for(int i=2;i<20;i++) drivers.add(f.driver("L"+i));
            var bookings=new ArrayList<UUID>();
            for(var driver:drivers) {
                driver.client().call("PATCH","/drivers/me/presence",Map.of("online",true),200);
                UUID booking=f.book(f.customerA);bookings.add(booking);
                var offer=f.admin.call("POST","/admin/dispatch/offers",Map.of("bookingId",booking,"driverId",driver.id()),201);
                driver.client().call("POST","/drivers/me/offers/"+offer.get("offerId").asString()+"/accept",null,200);
            }
            f.env.sql.update("DELETE FROM taxido.identity_rate_limit");
            var bearers=new ArrayList<String>();for(var driver:drivers) bearers.add(login(f,driver.email()));
            String owner=login(f,f.customerA.call("GET","/web/auth/me",null,200).get("email").asString());
            int routes=f.env.routing.calls.get(),matrix=f.matrix.calls.get();f.queries.reset();
            long start=System.nanoTime();var codes=new ArrayList<Integer>();
            String sample=f.env.mapper.writeValueAsString(Map.of("latitude",48.123456,"longitude",17.123456,"accuracyMeters",5.0,"observedAt",Instant.now().toString()));
            try(var pool=Executors.newFixedThreadPool(20)) {
                var writes=new ArrayList<Future<Integer>>();
                for(int i=0;i<20;i++) {final int index=i;writes.add(pool.submit(()->f.bearer("PUT","/drivers/me/bookings/"+bookings.get(index)+"/location",sample,bearers.get(index)).statusCode()));}
                for(var result:writes) codes.add(result.get(30,TimeUnit.SECONDS));
                var reads=new ArrayList<Future<Integer>>();
                for(var booking:bookings) reads.add(pool.submit(()->f.bearer("GET","/bookings/"+booking+"/driver-location",null,owner).statusCode()));
                for(var result:reads) codes.add(result.get(30,TimeUnit.SECONDS));
            }
            assertThat(codes).hasSize(40).containsOnly(200);
            var budgets=f.queries.snapshot();
            var put=budgets.get("PUT /api/v1/drivers/me/bookings/{id}/location 200");
            var get=budgets.get("GET /api/v1/bookings/{id}/driver-location 200");
            assertThat(put.get("requests")).isEqualTo(20);assertThat(put.get("maxSql")).isLessThanOrEqualTo(25);
            assertThat(get.get("requests")).isEqualTo(20);assertThat(get.get("maxSql")).isLessThanOrEqualTo(13);
            assertThat(f.env.routing.calls.get()).isEqualTo(routes);assertThat(f.matrix.calls.get()).isEqualTo(matrix);
            assertThat(f.count("ride_current_location","true")).isEqualTo(20);
            var results=new LinkedHashMap<String,Object>();results.put("rides",20);results.put("http",40);results.put("sql",budgets);
            results.put("elapsedMillis",(System.nanoTime()-start)/1_000_000);results.put("trackingProviderCalls",0);
            Files.writeString(Path.of("target/i26-int01-load.json"),f.env.mapper.writeValueAsString(results));
            System.out.println("I26_INT01_LOAD "+f.env.mapper.writeValueAsString(results));
        }
    }
    private static String login(AndroidRideTrackingFixture f,String email) throws Exception {
        var response=f.bearer("POST","/auth/login",f.env.mapper.writeValueAsString(Map.of("email",email,"password",f.env.password)),null);
        assertThat(response.statusCode()).isEqualTo(200);return "Bearer "+f.env.mapper.readTree(response.body()).get("accessToken").asString();
    }
}
