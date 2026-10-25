package eu.taxido.backend.fleet.application;

import java.util.UUID;

/** Narrow read port implemented by the owning modules; Fleet never imports their persistence. */
public interface FleetResources {
    DriverDetails driver(UUID id);
    VehicleDetails vehicle(UUID id);
    boolean driverAssigned(UUID id);
    boolean vehicleAssigned(UUID id);
    record DriverDetails(UUID driverId,UUID accountId,String approvalStatus,boolean online) { }
    record VehicleDetails(UUID vehicleId,String registrationNumber,String brand,String model,String approvalStatus,boolean active) { }
}
