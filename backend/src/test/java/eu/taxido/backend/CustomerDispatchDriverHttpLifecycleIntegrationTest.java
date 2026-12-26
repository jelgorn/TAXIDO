package eu.taxido.backend;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.JsonNode;
import static org.assertj.core.api.Assertions.assertThat;

/** Real HTTP/security/SMTP/lifecycle; only the correlated ETA is an in-process synthetic fixture. */
class CustomerDispatchDriverHttpLifecycleIntegrationTest {
    record Driver(FullRideTestEnvironment.Client client,String id,String vehicle,UUID account) { }

    @ParameterizedTest @CsvSource({"ECONOMY,4,BUSINESS","BUSINESS,4,FIRST_CLASS","FIRST_CLASS,3,XXL","XXL,7,ECONOMY"})
    void registrationThroughCompletionWithLiveSecurityAndImmutableReceipts(String category,int seats,String incompatible) throws Exception {
        try(var env=new FullRideTestEnvironment("i19","--taxido.earnings.sandbox.enabled=true",
                "--taxido.earnings.sandbox.activation-at=2026-01-01T00:00:00Z",
                "--taxido.earnings.sandbox.policy-version=2","--taxido.earnings.sandbox.activation-reference=CONTROLLED_ROUTE_HISTORY_TEST")) {
            env.sql.update("UPDATE taxido.realtime_policy SET enabled=true");
            var admin=env.client();admin.login(env.adminEmail);
            var customer=env.client();UUID owner=customer.register("i19-owner-"+env.suffix+"@example.test");
            assertThat(customer.call("GET","/web/auth/me",null,200).get("roles").toString()).isEqualTo("[\"CUSTOMER\"]");
            var other=env.client();other.register("i19-other-"+env.suffix+"@example.test");
            var driver=driver(env,admin,"one",category,seats);var foreign=driver(env,admin,"two",incompatible,3);
            var profile=customer.call("POST","/customers/me",Map.of("firstName","Synthetic","lastName","I19","phoneNumber","+421900000000"),201);
            assertThat(customer.call("GET","/customers/me",null,200)).isEqualTo(profile);
            var quote=quote(customer,category);String key=UUID.randomUUID().toString();
            String quoteId=quote.get("quoteId").asString();
            var intent=customer.cardBooking(quoteId,key);String id=intent.get("bookingId").asString();
            var booking=customer.call("GET","/bookings/"+id,null,200);
            assertThat(booking.get("status").asString()).isEqualTo("SEARCHING");
            var stops=booking.get("stops");
            assertThat(stops.size()).isEqualTo(2);
            assertThat(stops.get(0).get("kind").asString()).isEqualTo("PICKUP");
            assertThat(stops.get(1).get("kind").asString()).isEqualTo("DROPOFF");
            var request=quote.get("route").get("request");
            var points=List.of(request.get("pickup"),request.get("dropoff"));
            for(int position=0;position<points.size();position++) {
                var stop=stops.get(position);var point=points.get(position);
                assertThat(stop.get("position").asInt()).isEqualTo(position);
                assertThat(stop.get("latitude").decimalValue()).isEqualByComparingTo(point.get("latitude").decimalValue());
                assertThat(stop.get("longitude").decimalValue()).isEqualByComparingTo(point.get("longitude").decimalValue());
                assertThat(stop.get("source").asString()).isEqualTo(List.of("GPS","MANUAL").get(position));
                assertThat(stop.get("verification").asString()).isEqualTo("UNVERIFIED");
            }
            assertThat(stops.get(1).get("name").asString()).isEqualTo("Synthetic dropoff");
            assertThat(booking.get("price").get("grossTotal").decimalValue()).isEqualByComparingTo(quote.get("breakdown").get("grossTotal").decimalValue());
            assertThat(env.sql.queryForObject("""
                    SELECT routing_service='GOOGLE_ROUTES' AND acquired_at<=q.created_at AND NOT jsonb_exists(route,'request')
                    FROM taxido.pricing_quote_route r JOIN taxido.pricing_quote q ON q.id=r.quote_id WHERE q.id=?
                    """,Boolean.class,UUID.fromString(quoteId))).isTrue();
            assertThat(customer.cardBooking(quoteId,key)).isEqualTo(intent);
            admin.call("GET","/admin/dispatch/queue",null,404);
            assertThat(booking.get("price").get("vehicleCategory").asString()).isEqualTo(category);
            org.assertj.core.api.Assertions.assertThatThrownBy(()->eu.taxido.backend.dispatch.application.AutomaticOfferFixture.offer(
                    env.app,UUID.fromString(id),UUID.fromString(foreign.id()))).isInstanceOf(eu.taxido.backend.drivers.application.DriverException.class)
                    .hasMessage("Driver and vehicle are not eligible for this offer.");
            var fixture=eu.taxido.backend.dispatch.application.AutomaticOfferFixture.offer(env.app,UUID.fromString(id),UUID.fromString(driver.id()));
            var offer=new tools.jackson.databind.ObjectMapper().valueToTree(fixture);
            assertThat(eu.taxido.backend.dispatch.application.AutomaticOfferFixture.offer(env.app,UUID.fromString(id),UUID.fromString(driver.id())).offerId()).isEqualTo(fixture.offerId());
            String offered="/drivers/me/offers/"+offer.get("offerId").asString();
            var shown=driver.client().call("GET",offered,null,200);
            assertThat(shown.get("actionable").asBoolean()).isTrue();
            assertThat(shown.get("vehicleCategory").asString()).isEqualTo(category);
            var accepted=driver.client().call("POST",offered+"/accept",null,200);
            assertThat(accepted.get("driverId").asString()).isEqualTo(driver.id());
            assertThat(accepted.get("vehicleId").asString()).isEqualTo(driver.vehicle());
            assertThat(customer.call("GET","/bookings/"+id+"/assignment",null,200).get("driverId").asString()).isEqualTo(driver.id());
            var active=driver.client().call("GET","/drivers/me/active-booking",null,200);
            assertThat(active.get("bookingId").asString()).isEqualTo(id);
            assertThat(active.get("stops")).isEqualTo(booking.get("stops"));
            assertThat(driver.client().call("GET","/drivers/me/active-booking/customer-contact",null,200).get("bookingId").asString()).isEqualTo(id);
            assertThat(count(env,"dispatch_capacity_reservation",id,"status='ACTIVE'")).isEqualTo(1);

            customer.call("GET","/admin/dispatch/queue",null,403);
            other.call("GET","/bookings/"+id,null,404);
            other.call("GET","/bookings/"+id+"/assignment",null,404);
            foreign.client().call("GET","/drivers/me/active-booking/customer-contact",null,404);
            // Onboarding correctly grants DRIVER while retaining the registered CUSTOMER role; ownership still fails.
            driver.client().call("GET","/bookings/"+id,null,404);
            var anonymous=env.client();anonymous.call("GET","/drivers/me/active-booking",null,401);
            assertThat(anonymous.call("POST","/drivers/me/bookings/"+id+"/arrive",null,403).get("code").asString()).isEqualTo("CSRF_INVALID");
            customer.call("POST","/drivers/me/bookings/"+id+"/arrive",null,403);
            admin.call("POST","/drivers/me/bookings/"+id+"/arrive",null,403);
            assertThat(driver.client().send("POST","/drivers/me/bookings/"+id+"/arrive",null,null,true).statusCode()).isEqualTo(403);
            assertThat(count(env,"booking_transition_audit",id,"operation='ARRIVE'")).isZero();
            // Real entitlement change during the existing driver's session, via authorized ADMIN HTTP.
            admin.call("POST","/admin/drivers/"+driver.id()+"/suspend",Map.of("reason","Synthetic I19 session boundary"),200);
            driver.client().call("GET","/drivers/me/active-booking/customer-contact",null,404);
            driver.client().call("POST","/drivers/me/bookings/"+id+"/arrive",null,409);
            assertThat(count(env,"booking_transition_audit",id,"operation='ARRIVE'")).isZero();
            admin.call("POST","/admin/drivers/"+driver.id()+"/approve",null,200);

            String lifecycle="/drivers/me/bookings/"+id;
            var arrived=driver.client().call("POST",lifecycle+"/arrive",ArrivalFixture.MANUAL,200);
            assertThat(driver.client().call("POST",lifecycle+"/arrive",ArrivalFixture.MANUAL,200)).isEqualTo(arrived);
            var started=driver.client().call("POST",lifecycle+"/start",null,200);
            assertThat(driver.client().call("POST",lifecycle+"/start",null,200)).isEqualTo(started);
            driver.client().call("POST",lifecycle+"/arrive",null,409);
            RideDriveFixture.toDestination(env.sql,UUID.fromString(id));
            var completed=driver.client().call("POST",lifecycle+"/complete",null,200);
            assertThat(driver.client().call("POST",lifecycle+"/complete",null,200)).isEqualTo(completed);
            assertThat(completed.get("completed").asBoolean()).isTrue();
            assertThat(Instant.parse(completed.get("completedAt").asString())).isAfterOrEqualTo(Instant.parse(started.get("startedAt").asString()));
            driver.client().call("GET","/drivers/me/active-booking",null,404);
            customer.call("GET","/bookings/"+id+"/assignment",null,404);
            customer.call("POST","/web/auth/logout",null,204);customer.login("i19-owner-"+env.suffix+"@example.test");
            assertThat(customer.call("GET","/bookings?scope=HISTORY&limit=20",null,200).get("items").toString()).contains(id,"COMPLETED");
            env.app.getBean(eu.taxido.backend.payments.application.GoPayLifecycle.class).runBatch();
            assertThat(customer.call("GET","/bookings/"+id+"/payment",null,200).get("status").asString()).isEqualTo("CAPTURED");
            assertThat(driver.client().call("GET","/drivers/me/bookings/history/"+id,null,200)
                    .get("payment").get("status").asString()).isEqualTo("CAPTURED");
            int calls=env.routing.calls.get();
            var detail=customer.call("GET","/bookings/"+id,null,200);
            assertThat(detail.get("routeGeometry").get("encodedPolyline")).isEqualTo(quote.get("route").get("encodedPolyline"));
            var payment=customer.call("GET","/bookings/"+id+"/payment",null,200);
            var earning=driver.client().call("GET","/drivers/me/earnings/sandbox/"+id,null,200);
            assertThat(env.sql.update("UPDATE taxido.pricing_quote_route SET route=route-'encodedPolyline' WHERE quote_id=?",UUID.fromString(quoteId))).isOne();
            assertThat(customer.call("GET","/bookings/"+id,null,200).has("routeGeometry")).isFalse();
            assertThat(env.sql.update("DELETE FROM taxido.pricing_quote_route WHERE quote_id=?",UUID.fromString(quoteId))).isOne();
            var withoutRoute=customer.call("GET","/bookings/"+id,null,200);
            assertThat(withoutRoute.get("stops")).isEqualTo(stops);
            assertThat(withoutRoute.get("price")).isEqualTo(booking.get("price"));
            assertThat(customer.cardBooking(quoteId,key).get("bookingId").asString()).isEqualTo(id);
            assertThat(customer.call("GET","/bookings/"+id+"/payment",null,200)).isEqualTo(payment);
            assertThat(driver.client().call("GET","/drivers/me/earnings/sandbox/"+id,null,200)).isEqualTo(earning);
            var driverHistory=driver.client().call("GET","/drivers/me/bookings/history/"+id,null,200);
            assertThat(driverHistory.get("payment").get("status").asString()).isEqualTo("CAPTURED");
            assertThat(driverHistory.get("ride").get("vehicleCategory").asString()).isEqualTo(category);
            assertThat(customer.call("GET","/bookings?scope=HISTORY&limit=20",null,200).get("items").get(0).get("vehicleCategory").asString()).isEqualTo(category);
            assertThat(count(env,"payment_record",id,"true")).isOne();
            assertThat(count(env,"sandbox_earning_terms",id,"policy_version=2")).isOne();
            assertThat(env.routing.calls.get()).isEqualTo(calls);
            foreign.client().call("GET","/drivers/me/bookings/history/"+id,null,404);
            completedInvariants(env,id,owner,driver);
            assertThat(env.sql.queryForList("""
                    SELECT aggregate_revision FROM taxido.realtime_event
                    WHERE account_id=? AND event_type='booking.changed' AND aggregate_id=? ORDER BY position
                    """,Long.class,owner,UUID.fromString(id))).containsExactly(1L,2L,3L,4L,5L);
            assertThat(env.sql.queryForList("""
                    SELECT aggregate_revision FROM taxido.realtime_event
                    WHERE account_id=? AND event_type='ride.changed' AND aggregate_id=? ORDER BY position
                    """,Long.class,driver.account(),UUID.fromString(id))).containsExactly(1L,2L,3L,4L);
            assertThat(env.sql.queryForList("""
                    SELECT aggregate_revision FROM taxido.realtime_event
                    WHERE account_id=? AND event_type='offer.changed' AND aggregate_id=? ORDER BY position
                    """,Long.class,driver.account(),fixture.offerId())).containsExactly(1L,2L);
            assertThat(env.sql.queryForObject("""
                    SELECT e.expires_at=o.expires_at AND o.expires_at-o.created_at=interval '15 seconds'
                    FROM taxido.realtime_event e JOIN taxido.dispatch_offer o ON o.id=e.aggregate_id
                    WHERE e.event_type='offer.changed' AND e.aggregate_revision=1 AND o.id=?
                    """,Boolean.class,fixture.offerId())).isTrue();
            assertThat(env.sql.queryForObject("""
                    SELECT count(*) FROM taxido.realtime_event
                    WHERE account_id=? AND event_type='payment.changed' AND aggregate_id=?
                    """,Integer.class,owner,UUID.fromString(id))).isPositive();
            assertThat(env.sql.queryForList("""
                    SELECT aggregate_revision FROM taxido.realtime_event
                    WHERE account_id=? AND recipient_role='DRIVER' AND event_type='payment.changed' AND aggregate_id=?
                    ORDER BY position
                    """,Long.class,driver.account(),UUID.fromString(id))).containsExactly(1L);
            assertThat(env.sql.queryForObject("""
                    SELECT (SELECT count(*) FROM taxido.realtime_event e
                        WHERE e.account_id=p.owner_account_id AND e.event_type='payment-intent.changed' AND e.aggregate_id=p.id)
                      > (SELECT count(*) FROM taxido.payment_intent_event i WHERE i.intent_id=p.id)
                    FROM taxido.payment_intent p WHERE p.owner_account_id=? AND p.booking_id=?
                    """,Boolean.class,owner,UUID.fromString(id))).isTrue();
            assertThat(env.sql.queryForObject("""
                    SELECT count(*) FROM taxido.realtime_event
                    WHERE aggregate_id=? AND account_id NOT IN (?,?)
                    """,Integer.class,UUID.fromString(id),owner,driver.account())).isZero();
            assertThat(env.routing.calls.get()).isGreaterThan(0);
            assertThat(env.sql.queryForObject("SELECT max(version::int) FROM taxido.flyway_schema_history WHERE success",Integer.class)).isEqualTo(MigrationCatalog.latestVersion());
            assertThat(env.sql.queryForObject("SELECT count(*) FROM pg_stat_activity WHERE datname=current_database() AND usename='taxido_app'",Integer.class)).isPositive();
            if(category.equals("XXL")) {
                var receipt=customer.cardBooking(quoteId,key);
                renamesStoredXx7Rows(env);
                assertThat(customer.cardBooking(quoteId,key)).isEqualTo(receipt);
                assertThat(customer.call("GET","/bookings/"+id,null,200)).isEqualTo(withoutRoute);
                assertThat(driver.client().call("GET","/drivers/me/bookings/history/"+id,null,200)).isEqualTo(driverHistory);
            }
        }
    }

    /** Turns the finished XXL ride back into genuine pre-V77 XX7 rows and runs the V77 script over them. */
    private void renamesStoredXx7Rows(FullRideTestEnvironment env) throws Exception {
        String rename=java.nio.file.Files.readString(java.nio.file.Path.of("src/main/resources/db/migration/V77__rename_xxl_vehicle_category.sql"));
        String reverse=rename.replace("XX7","{old}").replace("XXL","XX7").replace("{old}","XXL");
        String snapshotCheck="ALTER TABLE taxido.dispatch_ride_snapshot DROP CONSTRAINT dispatch_ride_snapshot_category_check";
        var before=storedRows(env);
        env.sql.execute(snapshotCheck);env.sql.execute(reverse);env.sql.execute(snapshotCheck);
        var legacy=storedRows(env);
        assertThat(legacy).allSatisfy((table,rows)->assertThat(rows).as(table).contains("XX7").doesNotContain("XXL"));
        env.sql.execute(rename);
        assertThat(storedRows(env)).isEqualTo(before);
        assertThat(env.sql.queryForObject("SELECT count(*) FROM pg_trigger WHERE tgenabled='D'",Integer.class)).isZero();
        org.assertj.core.api.Assertions.assertThatThrownBy(()->env.sql.update("UPDATE taxido.vehicle SET category='XX7'"))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    }
    private Map<String,String> storedRows(FullRideTestEnvironment env) {
        var rows=new java.util.TreeMap<String,String>();
        for(String table:List.of("vehicle","pricing_tariff_version","pricing_quote","booking","booking_creation_idempotency",
                "dispatch_offer","dispatch_ride_snapshot"))
            rows.put(table,env.sql.queryForObject("SELECT jsonb_agg(to_jsonb(t) ORDER BY to_jsonb(t)::text)::text FROM taxido."+table+" t",String.class));
        return rows;
    }

    @Test void twoEligibleDriversRaceForOneOfferAndOnlyItsOwnerCanAcceptThroughHttp() throws Exception {
        try(var env=new FullRideTestEnvironment()) {
            env.sql.update("UPDATE taxido.realtime_policy SET enabled=true");
            var admin=env.client();admin.login(env.adminEmail);var customer=env.client();
            customer.register("i19-race-"+env.suffix+"@example.test");
            customer.call("POST","/customers/me",Map.of("firstName","Synthetic","lastName","Race","phoneNumber","+421900000001"),201);
            var one=driver(env,admin,"one","ECONOMY",4);var two=driver(env,admin,"two","ECONOMY",4);
            var booking=customer.cardBooking(quote(customer,"ECONOMY").get("quoteId").asString(),UUID.randomUUID().toString());
            String id=booking.get("bookingId").asString();
            var ready=new CountDownLatch(2);var go=new CountDownLatch(1);
            try(var executor=Executors.newVirtualThreadPerTaskExecutor()) {
                var first=executor.submit(()->{ready.countDown();go.await();return tryOffer(env,id,one);});
                var second=executor.submit(()->{ready.countDown();go.await();return tryOffer(env,id,two);});
                assertThat(ready.await(10,java.util.concurrent.TimeUnit.SECONDS)).isTrue();go.countDown();
                var r1=first.get(30,java.util.concurrent.TimeUnit.SECONDS);var r2=second.get(30,java.util.concurrent.TimeUnit.SECONDS);
                assertThat(r1.isPresent()).isNotEqualTo(r2.isPresent());
                var owner=r1.isPresent()?one:two;
                var other=r1.isPresent()?two:one;
                String path="/drivers/me/offers/"+r1.or(()->r2).orElseThrow()+"/accept";
                other.client().call("POST",path,null,404);
                String winner=owner.client().call("POST",path,null,200).get("driverId").asString();
                assertThat(winner).isEqualTo(owner.id());
                assertThat(customer.call("GET","/bookings/"+id+"/assignment",null,200).get("driverId").asString()).isEqualTo(winner);
                assertThat(env.sql.queryForObject("SELECT driver_id::text FROM taxido.dispatch_capacity_reservation WHERE booking_id=? AND status='ACTIVE'",String.class,UUID.fromString(id))).isEqualTo(winner);
            }
            assertThat(count(env,"dispatch_capacity_reservation",id,"status='ACTIVE'")).isEqualTo(1);
            assertThat(count(env,"booking_transition_audit",id,"operation='ASSIGN'")).isEqualTo(1);
            assertThat(count(env,"dispatch_offer",id,"status='ACCEPTED'")).isEqualTo(1);
            assertThat(count(env,"dispatch_offer",id,"true")).isEqualTo(1);
            assertThat(env.sql.queryForList("""
                    SELECT e.aggregate_revision FROM taxido.realtime_event e JOIN taxido.dispatch_offer o ON o.id=e.aggregate_id
                    WHERE o.booking_id=? AND e.event_type='offer.changed' ORDER BY e.position
                    """,Long.class,UUID.fromString(id))).containsExactly(1L,2L);
        }
    }

    private java.util.Optional<UUID> tryOffer(FullRideTestEnvironment env,String booking,Driver driver) {
        try {
            return java.util.Optional.of(eu.taxido.backend.dispatch.application.AutomaticOfferFixture.offer(
                    env.app,UUID.fromString(booking),UUID.fromString(driver.id())).offerId());
        } catch(eu.taxido.backend.dispatch.application.DispatchException conflict) {
            assertThat(conflict.code()).isEqualTo("AUTOMATIC_OFFER_PENDING");
            return java.util.Optional.empty();
        }
    }

    static Driver driver(FullRideTestEnvironment env,FullRideTestEnvironment.Client admin,String name,String category,int seats) throws Exception {
        var client=env.client();UUID account=client.register("i19-driver-"+name+"-"+env.suffix+"@example.test");
        String id=admin.call("POST","/admin/drivers",Map.of("accountId",account),201).get("driverId").asString();
        assertThat(client.call("GET","/web/auth/me",null,200).get("roles").toString()).contains("DRIVER");
        admin.call("POST","/admin/drivers/"+id+"/approve",null,200);
        String vehicle=admin.call("POST","/admin/vehicles",Map.of("registrationNumber","I19"+name.toUpperCase(),"brand","Synthetic","model","I19","passengerCapacity",seats,"category",category),201).get("vehicleId").asString();
        admin.call("POST","/admin/vehicles/"+vehicle+"/approve",null,200);
        admin.call("POST","/admin/vehicles/"+vehicle+"/activity",Map.of("active",true),200);
        admin.call("POST","/admin/drivers/"+id+"/vehicle-assignments",Map.of("vehicleId",vehicle),201);
        client.call("PATCH","/drivers/me/presence",Map.of("online",true),200);
        return new Driver(client,id,vehicle,account);
    }
    static JsonNode quote(FullRideTestEnvironment.Client customer,String category) throws Exception {
        return customer.call("POST","/quotes",Map.of("serviceType","TAXI","vehicleCategory",category,
                "pickup",Map.of("latitude",48.123456,"longitude",17.123456),
                "dropoff",Map.of("latitude",48.423456,"longitude",17.423456),
                "labels",List.of(Map.of("source","GPS"),Map.of("source","MANUAL","name","Synthetic dropoff"))),201);
    }
    private int count(FullRideTestEnvironment env,String table,String id,String condition) {
        if(table.equals("dispatch_offer_audit")) return env.sql.queryForObject("SELECT count(*) FROM taxido.dispatch_offer_audit WHERE offer_id IN (SELECT id FROM taxido.dispatch_offer WHERE booking_id=?) AND "+condition,Integer.class,UUID.fromString(id));
        return env.sql.queryForObject("SELECT count(*) FROM taxido."+table+" WHERE booking_id=? AND "+condition,Integer.class,UUID.fromString(id));
    }
    private void completedInvariants(FullRideTestEnvironment env,String id,UUID owner,Driver driver) {
        assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.booking WHERE id=? AND owner_account_id=? AND status='COMPLETED'",Integer.class,UUID.fromString(id),owner)).isEqualTo(1);
        assertThat(count(env,"booking_creation_idempotency",id,"true")).isEqualTo(1);
        for(String operation:List.of("CREATE","ASSIGN","ARRIVE","START","COMPLETE"))
            assertThat(count(env,"booking_transition_audit",id,"operation='"+operation+"'")).as(operation).isEqualTo(1);
        assertThat(count(env,"dispatch_offer_audit",id,"actor_type='SYSTEM' AND reason_code='OFFER_CREATED' AND actor_account_id IS NULL")).isEqualTo(1);
        assertThat(count(env,"dispatch_offer_audit",id,"actor_type='DRIVER' AND reason_code='DRIVER_ACCEPTED' AND actor_driver_id='"+driver.id()+"'")).isEqualTo(1);
        assertThat(count(env,"dispatch_capacity_release_audit",id,"reason_code='RIDE_COMPLETED'")).isEqualTo(1);
        assertThat(count(env,"dispatch_capacity_reservation",id,"status='ACTIVE'")).isZero();
        assertThat(count(env,"dispatch_capacity_reservation",id,"status='RELEASED' AND driver_id='"+driver.id()+"' AND vehicle_id='"+driver.vehicle()+"'")).isEqualTo(1);
        assertThat(env.sql.queryForObject("""
                SELECT bool_and(b.created_at<=r.created_at AND r.created_at<=b.arrived_at AND b.arrived_at<=b.started_at
                    AND b.started_at<=b.completed_at AND b.completed_at=r.released_at AND r.accepted_offer_id=o.id
                    AND o.status='ACCEPTED' AND o.driver_id=r.driver_id AND o.vehicle_id=r.vehicle_id)
                FROM taxido.booking b JOIN taxido.dispatch_capacity_reservation r ON r.booking_id=b.id
                    JOIN taxido.dispatch_offer o ON o.id=r.accepted_offer_id WHERE b.id=?
                """,Boolean.class,UUID.fromString(id))).isTrue();
    }
}
