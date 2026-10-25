package eu.taxido.backend.fleet.domain;

import java.time.Instant;
import java.util.UUID;

public record FleetMembership(UUID membershipId,UUID fleetId,UUID accountId,Role role,Instant startedAt,Instant endedAt) {
    public enum Role { MEMBER, MANAGER }
}
