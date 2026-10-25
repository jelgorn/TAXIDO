package eu.taxido.backend.drivers.application;

import java.time.Instant;
import java.util.UUID;

public record DriverAuditView(UUID id, UUID driverId, String operation, String previousState, String newState,
        Boolean previousOnline, boolean newOnline, UUID actorAccountId, Instant occurredAt, String reason,
        UUID vehicleId, UUID assignmentId) {
    @Override public String toString() { return "DriverAuditView[id="+id+"]"; }
}
