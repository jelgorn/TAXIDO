package eu.taxido.backend.dispatch.application;

import java.time.Instant;
import java.util.UUID;
import eu.taxido.backend.bookings.application.BookingService.AbortReason;

public record AbortView(UUID bookingId,String status,UUID driverId,UUID vehicleId,AbortReason reason,Instant abortedAt) { }
