package eu.taxido.backend.dispatch.application;

import java.time.Instant;
import java.util.UUID;

public record AcceptanceView(UUID bookingId,UUID acceptedOfferId,String status,UUID driverId,UUID vehicleId,Instant confirmedAt) { }
