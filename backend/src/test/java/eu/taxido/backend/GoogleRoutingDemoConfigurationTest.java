package eu.taxido.backend;

import java.time.Clock;
import java.util.List;
import eu.taxido.backend.dispatch.application.DriverPickupEtaProvider;
import eu.taxido.backend.dispatch.infrastructure.AutomaticDispatchConfiguration;
import eu.taxido.backend.dispatch.infrastructure.GoogleRouteMatrixEtaProvider;
import eu.taxido.backend.pricing.application.QuoteRateLimiter;
import eu.taxido.backend.pricing.application.GoogleUsageTelemetry;
import eu.taxido.backend.pricing.application.PricingException;
import eu.taxido.backend.pricing.domain.RoutingProvider;
import eu.taxido.backend.pricing.infrastructure.GoogleRoutesRoutingProvider;
import eu.taxido.backend.pricing.infrastructure.PricingConfiguration;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class GoogleRoutingDemoConfigurationTest {
    private final GoogleUsageTelemetry telemetry=mock(GoogleUsageTelemetry.class);
    private final ApplicationContextRunner runner=new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withUserConfiguration(PricingConfiguration.class,AutomaticDispatchConfiguration.class)
            .withBean(Clock.class,Clock::systemUTC)
            .withBean(QuoteRateLimiter.class,()->mock(QuoteRateLimiter.class))
            .withBean(GoogleUsageTelemetry.class,()->telemetry)
            .withBean(MeterRegistry.class,SimpleMeterRegistry::new);
    private ApplicationContextRunner hosted;

    @BeforeEach void configureHostedPreset() throws Exception {
        hosted=runner.withPropertyValues("spring.config.additional-location=file:./config/google-routing-demo.properties",
                "spring.profiles.active=staging",
                "taxido.pricing.google-routes.api-key=synthetic-routes-key-no-access",
                "taxido.dispatch.automatic.api-key=synthetic-matrix-key-no-access");
    }

    @Test void hostedPresetActivatesFromKeysAlone() {
        hosted.run(c->{
            assertThat(c).hasNotFailed();
            assertThat(c.getBean(RoutingProvider.class)).isInstanceOf(GoogleRoutesRoutingProvider.class);
            assertThat(c.getBean(DriverPickupEtaProvider.class)).isInstanceOf(GoogleRouteMatrixEtaProvider.class);
        });
    }

    @Test void defaultOffDoesNotReachEitherSyntheticServer() {
        try(var routes=new GoogleRoutesMock();var matrix=new MatrixHttpStub()) {
            runner.withPropertyValues("spring.profiles.active=test","taxido.pricing.google-routes.isolated-test=true",
                    "taxido.dispatch.automatic.isolated-test=true","taxido.pricing.google-routes.endpoint="+routes.endpoint(),
                    "taxido.dispatch.automatic.endpoint="+matrix.endpoint()).run(c->{
                assertThat(c).hasNotFailed();
                assertThatThrownBy(()->c.getBean(RoutingProvider.class).publicRoute(null)).isInstanceOf(PricingException.class);
                assertThat(c.getBean(DriverPickupEtaProvider.class).estimate(null,List.of(),null).outcome())
                        .isEqualTo(DriverPickupEtaProvider.Outcome.PROVIDER_DISABLED);
                assertThat(routes.calls.get()).isZero();
                assertThat(matrix.calls.get()).isZero();
            });
        }
    }

    @ParameterizedTest @ValueSource(strings={
            "taxido.pricing.google-routes.endpoint=http://127.0.0.1:12345/directions/v2:computeRoutes",
            "taxido.dispatch.automatic.endpoint=http://127.0.0.1:12345/distanceMatrix/v2:computeRouteMatrix",
            "taxido.pricing.google-routes.isolated-test=true",
            "taxido.dispatch.automatic.isolated-test=true"})
    void stagingRejectsTestEndpointsAndModes(String setting) {
        hosted.withPropertyValues(setting)
                .run(c->assertThat(c).hasFailed());
    }

    @ParameterizedTest @ValueSource(strings={"taxido.pricing.google-routes.isolated-test=true","taxido.dispatch.automatic.isolated-test=true"})
    void addingATestProfileDoesNotAuthorizeFixturesInStaging(String setting) {
        runner.withPropertyValues("spring.profiles.active=staging,test",setting).run(c->assertThat(c).hasFailed());
    }
}
