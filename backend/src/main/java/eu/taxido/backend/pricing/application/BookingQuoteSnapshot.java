package eu.taxido.backend.pricing.application;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/** Detached immutable boundary; consumers need no Pricing domain or persistence dependency. */
public record BookingQuoteSnapshot(UUID quoteId,UUID ownerAccountId,UUID tariffVersionId,String serviceType,String vehicleCategory,
        String currency,BigDecimal netTotal,BigDecimal vatTotal,BigDecimal grossTotal,List<Stop> stops,String quoteJson,java.time.Instant expiresAt) {
    public BookingQuoteSnapshot {
        stops=List.copyOf(stops);
    }
    public record Stop(BigDecimal latitude,BigDecimal longitude,PlaceLabel label) {
        @Override public String toString() {return "Stop[redacted]";}
    }
    @Override public String toString() {return "BookingQuoteSnapshot[quoteId="+quoteId+"]";}
}
