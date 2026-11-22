package eu.taxido.backend.pricing.infrastructure;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import eu.taxido.backend.pricing.application.PricingException;
import eu.taxido.backend.pricing.domain.RouteRequest.Point;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.ObjectMapper;

/** Explicitly approved conservative pilot cells, not inferred municipal boundaries or a geocoding fallback. */
public final class PilotCoverage {
    private final List<Cell> cells;
    private final String fingerprint;
    public PilotCoverage(Path file,ObjectMapper mapper) {
        try {
            byte[] bytes;
            try(var input=Files.newInputStream(file)) {bytes=input.readNBytes(262145);}
            if(bytes.length>262144) throw new IllegalArgumentException();
            var definition=mapper.readValue(bytes,Definition.class);
            if(definition.approvalReference()==null || !definition.approvalReference().matches("[A-Za-z0-9_./-]{1,160}")
                    || definition.cells()==null || definition.cells().isEmpty() || definition.cells().size()>128) throw new IllegalArgumentException();
            cells=List.copyOf(definition.cells());
            for(var cell:cells) cell.validate();
            for(int i=0;i<cells.size();i++) for(int j=i+1;j<cells.size();j++) if(cells.get(i).overlaps(cells.get(j))) throw new IllegalArgumentException();
            fingerprint=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)).substring(0,32);
        } catch(Exception invalid) {throw new IllegalArgumentException("Approved pilot coverage configuration is invalid.");}
    }
    public Cell resolve(Point point) {
        return cells.stream().filter(c->c.contains(point)).findFirst()
                .orElseThrow(()->new PricingException(HttpStatus.UNPROCESSABLE_CONTENT,"ROUTING_OUTSIDE_COVERAGE","Route point is outside approved pilot coverage."));
    }
    public Cell resolve(BigDecimal latitude,BigDecimal longitude) {
        return cells.stream().filter(c->latitude.compareTo(c.minLatitude())>0 && latitude.compareTo(c.maxLatitude())<0
                        && longitude.compareTo(c.minLongitude())>0 && longitude.compareTo(c.maxLongitude())<0).findFirst()
                .orElseThrow(()->new PricingException(HttpStatus.UNPROCESSABLE_CONTENT,"ROUTING_OUTSIDE_COVERAGE","Route point is outside approved pilot coverage."));
    }
    public String providerTag() {return providerTag("osrm");}
    public String providerTag(String provider) {
        if(!List.of("osrm","google").contains(provider)) throw new IllegalArgumentException("Unsupported coverage provider.");
        return provider+"_"+fingerprint;
    }
    public record Definition(String approvalReference,List<Cell> cells) { }
    public record Cell(String regionCode,String municipalityCode,BigDecimal minLatitude,BigDecimal maxLatitude,
                       BigDecimal minLongitude,BigDecimal maxLongitude) {
        void validate() {
            if(regionCode==null || municipalityCode==null || !regionCode.matches("[A-Z0-9_-]{1,32}") || !municipalityCode.matches("[A-Z0-9_-]{1,32}")) throw new IllegalArgumentException();
            new Point(minLatitude,minLongitude);new Point(maxLatitude,maxLongitude);
            if(minLatitude.compareTo(maxLatitude)>=0 || minLongitude.compareTo(maxLongitude)>=0) throw new IllegalArgumentException();
        }
        boolean contains(Point p) {
            return p.latitude().compareTo(minLatitude)>0 && p.latitude().compareTo(maxLatitude)<0
                    && p.longitude().compareTo(minLongitude)>0 && p.longitude().compareTo(maxLongitude)<0;
        }
        boolean overlaps(Cell c) {
            return minLatitude.compareTo(c.maxLatitude)<0 && maxLatitude.compareTo(c.minLatitude)>0
                    && minLongitude.compareTo(c.maxLongitude)<0 && maxLongitude.compareTo(c.minLongitude)>0;
        }
    }
}
