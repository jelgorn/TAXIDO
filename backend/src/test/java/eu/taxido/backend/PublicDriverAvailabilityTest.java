package eu.taxido.backend;

import java.math.BigDecimal;
import java.time.*;
import java.util.Map;
import eu.taxido.backend.dispatch.application.*;
import eu.taxido.backend.dispatch.repository.DispatchDiscoveryRepository;
import eu.taxido.backend.drivers.application.DriverLocationPolicy;
import eu.taxido.backend.pricing.application.PublicAvailability.State;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class PublicDriverAvailabilityTest {
    final DispatchDiscoveryRepository repository=mock(DispatchDiscoveryRepository.class);
    PublicDriverAvailability service(boolean offers,boolean automatic,boolean worker) {
        var orchestration=new AutomaticOrchestrationSettings(worker,Duration.ofSeconds(2),20,2,Duration.ofSeconds(30),Duration.ofSeconds(2),Duration.ofMinutes(1),12,DispatchPolicy.AUTOMATIC_RESPONSE_WINDOW,Duration.ofMinutes(15));
        return new PublicDriverAvailability(new DispatchPolicy(offers,100),Ad02Settings.settings(Map.of("enabled",String.valueOf(automatic))),orchestration,
                repository,new DriverLocationPolicy(Duration.ofSeconds(30),Duration.ofSeconds(2),100,Duration.ofSeconds(2),Duration.ofMinutes(5)),Clock.systemUTC(),new GeographicDiscoverySettings(false));
    }
    @Test void everyDisabledGatePrecedesDiscovery() {
        for(var service:java.util.List.of(service(false,true,true),service(true,false,true),service(true,true,false)))
            assertThat(service.inspect(BigDecimal.ZERO,BigDecimal.ZERO,"ECONOMY")).isEqualTo(State.SERVICE_NOT_READY);
        verifyNoInteractions(repository);
    }
    @Test void candidateNeverProvesWorkerHealthAndAbsentCandidateIsExplicit() {
        var service=service(true,true,true);
        when(repository.publicCandidate(anyDouble(),anyDouble(),anyString(),any(),any(),anyInt(),anyBoolean())).thenReturn(false,true);
        assertThat(service.inspect(BigDecimal.ZERO,BigDecimal.ZERO,"ECONOMY")).isEqualTo(State.NO_NEARBY_DRIVER);
        assertThat(service.inspect(BigDecimal.ZERO,BigDecimal.ZERO,"ECONOMY")).isEqualTo(State.AVAILABILITY_UNKNOWN);
    }
}
