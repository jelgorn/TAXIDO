package eu.taxido.backend.bookings.application;

import java.util.UUID;
import java.util.Optional;

/** Internal port. Booking ownership must be checked before invoking it. */
public interface BookingRideData {
    Optional<Snapshot> snapshot(UUID booking,Phase phase);
    enum Phase { ACTIVE, COMPLETED, ABORTED }
    Optional<byte[]> image(UUID image);
    record Snapshot(UUID reservationId,UUID driverId,String displayName,UUID imageId,Vehicle vehicle) {
        @Override public String toString(){return "Snapshot[redacted]";}
    }
    record Vehicle(UUID vehicleId,String brand,String model,String color,String registrationNumber,String category) {
        @Override public String toString(){return "Vehicle[vehicleId="+vehicleId+"]";}
    }
}
