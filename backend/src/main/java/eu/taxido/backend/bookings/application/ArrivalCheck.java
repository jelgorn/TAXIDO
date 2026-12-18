package eu.taxido.backend.bookings.application;

/** Driver-only advisory result. The command evaluates it again under the booking lock. */
public record ArrivalCheck(Outcome outcome,int radiusMeters) {
    public enum Mode { STANDARD, MANUAL }
    public enum Outcome { INSIDE_ZONE, OUTSIDE_ZONE, GPS_STALE, GPS_INACCURATE, GPS_UNAVAILABLE, PICKUP_UNAVAILABLE }
}
