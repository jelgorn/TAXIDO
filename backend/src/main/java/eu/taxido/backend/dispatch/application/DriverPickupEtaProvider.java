package eu.taxido.backend.dispatch.application;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import eu.taxido.backend.bookings.application.DispatchPickup;

public interface DriverPickupEtaProvider {
    default boolean dispatchEnabled() {return true;}
    EtaBatch estimate(DispatchPickup pickup,List<LocationSnapshot> candidates,Instant deadline);
    @FunctionalInterface interface AttemptBudget {boolean reserve(int elements,boolean round);}
    default EtaBatch estimate(DispatchPickup pickup,List<LocationSnapshot> candidates,Instant deadline,AttemptBudget budget) {
        throw new IllegalStateException("Provider does not support persistent attempt accounting");
    }
    default EtaBatch estimateClaimed(DispatchPickup pickup,List<LocationSnapshot> candidates,Instant deadline,
            AutomaticDispatchClaim claim,AutomaticDispatchCoordination coordination) {
        return estimate(pickup,candidates,deadline,(elements,round)->coordination.reserveEta(claim,elements,round).allowed());
    }
    enum Outcome {SUCCESS,PARTIAL_FAILURE,NO_ROUTE,PROVIDER_DISABLED,PROVIDER_FAILURE,TRANSPORT_FAILURE,TIMEOUT,BUDGET_EXHAUSTED,STALE_SNAPSHOT}
    record LocationSnapshot(UUID driverId,UUID vehicleId,UUID assignmentId,double latitude,double longitude,double accuracyMeters,
            Instant observedAt,Instant receivedAt,Instant expiresAt) {
        @Override public String toString() {return "EtaLocation[redacted]";}
    }
    record Eta(DispatchPickup pickup,LocationSnapshot origin,String provider,Outcome outcome,BigDecimal durationSeconds,
            long distanceMeters,Instant computedAt,Instant validUntil) {
        public boolean current(Instant now) {return outcome==Outcome.SUCCESS && computedAt!=null && !computedAt.isAfter(now)
                && validUntil!=null && now.isBefore(validUntil) && now.isBefore(origin.expiresAt());}
        @Override public String toString() {return "PickupEta[redacted]";}
    }
    record EtaBatch(Outcome outcome,List<Eta> results) {public EtaBatch {results=List.copyOf(results);}}
}
