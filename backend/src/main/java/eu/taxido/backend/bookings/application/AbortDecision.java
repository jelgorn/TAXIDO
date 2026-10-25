package eu.taxido.backend.bookings.application;

import java.time.Instant;
import java.util.UUID;

/** Internal immutable decision receipt, never serialized by a controller. */
public record AbortDecision(UUID decisionId,UUID bookingId,UUID actorAccountId,UUID driverId,UUID reservationId,
                            String previousStatus,String reasonCode,Instant abortedAt,byte[] requestHash) {
    @Override public String toString() {return "AbortDecision[decisionId="+decisionId+"]";}
}
