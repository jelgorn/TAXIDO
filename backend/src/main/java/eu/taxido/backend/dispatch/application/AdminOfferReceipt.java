package eu.taxido.backend.dispatch.application;

import java.time.Instant;
import java.util.UUID;

/** Minimal operator receipt. Created means a new offer, never an accepted ride or reserved capacity. */
public record AdminOfferReceipt(UUID offerId,UUID bookingId,UUID driverId,UUID vehicleId,String status,String effectiveStatus,
        boolean actionable,Instant createdAt,Instant expiresAt,String unavailabilityReason,boolean created) { }
