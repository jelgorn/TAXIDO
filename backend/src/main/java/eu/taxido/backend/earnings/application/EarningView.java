package eu.taxido.backend.earnings.application;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record EarningView(UUID earningId,UUID bookingId,Instant completedAt,String paymentMethod,String currency,
        BigDecimal grossAmount,BigDecimal platformCommission,BigDecimal driverEarning,String status) { }
