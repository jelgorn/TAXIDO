package eu.taxido.backend;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import eu.taxido.backend.dispatch.application.AutomaticDispatchEvaluation;
import eu.taxido.backend.payments.application.GoPayLifecycle;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

class GoogleRoutingDemoIntegrationTest {
    @Test void sharedPresetRoutesConfirmedStopsThroughV63AndScheduledMatrixDispatch() throws Exception {
        var fixture=new AutomaticDispatchAd02IntegrationTest();
        try {
            fixture.startWith("--spring.config.additional-location=file:./config/google-routing-demo.properties",
                    "--taxido.google.usage.routes.daily-limit=3","--taxido.google.usage.routes.monthly-limit=3",
                    "--taxido.google.usage.routes.daily-owned-reserve=0","--taxido.google.usage.routes.monthly-owned-reserve=0",
                    "--taxido.google.usage.matrix.daily-element-limit=2","--taxido.google.usage.matrix.monthly-element-limit=2");
            fixture.restore();
            var env=fixture.env;
            var customer=fixture.customer;
            var driver=fixture.far.client();
            var pickup=Map.of("latitude",48.123456,"longitude",17.123456);
            var via=Map.of("latitude",48.2,"longitude",17.2);
            var dropoff=Map.of("latitude",48.4,"longitude",17.4);
            var estimateRequest=HttpRequest.newBuilder(URI.create(env.origin+"/api/v1/public/ride-options"))
                    .timeout(Duration.ofSeconds(10)).header("Content-Type","application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(env.mapper.writeValueAsString(Map.of("pickup",pickup,"stops",List.of(via),"dropoff",dropoff))))
                    .build();
            var estimate=env.http.send(estimateRequest,HttpResponse.BodyHandlers.ofString());
            assertThat(estimate.statusCode()).isEqualTo(200);
            assertThat(env.mapper.readTree(estimate.body()).path("categories")).hasSize(4);
            assertThat(env.routing.calls.get()).isOne();
            assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.pricing_quote",Integer.class)).isZero();

            var quoteBody=Map.of("serviceType","TAXI","vehicleCategory","ECONOMY","pickup",pickup,"dropoff",dropoff,
                    "stops",List.of(via),"labels",List.of(Map.of("source","MAP"),Map.of("source","MANUAL"),Map.of("source","GPS")));
            var quote=customer.call("POST","/quotes",quoteBody,201);
            assertThat(quote.at("/route/provider").asString()).startsWith("fixture_google_");
            assertThat(quote.at("/route/encodedPolyline").asString()).isNotBlank();
            assertThat(quote.at("/route/distanceMeters").asInt()).isEqualTo(2000);
            assertThat(quote.at("/route/durationSeconds").asInt()).isEqualTo(120);
            var quoteId=UUID.fromString(quote.path("quoteId").asString());
            assertThat(env.sql.queryForObject("""
                    SELECT confirmed_inputs #>> '{labels,1,source}' FROM taxido.pricing_quote WHERE id=?
                    """,String.class,quoteId)).isEqualTo("MANUAL");
            assertThat(env.sql.queryForMap("""
                    SELECT routing_service, acquired_at IS NOT NULL AS stamped, jsonb_exists(route,'request') AS contains_inputs
                    FROM taxido.pricing_quote_route WHERE quote_id=?
                    """,quoteId)).containsEntry("routing_service","GOOGLE_ROUTES")
                    .containsEntry("stamped",true).containsEntry("contains_inputs",false);

            var badLabels=new java.util.HashMap<String,Object>(quoteBody);
            badLabels.put("labels",List.of(Map.of("source","MAP","placeId","fixture-place"),Map.of("source","MAP"),Map.of("source","MAP")));
            assertThat(customer.call("POST","/quotes",badLabels,422).path("code").asString()).isEqualTo("ROUTE_POINT_SOURCE_UNSUPPORTED");
            assertThat(env.routing.calls.get()).isEqualTo(2);

            var booking=UUID.fromString(customer.cardBooking(quoteId.toString(),UUID.randomUUID().toString()).path("bookingId").asString());
            assertThat(env.sql.queryForObject("SELECT quote_snapshot_schema_version FROM taxido.booking WHERE id=?",Integer.class,booking)).isEqualTo(2);
            assertThat(env.sql.queryForList("""
                    SELECT kind || ':' || source FROM taxido.booking_stop WHERE booking_id=? ORDER BY position
                    """,String.class,booking)).containsExactly("PICKUP:MAP","VIA:MANUAL","DROPOFF:GPS");
            // Exercise the retention trigger with a Places-origin stop in the controlled lifecycle.
            assertThat(env.sql.update("UPDATE taxido.booking_stop SET source='PLACES' WHERE booking_id=? AND position=0",booking)).isOne();

            var offer=await().atMost(Duration.ofSeconds(15)).until(() -> {
                for(var candidate:driver.call("GET","/drivers/me/offers",null,200).path("items")) {
                    if(booking.toString().equals(candidate.path("bookingId").asString()) && candidate.path("actionable").asBoolean()) return candidate;
                }
                return null;
            },java.util.Objects::nonNull);
            var offerId=UUID.fromString(offer.path("offerId").asString());
            assertThat(Duration.between(Instant.parse(offer.path("createdAt").asString()),Instant.parse(offer.path("expiresAt").asString())))
                    .isEqualTo(Duration.ofSeconds(15));
            assertThat(env.sql.queryForList("""
                    SELECT actor_type FROM taxido.dispatch_offer_audit WHERE offer_id=? AND reason_code='OFFER_CREATED'
                    """,String.class,offerId)).containsExactly("SYSTEM");
            assertThat(driver.call("POST","/drivers/me/offers/"+offerId+"/accept",null,200).path("status").asString()).isEqualTo("ASSIGNED");
            var stops=driver.call("GET","/drivers/me/active-booking",null,200).path("stops");
            var latitudes=new ArrayList<String>();
            stops.forEach(stop->latitudes.add(stop.path("latitude").decimalValue().stripTrailingZeros().toPlainString()));
            assertThat(latitudes).containsExactly("48.123456","48.2","48.4");
            fixture.complete(fixture.far,booking);
            assertThat(env.sql.queryForList("SELECT latitude FROM taxido.booking_stop WHERE booking_id=? ORDER BY position",
                    java.math.BigDecimal.class,booking)).containsExactly(null,new java.math.BigDecimal("48.2000000"),new java.math.BigDecimal("48.4000000"));
            var worker=env.app.getBean(GoPayLifecycle.class);
            worker.runBatch();
            worker.runBatch();
            assertThat(customer.call("GET","/bookings/"+booking+"/payment",null,200).path("status").asString()).isEqualTo("CAPTURED");
            driver.call("GET","/drivers/me/bookings/history/"+booking,null,200);
            customer.call("GET","/bookings/"+booking,null,200);
            assertThat(env.routing.calls.get()).isEqualTo(2);
            assertThat(fixture.matrix.requestLines).containsExactly("POST HTTP/1.1");
            var request=fixture.matrix.requests.getFirst();
            assertThat(request.path("origins")).hasSize(2);
            assertThat(request.path("destinations")).hasSize(1);
            assertThat(request.at("/destinations/0/waypoint/location/latLng/latitude").decimalValue()).isEqualByComparingTo("48.123456");

            var next=fixture.booking();
            var rejected=env.app.getBean(MeterRegistry.class).counter("taxido.google.usage.rejected","unit","MATRIX_ELEMENT","reason","usage_limit");
            await().atMost(Duration.ofSeconds(15)).untilAsserted(()->assertThat(rejected.count()).isEqualTo(1));
            assertThat(fixture.count("dispatch_offer",next,"true")).isZero();
            assertThat(fixture.matrix.calls.get()).isOne();
            assertThat(customer.call("POST","/quotes",quoteBody,429).path("code").asString()).isEqualTo("ROUTING_RATE_LIMITED");
            assertThat(env.routing.calls.get()).isEqualTo(3);
            assertThat(env.sql.queryForList("""
                    SELECT reserved_units FROM taxido.google_usage_counter ORDER BY unit_kind,period_kind
                    """,Long.class)).containsExactly(2L,2L,3L,3L);
        } finally {
            fixture.stop();
        }
    }

    @ParameterizedTest @ValueSource(strings={"DISCONNECT","TIMEOUT","HTTP503"})
    void matrixPostsEachObserveTheirCommittedReservation(String failure) throws Exception {
        var fixture=new AutomaticDispatchAd02IntegrationTest();
        try {
            fixture.startWith("--taxido.dispatch.automatic.response-timeout=PT1S",
                    "--taxido.google.usage.matrix.daily-element-limit=4","--taxido.google.usage.matrix.monthly-element-limit=4");
            fixture.restore();
            var observed=new CopyOnWriteArrayList<List<Long>>();
            fixture.matrix.beforeResponse=()->observed.add(matrixUnits(fixture));
            fixture.matrix.disconnect=failure.equals("DISCONNECT");
            if(failure.equals("TIMEOUT")) fixture.matrix.delayMillis=3000;
            if(failure.equals("HTTP503")) fixture.matrix.status=503;
            var booking=fixture.booking();
            assertThat(fixture.evaluateClaimed(booking).status()).isEqualTo(AutomaticDispatchEvaluation.Status.ETA_PROVIDER_UNAVAILABLE);
            assertThat(fixture.matrix.requestLines).containsExactly("POST HTTP/1.1","POST HTTP/1.1");
            assertThat(fixture.matrix.upgrades.get()).isZero();
            assertThat(observed).containsExactly(List.of(2L,2L),List.of(4L,4L));
            assertThat(matrixUnits(fixture)).containsExactly(4L,4L);
            assertThat(fixture.count("dispatch_offer",booking,"true")).isZero();
        } finally {
            fixture.stop();
        }
    }

    private List<Long> matrixUnits(AutomaticDispatchAd02IntegrationTest fixture) {
        return fixture.env.sql.queryForList("""
                SELECT reserved_units FROM taxido.google_usage_counter WHERE unit_kind='MATRIX_ELEMENT' ORDER BY period_kind
                """,Long.class);
    }
}
