package eu.taxido.backend.fleet.application;

import java.time.Instant;
import java.util.UUID;

public record FleetAuditView(UUID auditId,UUID fleetId,String operation,UUID targetId,String previousState,String newState,
                             UUID actorAccountId,Instant occurredAt,String reason) {
    @Override public String toString() { return "FleetAuditView[auditId="+auditId+"]"; }
}
