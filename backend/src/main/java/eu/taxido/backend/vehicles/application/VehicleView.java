package eu.taxido.backend.vehicles.application;

import java.time.Instant;
import java.util.UUID;

public record VehicleView(UUID vehicleId, String registrationNumber, String brand, String model,
        int passengerCapacity, String category, String approvalStatus, boolean active, Instant createdAt, Instant updatedAt, @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) String color) {
    public VehicleView(UUID vehicleId,String registrationNumber,String brand,String model,int passengerCapacity,String category,String approvalStatus,boolean active,Instant createdAt,Instant updatedAt){this(vehicleId,registrationNumber,brand,model,passengerCapacity,category,approvalStatus,active,createdAt,updatedAt,null);}
    public boolean eligible() { return active && approvalStatus.equals("APPROVED"); }
    @Override public String toString() { return "VehicleView[vehicleId="+vehicleId+"]"; }
}
