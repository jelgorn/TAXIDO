package eu.taxido.backend.pricing.domain;

import java.math.BigDecimal;
import java.util.List;

/** A ride is exactly one transfer from pickup to drop-off; intermediate stops are not part of the product. */
public record RouteRequest(Point pickup,Point dropoff) {
    public RouteRequest {
        if(pickup==null || dropoff==null) throw new IllegalArgumentException("Valid route points are required.");
        if(pickup.equals(dropoff)) throw new IllegalArgumentException("Consecutive route points must differ.");
    }
    /** Constant legacy field kept in served and stored quote JSON; a ride never has intermediate stops. */
    @com.fasterxml.jackson.annotation.JsonProperty(value="stops",access=com.fasterxml.jackson.annotation.JsonProperty.Access.READ_ONLY)
    public List<Point> stops() {return List.of();}
    public List<Point> orderedPoints() {return List.of(pickup,dropoff);}
    public record Point(BigDecimal latitude,BigDecimal longitude) {
        public Point {
            if(latitude==null || longitude==null || latitude.abs().compareTo(new BigDecimal("90"))>0
                    || longitude.abs().compareTo(new BigDecimal("180"))>0
                    || latitude.stripTrailingZeros().scale()>7 || longitude.stripTrailingZeros().scale()>7) {
                throw new IllegalArgumentException("Coordinates are invalid.");
            }
            latitude=latitude.stripTrailingZeros();longitude=longitude.stripTrailingZeros();
        }
        @Override public String toString() { return "Point[redacted]"; }
    }
    @Override public String toString() { return "RouteRequest[redacted]"; }
}
