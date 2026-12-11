package eu.taxido.backend;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import eu.taxido.backend.dispatch.infrastructure.GoogleRouteMatrixEtaProvider;
import eu.taxido.backend.payments.application.GoPayLifecycle;
import eu.taxido.backend.payments.infrastructure.GoPayPaymentGateway;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

class GoogleMatrixDemoIntegrationTest {
    @Test void scheduledMatrixOfferCompletesTheCardRideAndCapturesExactlyOnce() throws Exception {
        var fixture = new AutomaticDispatchAd02IntegrationTest();
        try {
            start(fixture);
            fixture.bridgePositions();
            var env = fixture.env;
            var sql = env.sql;
            var worker = env.app.getBean(GoPayLifecycle.class);
            var customer = fixture.customer;
            var driver = fixture.far.client();
            var quote = customer.call("POST", "/quotes", Map.of(
                    "serviceType", "TAXI", "vehicleCategory", "ECONOMY",
                    "pickup", Map.of("latitude", 48.1397, "longitude", 17.1049),
                    "dropoff", Map.of("latitude", 48.1460, "longitude", 17.1120)), 201);
            var intentId = UUID.randomUUID();
            var key = UUID.randomUUID().toString();
            var request = Map.of("intentId", intentId, "quoteId", quote.get("quoteId").asString());
            customer.call("POST", "/payment-intents", request, 200, key);
            worker.runBatch();
            worker.runBatch();
            var intent = customer.call("GET", "/payment-intents/" + intentId, null, 200);
            assertThat(intent.path("status").asString()).isEqualTo("BOOKING_CREATED");
            var booking = UUID.fromString(intent.path("bookingId").asString());
            var bookingPath = "/bookings/" + booking;
            assertThat(customer.call("GET", bookingPath, null, 200).path("status").asString()).isEqualTo("SEARCHING");
            assertThat(customer.call("GET", bookingPath + "/payment", null, 200).path("status").asString()).isEqualTo("AUTHORIZED");
            assertThat(sql.queryForObject("SELECT quote_snapshot_schema_version FROM taxido.booking WHERE id=?", Integer.class, booking))
                    .isEqualTo(2);

            var offer = await().atMost(Duration.ofSeconds(15)).until(() -> {
                for (JsonNode candidate : driver.call("GET", "/drivers/me/offers", null, 200).path("items")) {
                    if (booking.toString().equals(candidate.path("bookingId").asString()) && candidate.path("actionable").asBoolean()) {
                        return candidate;
                    }
                }
                return null;
            }, Objects::nonNull);
            var offerId = UUID.fromString(offer.path("offerId").asString());
            var accepted = driver.call("POST", "/drivers/me/offers/" + offerId + "/accept", Map.of(), 200);
            var confirmed = Instant.parse(accepted.path("confirmedAt").asString());
            var expires = Instant.parse(offer.path("expiresAt").asString());
            assertThat(Duration.between(Instant.parse(offer.path("createdAt").asString()), expires)).isEqualTo(Duration.ofSeconds(15));
            assertThat(confirmed).isBefore(expires);
            assertThat(accepted.path("bookingId").asString()).isEqualTo(booking.toString());
            assertThat(accepted.path("status").asString()).isEqualTo("ASSIGNED");
            assertThat(customer.call("GET", bookingPath, null, 200).path("status").asString()).isEqualTo("ASSIGNED");
            assertThat(sql.queryForObject("""
                    SELECT count(*) FROM taxido.dispatch_offer_audit
                    WHERE offer_id=? AND actor_type='SYSTEM' AND reason_code='OFFER_CREATED'
                    """, Integer.class, offerId)).isOne();

            fixture.clock.now = confirmed;
            var driverBookingPath = "/drivers/me" + bookingPath;
            assertThat(driver.call("POST", driverBookingPath + "/arrive", Map.of(), 200).path("status").asString()).isEqualTo("ARRIVED");
            assertThat(driver.call("POST", driverBookingPath + "/start", Map.of(), 200).path("status").asString()).isEqualTo("IN_PROGRESS");
            assertThat(sql.queryForList("SELECT state FROM taxido.gopay_operation WHERE intent_id=? AND kind='CAPTURE'",
                    String.class, intentId)).isEmpty();
            assertThat(driver.call("POST", driverBookingPath + "/complete", Map.of(), 200).path("status").asString()).isEqualTo("COMPLETED");
            driver.call("POST", driverBookingPath + "/complete", Map.of(), 200);
            worker.runBatch();
            worker.runBatch();
            assertThat(customer.call("POST", "/payment-intents", request, 200, key).path("bookingId").asString()).isEqualTo(booking.toString());
            worker.runBatch();

            var payment = customer.call("GET", bookingPath + "/payment", null, 200);
            var gross = quote.path("breakdown").path("grossTotal").decimalValue();
            assertThat(payment.path("status").asString()).isEqualTo("CAPTURED");
            assertThat(payment.path("amount").decimalValue()).isEqualByComparingTo(gross);
            assertThat(sql.queryForObject("SELECT provider_state FROM taxido.gopay_payment WHERE intent_id=?",
                    String.class, intentId)).isEqualTo("PAID");
            assertThat(sql.queryForList("SELECT state FROM taxido.gopay_operation WHERE intent_id=? AND kind='CAPTURE'",
                    String.class, intentId)).containsExactly("FINISHED");
            verify(env.app.getBean(GoPayPaymentGateway.class), times(1)).capture(anyString());
            assertThat(sql.queryForObject("SELECT count(*) FROM taxido.payment_intent", Integer.class)).isOne();
            assertThat(sql.queryForObject("SELECT count(*) FROM taxido.booking", Integer.class)).isOne();
            assertThat(fixture.count("payment_record", booking, "true")).isOne();
            assertThat(fixture.count("dispatch_capacity_reservation", booking, "status='ACTIVE'")).isZero();
            assertThat(sql.queryForList("SELECT driver_id FROM taxido.sandbox_driver_earning WHERE booking_id=?",
                    UUID.class, booking)).containsExactly(fixture.far.id());
            var earning = driver.call("GET", "/drivers/me/earnings/sandbox/" + booking, null, 200);
            var commission = gross.multiply(new BigDecimal("0.05")).setScale(2, RoundingMode.HALF_UP);
            assertThat(earning.path("status").asString()).isEqualTo("CONFIRMED");
            assertThat(earning.path("policyVersion").asInt()).isEqualTo(2);
            assertThat(earning.path("grossAmount").decimalValue()).isEqualByComparingTo(gross);
            assertThat(earning.path("platformCommission").decimalValue()).isEqualByComparingTo(commission);
            assertThat(earning.path("driverEarning").decimalValue()).isEqualByComparingTo(gross.subtract(commission));
            assertThat(sql.queryForObject("""
                    SELECT count(*) FROM taxido.gopay_operation
                    WHERE state IN ('READY','IN_FLIGHT','UNKNOWN','REVIEW')
                    """, Integer.class)).isZero();
            assertMatrixBudget(fixture);
        } finally {
            fixture.stop();
        }
    }

    @Test void expiredMatrixOfferCannotSendAgainAndFurtherSpendIsRejected() throws Exception {
        var fixture = new AutomaticDispatchAd02IntegrationTest();
        try {
            start(fixture);
            var sql = fixture.env.sql;
            var metrics = fixture.env.app.getBean(MeterRegistry.class);
            assertThat(sql.queryForObject("SELECT max(version::int) FROM taxido.flyway_schema_history WHERE success",
                    Integer.class)).isEqualTo(62);

            fixture.far.client().call("PATCH", "/drivers/me/presence", Map.of("online", false), 200);
            UUID shortBatch = fixture.booking(48.1397, 17.1049, 48.1460, 17.1120);
            var shortBatches = metrics.counter("taxido.dispatch.evaluations", "outcome", "NO_MATCHABLE_DRIVERS");
            await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertThat(shortBatches.count()).isEqualTo(1));
            assertThat(fixture.matrix.calls.get()).isZero();
            assertThat(sql.queryForObject("""
                    SELECT eta_requests FROM taxido.automatic_dispatch_state WHERE booking_id=?
                    """, Integer.class, shortBatch)).isZero();
            fixture.customer.call("POST", "/bookings/" + shortBatch + "/cancel", null, 200);
            fixture.far.client().call("PATCH", "/drivers/me/presence", Map.of("online", true), 200);
            fixture.bridgePositions();

            var reservedAtRequest = new AtomicLong();
            fixture.matrix.beforeResponse = () -> reservedAtRequest.set(sql.queryForObject("""
                    SELECT coalesce(sum(reserved_units),0) FROM taxido.google_usage_counter
                    WHERE unit_kind='MATRIX_ELEMENT' AND period_kind='DAY'
                    """, Long.class));

            UUID booking = fixture.booking(48.1397, 17.1049, 48.1460, 17.1120);
            await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertThat(sql.queryForList("""
                    SELECT driver_id FROM taxido.dispatch_offer WHERE booking_id=? AND automatic AND status='OFFERED'
                    """, UUID.class, booking)).containsExactly(fixture.far.id()));
            assertThat(sql.queryForMap("""
                    SELECT b.status, b.quote_snapshot_schema_version, p.status AS payment_status, p.method
                    FROM taxido.booking b JOIN taxido.payment_record p ON p.booking_id=b.id WHERE b.id=?
                    """, booking)).containsEntry("status", "SEARCHING").containsEntry("quote_snapshot_schema_version", 2)
                    .containsEntry("payment_status", "AUTHORIZED").containsEntry("method", "CARD");
            assertThat(sql.queryForMap("""
                    SELECT eta_requests,eta_rounds,eta_elements FROM taxido.automatic_dispatch_state WHERE booking_id=?
                    """, booking)).containsEntry("eta_requests", 1).containsEntry("eta_rounds", 1).containsEntry("eta_elements", 2);
            assertThat(reservedAtRequest.get()).isEqualTo(2);
            var request = fixture.matrix.requests.getFirst();
            assertThat(request.path("origins")).hasSize(2);
            assertThat(request.at("/origins/0/waypoint/location/latLng/latitude").asDouble()).isEqualTo(48.1362);
            assertThat(request.at("/origins/0/waypoint/location/latLng/longitude").asDouble()).isEqualTo(17.1060);
            assertThat(request.at("/origins/1/waypoint/location/latLng/latitude").asDouble()).isEqualTo(48.1452);
            assertThat(request.at("/origins/1/waypoint/location/latLng/longitude").asDouble()).isEqualTo(17.1080);
            assertThat(request.path("destinations")).hasSize(1);
            assertThat(request.at("/destinations/0/waypoint/location/latLng/latitude").asDouble()).isEqualTo(48.1397);
            assertThat(request.at("/destinations/0/waypoint/location/latLng/longitude").asDouble()).isEqualTo(17.1049);
            assertThat(request.path("routingPreference").asString()).isEqualTo("TRAFFIC_AWARE");
            assertThat(request.path("travelMode").asString()).isEqualTo("DRIVE");
            assertThat(fixture.matrix.masks).containsExactly(GoogleRouteMatrixEtaProvider.FIELD_MASK);

            var offerId = sql.queryForObject("SELECT id FROM taxido.dispatch_offer WHERE booking_id=?", UUID.class, booking);
            await().atMost(Duration.ofSeconds(17)).until(() -> sql.queryForObject("""
                    SELECT clock_timestamp()>=expires_at FROM taxido.dispatch_offer WHERE id=?
                    """, Boolean.class, offerId));
            assertThat(fixture.far.client().call("POST", "/drivers/me/offers/" + offerId + "/accept", Map.of(), 409)
                    .path("code").asString()).isEqualTo("OFFER_NOT_ACTIONABLE");
            fixture.dispatch.reconcileBatch();
            await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(sql.queryForObject("""
                    SELECT last_outcome FROM taxido.automatic_dispatch_state WHERE booking_id=?
                    """, String.class, booking)).isEqualTo("ATTEMPTS_EXHAUSTED"));
            assertThat(fixture.count("dispatch_offer", booking, "status='EXPIRED'")).isOne();
            assertThat(fixture.count("dispatch_offer", booking, "true")).isOne();
            assertMatrixBudget(fixture);

            fixture.customer.call("POST", "/bookings/" + booking + "/cancel", null, 200);
            var worker = fixture.env.app.getBean(GoPayLifecycle.class);
            worker.runBatch();
            assertThat(fixture.customer.call("GET", "/bookings/" + booking + "/payment", null, 200)
                    .path("status").asString()).isEqualTo("VOIDED");
            UUID rejected = fixture.booking(48.1397, 17.1049, 48.1460, 17.1120);
            var rejectedSpends = metrics.counter("taxido.google.usage.rejected", "unit", "MATRIX_ELEMENT", "reason", "usage_limit");
            await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertThat(rejectedSpends.count()).isEqualTo(1));
            assertThat(fixture.count("dispatch_offer", rejected, "true")).isZero();
            fixture.customer.call("POST", "/bookings/" + rejected + "/cancel", null, 200);
            worker.runBatch();
            assertMatrixBudget(fixture);
        } finally {
            fixture.stop();
        }
    }

    private void start(AutomaticDispatchAd02IntegrationTest fixture) throws Exception {
        fixture.startWith("--" + AutomaticDispatchConfigurationTest.MATRIX_DEMO_CONFIG,
                "--taxido.google.usage.matrix.daily-element-limit=2",
                "--taxido.google.usage.matrix.monthly-element-limit=2",
                "--taxido.earnings.sandbox.enabled=true",
                "--taxido.earnings.sandbox.activation-at=" + Instant.now().minusSeconds(60),
                "--taxido.earnings.sandbox.activation-reference=CONTROLLED_MATRIX_CARD",
                "--taxido.earnings.sandbox.policy-version=2");
        fixture.restore();
    }

    private void assertMatrixBudget(AutomaticDispatchAd02IntegrationTest fixture) {
        var metrics = fixture.env.app.getBean(MeterRegistry.class);
        assertThat(metrics.counter("taxido.google.provider.attempts", "unit", "MATRIX_ELEMENT", "attempt", "initial").count()).isEqualTo(1);
        assertThat(metrics.counter("taxido.google.provider.attempts", "unit", "MATRIX_ELEMENT", "attempt", "retry").count()).isZero();
        assertThat(fixture.matrix.calls.get()).isEqualTo(1);
        assertThat(fixture.matrix.requestLines).containsExactly("POST HTTP/1.1");
        assertThat(fixture.env.sql.queryForList("""
                SELECT reserved_units FROM taxido.google_usage_counter
                WHERE unit_kind='MATRIX_ELEMENT' ORDER BY period_kind
                """, Long.class)).containsExactly(2L, 2L);
    }
}
