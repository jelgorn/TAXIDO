package eu.taxido.backend.earnings.application;

import java.math.BigDecimal;
import java.time.LocalDate;

public record SandboxEarningsSummary(String currency,String timeZone,LocalDate date,Totals allTime,Totals day,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) java.util.List<Day> days) {
    /** One accounting day of a requested range, from the same transaction as [allTime]. */
    public record Day(LocalDate date,Totals totals) { }
    public record Totals(long totalCompletedRides,BigDecimal grossRideValue,BigDecimal totalPlatformCommission,
            BigDecimal totalDriverEarnings,BigDecimal pendingEarnings,BigDecimal confirmedEarnings,
            long reconciliationRequired,long refundedRides) { }
}
