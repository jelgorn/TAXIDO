package eu.taxido.backend.bookings.application;

/** Server-received Driver position at a lifecycle step, reduced to distances. A null distance means the stop has no point. */
public record RideEvidence(Integer pickupMeters,Integer dropoffMeters,int accuracyMeters,int ageSeconds,java.time.Instant receivedAt) { }
