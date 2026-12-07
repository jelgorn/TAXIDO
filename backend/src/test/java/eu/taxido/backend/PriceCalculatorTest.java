package eu.taxido.backend;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import eu.taxido.backend.pricing.domain.PriceCalculator;
import eu.taxido.backend.pricing.domain.TariffVersion;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PriceCalculatorTest {
    private final PriceCalculator calculator=new PriceCalculator();
    // Expectations derived statically from pricing_engine.php reachable max(km*rate,minimum)*VAT.
    // These are isolated regression examples, not approved production tariff seeds or executed PHP parity.
    @ParameterizedTest
    @CsvSource({"4000,1,6,23,6.00,7.38", "7890,1,6,23,7.89,9.70", "10000,1.5,9,23,15.00,18.45",
            "12345.678,2,12,23,24.69,30.37", "8000,2.5,15,23,20.00,24.60", "1234.5,1,0,23,1.23,1.52",
            "1005,1,0,0,1.01,1.01", "1,1,6.005,23,6.01,7.39", "1000,1,0,100,1.00,2.00"})
    void reachableLegacyFormulaUsesExactDecimalsAndExplicitHalfUp(String meters,String rate,String minimum,String vat,String net,String gross) {
        var t=tariff(rate,rate,minimum,vat);var result=calculator.calculate(t,new BigDecimal(meters),false);
        assertThat(result.netTotal()).isEqualByComparingTo(net);assertThat(result.grossTotal()).isEqualByComparingTo(gross);
        assertThat(result.vatTotal().add(result.netTotal())).isEqualByComparingTo(result.grossTotal());
        assertThat(result.distanceChargeNet().add(result.minimumAdjustmentNet())).isEqualByComparingTo(result.netTotal());
        assertThat(result.entryFeeNet()).isZero();assertThat(result.fixedFeeNet()).isZero();assertThat(result.timeChargeNet()).isZero();assertThat(result.surchargeNet()).isZero();
    }
    @Test void municipalityOrTwentyKilometerThresholdSelectsOutsideRateForEntireRoute() {
        var t=tariff("1","1.5","0","23");
        assertThat(calculator.calculate(t,new BigDecimal("19999.999"),false).outsideRateApplied()).isFalse();
        var outside=calculator.calculate(t,new BigDecimal("20000"),false);
        assertThat(outside.outsideRateApplied()).isTrue();assertThat(outside.grossTotal()).isEqualByComparingTo("36.90");
        assertThat(calculator.calculate(t,new BigDecimal("1500"),true).grossTotal()).isEqualByComparingTo("2.77");
    }
    @Test void sameInputsAreDeterministicAndDoNotDependOnTime() {
        var t=tariff("1.2345","1.5","6","23");var a=calculator.calculate(t,new BigDecimal("4567.890"),false);
        assertThat(calculator.calculate(t,new BigDecimal("4567.890"),false)).isEqualTo(a);
    }
    @Test void maximumVerifiedDistanceAndRepresentableMoneyUseExactDecimals() {
        var t=tariff("99999999.9999","99999999.9999","6","100");
        var result=calculator.calculate(t,new BigDecimal("10000000"),false);
        assertThat(result.netTotal()).isEqualByComparingTo("999999999999.00");
        assertThat(result.grossTotal()).isEqualByComparingTo("1999999999998.00");
        for(var invalid:new String[]{"0","-1","10000000.001","1.0001"}) {
            assertThatThrownBy(()->calculator.calculate(t,new BigDecimal(invalid),false))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }
    @Test void nonzeroMinuteEntryAndFixedFeesAreRejectedInsteadOfSilentlyCharged() {
        var t=tariff("1","1.5","6","23");
        for(int field=0;field<3;field++) {
            var invalid=new TariffVersion(t.id(),1,null,"TAXI","ECONOMY","EUR",t.algorithm(),
                    field==0?BigDecimal.ONE:BigDecimal.ZERO,field==1?BigDecimal.ONE:BigDecimal.ZERO,field==2?BigDecimal.ONE:BigDecimal.ZERO,
                    t.perKmNet(),t.outsidePerKmNet(),t.minimumNet(),t.vatPercent(),t.validFrom(),t.validUntil(),"ACTIVE");
            assertThatThrownBy(()->calculator.calculate(invalid,BigDecimal.ONE,false)).isInstanceOf(IllegalArgumentException.class);
        }
    }
    private TariffVersion tariff(String rate,String outside,String minimum,String vat) {
        return new TariffVersion(UUID.randomUUID(),1,null,"TAXI","ECONOMY","EUR",TariffVersion.ALGORITHM,
                BigDecimal.ZERO,BigDecimal.ZERO,BigDecimal.ZERO,new BigDecimal(rate),new BigDecimal(outside),new BigDecimal(minimum),
                new BigDecimal(vat),Instant.EPOCH,Instant.parse("2100-01-01T00:00:00Z"),"ACTIVE");
    }
}
