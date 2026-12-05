package eu.taxido.backend.realtime.application;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Dispatch supplies its existing authorized read projections to realtime. */
public interface RealtimeDispatchAccess {
    String TRACKING_CAPABILITY_HEADER="X-Tracking-Authorization";
    String TRACKING_CAPABILITY="lease-v1";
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
    Tracking requireTracking(UUID booking);
    Tracking tracking(UUID booking);
    Location latestTracking(UUID booking);
    Map<UUID,TrackingState> trackingStates(List<UUID> bookings);

    record Tracking(long generation,Instant expiresAt,Location location) {
        public static final Tracking DENIED=new Tracking(-1,null,null);
    }
    record TrackingState(long generation,Instant sampleAt,Instant expiresAt) { }

    record Location(double latitude,double longitude,double accuracyMeters,Instant observedAt,Instant expiresAt) {
        @Override public String toString() {return "RealtimeLocation[redacted]";}
    }
}
