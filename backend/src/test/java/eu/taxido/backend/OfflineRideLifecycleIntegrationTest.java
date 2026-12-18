package eu.taxido.backend;

import java.math.BigDecimal;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import eu.taxido.backend.payments.infrastructure.GoPayConfiguration;
import eu.taxido.backend.payments.infrastructure.GoPayPaymentGateway;
import eu.taxido.backend.payments.infrastructure.GoPayRecoveryHttpFixture;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import static eu.taxido.backend.RealtimeDeliveryIntegrationTest.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

class OfflineRideLifecycleIntegrationTest {
    private static final String DRIVER = "/realtime/driver";
    private static final String CUSTOMER = "/realtime/customer";

    @TestConfiguration(proxyBeanMethods=false)
    @Import(AutomaticDispatchAd02IntegrationTest.TimeConfiguration.class)
    static class ProviderConfiguration {
        @Bean GoPayRecoveryHttpFixture goPayHttp() throws Exception {return new GoPayRecoveryHttpFixture();}

        @Bean @Primary GoPayPaymentGateway loopbackGoPay(GoPayRecoveryHttpFixture fixture,GoPayConfiguration config,ObjectMapper mapper) {
            return fixture.gateway(config,mapper);
        }
    }

    @ParameterizedTest(name = "manual arrival: {0}")
    @ValueSource(booleans = {false, true})
    void confirmedQuoteThroughDeclineReassignmentTrackingAndVerifiedCapture(boolean manual, @TempDir Path selectors) throws Exception {
        var fixture=new AutomaticDispatchAd02IntegrationTest();
        try {
            start(fixture,selectors.resolve("native-admission.json"));
            var env=fixture.env;
            var customer=fixture.customer;
            var near=fixture.near.client();
            var far=fixture.far.client();
            var owner=UUID.fromString(customer.call("GET","/web/auth/me",null,200).path("accountId").asString());
            GoPayTestConfiguration.admit(env,List.of(owner),1000,1,1,1000,"OFFLINE_RIDE_83A");
            assertThat(env.sql.queryForList("SELECT version::int FROM taxido.flyway_schema_history WHERE success AND version IS NOT NULL ORDER BY version::int",Integer.class))
                    .containsExactlyElementsOf(java.util.stream.IntStream.rangeClosed(1,69).boxed().toList());
            var roadLatitude=new BigDecimal("48.12425");
            var pickup=point(manual ? roadLatitude.doubleValue() : 48.123456,17.123456);
            var labels=List.of(manual ? Map.of("source","PLACES") : Map.of("source","PLACES","placeId","fixture-pickup"),
                    Map.of("source","MANUAL"),Map.of("source","GPS"));
            env.routing.placeLocations=Map.of("fixture-pickup",new eu.taxido.backend.pricing.domain.RouteRequest.Point(
                    roadLatitude,new BigDecimal("17.123456")));
            var unsupported=customer.call("POST","/quotes",Map.of("serviceType","TAXI","vehicleCategory","ECONOMY",
                    "pickup",point(48.123456,17.123456),"stops",List.of(point(48.2,17.2)),"dropoff",point(48.4,17.4),
                    "labels",java.util.Collections.nCopies(3,Map.of("source","PLACES","formattedAddress","fixture"))),422);
            assertThat(unsupported.path("code").asString()).isEqualTo("ROUTE_POINT_SOURCE_UNSUPPORTED");
            assertThat(env.routing.calls.get()).isZero();
            env.routing.mode="NO_ROUTE";
            var missing=customer.call("POST","/quotes",Map.of("serviceType","TAXI","vehicleCategory","ECONOMY",
                    "pickup",pickup,"stops",List.of(point(48.2,17.2)),"dropoff",point(48.4,17.4),"labels",labels),422);
            assertThat(missing.path("code").asString()).isEqualTo("ROUTE_NOT_FOUND");
            env.routing.mode="OK";
            assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.pricing_quote",Integer.class)).isZero();
            var quote=customer.call("POST","/quotes",Map.of("serviceType","TAXI","vehicleCategory","ECONOMY",
                    "pickup",pickup,"stops",List.of(point(48.2,17.2)),"dropoff",point(48.4,17.4),
                    "labels",labels),201);
            String quoteId=quote.path("quoteId").asString();
            var origin=env.routing.requests.getLast().path("origin");
            if (manual) {
                assertThat(origin.path("placeId").isMissingNode()).isTrue();
                assertThat(origin.at("/location/latLng/latitude").decimalValue()).isEqualByComparingTo(roadLatitude);
            } else {
                assertThat(origin.path("placeId").asString()).isEqualTo("fixture-pickup");
                assertThat(quote.at("/placesPositions/0").asInt(-1)).isZero();
            }
            assertThat(quote.at("/route/request/pickup/latitude").decimalValue())
                    .isEqualByComparingTo(manual ? roadLatitude : new BigDecimal("48.123456"));
            String pickupPath=manual ? "/route/request/pickup/latitude" : "/route/operationalRequest/pickup/latitude";
            assertThat(quote.at(pickupPath).decimalValue()).isEqualByComparingTo(roadLatitude);
            assertThat(customer.call("GET","/quotes/"+quoteId,null,200).at(pickupPath)
                    .decimalValue()).isEqualByComparingTo(roadLatitude);
            assertThat(env.sql.queryForObject("SELECT confirmed_inputs::text FROM taxido.pricing_quote WHERE id=?",
                    String.class,UUID.fromString(quoteId))).doesNotContain("fixture-pickup","encodedPolyline","distanceMeters");
            assertThat(quote.at("/route/provider").asString()).startsWith("fixture_google_");
            assertThat(env.routing.masks).containsExactlyElementsOf(java.util.Collections.nCopies(2,
                    eu.taxido.backend.pricing.infrastructure.GoogleRoutesRoutingProvider.FIELD_MASK));
            assertThat(quote.at("/route/distanceMeters").asInt()).isEqualTo(2000);
            assertThat(quote.at("/route/durationSeconds").asInt()).isEqualTo(120);
            assertThat(quote.at("/breakdown/grossTotal").decimalValue()).isEqualByComparingTo("2.46");

            var provider=env.app.getBean(GoPayRecoveryHttpFixture.class);
            var intent=UUID.randomUUID();
            String intentPath="/payment-intents/"+intent;
            String idempotencyKey=UUID.randomUUID().toString();
            var intentBody=Map.of("intentId",intent,"quoteId",quoteId);
            var farCredentials=driverCredentials(env,fixture.far);
            var nearCredentials=driverCredentials(env,fixture.near);
            UUID booking;
            String customerPath,driverPath;
            String nearOffer;
            String financialSnapshot;
            try(var first=subscribe(env,DRIVER,farCredentials);var second=subscribe(env,DRIVER,nearCredentials)) {
                assertThat(customer.call("POST","/payment-intents",intentBody,200,idempotencyKey).path("intentId").asString())
                        .isEqualTo(intent.toString());
                var booked=await().atMost(Duration.ofSeconds(15)).until(()->customer.call("GET",intentPath,null,200),
                        view->view.path("status").asString().equals("BOOKING_CREATED"));
                booking=UUID.fromString(booked.path("bookingId").asString());
                customerPath="/bookings/"+booking;
                driverPath="/drivers/me/bookings/"+booking;
                assertThat(customer.call("GET",customerPath+"/payment",null,200).path("status").asString()).isEqualTo("AUTHORIZED");
                financialSnapshot=env.sql.queryForObject("SELECT quote_snapshot::text FROM taxido.booking WHERE id=?",String.class,booking);
                assertThat(env.sql.queryForObject("SELECT latitude FROM taxido.booking_stop WHERE booking_id=? AND kind='PICKUP'",
                        BigDecimal.class,booking)).isEqualByComparingTo(roadLatitude);

                String farOffer=observeOffer(first,far,booking);
                assertThat(far.call("POST","/drivers/me/offers/"+farOffer+"/decline",null,200).path("status").asString())
                        .isEqualTo("DECLINED");
                assertThat(fixture.count("dispatch_capacity_reservation",booking,"true")).isZero();
                nearOffer=observeOffer(second,near,booking);
                assertThat(near.call("POST","/drivers/me/offers/"+nearOffer+"/accept",null,200).path("status").asString())
                        .isEqualTo("ASSIGNED");
            }
            assertThat(env.sql.queryForObject("SELECT responded_at<expires_at FROM taxido.dispatch_offer WHERE id=?",Boolean.class,UUID.fromString(nearOffer))).isTrue();
            var reservation=env.sql.queryForObject("SELECT id FROM taxido.dispatch_capacity_reservation WHERE booking_id=? AND status='ACTIVE'",
                    UUID.class,booking);
            assertThat(fixture.matrix.requests).isNotEmpty().allSatisfy(request ->
                    assertThat(request.at("/destinations/0/waypoint/location/latLng/latitude").decimalValue()).isEqualByComparingTo(roadLatitude));
            assertThat(near.call("GET","/drivers/me/active-booking",null,200).at("/stops/0/latitude")
                    .decimalValue()).isEqualByComparingTo(roadLatitude);
            double latitude=manual ? 48.12535 : 48.12461;
            String grant=trackingSample(env,customer,nearCredentials,customerPath,driverPath,latitude);
            fixture.clock.now=Instant.now();
            assertThat(env.sql.queryForObject("SELECT reservation_id FROM taxido.tracking_current_location WHERE booking_id=?",UUID.class,booking))
                    .isEqualTo(reservation);
            String outcome=manual ? "OUTSIDE_ZONE" : "INSIDE_ZONE";
            String mode=manual ? "MANUAL" : "STANDARD";
            var assigned=near.call("GET","/drivers/me/active-booking",null,200);
            assertThat(assigned.path("status").asString()).isEqualTo("ASSIGNED");
            assertThat(assigned.at("/arrival/outcome").asString()).isEqualTo(outcome);
            if (manual) {
                assertThat(near.call("POST",driverPath+"/arrive",Map.of("mode","STANDARD"),409).path("code").asString())
                        .isEqualTo("ARRIVAL_OUTSIDE_ZONE");
            }
            try(var arrivals=subscribe(env,CUSTOMER,cookie(customer))) {
                assertThat(near.call("POST",driverPath+"/arrive",Map.of("mode",mode),200).path("status").asString()).isEqualTo("ARRIVED");
                assertThat(arrivals.event("booking.changed").path("aggregateId").asString()).isEqualTo(booking.toString());
                assertThat(customer.call("GET",customerPath,null,200).path("status").asString()).isEqualTo("ARRIVED");
                assertThat(customer.call("GET",customerPath+"/driver-location",null,200).path("latitude").asDouble()).isEqualTo(latitude);
            }
            assertThat(env.sql.queryForMap("""
                    SELECT arrival_mode,arrival_geography,arrival_radius_meters FROM taxido.booking_transition_audit
                    WHERE booking_id=? AND operation='ARRIVE'
                    """,booking)).containsEntry("arrival_mode",mode).containsEntry("arrival_geography",outcome)
                    .containsEntry("arrival_radius_meters",100);
            assertThat(env.sql.queryForObject("SELECT latitude FROM taxido.booking_stop WHERE booking_id=? AND kind='PICKUP'",
                    BigDecimal.class,booking)).isEqualByComparingTo(roadLatitude);
            assertThat(near.call("POST",driverPath+"/start",null,200).path("status").asString()).isEqualTo("IN_PROGRESS");

            var capture=new GoPayRecoveryHttpFixture.StatusGate(new CountDownLatch(1),new CountDownLatch(1));
            provider.captureGate=capture;
            try {
                var completed=near.call("POST",driverPath+"/complete",null,200);
                assertThat(completed.path("status").asString()).isEqualTo("COMPLETED");
                assertThat(completed.path("driverId").asString()).isEqualTo(fixture.near.id().toString());
                assertThat(completed.path("vehicleId").asString()).isEqualTo(fixture.near.vehicle().toString());
                assertThat(near.call("POST",driverPath+"/complete",null,200)).isEqualTo(completed);
                assertThat(capture.entered().await(8,TimeUnit.SECONDS)).isTrue();
                assertThat(customer.call("GET",customerPath+"/payment",null,200).path("status").asString()).isEqualTo("AUTHORIZED");
                assertThat(customer.call("GET",customerPath+"/driver-location",null,409).path("code").asString()).isEqualTo("RIDE_TRACKING_INACTIVE");
                assertThat(trackingCall(env,nearCredentials,"POST",driverPath+"/tracking-grant/confirm",Map.of("ticket",grant),409)
                        .path("code").asString()).isEqualTo("RIDE_TRACKING_INACTIVE");

                try(var customerStream=subscribe(env,CUSTOMER,cookie(customer));var driverStream=subscribe(env,DRIVER,nearCredentials)) {
                    capture.release().countDown();
                    assertThat(customerStream.event("payment.changed").path("aggregateId").asString()).isEqualTo(booking.toString());
                    assertThat(driverStream.event("payment.changed").path("aggregateId").asString()).isEqualTo(booking.toString());
                }
            } finally {
                capture.release().countDown();
            }

            assertThat(customer.call("POST","/payment-intents",intentBody,200,idempotencyKey).path("bookingId").asString())
                    .isEqualTo(booking.toString());
            assertThat(customer.call("GET",customerPath,null,200).at("/stops/0/latitude").isNull()).isTrue();
            assertReceipts(customer,near,customerPath,booking);
            far.call("GET","/drivers/me/bookings/history/"+booking,null,404);
            assertThat(env.sql.queryForObject("SELECT quote_snapshot::text FROM taxido.booking WHERE id=?",String.class,booking))
                    .isEqualTo(financialSnapshot);
            assertSettlement(fixture,booking,reservation,owner,intent,quoteId,provider);
        } finally {
            fixture.stop();
        }
    }

    private static void start(AutomaticDispatchAd02IntegrationTest fixture,Path admission) throws Exception {
        String goPay="--taxido.payments.gopay.";
        fixture.startWith(ProviderConfiguration.class,"--spring.config.additional-location=file:./config/google-routing-demo.properties",
                "--taxido.test.gopay.fixture=false",goPay+"environment=SANDBOX",goPay+"enabled=true",goPay+"checkout-enabled=true",goPay+"worker-enabled=true",
                goPay+"poll-delay=PT0.1S",goPay+"v3-preauthorization-confirmed=true",goPay+"verification-reference=OFFLINE_RIDE_83A",
                goPay+"sandbox.goid=1234567890",goPay+"sandbox.client-id=offline-fixture",goPay+"sandbox.client-secret=offline-fixture",
                goPay+"return-url=https://taxido.example/return",goPay+"notification-url=https://taxido.example/notify",
                goPay+"native-admission-file="+admission,
                "--taxido.earnings.sandbox.enabled=true","--taxido.earnings.sandbox.activation-at=2026-01-01T00:00:00Z",
                "--taxido.earnings.sandbox.policy-version=2","--taxido.earnings.sandbox.activation-reference=OFFLINE_RIDE_83A",
                "--taxido.notifications.push.enabled=false","--taxido.notifications.push.registration-enabled=false",
                "--taxido.notifications.push.driver-updates-enabled=false","--taxido.notifications.push.customer-registration-enabled=false",
                "--taxido.realtime.delivery.enabled=true","--taxido.realtime.cursor-key="+Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]),
                "--taxido.realtime.delivery.reconnect-millis=100","--spring.datasource.hikari.maximum-pool-size=10",
                "--taxido.tracking.grant.enabled=true","--taxido.dispatch.automatic.poll-delay=PT0.1S",
                "--taxido.dispatch.automatic.max-booking-attempts=2","--taxido.dispatch.automatic.max-rounds=2",
                "--taxido.dispatch.automatic.booking-elements=3","--taxido.google.usage.routes.daily-limit=2",
                "--taxido.google.usage.routes.monthly-limit=2","--taxido.google.usage.routes.daily-owned-reserve=0",
                "--taxido.google.usage.routes.monthly-owned-reserve=0","--taxido.google.usage.matrix.daily-element-limit=3",
                "--taxido.google.usage.matrix.monthly-element-limit=3");
        fixture.env.sql.update("UPDATE taxido.realtime_policy SET enabled=true");
        fixture.restore();
    }

    private static Map<String,Double> point(double latitude,double longitude) {return Map.of("latitude",latitude,"longitude",longitude);}

    private static String driverCredentials(FullRideTestEnvironment env,AutomaticDispatchAd02IntegrationTest.Driver driver) throws Exception {
        return bearer(AndroidAuthenticationHttpIntegrationTest.login(env,driver.email()).path("accessToken").asString());
    }

    private static Stream subscribe(FullRideTestEnvironment env,String channel,String credentials) throws Exception {
        return stream(env,channel,credentials,snapshot(env,channel,credentials).path("watermark").asString());
    }

    private static String observeOffer(Stream events,FullRideTestEnvironment.Client driver,UUID booking) throws Exception {
        String offerId=events.event("offer.changed").path("aggregateId").asString();
        var offer=driver.call("GET","/drivers/me/offers/"+offerId,null,200);
        assertThat(offer.path("bookingId").asString()).isEqualTo(booking.toString());
        assertThat(offer.path("actionable").asBoolean()).isTrue();
        assertThat(Duration.between(Instant.parse(offer.path("createdAt").asString()),Instant.parse(offer.path("expiresAt").asString())))
                .isEqualTo(Duration.ofSeconds(15));
        return offerId;
    }

    private static String trackingSample(FullRideTestEnvironment env,FullRideTestEnvironment.Client customer,String credentials,
                                         String customerPath,String driverPath,double latitude) throws Exception {
        String grantPath=driverPath+"/tracking-grant";
        String revoked=trackingCall(env,credentials,"POST",grantPath,Map.of("attemptId",UUID.randomUUID()),200).path("ticket").asString();
        trackingCall(env,credentials,"POST",grantPath+"/confirm",Map.of("ticket",revoked),200);
        trackingCall(env,credentials,"POST",grantPath+"/revoke",Map.of("ticket",revoked),204);
        customer.call("GET",customerPath+"/driver-location",null,204);
        String active=trackingCall(env,credentials,"POST",grantPath,Map.of("attemptId",UUID.randomUUID()),200).path("ticket").asString();
        trackingCall(env,credentials,"POST",grantPath+"/confirm",Map.of("ticket",active),200);
        trackingCall(env,credentials,"PUT",driverPath+"/location",Map.of("trackingGrant",active,"observedAt",Instant.now(),
                "latitude",latitude,"longitude",17.123456,"accuracyMeters",5),200);
        assertThat(customer.call("GET",customerPath+"/driver-location",null,200).path("latitude").asDouble()).isEqualTo(latitude);
        return active;
    }

    private static JsonNode trackingCall(FullRideTestEnvironment env,String credentials,String method,String path,Object payload,int expected) throws Exception {
        var response=env.http.send(request(env,path,credentials).header("Content-Type","application/json")
                .method(method,HttpRequest.BodyPublishers.ofString(env.mapper.writeValueAsString(payload))).build(),HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("%s %s",method,path).isEqualTo(expected);
        return expected==204?null:env.mapper.readTree(response.body());
    }

    private static void assertReceipts(FullRideTestEnvironment.Client customer,FullRideTestEnvironment.Client driver,String path,UUID booking) throws Exception {
        var receipt=customer.call("GET",path+"/payment",null,200);
        assertThat(receipt.path("status").asString()).isEqualTo("CAPTURED");
        assertThat(receipt.path("amount").decimalValue()).isEqualByComparingTo("2.46");
        assertThat(receipt.path("currency").asString()).isEqualTo("EUR");
        var detail=customer.call("GET",path,null,200);
        assertThat(detail.path("status").asString()).isEqualTo("COMPLETED");
        assertThat(detail.path("payment")).isEqualTo(receipt);
        assertThat(customer.call("GET","/bookings?scope=HISTORY",null,200).at("/items/0/bookingId").asString()).isEqualTo(booking.toString());
        assertThat(driver.call("GET","/drivers/me/bookings/history",null,200).at("/items/0/bookingId").asString()).isEqualTo(booking.toString());
        assertThat(driver.call("GET","/drivers/me/bookings/history/"+booking,null,200).at("/payment/status").asString()).isEqualTo("CAPTURED");
        var earning=driver.call("GET","/drivers/me/earnings/sandbox/"+booking,null,200);
        assertThat(earning.path("status").asString()).isEqualTo("CONFIRMED");
        assertThat(earning.path("paymentStatus").asString()).isEqualTo("CAPTURED");
        assertThat(earning.path("currency").asString()).isEqualTo("EUR");
        assertThat(earning.path("environment").asString()).isEqualTo("SANDBOX");
        assertThat(earning.path("policyVersion").asInt()).isEqualTo(2);
        assertThat(earning.path("grossAmount").decimalValue()).isEqualByComparingTo("2.46");
        assertThat(earning.path("platformCommission").decimalValue()).isEqualByComparingTo("0.12");
        assertThat(earning.path("driverEarning").decimalValue()).isEqualByComparingTo("2.34");
    }

    private static void assertSettlement(AutomaticDispatchAd02IntegrationTest fixture,UUID booking,UUID reservation,UUID owner,UUID intent,
                                         String quote,GoPayRecoveryHttpFixture provider) {
        var sql=fixture.env.sql;
        assertThat(sql.queryForList("""
                SELECT o.status || ':' || o.driver_id || ':' || o.vehicle_id FROM taxido.dispatch_offer o
                JOIN taxido.dispatch_offer_audit a ON a.offer_id=o.id AND a.actor_type='SYSTEM' AND a.reason_code='OFFER_CREATED'
                WHERE o.booking_id=? AND o.automatic ORDER BY o.created_at
                """,String.class,booking)).containsExactly("DECLINED:"+fixture.far.id()+":"+fixture.far.vehicle(),
                "ACCEPTED:"+fixture.near.id()+":"+fixture.near.vehicle());
        assertThat(sql.queryForList("""
                SELECT id FROM taxido.dispatch_capacity_reservation WHERE booking_id=? AND status='RELEASED' AND driver_id=? AND vehicle_id=?
                """,UUID.class,booking,fixture.near.id(),fixture.near.vehicle())).containsExactly(reservation);
        assertThat(fixture.count("dispatch_capacity_reservation",booking,"true")).isOne();
        assertThat(fixture.count("tracking_current_location",booking,"true")).isZero();
        assertThat(sql.queryForList("SELECT kind || ':' || source FROM taxido.booking_stop WHERE booking_id=? ORDER BY position",String.class,booking))
                .containsExactly("PICKUP:PLACES","VIA:MANUAL","DROPOFF:GPS");
        assertThat(sql.queryForObject("SELECT count(*) FROM taxido.booking_stop WHERE booking_id=? AND source='PLACES' AND latitude IS NULL AND longitude IS NULL AND place_id IS NULL",
                Integer.class,booking)).isOne();
        assertThat(sql.queryForObject("""
                SELECT b.gross_total FROM taxido.booking b JOIN taxido.payment_record p ON p.booking_id=b.id AND p.intent_id=b.payment_intent_id
                JOIN taxido.gopay_payment g ON g.intent_id=p.intent_id AND g.owner_account_id=b.owner_account_id AND g.quote_id=b.quote_id
                JOIN taxido.gopay_observation e ON e.id=g.last_observation_id AND e.provider_state='PAID'
                    AND e.provider_payment_id=g.provider_payment_id
                JOIN taxido.payment_event capture ON capture.payment_id=p.id AND capture.revision=p.revision
                    AND capture.adapter_reference=e.operation_id
                WHERE b.id=? AND b.owner_account_id=? AND b.payment_intent_id=? AND b.quote_id=? AND g.provider_payment_id=?
                  AND b.status='COMPLETED' AND b.quote_snapshot_schema_version=2 AND p.status='CAPTURED' AND g.provider_state='PAID'
                  AND g.captured_at IS NOT NULL AND p.currency=b.currency AND b.currency=g.currency AND b.currency='EUR'
                  AND b.gross_total*100=g.amount_cents AND b.gross_total=p.amount AND NOT jsonb_exists(b.quote_snapshot,'route')
                """,BigDecimal.class,booking,owner,intent,UUID.fromString(quote),provider.paymentId())).isEqualByComparingTo("2.46");
        assertThat(sql.queryForList("""
                SELECT e.operation || ':' || e.status || ':' || e.source || ':' || e.adapter_reference
                FROM taxido.payment_record p JOIN taxido.payment_event e ON e.payment_id=p.id
                WHERE p.booking_id=? AND e.operation IN ('CAPTURE','VOID','REFUND')
                """,String.class,booking)).containsExactly("CAPTURE:CAPTURED:GOPAY:"+sql.queryForObject(
                "SELECT id FROM taxido.gopay_operation WHERE intent_id=? AND kind='CAPTURE' AND state='FINISHED'",UUID.class,intent));
        assertThat(sql.queryForList("""
                SELECT s.driver_id FROM taxido.sandbox_driver_earning s JOIN taxido.sandbox_earning_terms t ON t.booking_id=s.booking_id
                JOIN taxido.payment_record p ON p.id=t.payment_id AND p.booking_id=s.booking_id AND p.intent_id=?
                WHERE s.booking_id=? AND s.reservation_id=?
                """,UUID.class,intent,booking,reservation))
                .containsExactly(fixture.near.id());
        assertThat(fixture.count("driver_earning",booking,"true")).isZero();
        assertThat(fixture.env.routing.calls.get()).isEqualTo(2);
        assertThat(fixture.matrix.requestLines).containsExactly("POST HTTP/1.1","POST HTTP/1.1");
        assertThat(fixture.matrix.requests.stream().map(request->request.path("origins").size())).containsExactly(2,1);
        String originLatitude="/origins/0/waypoint/location/latLng/latitude";
        assertThat(fixture.matrix.requests.getFirst().at(originLatitude).decimalValue()).isEqualByComparingTo("48.1235");
        assertThat(fixture.matrix.requests.getFirst().at("/origins/1/waypoint/location/latLng/latitude").decimalValue()).isEqualByComparingTo("48.13");
        assertThat(fixture.matrix.requests.getLast().at(originLatitude).decimalValue()).isEqualByComparingTo("48.1235");
        assertThat(sql.queryForList("SELECT reserved_units FROM taxido.google_usage_counter ORDER BY unit_kind,period_kind",Long.class))
                .containsExactly(3L,3L,2L,2L);
        assertThat(provider.mutations()).isEqualTo(2);
        assertThat(provider.count("CREATE")).isOne();
        assertThat(provider.count("CAPTURE")).isOne();
        assertThat(provider.count("STATUS")).isEqualTo(3);
    }
}
