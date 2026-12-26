package eu.taxido.backend.pricing.application;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import eu.taxido.backend.pricing.domain.PriceBreakdown;
import eu.taxido.backend.pricing.domain.RouteRequest;
import eu.taxido.backend.pricing.domain.RoutingProvider.VerifiedRoute;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PricedOffersTest {
    private final Instant start=Instant.parse("2026-12-26T12:00:00Z");
    private Instant now=start;
    private final Clock clock=new Clock() {
        public ZoneId getZone() {return ZoneOffset.UTC;}public Clock withZone(ZoneId zone) {return this;}public Instant instant() {return now;}
    };
    private final PricedOffers offers=new PricedOffers(clock,new GoogleUsageTelemetry(new SimpleMeterRegistry()),Duration.ofMinutes(60));
    private final RouteRequest request=new RouteRequest(point("48.1"),point("48.2"));
    private final UUID owner=UUID.randomUUID(),tariff=UUID.randomUUID();
    private final Map<String,PricedOffers.Price> prices=Map.of("ECONOMY",new PricedOffers.Price(tariff,new PriceBreakdown(BigDecimal.ZERO,
            BigDecimal.ZERO,BigDecimal.ZERO,BigDecimal.ZERO,BigDecimal.ONE,false,BigDecimal.TEN,BigDecimal.ZERO,BigDecimal.ZERO,BigDecimal.TEN,BigDecimal.ZERO,BigDecimal.TEN)));

    @Test void keepsPricesAndPointsButNoGoogleMetricsOrGeometry() {
        var held=offers.find(offers.hold(route("google_nationwide"),Map.of(),prices),owner,request,Map.of(),"ECONOMY").orElseThrow();
        assertThat(held.price()).isEqualTo(prices.get("ECONOMY"));
        assertThat(held.route().request()).isEqualTo(request);
        assertThat(held.route().distanceMeters()).isNull();
        assertThat(held.route().durationSeconds()).isNull();
        assertThat(held.route().encodedPolyline()).isNull();
    }
    @Test void onlyGoogleRoutesWithAPriceAreOffered() {
        assertThat(offers.hold(route("deterministic_test"),Map.of(),prices)).isNull();
        assertThat(offers.hold(route("google_nationwide"),Map.of(),Map.of())).isNull();
    }
    @Test void expiryOwnerRouteCategoryAndQuoteCountAreEnforced() {
        String token=offers.hold(route("google_nationwide"),Map.of(0,"place"),prices);
        assertThat(offers.find(token,owner,request,Map.of(),"ECONOMY")).isEmpty();
        assertThat(offers.find(token,owner,request,Map.of(0,"place"),"XXL")).isEmpty();
        assertThat(offers.find(token,owner,new RouteRequest(request.dropoff(),request.pickup()),Map.of(0,"place"),"ECONOMY")).isEmpty();
        assertThat(offers.find(null,owner,request,Map.of(0,"place"),"ECONOMY")).isEmpty();
        for(int i=0;i<PricedOffers.MAX_QUOTES;i++) assertThat(offers.find(token,owner,request,Map.of(0,"place"),"ECONOMY")).isPresent();
        assertThat(offers.find(token,owner,request,Map.of(0,"place"),"ECONOMY")).isEmpty();

        String second=offers.hold(route("google_nationwide"),Map.of(),prices);
        assertThat(offers.find(second,owner,request,Map.of(),"ECONOMY")).isPresent();
        assertThat(offers.find(second,UUID.randomUUID(),request,Map.of(),"ECONOMY")).isEmpty();
        now=start.plus(Duration.ofMinutes(60)).minusNanos(1);assertThat(offers.find(second,owner,request,Map.of(),"ECONOMY")).isPresent();
        now=start.plus(Duration.ofMinutes(60));assertThat(offers.find(second,owner,request,Map.of(),"ECONOMY")).isEmpty();
    }
    @Test void memoryIsBoundedByDroppingTheOldestOffer() {
        String first=offers.hold(route("google_nationwide"),Map.of(),prices),second=offers.hold(route("google_nationwide"),Map.of(),prices);
        for(int i=2;i<=PricedOffers.MAX_OFFERS;i++) offers.hold(route("google_nationwide"),Map.of(),prices);
        assertThat(offers.find(first,owner,request,Map.of(),"ECONOMY")).isEmpty();
        assertThat(offers.find(second,owner,request,Map.of(),"ECONOMY")).isPresent();
    }
    @Test void lifetimeIsBounded() {
        for(var ttl:new Duration[] {Duration.ZERO,Duration.ofSeconds(59),Duration.ofHours(2).plusSeconds(1)})
            assertThatThrownBy(()->new PricedOffers(clock,new GoogleUsageTelemetry(new SimpleMeterRegistry()),ttl)).isInstanceOf(IllegalArgumentException.class);
    }
    private VerifiedRoute route(String provider) {
        return new VerifiedRoute(request,new BigDecimal("1000"),new BigDecimal("60"),"SK","UNCLASSIFIED","UNCLASSIFIED",provider,"geometry");
    }
    private static RouteRequest.Point point(String latitude) {return new RouteRequest.Point(new BigDecimal(latitude),new BigDecimal("17.1"));}
}
