package eu.taxido.backend;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import eu.taxido.backend.pricing.domain.PriceCalculator;
import eu.taxido.backend.pricing.domain.TariffVersion;
import eu.taxido.backend.pricing.infrastructure.PilotTariffDraftPlan;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PilotTariffDraftPlanTest {
    @Test void nationwidePlanUsesApprovedRatesWithoutCoverageOrRegion() throws Exception {
        var drafts=PilotTariffDraftPlan.generateNationwide(RATES,2,FROM,UNTIL);
        assertThat(drafts).hasSize(4).allSatisfy(draft->{
            assertThat(draft.regionCode()).isNull();
            assertThat(draft.versionNumber()).isEqualTo(2);
            assertThat(draft.outsidePerKmNet()).isEqualByComparingTo(draft.perKmNet());
        });
        assertThat(drafts).extracting(PilotTariffDraftPlan.DraftRequest::perKmNet)
                .containsExactly(new BigDecimal("0.8130"),new BigDecimal("1.0569"),new BigDecimal("1.4634"),new BigDecimal("1.2195"));
    }
    private static final Instant FROM=Instant.parse("2026-01-01T00:00:00Z"),UNTIL=FROM.plusSeconds(3600);
    private static final Path RATES=Path.of("config/pilot-tariffs.json");
    @TempDir Path temporary;

    @ParameterizedTest
    @CsvSource({"ECONOMY,2,4.07,5.00","ECONOMY,5,4.07,5.00","ECONOMY,10,8.13,10.00","ECONOMY,15,12.20,15.00",
            "BUSINESS,2,5.69,7.00","BUSINESS,5,5.69,7.00","BUSINESS,10,10.57,13.00","BUSINESS,15,15.85,19.50",
            "FIRST_CLASS,2,8.13,10.00","FIRST_CLASS,5,8.13,10.00","FIRST_CLASS,10,14.63,18.00","FIRST_CLASS,15,21.95,27.00",
            "XXL,2,7.32,9.00","XXL,5,7.32,9.00","XXL,10,12.20,15.00","XXL,15,18.29,22.50"})
    void configuredPilotRatesUseExistingCalculatorWithMinimumVatAndRounding(String category,String km,String net,String gross) throws Exception {
        var d=plan(RATES).stream().filter(r->r.vehicleCategory().equals(category)).findFirst().orElseThrow();
        var tariff=new TariffVersion(UUID.randomUUID(),d.versionNumber(),d.regionCode(),d.serviceType(),d.vehicleCategory(),d.currency(),
                TariffVersion.ALGORITHM,BigDecimal.ZERO,BigDecimal.ZERO,BigDecimal.ZERO,d.perKmNet(),d.outsidePerKmNet(),d.minimumNet(),d.vatPercent(),FROM,UNTIL,"ACTIVE");
        var calculator=new PriceCalculator();var meters=new BigDecimal(km).movePointRight(3);
        var price=calculator.calculate(tariff,meters,false);
        assertThat(price.netTotal()).isEqualByComparingTo(net);assertThat(price.grossTotal()).isEqualByComparingTo(gross);
        assertThat(price.vatTotal()).isEqualByComparingTo(new BigDecimal(gross).subtract(new BigDecimal(net)));
        assertThat(price.distanceChargeNet().add(price.minimumAdjustmentNet())).isEqualByComparingTo(net);
        assertThat(calculator.calculate(tariff,meters,true).grossTotal()).isEqualByComparingTo(gross);
        assertThat(price.entryFeeNet()).isZero();assertThat(price.fixedFeeNet()).isZero();assertThat(price.timeChargeNet()).isZero();assertThat(price.surchargeNet()).isZero();
    }
    @Test void planIsRepeatableNationwideAndContainsOnlyExistingAdminRequestFields() throws Exception {
        var plan=plan(RATES);assertThat(plan(RATES)).isEqualTo(plan);
        assertThat(plan).hasSize(4).allSatisfy(d->{
            assertThat(d.regionCode()).isNull();assertThat(d.versionNumber()).isEqualTo(1);
            assertThat(d.perKmNet()).isEqualByComparingTo(d.outsidePerKmNet());assertThat(d.validFrom()).isEqualTo(FROM);
        });
        String json=JsonMapper.builder().build().writeValueAsString(plan);
        assertThat(json).doesNotContain("status","actor","algorithm","entryFee","fixedFee","perMinute");
    }
    @ParameterizedTest @ValueSource(strings={"empty","duplicate","unknown","negative","precision","vat","oversize"})
    void invalidRateConfigurationCannotGenerateRequests(String invalid) throws Exception {
        String source=Files.readString(RATES);
        String changed=switch(invalid) {
            case "empty"->"[]";
            case "duplicate"->source.replace("BUSINESS","ECONOMY");
            case "unknown"->source.replace("\"perKmNet\":0.8130","\"internal\":true,\"perKmNet\":0.8130");
            case "negative"->source.replace("0.8130","-0.8130");
            case "precision"->source.replace("0.8130","0.81301");
            case "vat"->source.replace("\"vatPercent\":23","\"vatPercent\":101");
            default->" ".repeat(16385);
        };
        var file=temporary.resolve("invalid.json");Files.writeString(file,changed);
        assertThatThrownBy(()->plan(file)).isInstanceOf(RuntimeException.class);
    }
    @Test void invalidValidityOrVersionNeverProducesRequests() {
        assertThatThrownBy(()->PilotTariffDraftPlan.generateNationwide(RATES,0,FROM,UNTIL)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->PilotTariffDraftPlan.generateNationwide(RATES,1,UNTIL,FROM)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->PilotTariffDraftPlan.generateNationwide(RATES,1,FROM.plusNanos(1),UNTIL)).isInstanceOf(IllegalArgumentException.class);
    }
    private java.util.List<PilotTariffDraftPlan.DraftRequest> plan(Path file) throws Exception {
        return PilotTariffDraftPlan.generateNationwide(file,1,FROM,UNTIL);
    }
}
