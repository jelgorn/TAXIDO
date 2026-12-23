package eu.taxido.backend.pricing.application;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import eu.taxido.backend.pricing.domain.RouteRequest;
import eu.taxido.backend.pricing.domain.RoutingProvider;
import org.springframework.stereotype.Service;

@Service
public class DemoRouteGeometry {
    private final RoutingProvider routing;

    public DemoRouteGeometry(RoutingProvider routing) {this.routing=routing;}

    public Optional<Preview> route(List<Point> stops) {
        var points=stops.stream().map(p->new RouteRequest.Point(p.latitude(),p.longitude())).toList();
        if(points.size()!=2) return Optional.empty(); // Only a single transfer from A to B has a route preview.
        var request=new RouteRequest(points.getFirst(),points.getLast());
        var result=routing.route(request);
        if(result==null || !result.validFor(request) || !(result.provider().startsWith("google_") || result.provider().startsWith("fixture_google_"))) return Optional.empty();
        String line=result.encodedPolyline();
        if(line==null || line.length()<2 || line.length()>100000 || !line.chars().allMatch(c->c>='?' && c<='~')) return Optional.empty();
        return Optional.of(new Preview(result.provider(),line));
    }

    public record Point(BigDecimal latitude,BigDecimal longitude) { }
    public record Preview(String provider,String encodedPolyline) {
        @Override public String toString() {return "RoutePreview[redacted]";}
    }
}
