package eu.taxido.backend.vehicles.application;

import java.time.Instant;
import java.util.UUID;

public record VehicleView(UUID vehicleId, String registrationNumber, String brand, String model,
        int passengerCapacity, String category, String approvalStatus, boolean active, Instant createdAt, Instant updatedAt) {
    public boolean eligible() { return active && approvalStatus.equals("APPROVED"); }
    @Override public String toString() { return "VehicleView[vehicleId="+vehicleId+"]"; }
}
