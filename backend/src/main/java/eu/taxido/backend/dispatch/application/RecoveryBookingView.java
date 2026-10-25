package eu.taxido.backend.dispatch.application;

import java.time.Instant;
import java.util.UUID;

public record RecoveryBookingView(UUID bookingId,String status,Instant createdAt,Instant arrivedAt,Instant startedAt,
                                  UUID driverId,UUID vehicleId,boolean capacityReserved) { }
