package eu.taxido.backend.bookings.application;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** Immutable Bookings-owned pickup identity. Never a customer or pricing DTO. */
public record DispatchPickup(UUID bookingId,String vehicleCategory,int position,BigDecimal latitude,BigDecimal longitude,Instant searchDeadline,
                             boolean placesPoint) {
    public DispatchPickup(UUID bookingId,String vehicleCategory,int position,BigDecimal latitude,BigDecimal longitude,Instant searchDeadline) {
        this(bookingId,vehicleCategory,position,latitude,longitude,searchDeadline,false);
    }
    @Override public String toString() {return "DispatchPickup[redacted]";}
}
