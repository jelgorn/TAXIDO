package eu.taxido.backend.drivers.application;

import java.time.Instant;
import java.util.UUID;

public record DriverView(UUID driverId, UUID accountId, String approvalStatus, boolean online,
                         Instant approvedAt, Instant createdAt, Instant updatedAt) { }
