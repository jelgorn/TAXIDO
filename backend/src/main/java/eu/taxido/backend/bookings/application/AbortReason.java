package eu.taxido.backend.bookings.application;

/** Pilot operational decisions; none determines payment, compensation or refund. */
public enum AbortReason {
    DRIVER_UNAVAILABLE, VEHICLE_BREAKDOWN, SAFETY_INCIDENT, OPERATIONAL_FAILURE, OTHER
}
