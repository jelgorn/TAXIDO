package eu.taxido.backend.earnings.application;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record SandboxEarningView(UUID bookingId,Instant completedAt,BigDecimal grossAmount,BigDecimal platformCommission,
        BigDecimal driverEarning,BigDecimal adjustment,BigDecimal netDriverEarning,String currency,String paymentMethod,
        String environment,int policyVersion,BigDecimal commissionRate,String commissionBasis,String rounding,
        String paymentStatus,String status) { }
