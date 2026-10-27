package eu.taxido.backend.dispatch.application;

import java.time.Instant;
import java.util.UUID;

public record AutomaticDispatchClaim(UUID bookingId,UUID owner,long generation,Instant leaseUntil) {
    @Override public String toString() {return "AutomaticDispatchClaim[redacted]";}
}
