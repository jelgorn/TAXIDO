package eu.taxido.backend;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import eu.taxido.backend.dispatch.infrastructure.GoogleRouteMatrixEtaProvider;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

class GoogleMatrixDemoIntegrationTest {
    @Test void scheduledBridgeDispatchReservesTwoElementsBeforeOneRequestAndRejectsFurtherSpend() throws Exception {
        var fixture = new AutomaticDispatchAd02IntegrationTest();
        try {
            fixture.startWith("--" + AutomaticDispatchConfigurationTest.MATRIX_DEMO_CONFIG,
                    "--taxido.google.usage.matrix.daily-element-limit=2",
                    "--taxido.google.usage.matrix.monthly-element-limit=2");
            fixture.restore();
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

            fixture.customer.call("POST", "/bookings/" + booking + "/cancel", null, 200);
            fixture.dispatch.reconcileBatch();
            await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                    assertThat(fixture.count("dispatch_offer", booking, "status='OFFERED'")).isZero());
            UUID rejected = fixture.booking(48.1397, 17.1049, 48.1460, 17.1120);
            var rejectedSpends = metrics.counter("taxido.google.usage.rejected", "unit", "MATRIX_ELEMENT", "reason", "usage_limit");
            await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertThat(rejectedSpends.count()).isEqualTo(1));
            assertThat(fixture.matrix.calls.get()).isEqualTo(1);
            assertThat(fixture.count("dispatch_offer", rejected, "true")).isZero();
        } finally {
            fixture.stop();
        }
    }
}
