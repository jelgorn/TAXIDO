package eu.taxido.backend.realtime.application;

import java.time.Instant;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonValue;

/** Transport projection of a durable invalidation. The recipient and session are server-side. */
public record RealtimeEvent(UUID eventId, EventType eventType, int schemaVersion, Aggregate aggregateType,
                            UUID aggregateId, long aggregateRevision, Instant occurredAt, String cursor,
                            Instant expiresAt, Invalidation payload) {

    public enum Aggregate { BOOKING, RIDE, OFFER, PAYMENT, PAYMENT_INTENT, DRIVER_READINESS }

    public enum EventType {
        BOOKING_CHANGED("booking.changed", Aggregate.BOOKING),
        RIDE_CHANGED("ride.changed", Aggregate.RIDE),
        OFFER_CHANGED("offer.changed", Aggregate.OFFER),
        PAYMENT_CHANGED("payment.changed", Aggregate.PAYMENT),
        PAYMENT_INTENT_CHANGED("payment-intent.changed", Aggregate.PAYMENT_INTENT),
        READINESS_CHANGED("readiness.changed", Aggregate.DRIVER_READINESS);

        private final String wireName;
        private final Aggregate aggregate;

        EventType(String wireName, Aggregate aggregate) {
            this.wireName = wireName;
            this.aggregate = aggregate;
        }

        @JsonValue
        public String wireName() { return wireName; }

        public Aggregate aggregate() { return aggregate; }

        static EventType fromWire(String value) {
            for (var type : values()) {
                if (type.wireName.equals(value)) return type;
            }
            return null;
        }
    }

    public record Invalidation(UUID snapshotId) { }
}
