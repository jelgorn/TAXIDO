package eu.taxido.backend.pricing.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Reachable legacy km/minimum branch; entry, fixed, minute and supplementary charges are zero. */
public final class PriceCalculator {
    private static final BigDecimal ZERO=new BigDecimal("0.00");
    public PriceBreakdown calculate(TariffVersion tariff,BigDecimal distanceMeters,boolean outsideMunicipality) {
        return calculateDistance(tariff,distanceMeters,outsideMunicipality || RoutingProvider.VerifiedRoute.validDistance(distanceMeters)
                && distanceMeters.compareTo(new BigDecimal("20000"))>=0);
    }
    public PriceBreakdown calculate(TariffVersion tariff,RoutingProvider.VerifiedRoute route) {
        return calculateDistance(tariff,route.distanceMeters(),!route.nationwide() && route.outsideMunicipality());
    }
    private PriceBreakdown calculateDistance(TariffVersion tariff,BigDecimal distanceMeters,boolean outside) {
        if(!TariffVersion.ALGORITHM.equals(tariff.algorithm()) || !"EUR".equals(tariff.currency()) || tariff.entryFeeNet().signum()!=0
                || tariff.fixedFeeNet().signum()!=0 || tariff.perMinuteNet().signum()!=0
                || tariff.perKmNet().signum()<0 || tariff.outsidePerKmNet().signum()<0 || tariff.minimumNet().signum()<0
                || tariff.vatPercent().signum()<0 || tariff.vatPercent().compareTo(new BigDecimal("100"))>0
                || !RoutingProvider.VerifiedRoute.validDistance(distanceMeters)) throw new IllegalArgumentException("Unsupported tariff or metrics.");
        var rate=outside?tariff.outsidePerKmNet():tariff.perKmNet();
        var rawDistance=distanceMeters.movePointLeft(3).multiply(rate);
        var rawNet=rawDistance.max(tariff.minimumNet());
        var net=money(rawNet);
        // VAT is applied before net rounding, matching the reachable legacy formula.
        var gross=money(rawNet.multiply(BigDecimal.ONE.add(tariff.vatPercent().movePointLeft(2))));
        var distance=money(rawDistance);
        return new PriceBreakdown(ZERO,ZERO,ZERO,ZERO,rate,outside,distance,net.subtract(distance),
                tariff.vatPercent(),net,gross.subtract(net),gross);
    }
    private BigDecimal money(BigDecimal amount) { return amount.setScale(2,RoundingMode.HALF_UP); }
}
