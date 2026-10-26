package eu.taxido.backend.vehicles.application;

import java.util.UUID;

/** Identification of the vehicle in the accepted reservation, without operational flags or administrative data. */
public record VehicleIdentification(UUID vehicleId,String registrationNumber,String brand,String model,String category) {
    @Override public String toString() {return "VehicleIdentification[vehicleId="+vehicleId+"]";}
}
