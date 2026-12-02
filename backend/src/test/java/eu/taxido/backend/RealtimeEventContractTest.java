package eu.taxido.backend;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;

import eu.taxido.backend.realtime.application.RealtimeEvent;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

class RealtimeEventContractTest {
    @Test
    void serializesV1FixtureWithNoInternalRoutingOrBusinessPayload() throws Exception {
        var fixture = Path.of("..", "contracts", "fixtures", "realtime", "v1-booking-changed.json");
        var json = new ObjectMapper();
        var aggregate = UUID.fromString("30000000-0000-4000-8000-000000000002");
        var event = new RealtimeEvent(UUID.fromString("30000000-0000-4000-8000-000000000001"),
                RealtimeEvent.EventType.BOOKING_CHANGED, 1, RealtimeEvent.Aggregate.BOOKING, aggregate, 4,
                Instant.parse("2026-11-26T12:00:00Z"), "opaque-fixture-cursor",
                Instant.parse("2026-11-26T12:05:00Z"), new RealtimeEvent.Invalidation(aggregate));
        assertThat(json.readTree(json.writeValueAsString(event))).isEqualTo(json.readTree(Files.readString(fixture)));
    }
}
