package eu.taxido.backend.realtime.application;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Dispatch supplies its existing authorized read projections to realtime. */
public interface RealtimeDispatchAccess {
    boolean ownsOffer(UUID id);
    boolean ownsRide(UUID id,boolean terminalOnly);
    boolean ownsReadiness(UUID id);
    Object activeSnapshot(int limit);
    Object snapshot(int limit);
    Object assignment(UUID booking);
    Object offer(UUID id);
    Optional<Instant> ownedOfferExpiry(UUID id);
    Object ride(UUID booking);
    Object historicalPayment(UUID booking);
    Object readiness();
    void requireTracking(UUID booking);
    Location latestTracking(UUID booking);

    record Location(double latitude,double longitude,double accuracyMeters,Instant observedAt,Instant expiresAt) {
        @Override public String toString() {return "RealtimeLocation[redacted]";}
    }
}
