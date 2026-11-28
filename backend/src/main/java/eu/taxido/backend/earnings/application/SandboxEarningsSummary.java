package eu.taxido.backend.earnings.application;

import java.math.BigDecimal;
import java.time.LocalDate;

public record SandboxEarningsSummary(String currency,String timeZone,LocalDate date,Totals allTime,Totals day) {
    public record Totals(long totalCompletedRides,BigDecimal grossRideValue,BigDecimal totalPlatformCommission,
            BigDecimal totalDriverEarnings,BigDecimal pendingEarnings,BigDecimal confirmedEarnings,
            long reconciliationRequired,long refundedRides) { }
}
