package eu.taxido.backend;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import eu.taxido.backend.dispatch.application.DriverPickupEtaProvider;
import eu.taxido.backend.dispatch.infrastructure.AutomaticDispatchConfiguration;
import eu.taxido.backend.dispatch.infrastructure.GoogleRouteMatrixEtaProvider;
import eu.taxido.backend.pricing.application.GoogleCallBudget;
import eu.taxido.backend.pricing.application.GoogleQuoteAdmission;
import eu.taxido.backend.pricing.application.GoogleUsageBudget;
import eu.taxido.backend.pricing.application.GoogleUsageTelemetry;
import eu.taxido.backend.pricing.application.GoogleUsageTelemetry.Unit;
import eu.taxido.backend.pricing.application.PricingException;
import eu.taxido.backend.pricing.domain.RoutingProvider;
import eu.taxido.backend.pricing.infrastructure.GoogleRoutesRoutingProvider;
import eu.taxido.backend.pricing.infrastructure.PricingConfiguration;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class GoogleRoutingDemoConfigurationTest {
    private final GoogleUsageBudget usage=mock(GoogleUsageBudget.class);
    private final GoogleUsageTelemetry telemetry=mock(GoogleUsageTelemetry.class);
    private final ApplicationContextRunner runner=new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withUserConfiguration(PricingConfiguration.class,AutomaticDispatchConfiguration.class)
            .withBean(Clock.class,Clock::systemUTC)
            .withBean(GoogleUsageBudget.class,()->usage)
            .withBean(GoogleQuoteAdmission.class,()->mock(GoogleQuoteAdmission.class))
            .withBean(GoogleUsageTelemetry.class,()->telemetry)
            .withBean(MeterRegistry.class,SimpleMeterRegistry::new);
    @TempDir Path temp;
    private ApplicationContextRunner hosted;

    @BeforeEach void configureHostedPreset() throws Exception {
        var coverage=Files.writeString(temp.resolve("coverage.json"),"""
                {"approvalReference":"CONFIGURATION_TEST_ONLY","cells":[{"regionCode":"TEST","municipalityCode":"TEST_CITY",
                "minLatitude":48,"maxLatitude":49,"minLongitude":17,"maxLongitude":18}]}
                """);
        hosted=runner.withPropertyValues("spring.config.additional-location=file:./config/google-routing-demo.properties",
                "spring.profiles.active=staging","taxido.pricing.google-routes.coverage-file="+coverage,
                "taxido.pricing.google-routes.api-key=synthetic-routes-key-no-access",
                "taxido.dispatch.automatic.api-key=synthetic-matrix-key-no-access");
    }

    @Test void matrixPreservesPricingReserveAndBothRespectCombinedCap() {
        runner.withInitializer(context->context.getEnvironment().getPropertySources().addFirst(
                new org.springframework.core.env.SystemEnvironmentPropertySource("systemEnvironment",
                        java.util.Map.of("TAXIDO_GOOGLE_CALLSPERMINUTE","4","TAXIDO_GOOGLE_PRICINGRESERVE","2"))))
                .run(context->assertSlots(context.getBean(GoogleCallBudget.class)));
    }

    private void assertSlots(GoogleCallBudget budget) {
        assertThat(budget.acquire(false)).isTrue();
        assertThat(budget.acquire(false)).isTrue();
        assertThat(budget.acquire(false)).isFalse();
        assertThat(budget.acquire(true)).isTrue();
        assertThat(budget.acquire(true)).isTrue();
        assertThat(budget.acquire(true)).isFalse();
    }

    @Test void hostedPresetRequiresApprovalAndIndependentUsagePolicies() {
        when(usage.routesConfigured()).thenReturn(true);
        hosted.run(c->{
            assertThat(c).hasNotFailed();
            assertThat(c.getBean(RoutingProvider.class)).isNotInstanceOf(GoogleRoutesRoutingProvider.class);
            assertThat(c.getBean(DriverPickupEtaProvider.class).dispatchEnabled()).isFalse();
        });
        var approved=hosted.withPropertyValues("TAXIDO_HOSTED_GOOGLE_APPROVED_SCOPE=routes-matrix-transient");
        approved.run(c->{
            assertThat(c).hasNotFailed();
            assertThat(c.getBean(RoutingProvider.class)).isInstanceOf(GoogleRoutesRoutingProvider.class);
            assertThat(c.getBean(DriverPickupEtaProvider.class).dispatchEnabled()).isFalse();
        });
        when(usage.matrixConfigured()).thenReturn(true);
        approved.run(c->{
            assertThat(c).hasNotFailed();
            assertThat(c.getBean(DriverPickupEtaProvider.class)).isInstanceOf(GoogleRouteMatrixEtaProvider.class);
            var routes=c.getBean(RoutingProvider.class);
            assertThat(routes).isInstanceOf(GoogleRoutesRoutingProvider.class);
            assertThatThrownBy(()->routes.ownedQuoteRoute(null,UUID.randomUUID())).isInstanceOf(PricingException.class);
            verify(telemetry).rejected(Unit.ROUTES_HTTP_ATTEMPT,"owned_quotes_disabled");
            verify(usage,never()).reserveRoute(any());
        });
    }

    @ParameterizedTest @ValueSource(strings={"spring.profiles.active=local,test","server.address=0.0.0.0"})
    void hostedApprovalRequiresStagingAndLoopbackBind(String setting) {
        when(usage.routesConfigured()).thenReturn(true);
        when(usage.matrixConfigured()).thenReturn(true);
        hosted.withPropertyValues("TAXIDO_HOSTED_GOOGLE_APPROVED_SCOPE=routes-matrix-transient",setting).run(c->{
            assertThat(c).hasNotFailed();
            assertThat(c.getBean(RoutingProvider.class)).isNotInstanceOf(GoogleRoutesRoutingProvider.class);
            assertThat(c.getBean(DriverPickupEtaProvider.class).dispatchEnabled()).isFalse();
        });
    }

    @Test void defaultOffDoesNotReachEitherSyntheticServer() {
        when(usage.routesConfigured()).thenReturn(true);
        when(usage.matrixConfigured()).thenReturn(true);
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
                verifyNoInteractions(usage);
            });
        }
    }

    @ParameterizedTest @ValueSource(strings={
            "taxido.pricing.google-routes.endpoint=http://127.0.0.1:12345/directions/v2:computeRoutes",
            "taxido.dispatch.automatic.endpoint=http://127.0.0.1:12345/distanceMatrix/v2:computeRouteMatrix",
            "taxido.pricing.google-routes.isolated-test=true",
            "taxido.dispatch.automatic.isolated-test=true"})
    void approvedStagingRejectsTestEndpointsAndModes(String setting) {
        when(usage.routesConfigured()).thenReturn(true);
        when(usage.matrixConfigured()).thenReturn(true);
        hosted.withPropertyValues("TAXIDO_HOSTED_GOOGLE_APPROVED_SCOPE=routes-matrix-transient",setting)
                .run(c->assertThat(c).hasFailed());
    }

    @ParameterizedTest @ValueSource(strings={"taxido.pricing.google-routes.isolated-test=true","taxido.dispatch.automatic.isolated-test=true"})
    void addingATestProfileDoesNotAuthorizeFixturesInStaging(String setting) {
        runner.withPropertyValues("spring.profiles.active=staging,test",setting).run(c->assertThat(c).hasFailed());
    }
}
