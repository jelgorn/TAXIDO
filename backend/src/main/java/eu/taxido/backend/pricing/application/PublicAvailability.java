package eu.taxido.backend.pricing.application;

import java.math.BigDecimal;

/** Aggregate port implemented by Dispatch; no identities, counts or locations leave that module. */
public interface PublicAvailability {
    enum State { UNPRICED, SERVICE_NOT_READY, NO_NEARBY_DRIVER, CANDIDATE_DETECTED, AVAILABILITY_UNKNOWN }
    State inspect(BigDecimal latitude,BigDecimal longitude,String category);
}
