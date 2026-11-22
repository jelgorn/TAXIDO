package eu.taxido.backend;

import java.time.*;
import java.util.Map;
import eu.taxido.backend.dispatch.application.*;
import eu.taxido.backend.dispatch.infrastructure.AutomaticDispatchWorker;
import eu.taxido.backend.bookings.application.BookingSearchPolicy;
import eu.taxido.backend.drivers.application.DriverLocationPolicy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.bind.*;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.mock.env.MockEnvironment;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class AutomaticOrchestrationConfigurationTest {
    AutomaticOrchestrationSettings settings(String field,String value) {
        return new Binder(new MapConfigurationPropertySource(Map.of("taxido.dispatch.automatic."+field,value))).bind("taxido.dispatch.automatic",Bindable.of(AutomaticOrchestrationSettings.class)).get();
    }
    @Test void workerDefaultIsDisabledAndBackoffIsBounded() {
        var policy=settings("max-booking-attempts","12");assertThat(policy.workerEnabled()).isFalse();assertThat(policy.backoff(99)).isEqualTo(Duration.ofMinutes(1));
        assertThat(policy.responseWindow()).isEqualTo(Duration.ofSeconds(15));
    }
    @ParameterizedTest @ValueSource(strings={"poll-delay=PT0S","max-bookings-per-batch=101","max-concurrent-evaluations=5","lease-duration=PT0S","retry-backoff-min=PT0S","max-booking-attempts=0","response-window=PT20S","max-search-age=P2D"})
    void invalidLimitsFailBinding(String setting) {var split=setting.split("=",2);assertThatThrownBy(()->settings(split[0],split[1])).isInstanceOf(RuntimeException.class);}
    @Test void unsafeWorkerConfigurationFailsBeforeScheduling() {
        var gps=new DriverLocationPolicy(Duration.ofSeconds(30),Duration.ofSeconds(2),100,Duration.ofSeconds(2),Duration.ofMinutes(5));
        assertThatThrownBy(()->new AutomaticDispatchWorker(mock(AutomaticDispatchCoordination.class),mock(AutomaticDispatchOrchestrator.class),settings("worker-enabled","true"),
                Ad02Settings.settings(Map.of()),new DispatchPolicy(true,100),new BookingSearchPolicy(true,"PT5M",100),gps,new MockEnvironment()))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
