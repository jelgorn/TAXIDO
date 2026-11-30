package eu.taxido.backend.pricing.repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import eu.taxido.backend.pricing.domain.PriceCalculator;
import eu.taxido.backend.pricing.domain.PriceQuote;
import eu.taxido.backend.pricing.domain.RouteRequest;
import eu.taxido.backend.pricing.domain.RoutingProvider.VerifiedRoute;
import eu.taxido.backend.pricing.domain.TariffVersion;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataRetrievalFailureException;
import tools.jackson.databind.cfg.DateTimeFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PriceQuoteSnapshotV1Test {
    private static final JsonMapper LEGACY_JSON = JsonMapper.builder()
            .disable(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS).build();

    @Test void unknownVersionIsRejectedBeforeThePayloadIsRead() {
        assertThatThrownBy(() -> PriceQuoteSnapshotV1.read(2, "internal-fixture-marker"))
                .isInstanceOf(DataRetrievalFailureException.class)
                .hasMessage("Unsupported stored quote snapshot schema.").hasNoCause();
    }

    @ParameterizedTest
    @CsvSource({"0,1.5", "1,1.5", "0,2.0", "1,2.0", "0,9223372036854775808", "1,9223372036854775808",
            "0,-9223372036854775809", "1,-9223372036854775809"})
    void rejectsNonIntegerOrOutOfRangeTariffVersion(int version, String value) {
        var stored = snapshot(version, quote());
        ((ObjectNode) stored.get("tariff")).set("versionNumber", LEGACY_JSON.readTree(value));

        assertThatThrownBy(() -> PriceQuoteSnapshotV1.read(version, stored.toString()))
                .isInstanceOf(DataRetrievalFailureException.class)
                .hasMessage("Invalid stored quote snapshot.").hasNoCause();
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    void readsValidTariffVersionAndKeepsDecimalFacts(int version) {
        var initial = quote();
        var stored = snapshot(version, initial);
        assertThat(stored.get("tariff").get("versionNumber").isIntegralNumber()).isTrue();

        var read = PriceQuoteSnapshotV1.read(version, stored.toString());
        assertThat(read.quoteId()).isEqualTo(initial.quoteId());
        assertThat(read.tariff().id()).isEqualTo(initial.tariff().id());
        assertThat(read.createdAt()).isEqualTo(initial.createdAt());
        assertThat(read.tariff().versionNumber()).isEqualTo(Long.MAX_VALUE);
        assertThat(read.tariff().regionCode()).isNull();
        assertThat(read.route().encodedPolyline()).isNull();
        assertThat(read.availability()).isNull();
        assertThat(read.route().request().stops()).isEmpty();
        assertThat(read.route().request().pickup().latitude()).isEqualByComparingTo("48.1485962");
        assertThat(read.route().distanceMeters()).isEqualByComparingTo("1005.500");
        assertThat(read.route().durationSeconds()).isEqualByComparingTo("90.125");
        assertThat(read.currency()).isEqualTo("EUR");
        assertThat(read.breakdown().netTotal()).isEqualByComparingTo("1.01");
        assertThat(read.breakdown().vatTotal()).isEqualByComparingTo("0.23");
        assertThat(read.breakdown().grossTotal()).isEqualByComparingTo("1.24");
    }

    private static ObjectNode snapshot(int version, PriceQuote quote) {
        var stored = (ObjectNode) LEGACY_JSON.readTree(version == 0
                ? LEGACY_JSON.writeValueAsString(quote) : PriceQuoteSnapshotV1.write(quote));
        if (version == 0) {
            ((ObjectNode) stored.get("route").get("request")).remove("stops");
        }
        return stored;
    }

    private static PriceQuote quote() {
        var now = Instant.parse("2026-11-30T12:00:00Z");
        var zero = BigDecimal.ZERO;
        var one = BigDecimal.ONE;
        var request = new RouteRequest(new RouteRequest.Point(new BigDecimal("48.1485962"), new BigDecimal("17.1077477")),
                new RouteRequest.Point(new BigDecimal("48.1501234"), new BigDecimal("17.1105678")));
        var route = new VerifiedRoute(request, new BigDecimal("1005.500"), new BigDecimal("90.125"),
                "REGION", "CITY", "CITY", "OSRM");
        var tariff = new TariffVersion(UUID.randomUUID(), Long.MAX_VALUE, null, "TAXI", "ECONOMY", "EUR",
                TariffVersion.ALGORITHM, zero, zero, zero, one, one, zero, new BigDecimal("23.00"),
                now, now.plusSeconds(600), "ACTIVE");
        return new PriceQuote(UUID.randomUUID(), UUID.randomUUID(), route, tariff, "EUR",
                new PriceCalculator().calculate(tariff, route.distanceMeters(), false), now, now.plusSeconds(120));
    }
}
