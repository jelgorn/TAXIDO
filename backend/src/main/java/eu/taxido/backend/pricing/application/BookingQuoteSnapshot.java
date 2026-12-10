package eu.taxido.backend.pricing.application;

import java.math.BigDecimal;
import java.util.UUID;

/** Detached immutable boundary; consumers need no Pricing domain or persistence dependency. */
public record BookingQuoteSnapshot(UUID quoteId,UUID ownerAccountId,UUID tariffVersionId,String serviceType,String vehicleCategory,
        String currency,BigDecimal netTotal,BigDecimal vatTotal,BigDecimal grossTotal,int stopCount,String quoteJson,java.time.Instant expiresAt) {
    @Override public String toString() {return "BookingQuoteSnapshot[quoteId="+quoteId+"]";}
}
