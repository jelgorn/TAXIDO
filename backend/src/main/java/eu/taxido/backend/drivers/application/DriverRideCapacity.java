package eu.taxido.backend.drivers.application;

import java.util.UUID;

/** Dispatch-owned occupancy read. Presence calls this after locking the driver account and profile. */
public interface DriverRideCapacity {
    boolean hasActiveReservation(UUID driverId);
}
