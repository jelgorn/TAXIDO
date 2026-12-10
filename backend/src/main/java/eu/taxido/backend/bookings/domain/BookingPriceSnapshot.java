package eu.taxido.backend.bookings.domain;

import java.math.BigDecimal;
import java.util.UUID;

public record BookingPriceSnapshot(UUID tariffVersionId,String vehicleCategory,String currency,BigDecimal netTotal,
                                   BigDecimal vatTotal,BigDecimal grossTotal,String quoteJson) {
    @Override public String toString() {return "BookingPriceSnapshot[tariffVersionId="+tariffVersionId+"]";}
}
