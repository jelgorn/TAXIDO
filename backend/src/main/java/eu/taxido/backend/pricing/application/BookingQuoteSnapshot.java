package eu.taxido.backend.pricing.application;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/** Detached immutable boundary; consumers need no Pricing domain or persistence dependency. */
public record BookingQuoteSnapshot(UUID quoteId,UUID ownerAccountId,UUID tariffVersionId,String serviceType,String vehicleCategory,
        String currency,BigDecimal netTotal,BigDecimal vatTotal,BigDecimal grossTotal,List<Point> points,String quoteJson,
        int quoteSchemaVersion,java.time.Instant expiresAt) {
    public BookingQuoteSnapshot {points=List.copyOf(points);}
    public record Point(BigDecimal latitude,BigDecimal longitude,PlaceLabel label) {
        public Point(BigDecimal latitude,BigDecimal longitude){this(latitude,longitude,null);}
    }
    @Override public String toString() {return "BookingQuoteSnapshot[quoteId="+quoteId+"]";}
}
