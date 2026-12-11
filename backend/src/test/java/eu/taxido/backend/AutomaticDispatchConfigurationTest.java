package eu.taxido.backend;

import java.time.Clock;
import eu.taxido.backend.bookings.application.BookingSearchPolicy;
import eu.taxido.backend.bookings.application.BookingService;
import eu.taxido.backend.bookings.infrastructure.BookingExpirationWorker;
import eu.taxido.backend.dispatch.application.AutomaticDispatchCoordination;
import eu.taxido.backend.dispatch.application.AutomaticDispatchOrchestrator;
import eu.taxido.backend.dispatch.application.AutomaticDispatchSettings;
import eu.taxido.backend.dispatch.application.DispatchPolicy;
import eu.taxido.backend.dispatch.application.DispatchService;
import eu.taxido.backend.dispatch.application.DriverPickupEtaProvider;
import eu.taxido.backend.dispatch.infrastructure.AutomaticDispatchConfiguration;
import eu.taxido.backend.dispatch.infrastructure.AutomaticDispatchWorker;
import eu.taxido.backend.dispatch.infrastructure.DispatchReconciliationWorker;
import eu.taxido.backend.dispatch.infrastructure.GoogleRouteMatrixEtaProvider;
import eu.taxido.backend.drivers.application.DriverLocationPolicy;
import eu.taxido.backend.pricing.application.GoogleCallBudget;
import eu.taxido.backend.pricing.application.GoogleUsageBudget;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.convert.ApplicationConversionService;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class AutomaticDispatchConfigurationTest {
    static final String MATRIX_DEMO_CONFIG = "spring.config.additional-location=file:./config/google-matrix-demo.properties";
    private final GoogleUsageBudget usage=mock(GoogleUsageBudget.class);
    final ApplicationContextRunner runner=new ApplicationContextRunner().withUserConfiguration(AutomaticDispatchConfiguration.class)
            .withBean(Clock.class,Clock::systemUTC).withBean(GoogleCallBudget.class,()->new GoogleCallBudget(120,20))
            .withBean(GoogleUsageBudget.class,()->usage)
            .withBean(eu.taxido.backend.pricing.application.GoogleUsageTelemetry.class,()->mock(eu.taxido.backend.pricing.application.GoogleUsageTelemetry.class))
            .withBean(MeterRegistry.class,SimpleMeterRegistry::new);
    @Test void defaultIsDisabledAndHasNoAutomaticScheduler() {runner.run(c->{assertThat(c).hasNotFailed();assertThat(c.getBean(AutomaticDispatchSettings.class).enabled()).isFalse();
        assertThat(c.getBean(DriverPickupEtaProvider.class).estimate(null,null,null).outcome()).isEqualTo(DriverPickupEtaProvider.Outcome.PROVIDER_DISABLED);});}
    @ParameterizedTest @ValueSource(strings={"candidates=21","candidates=0","max-rounds=4","booking-elements=61","elements-per-minute=121","concurrent-requests=3",
            "connect-timeout=PT0.501S","response-timeout=PT2.501S","round-deadline=PT4.001S","retries=2","eta-ttl=PT5.001S","radii-meters=10000,5000","routing-preference=TRAFFIC_AWARE_OPTIMAL",
            "minimum-candidates=0","minimum-candidates=21"})
    void invalidLimitsFailStartup(String setting) {runner.withPropertyValues("taxido.dispatch.automatic."+setting).run(c->assertThat(c).hasFailed());}
    @Test void selectedGoogleWithoutUsagePolicyStaysDisabled() {
        runner.withPropertyValues("taxido.dispatch.automatic.enabled=true").run(c->{
            assertThat(c).hasNotFailed();
            assertThat(c.getBean(DriverPickupEtaProvider.class).estimate(null,null,null).outcome())
                    .isEqualTo(DriverPickupEtaProvider.Outcome.PROVIDER_DISABLED);
        });
    }
    @Test void privateOsrmRequiresNoGoogleKey() {
        runner.withPropertyValues("spring.profiles.active=test","taxido.dispatch.automatic.enabled=true","taxido.dispatch.automatic.provider=OSRM",
                "taxido.dispatch.automatic.osrm.base-url=http://127.0.0.1:15000","taxido.dispatch.automatic.osrm.allowed-addresses=127.0.0.1",
                "taxido.dispatch.automatic.osrm.allow-loopback=true").run(c->{
            assertThat(c).hasNotFailed();assertThat(c.getBean(DriverPickupEtaProvider.class)).isInstanceOf(eu.taxido.backend.dispatch.infrastructure.OsrmTableEtaProvider.class);
        });
    }
    @Test void localDemoWiresGoogleMatrixOnlyWithApprovedScopeAndCentralBudget() {
        var local=runner.withPropertyValues("spring.profiles.active=local","server.address=127.0.0.1",
                "TAXIDO_LOCAL_GOOGLE_DEMO=confirm-local-google-demo","taxido.dispatch.automatic.enabled=true",
                "taxido.dispatch.automatic.api-key=isolated-test-no-access");
        var approved=local.withPropertyValues("TAXIDO_LOCAL_GOOGLE_APPROVED_SCOPE=matrix-transient");
        approved.run(c->assertThat(c.getBean(DriverPickupEtaProvider.class).dispatchEnabled()).isFalse());
        when(usage.matrixConfigured()).thenReturn(true);
        local.run(c->assertThat(c.getBean(DriverPickupEtaProvider.class).dispatchEnabled()).isFalse());
        local.withPropertyValues("TAXIDO_LOCAL_GOOGLE_APPROVED_SCOPE=routes-transient")
                .run(c->assertThat(c.getBean(DriverPickupEtaProvider.class).dispatchEnabled()).isFalse());
        approved.run(c->{
            assertThat(c.getBean(DriverPickupEtaProvider.class)).isInstanceOf(GoogleRouteMatrixEtaProvider.class);
            assertThat(c.getBean(DriverPickupEtaProvider.class).dispatchEnabled()).isTrue();
        });
        approved.withPropertyValues("taxido.dispatch.automatic.routing-preference=TRAFFIC_UNAWARE")
                .run(c->assertThat(c).getFailure().hasRootCauseMessage("Live Google Matrix requires the approved Pro SKU."));
        local.withPropertyValues("taxido.dispatch.automatic.provider=OSRM")
                .run(c->assertThat(c).getFailure().hasRootCauseMessage("OSRM requires an isolated local or test runtime."));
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
    @Test void matrixDemoStartsAllThreeWorkersAndKeepsRoutesOff() {
        when(usage.matrixConfigured()).thenReturn(true);
        var local = runner.withInitializer(context -> {
                    new ConfigDataApplicationContextInitializer().initialize(context);
                    context.getBeanFactory().setConversionService(ApplicationConversionService.getSharedInstance());
                })
                .withUserConfiguration(AutomaticDispatchWorker.class, BookingExpirationWorker.class,
                        DispatchReconciliationWorker.class, BookingSearchPolicy.class, DispatchPolicy.class, DriverLocationPolicy.class)
                .withBean(AutomaticDispatchCoordination.class, () -> mock(AutomaticDispatchCoordination.class))
                .withBean(AutomaticDispatchOrchestrator.class, () -> mock(AutomaticDispatchOrchestrator.class))
                .withBean(BookingService.class, () -> mock(BookingService.class))
                .withBean(DispatchService.class, () -> mock(DispatchService.class))
                .withPropertyValues("spring.profiles.active=local",
                        "TAXIDO_LOCAL_GOOGLE_DEMO=confirm-local-google-demo",
                        "TAXIDO_LOCAL_GOOGLE_APPROVED_SCOPE=matrix-transient",
                        "taxido.dispatch.automatic.api-key=isolated-test-no-access");
        local.run(c -> {
            assertThat(c).hasNotFailed().doesNotHaveBean(AutomaticDispatchWorker.class)
                    .doesNotHaveBean(BookingExpirationWorker.class).doesNotHaveBean(DispatchReconciliationWorker.class);
            assertThat(c.getBean(DriverPickupEtaProvider.class).dispatchEnabled()).isFalse();
        });
        var demo = local.withPropertyValues(MATRIX_DEMO_CONFIG);
        demo.run(c -> {
            assertThat(c).hasNotFailed().hasSingleBean(AutomaticDispatchWorker.class)
                    .hasSingleBean(BookingExpirationWorker.class).hasSingleBean(DispatchReconciliationWorker.class);
            assertThat(c.getBean(DriverPickupEtaProvider.class)).isInstanceOf(GoogleRouteMatrixEtaProvider.class);
            assertThat(c.getEnvironment().getProperty("taxido.pricing.routing.provider")).isEqualTo("DISABLED");
            assertThat(c.getBean(AutomaticDispatchSettings.class).retries()).isZero();
            assertThat(c.getBean(AutomaticDispatchSettings.class).minimumCandidates()).isEqualTo(2);
            verify(c.getBean(AutomaticDispatchCoordination.class)).requireStorage();
        });
        for (String worker : new String[]{"taxido.bookings.search.worker-enabled", "taxido.dispatch.offers.worker-enabled"}) {
            demo.withPropertyValues(worker + "=false").run(c -> assertThat(c).getFailure().hasRootCauseMessage(
                    "Automatic worker requires bounded search, expiration/reconciliation, offers and an enabled ETA provider"));
        }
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
