package eu.taxido.backend;

import java.time.Clock;
import eu.taxido.backend.dispatch.application.ArrivalSettings;
import eu.taxido.backend.dispatch.application.AutomaticDispatchSettings;
import eu.taxido.backend.dispatch.application.DriverPickupEtaProvider;
import eu.taxido.backend.dispatch.infrastructure.AutomaticDispatchConfiguration;
import eu.taxido.backend.dispatch.infrastructure.GoogleRouteMatrixEtaProvider;
import eu.taxido.backend.pricing.application.GoogleCallBudget;
import eu.taxido.backend.pricing.application.GoogleUsageBudget;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class AutomaticDispatchConfigurationTest {
    private final GoogleUsageBudget usage=mock(GoogleUsageBudget.class);
    final ApplicationContextRunner runner=new ApplicationContextRunner().withUserConfiguration(AutomaticDispatchConfiguration.class)
            .withBean(Clock.class,Clock::systemUTC).withBean(GoogleCallBudget.class,()->new GoogleCallBudget(120,20))
            .withBean(GoogleUsageBudget.class,()->usage)
            .withBean(eu.taxido.backend.pricing.application.GoogleUsageTelemetry.class,()->mock(eu.taxido.backend.pricing.application.GoogleUsageTelemetry.class))
            .withBean(MeterRegistry.class,SimpleMeterRegistry::new);
    @Test void defaultIsDisabledAndHasNoAutomaticScheduler() {runner.run(c->{assertThat(c).hasNotFailed();assertThat(c.getBean(AutomaticDispatchSettings.class).enabled()).isFalse();
        assertThat(c.getBean(DriverPickupEtaProvider.class).estimate(null,null,null).outcome()).isEqualTo(DriverPickupEtaProvider.Outcome.PROVIDER_DISABLED);});}
    @Test void arrivalDefaultsMatchTheDemoPolicy() {
        runner.run(c -> assertThat(c.getBean(ArrivalSettings.class)).isEqualTo(new ArrivalSettings(100,30,50)));
    }
    @ParameterizedTest @ValueSource(ints={50,100,150})
    void arrivalRadiusBindsWithinTheSupportedRange(int meters) {
        runner.withPropertyValues("taxido.dispatch.arrival.radius-meters="+meters)
                .run(c -> assertThat(c.getBean(ArrivalSettings.class).radiusMeters()).isEqualTo(meters));
    }
    @ParameterizedTest @ValueSource(strings={"radius-meters=49","radius-meters=151","max-age-seconds=0","max-age-seconds=31",
            "max-accuracy-meters=0","max-accuracy-meters=51"})
    void invalidArrivalPolicyFailsStartup(String setting) {
        runner.withPropertyValues("taxido.dispatch.arrival."+setting).run(c -> assertThat(c).hasFailed());
    }
    @ParameterizedTest @ValueSource(strings={"candidates=6","candidates=0","max-rounds=4","booking-elements=61","elements-per-minute=121","concurrent-requests=3",
            "connect-timeout=PT0.501S","response-timeout=PT2.501S","round-deadline=PT4.001S","retries=2","eta-ttl=PT5.001S","radii-meters=10000,5000","routing-preference=TRAFFIC_AWARE_OPTIMAL"})
    void invalidLimitsFailStartup(String setting) {runner.withPropertyValues("taxido.dispatch.automatic."+setting).run(c->assertThat(c).hasFailed());}
    @Test void selectedGoogleWithoutUsagePolicyStaysDisabled() {
        runner.withPropertyValues("taxido.dispatch.automatic.enabled=true").run(c->{
            assertThat(c).hasNotFailed();
            assertThat(c.getBean(DriverPickupEtaProvider.class).estimate(null,null,null).outcome())
                    .isEqualTo(DriverPickupEtaProvider.Outcome.PROVIDER_DISABLED);
        });
    }
    @Test void removedProviderCannotEnableDispatch() {
        runner.withPropertyValues("spring.profiles.active=test","taxido.dispatch.automatic.enabled=true",
                "taxido.dispatch.automatic.provider=OSRM").run(c->assertThat(c).hasFailed());
    }
    @Test void localWiresGoogleMatrixWithoutCentralBudget() {
        var local=runner.withPropertyValues("spring.profiles.active=local","server.address=127.0.0.1",
                "taxido.dispatch.automatic.enabled=true",
                "taxido.dispatch.automatic.api-key=isolated-test-no-access");
        local.withPropertyValues("server.address=0.0.0.0")
                .run(c->assertThat(c.getBean(DriverPickupEtaProvider.class).dispatchEnabled()).isFalse());
        local.run(c->{
            assertThat(c.getBean(DriverPickupEtaProvider.class)).isInstanceOf(GoogleRouteMatrixEtaProvider.class);
            assertThat(c.getBean(DriverPickupEtaProvider.class).dispatchEnabled()).isTrue();
            verifyNoInteractions(usage);
        });
        local.withPropertyValues("taxido.dispatch.automatic.routing-preference=TRAFFIC_UNAWARE")
                .run(c->assertThat(c).getFailure().hasRootCauseMessage("Live Google Matrix requires the approved Pro SKU."));
        local.withPropertyValues("taxido.dispatch.automatic.provider=OSRM")
                .run(c->assertThat(c).hasFailed());
    }
    @Test void liveMatrixStaysDisabledEvenWithCentralOptInAndTestProfile() {
        when(usage.matrixConfigured()).thenReturn(true);
        runner.withPropertyValues("spring.profiles.active=test","taxido.dispatch.automatic.enabled=true",
                        "taxido.dispatch.automatic.isolated-test=true","taxido.google.usage.paid-calls-enabled=true").run(c->{
                    assertThat(c).hasNotFailed();
                    assertThat(c.getBean(DriverPickupEtaProvider.class).estimate(null,null,null).outcome())
                            .isEqualTo(DriverPickupEtaProvider.Outcome.PROVIDER_DISABLED);
                });
    }
    @Test void isolatedMatrixWithEnabledBudgetStillRequiresAValidKey() {
        when(usage.matrixConfigured()).thenReturn(true);
        runner.withPropertyValues("spring.profiles.active=test","taxido.dispatch.automatic.enabled=true",
                "taxido.dispatch.automatic.isolated-test=true",
                "taxido.dispatch.automatic.endpoint=http://127.0.0.1:12345/distanceMatrix/v2:computeRouteMatrix")
                .run(c->assertThat(c).hasFailed());
    }
    @Test void testOptInRequiresTestProfile() {runner.withPropertyValues("taxido.dispatch.automatic.isolated-test=true").run(c->assertThat(c).hasFailed());}
}
