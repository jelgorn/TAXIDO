package eu.taxido.backend.vehicles.application;

import java.time.Instant;
import java.util.UUID;

public record VehicleAuditView(UUID id, UUID vehicleId, String operation, String previousState, String newState,
        Boolean previousActive, boolean newActive, UUID actorAccountId, Instant occurredAt, String reason) {
    @Override public String toString() { return "VehicleAuditView[id="+id+"]"; }
}
