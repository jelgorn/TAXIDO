package eu.taxido.backend;

import java.math.BigDecimal;
import java.time.*;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import eu.taxido.backend.pricing.application.*;
import eu.taxido.backend.pricing.domain.*;
import eu.taxido.backend.pricing.repository.PricingRepository;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class PublicRideOptionsServiceTest {
    final Instant now=Instant.parse("2026-11-02T12:00:00Z");
    final PricingRepository repository=mock(PricingRepository.class);
    final RoutingProvider routing=mock(RoutingProvider.class);
    final PublicAvailability availability=mock(PublicAvailability.class);
    final PricedOffers offers=new PricedOffers(Clock.fixed(now,ZoneOffset.UTC),new GoogleUsageTelemetry(new io.micrometer.core.instrument.simple.SimpleMeterRegistry()),Duration.ofMinutes(60));
    final RouteRequest request=new RouteRequest(new RouteRequest.Point(new BigDecimal("48.1"),new BigDecimal("17.1")),
            new RouteRequest.Point(new BigDecimal("48.2"),new BigDecimal("17.2")));
    PublicRideOptionsService service(Clock clock) {
        var manager=mock(PlatformTransactionManager.class);when(manager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        when(routing.publicRoute(request)).thenReturn(new RoutingProvider.VerifiedRoute(request,new BigDecimal("12345.678"),new BigDecimal("780.5"),"REGION","CITY","CITY","fixture"));
        when(repository.activeTariffs(anyString(),any())).thenReturn(List.of());
        return new PublicRideOptionsService(repository,routing,availability,offers,clock,manager,Duration.ofSeconds(90));
    }
    TariffVersion tariff(String category,Instant until) {return new TariffVersion(UUID.randomUUID(),1,"REGION","TAXI",category,"EUR",TariffVersion.ALGORITHM,
            BigDecimal.ZERO,BigDecimal.ZERO,BigDecimal.ZERO,BigDecimal.ONE,new BigDecimal("1.5"),new BigDecimal("6"),new BigDecimal("23"),now.minusSeconds(1),until,"ACTIVE");}
    @Test void fourCategoriesUseOneRouteAndTariffExpiryBoundsResponse() {
        var service=service(Clock.fixed(now,ZoneOffset.UTC));
        when(repository.activeTariffs("REGION",now)).thenReturn(Arrays.stream(PublicRideOptionsService.Category.values())
                .map(category->tariff(category.name(),now.plusSeconds(2))).toList());
        when(availability.inspect(any(),any(),any())).thenReturn(PublicAvailability.State.SERVICE_NOT_READY);
        var result=service.estimate(request);assertThat(result.expiresAt()).isEqualTo(now.plusSeconds(2));assertThat(result.calculatedAt()).isEqualTo(now);
        assertThat(result.categories()).hasSize(4).allSatisfy(option->{assertThat(option.grossTotal()).isEqualByComparingTo("15.19");assertThat(option.currency()).isEqualTo("EUR");});
        assertThat(result.offerToken()).as("only Google routes are offered for reuse").isNull();
        verify(routing,times(1)).publicRoute(request);verify(repository,never()).insertQuote(any(),any(),any());
    }
    @Test void missingTariffTakesPrecedenceAndSkipsAvailability() {
        var result=service(Clock.fixed(now,ZoneOffset.UTC)).estimate(request);
        assertThat(result.categories()).allSatisfy(option->{assertThat(option.grossTotal()).isNull();assertThat(option.availability()).isEqualTo(PublicAvailability.State.UNPRICED);});
        verifyNoInteractions(availability);assertThat(result.expiresAt()).isEqualTo(now.plusSeconds(90));
    }
    @Test void unsupportedTariffDoesNotProduceAnInventedPrice() {
        var service=service(Clock.fixed(now,ZoneOffset.UTC));var t=tariff("ECONOMY",now.plusSeconds(60));
        var unsupported=new TariffVersion(t.id(),t.versionNumber(),t.regionCode(),t.serviceType(),t.vehicleCategory(),t.currency(),"UNSUPPORTED",
                t.entryFeeNet(),t.fixedFeeNet(),t.perMinuteNet(),t.perKmNet(),t.outsidePerKmNet(),t.minimumNet(),t.vatPercent(),t.validFrom(),t.validUntil(),t.status());
        when(repository.activeTariffs("REGION",now)).thenReturn(List.of(unsupported));
        var option=service.estimate(request).categories().getFirst();assertThat(option.grossTotal()).isNull();assertThat(option.availability()).isEqualTo(PublicAvailability.State.UNPRICED);
        verifyNoInteractions(availability);
    }
    @Test void discoveryFailureRemainsUnknown() {
        var service=service(Clock.fixed(now,ZoneOffset.UTC));when(repository.activeTariffs("REGION",now)).thenReturn(List.of(tariff("ECONOMY",now.plusSeconds(60))));
        when(availability.inspect(any(),any(),any())).thenThrow(new IllegalStateException("private"));
        assertThat(service.estimate(request).categories().getFirst().availability()).isEqualTo(PublicAvailability.State.AVAILABILITY_UNKNOWN);
    }
    @Test void expiredCalculationAndInvalidRoutingAreNotReturned() {
        var advancing=new Clock() {int reads;public ZoneId getZone(){return ZoneOffset.UTC;}public Clock withZone(ZoneId z){return this;}public Instant instant(){return reads++==0?now:now.plusSeconds(90);}};
        var service=service(advancing);assertThatThrownBy(()->service.estimate(request)).isInstanceOf(PricingException.class);
        when(routing.publicRoute(request)).thenReturn(null);assertThatThrownBy(()->service.estimate(request)).isInstanceOf(PricingException.class);
    }
    @Test void configuredTtlIsBoundedAndDoesNotExtendAvailability() {
        var manager=mock(PlatformTransactionManager.class);when(manager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        service(Clock.fixed(now,ZoneOffset.UTC));
        var configured=new PublicRideOptionsService(repository,routing,availability,offers,Clock.fixed(now,ZoneOffset.UTC),manager,Duration.ofSeconds(120));
        assertThat(configured.estimate(request).expiresAt()).isEqualTo(now.plusSeconds(120));verifyNoInteractions(availability);
        for(var ttl:java.util.List.of(Duration.ZERO,Duration.ofSeconds(-1),Duration.ofSeconds(121),Duration.ofNanos(1)))
            assertThatThrownBy(()->new PublicRideOptionsService(repository,routing,availability,offers,Clock.fixed(now,ZoneOffset.UTC),manager,ttl)).isInstanceOf(IllegalArgumentException.class);
    }
}
