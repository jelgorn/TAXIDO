package eu.taxido.backend.drivers.application;

import java.time.Instant;
import java.util.UUID;
import eu.taxido.backend.vehicles.application.VehicleView;

public record AssignedVehicleView(UUID assignmentId, VehicleView vehicle, Instant assignedAt, Instant endedAt) { }
