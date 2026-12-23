package eu.taxido.backend.pricing.repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import eu.taxido.backend.pricing.application.PlaceLabel;
import eu.taxido.backend.pricing.domain.PriceCalculator;
import eu.taxido.backend.pricing.domain.PriceQuote;
import eu.taxido.backend.pricing.domain.RouteRequest;
import eu.taxido.backend.pricing.domain.RoutingProvider.VerifiedRoute;
import eu.taxido.backend.pricing.domain.TariffVersion;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataRetrievalFailureException;
import tools.jackson.databind.cfg.DateTimeFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PriceQuoteSnapshotV2Test {
    private static final JsonMapper JSON = JsonMapper.builder()
            .disable(DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS).build();

    @Test void financialCodecRejectsEmbeddedOrMissingRoutes() {
        var initial=quote();
        String financial=PriceQuoteSnapshotV2.write(initial);
        var inputs=PriceQuoteSnapshotV2.Request.capture(initial.route().request());
        assertThatThrownBy(()->PriceQuoteSnapshotV2.read(financial,null,inputs))
                .isInstanceOf(DataRetrievalFailureException.class).hasNoCause();
        var stored=(ObjectNode)JSON.readTree(financial);
        stored.set("route",JSON.readTree(PriceQuoteSnapshotV2.writeRoute(initial)));
        assertThatThrownBy(()->PriceQuoteSnapshotV2.read(stored.toString(),PriceQuoteSnapshotV2.writeRoute(initial),inputs))
                .isInstanceOf(DataRetrievalFailureException.class).hasNoCause();
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.5","2.0","9223372036854775808","-9223372036854775809"})
    void rejectsNonIntegerOrOutOfRangeTariffVersion(String value) {
        var stored=(ObjectNode)JSON.readTree(PriceQuoteSnapshotV2.write(quote()));
        ((ObjectNode)stored.get("tariff")).set("versionNumber",JSON.readTree(value));
        var initial=quote();
        var inputs=PriceQuoteSnapshotV2.Request.capture(initial.route().request());
        assertThatThrownBy(()->PriceQuoteSnapshotV2.read(stored.toString(),PriceQuoteSnapshotV2.writeRoute(initial),inputs))
                .isInstanceOf(DataRetrievalFailureException.class)
                .hasMessage("Invalid stored quote snapshot.").hasNoCause();
    }

    @Test void temporaryPlaceProvenanceSurvivesQuoteRecoveryWithoutPlaceDetails() {
        var labels=List.of(new PlaceLabel(null,null,null,"PLACES"),new PlaceLabel(null,null,null,"GPS"));
        var sample=quote().route();
        var route=new VerifiedRoute(sample.request(),sample.distanceMeters(),sample.durationSeconds(),
                "REGION","CITY","CITY","google_fixture");
        var inputs=PriceQuoteSnapshotV2.readInputs(PriceQuoteSnapshotV2.writeInputs(route,labels,true));
        assertThat(inputs.labels()).isEqualTo(labels);
        assertThat(PricingRepository.placesPositions(inputs.labels())).containsExactly(0);
        var identified=List.of(new PlaceLabel(null,null,"place-id","PLACES"),labels.getLast());
        assertThatThrownBy(()->PriceQuoteSnapshotV2.writeInputs(route,identified,true)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test void readsOperationalRouteAndKeepsDecimalFacts() {
        var initial=quote();
        var labels=List.of(new PlaceLabel(null,null,null,"GPS"),new PlaceLabel("Cieľ",null,null,"MAP"));
        var inputs=PriceQuoteSnapshotV2.readInputs(PriceQuoteSnapshotV2.writeInputs(initial.route(),labels,false));
        var routeJson=PriceQuoteSnapshotV2.writeRoute(initial);
        assertThat(JSON.readTree(routeJson).has("request")).isFalse();
        assertThat(inputs.labels()).isEqualTo(labels);
        var read=PriceQuoteSnapshotV2.read(PriceQuoteSnapshotV2.write(initial),routeJson,inputs.request());
        assertThat(read.quoteId()).isEqualTo(initial.quoteId());
        assertThat(read.tariff().id()).isEqualTo(initial.tariff().id());
        assertThat(read.createdAt()).isEqualTo(initial.createdAt());
        assertThat(read.tariff().versionNumber()).isEqualTo(Long.MAX_VALUE);
        assertThat(read.tariff().regionCode()).isNull();
        assertThat(read.route().encodedPolyline()).isNull();
        assertThat(read.availability()).isNull();
        assertThat(read.route().request().orderedPoints()).hasSize(2);
        assertThat(read.route().request().pickup().latitude()).isEqualByComparingTo("48.1485962");
        assertThat(read.route().distanceMeters()).isEqualByComparingTo("1005.500");
        assertThat(read.route().durationSeconds()).isEqualByComparingTo("90.125");
        assertThat(read.currency()).isEqualTo("EUR");
        assertThat(read.breakdown().netTotal()).isEqualByComparingTo("1.01");
        assertThat(read.breakdown().vatTotal()).isEqualByComparingTo("0.23");
        assertThat(read.breakdown().grossTotal()).isEqualByComparingTo("1.24");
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
