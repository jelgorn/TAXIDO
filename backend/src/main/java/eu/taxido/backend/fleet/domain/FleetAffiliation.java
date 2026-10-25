package eu.taxido.backend.fleet.domain;

import java.time.Instant;
import java.util.UUID;

/** Same history shape for the separately constrained driver and vehicle affiliation tables. */
public record FleetAffiliation(UUID affiliationId,UUID fleetId,UUID resourceId,Instant startedAt,Instant endedAt) {
    public enum Resource { DRIVER, VEHICLE }
}
