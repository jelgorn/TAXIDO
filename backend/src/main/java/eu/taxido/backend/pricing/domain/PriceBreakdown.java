package eu.taxido.backend.pricing.domain;

import java.math.BigDecimal;

public record PriceBreakdown(BigDecimal entryFeeNet,BigDecimal fixedFeeNet,BigDecimal timeChargeNet,BigDecimal surchargeNet,
        BigDecimal perKmNetUsed,boolean outsideRateApplied,BigDecimal distanceChargeNet,BigDecimal minimumAdjustmentNet,
        BigDecimal vatPercent,BigDecimal netTotal,BigDecimal vatTotal,BigDecimal grossTotal) { }
