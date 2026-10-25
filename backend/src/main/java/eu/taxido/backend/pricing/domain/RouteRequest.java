package eu.taxido.backend.pricing.domain;

import java.math.BigDecimal;
import java.util.List;
import java.util.ArrayList;

public record RouteRequest(Point pickup,Point dropoff,List<Point> stops) {
    public RouteRequest(Point pickup,Point dropoff) {this(pickup,dropoff,List.of());}
    public RouteRequest {
        if(pickup==null || dropoff==null || (stops!=null && (stops.size()>8 || stops.stream().anyMatch(java.util.Objects::isNull)))) {
            throw new IllegalArgumentException("Valid route points are required.");
        }
        stops=stops==null?List.of():List.copyOf(stops);
        var points=new ArrayList<Point>();points.add(pickup);points.addAll(stops);points.add(dropoff);
        for(int i=1;i<points.size();i++) if(points.get(i).equals(points.get(i-1))) throw new IllegalArgumentException("Consecutive route points must differ.");
    }
    public List<Point> orderedPoints() {var points=new ArrayList<Point>();points.add(pickup);points.addAll(stops);points.add(dropoff);return List.copyOf(points);}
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
