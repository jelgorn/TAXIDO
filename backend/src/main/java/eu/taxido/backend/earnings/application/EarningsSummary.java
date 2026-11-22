package eu.taxido.backend.earnings.application;

import java.math.BigDecimal;

public record EarningsSummary(String currency,long totalCompletedRides,BigDecimal grossRideValue,
        BigDecimal totalPlatformCommission,BigDecimal totalDriverEarnings,BigDecimal pendingDemoConfirmation,
        BigDecimal confirmedDemoEarnings) { }
