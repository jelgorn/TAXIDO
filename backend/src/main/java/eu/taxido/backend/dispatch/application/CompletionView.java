package eu.taxido.backend.dispatch.application;

import java.time.Instant;
import java.util.UUID;

public record CompletionView(UUID bookingId,String status,Instant arrivedAt,Instant startedAt,Instant completedAt,UUID driverId,UUID vehicleId,boolean completed) { }
