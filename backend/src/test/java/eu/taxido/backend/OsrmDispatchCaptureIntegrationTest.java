package eu.taxido.backend;

import java.time.Instant;
import java.util.*;
import eu.taxido.backend.payments.application.GoPayLifecycle;
import eu.taxido.backend.payments.infrastructure.GoPayPaymentGateway;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Fresh PostgreSQL/PostGIS + actual HTTP business flows. Payment provider is explicitly controlled. */
class OsrmDispatchCaptureIntegrationTest {
    @Test void automaticOsrmOfferAndOwnedDriverCompletionCaptureExactlyOnce(@org.junit.jupiter.api.io.TempDir java.nio.file.Path directory) throws Exception {
        String real=System.getProperty("taxido.test.osrm.origin");
        var coverage=directory.resolve("coverage.json");
        java.nio.file.Files.writeString(coverage,"""
                {"approvalReference":"ISOLATED_TEST_ONLY","cells":[{"regionCode":"TEST","municipalityCode":"TEST_CITY",
                "minLatitude":48.145,"maxLatitude":48.153,"minLongitude":17.108,"maxLongitude":17.120}]}
                """);
        var fare=real==null?List.<String>of():List.of("--taxido.pricing.routing.provider=OSRM","--taxido.pricing.osrm.enabled=true",
                "--taxido.pricing.osrm.base-url="+real,"--taxido.pricing.osrm.allowed-addresses=127.0.0.1",
                "--taxido.pricing.osrm.allow-loopback=true","--taxido.pricing.osrm.coverage-file="+coverage);
        try(var table=new OsrmTableHttpStub();var live=new Ad03TestEnvironment(true,java.util.stream.Stream.concat(java.util.stream.Stream.of(
                "--taxido.dispatch.automatic.provider=OSRM","--taxido.dispatch.automatic.osrm.base-url="+System.getProperty("taxido.test.osrm.origin",table.origin()),
                "--taxido.dispatch.automatic.osrm.allowed-addresses=127.0.0.1","--taxido.dispatch.automatic.osrm.allow-loopback=true"),fare.stream()).toArray(String[]::new))) {
            var env=live.env;
            // The constructor publishes initial GPS. Respect the real GPS update rate before moving the test drivers.
            Thread.sleep(2100);live.gps(live.a,48.1486,17.1112);live.gps(live.b,48.1500,17.1140);
            var quote=live.customer.call("POST","/quotes",Map.of("serviceType","TAXI","vehicleCategory","ECONOMY",
                    "pickup",Map.of("latitude",48.1486,"longitude",17.1112),"dropoff",Map.of("latitude",48.1465,"longitude",17.1170)),201);
            if(real!=null) {assertThat(quote.get("route").get("provider").asString()).startsWith("osrm_");assertThat(quote.get("route").get("distanceMeters").asDouble()).isEqualTo(1376.2);}
            UUID booking=UUID.fromString(live.customer.cardBooking(quote.get("quoteId").asString(),UUID.randomUUID().toString()).get("bookingId").asString());
            await(()->live.offers(booking)==1);
            UUID offer=env.sql.queryForObject("SELECT id FROM taxido.dispatch_offer WHERE booking_id=? AND status='OFFERED'",UUID.class,booking);
            UUID driver=env.sql.queryForObject("SELECT driver_id FROM taxido.dispatch_offer WHERE id=?",UUID.class,offer);
            var selected=driver.equals(live.a.id())?live.a:live.b;var other=driver.equals(live.a.id())?live.b:live.a;
            other.client().call("POST","/drivers/me/offers/"+offer+"/accept",Map.of(),404);
            selected.client().call("POST","/drivers/me/offers/"+offer+"/accept",Map.of(),200);
            var gateway=env.app.getBean(GoPayPaymentGateway.class);clearInvocations(gateway);
            for(String action:List.of("arrive","start")) selected.client().call("POST","/drivers/me/bookings/"+booking+"/"+action,Map.of(),200);
            assertThat(count(env,booking,"CAPTURE")).isZero();
            var complete=selected.client().call("POST","/drivers/me/bookings/"+booking+"/complete",Map.of(),200);
            assertThat(complete.get("status").asString()).isEqualTo("COMPLETED");
            assertThat(count(env,booking,"CAPTURE")).isEqualTo(1);
            selected.client().call("POST","/drivers/me/bookings/"+booking+"/complete",Map.of(),200);
            var worker=env.app.getBean(GoPayLifecycle.class);worker.runBatch();worker.runBatch();
            var receipt=live.customer.call("GET","/bookings/"+booking+"/payment",null,200);
            assertThat(receipt.get("status").asString()).isEqualTo("CAPTURED");assertThat(receipt.get("settledAt").isNull()).isFalse();
            assertThat(env.sql.queryForObject("SELECT provider_state FROM taxido.gopay_payment WHERE intent_id=(SELECT intent_id FROM taxido.payment_record WHERE booking_id=?)",String.class,booking)).isEqualTo("PAID");
            assertThat(count(env,booking,"CAPTURE")).isEqualTo(1);assertThat(count(env,booking,"VOID")).isZero();assertThat(count(env,booking,"REFUND")).isZero();
            assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.payment_record WHERE booking_id=?",Integer.class,booking)).isEqualTo(1);
            assertThat(env.sql.queryForObject("SELECT count(*) FROM taxido.dispatch_capacity_reservation WHERE booking_id=? AND status='ACTIVE'",Integer.class,booking)).isZero();
            verify(gateway,times(1)).capture(anyString());verify(gateway,never()).voidAuthorization(anyString());verify(gateway,never()).refund(anyString(),anyLong());
            assertThat(live.matrix.requests).isEmpty(); // Google Matrix is never called by OSRM dispatch.
            assertThat(live.env.sql.queryForObject(
                    "SELECT count(*) FROM taxido.google_usage_counter WHERE unit_kind='MATRIX_ELEMENT'",Long.class)).isZero();
            if(System.getProperty("taxido.test.osrm.origin")==null) assertThat(table.requests).isNotEmpty();
        }
    }
    int count(FullRideTestEnvironment env,UUID booking,String kind) {
        return env.sql.queryForObject("SELECT count(*) FROM taxido.gopay_operation WHERE intent_id=(SELECT intent_id FROM taxido.payment_record WHERE booking_id=?) AND kind=?",Integer.class,booking,kind);
    }
    void await(java.util.function.BooleanSupplier condition) throws Exception {
        Instant deadline=Instant.now().plusSeconds(15);
        while(Instant.now().isBefore(deadline)) {if(condition.getAsBoolean())return;Thread.sleep(100);}
        throw new AssertionError("Automatic offer was not created within the bounded deadline");
    }
}
