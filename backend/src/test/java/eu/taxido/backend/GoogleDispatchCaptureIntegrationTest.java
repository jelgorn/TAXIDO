package eu.taxido.backend;

import java.time.Instant;
import java.util.*;
import eu.taxido.backend.payments.application.GoPayLifecycle;
import eu.taxido.backend.payments.infrastructure.GoPayPaymentGateway;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Fresh PostgreSQL/PostGIS + actual HTTP business flows. Payment provider is explicitly controlled. */
class GoogleDispatchCaptureIntegrationTest {
    @Test void automaticGoogleOfferAndOwnedDriverCompletionCaptureExactlyOnce() throws Exception {
        try(var live=new Ad03TestEnvironment(true)) {
            var env=live.env;
            // The constructor publishes initial GPS. Respect the real GPS update rate before moving the test drivers.
            Thread.sleep(2100);live.gps(live.a,48.1486,17.1112);live.gps(live.b,48.1500,17.1140);
            var quote=live.customer.call("POST","/quotes",Map.of("serviceType","TAXI","vehicleCategory","ECONOMY",
                    "pickup",Map.of("latitude",48.1486,"longitude",17.1112),"dropoff",Map.of("latitude",48.1465,"longitude",17.1170)),201);
            assertThat(quote.at("/route/provider").asString()).startsWith("fixture_google_");
            assertThat(quote.at("/route/distanceMeters").asInt()).isEqualTo(1000);
            UUID booking=UUID.fromString(live.customer.cardBooking(quote.get("quoteId").asString(),UUID.randomUUID().toString()).get("bookingId").asString());
            await(()->live.offers(booking)==1);
            UUID offer=env.sql.queryForObject("SELECT id FROM taxido.dispatch_offer WHERE booking_id=? AND status='OFFERED'",UUID.class,booking);
            UUID driver=env.sql.queryForObject("SELECT driver_id FROM taxido.dispatch_offer WHERE id=?",UUID.class,offer);
            var selected=driver.equals(live.a.id())?live.a:live.b;var other=driver.equals(live.a.id())?live.b:live.a;
            other.client().call("POST","/drivers/me/offers/"+offer+"/accept",Map.of(),404);
            selected.client().call("POST","/drivers/me/offers/"+offer+"/accept",Map.of(),200);
            var gateway=env.app.getBean(GoPayPaymentGateway.class);clearInvocations(gateway);
            for(String action:List.of("arrive","start")) selected.client().call("POST","/drivers/me/bookings/"+booking+"/"+action,ArrivalFixture.body(action,Map.of()),200);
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
            assertThat(live.matrix.requests).hasSize(1);
            assertThat(env.sql.queryForList(
                    "SELECT reserved_units FROM taxido.google_usage_counter WHERE unit_kind='MATRIX_ELEMENT'",Long.class))
                    .containsExactly(2L,2L);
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
