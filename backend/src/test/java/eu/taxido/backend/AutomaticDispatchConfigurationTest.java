package eu.taxido.backend;

import java.time.Clock;
import eu.taxido.backend.dispatch.application.AutomaticDispatchSettings;
import eu.taxido.backend.dispatch.application.DriverPickupEtaProvider;
import eu.taxido.backend.dispatch.infrastructure.AutomaticDispatchConfiguration;
import eu.taxido.backend.pricing.application.GoogleCallBudget;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import static org.assertj.core.api.Assertions.*;

class AutomaticDispatchConfigurationTest {
    final ApplicationContextRunner runner=new ApplicationContextRunner().withUserConfiguration(AutomaticDispatchConfiguration.class)
            .withBean(Clock.class,Clock::systemUTC).withBean(GoogleCallBudget.class,()->new GoogleCallBudget(120,20))
            .withBean(MeterRegistry.class,SimpleMeterRegistry::new);
    @Test void defaultIsDisabledAndHasNoAutomaticScheduler() {runner.run(c->{assertThat(c).hasNotFailed();assertThat(c.getBean(AutomaticDispatchSettings.class).enabled()).isFalse();
        assertThat(c.getBean(DriverPickupEtaProvider.class).estimate(null,null,null).outcome()).isEqualTo(DriverPickupEtaProvider.Outcome.PROVIDER_DISABLED);});}
    @ParameterizedTest @ValueSource(strings={"candidates=21","candidates=0","max-rounds=4","booking-elements=61","elements-per-minute=121","concurrent-requests=3",
            "connect-timeout=PT0.501S","response-timeout=PT2.501S","round-deadline=PT4.001S","retries=2","eta-ttl=PT5.001S","radii-meters=10000,5000","routing-preference=TRAFFIC_AWARE_OPTIMAL"})
    void invalidLimitsFailStartup(String setting) {runner.withPropertyValues("taxido.dispatch.automatic."+setting).run(c->assertThat(c).hasFailed());}
    @Test void enabledWithoutRestrictedKeyFailsFast() {runner.withPropertyValues("taxido.dispatch.automatic.enabled=true").run(c->assertThat(c).hasFailed());}
    @Test void privateOsrmRequiresNoGoogleKey() {
        runner.withPropertyValues("taxido.dispatch.automatic.enabled=true","taxido.dispatch.automatic.provider=OSRM",
                "taxido.dispatch.automatic.osrm.base-url=http://127.0.0.1:15000","taxido.dispatch.automatic.osrm.allowed-addresses=127.0.0.1",
                "taxido.dispatch.automatic.osrm.allow-loopback=true").run(c->{
            assertThat(c).hasNotFailed();assertThat(c.getBean(DriverPickupEtaProvider.class)).isInstanceOf(eu.taxido.backend.dispatch.infrastructure.OsrmTableEtaProvider.class);
        });
    }
    @Test void testOptInRequiresTestProfile() {runner.withPropertyValues("taxido.dispatch.automatic.isolated-test=true").run(c->assertThat(c).hasFailed());}
}
