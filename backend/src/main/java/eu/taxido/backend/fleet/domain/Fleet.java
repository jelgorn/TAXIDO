package eu.taxido.backend.fleet.domain;

import java.time.Instant;
import java.util.UUID;

public record Fleet(UUID fleetId,String name,boolean active,Instant createdAt,Instant updatedAt) { }
