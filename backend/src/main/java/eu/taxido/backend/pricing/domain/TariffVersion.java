package eu.taxido.backend.pricing.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record TariffVersion(UUID id,long versionNumber,String regionCode,String serviceType,String vehicleCategory,String currency,
        String algorithm,BigDecimal entryFeeNet,BigDecimal fixedFeeNet,BigDecimal perMinuteNet,BigDecimal perKmNet,
        BigDecimal outsidePerKmNet,BigDecimal minimumNet,BigDecimal vatPercent,Instant validFrom,Instant validUntil,String status) {
    public static final String ALGORITHM="LEGACY_KM_MIN_V1";
}
