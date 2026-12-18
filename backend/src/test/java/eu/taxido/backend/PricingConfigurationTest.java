package eu.taxido.backend;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import eu.taxido.backend.identity.application.IdentityAccountAccess;
import eu.taxido.backend.pricing.application.GoogleUsageBudget;
import eu.taxido.backend.pricing.application.PricingException;
import eu.taxido.backend.pricing.application.PublicAvailability;
import eu.taxido.backend.pricing.application.QuoteService;
import eu.taxido.backend.pricing.domain.RoutingProvider;
import eu.taxido.backend.pricing.infrastructure.GoogleRoutesRoutingProvider;
import eu.taxido.backend.pricing.infrastructure.PricingConfiguration;
import eu.taxido.backend.pricing.repository.PricingRepository;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class PricingConfigurationTest {
    private static final String GOOGLE_PROVIDER="taxido.pricing.routing.provider=GOOGLE";
    private final GoogleUsageBudget usage=mock(GoogleUsageBudget.class);
    private final ApplicationContextRunner runner=new ApplicationContextRunner()
            .withInitializer(c->c.getBeanFactory().setConversionService(ApplicationConversionService.getSharedInstance()))
            .withBean(GoogleUsageBudget.class,()->usage)
            .withBean(eu.taxido.backend.pricing.application.GoogleQuoteAdmission.class,()->mock(eu.taxido.backend.pricing.application.GoogleQuoteAdmission.class))
            .withBean(eu.taxido.backend.pricing.application.GoogleUsageTelemetry.class,()->mock(eu.taxido.backend.pricing.application.GoogleUsageTelemetry.class))
            .withBean(PricingRepository.class,()->mock(PricingRepository.class))
            .withBean(IdentityAccountAccess.class,()->mock(IdentityAccountAccess.class))
            .withBean(PublicAvailability.class,()->mock(PublicAvailability.class))
            .withBean(TransactionTemplate.class,()->mock(TransactionTemplate.class))
            .withBean(Clock.class,Clock::systemUTC)
            .withUserConfiguration(PricingConfiguration.class,QuoteService.class);
    @ParameterizedTest @ValueSource(strings={"PT0S","-PT1S","P2D","PT0.000000001S"})
    void invalidTtlFailsStartup(String ttl) {
        runner.withPropertyValues("taxido.pricing.quote-ttl="+ttl).run(c->assertThat(c).hasFailed());
    }
    @Test void defaultRoutingFailsClosedWithoutCallingAnyService() {
        runner.run(c->{
            assertThat(c).hasNotFailed();
            assertThatThrownBy(()->c.getBean(RoutingProvider.class).route(null)).isInstanceOf(PricingException.class)
                    .hasMessage("Trusted routing is not configured.");
        });
    }
    @Test void positiveTtlIsConfigurable() {
        runner.withPropertyValues("taxido.pricing.quote-ttl=PT10M").run(c->assertThat(c).hasNotFailed());
    }
    @Test void legacyOsrmFlagDoesNotImplicitlyActivateRouting() {
        runner.withPropertyValues("taxido.pricing.osrm.enabled=true").run(c->{
            assertThat(c).hasNotFailed();assertThat(c.getBeansOfType(RoutingProvider.class)).hasSize(1);
            assertThatThrownBy(()->c.getBean(RoutingProvider.class).route(null)).hasMessage("Trusted routing is not configured.");
        });
    }
    @ParameterizedTest @ValueSource(strings={"OSRM","UNKNOWN"})
    void selectingAnUnconfiguredProviderFailsStartupInsteadOfFallback(String provider) {
        runner.withPropertyValues("taxido.pricing.routing.provider="+provider).run(c->assertThat(c).hasFailed());
    }
    @Test void isolatedGoogleEndpointRequiresAnExplicitTestProfile() {
        runner.withPropertyValues("taxido.pricing.routing.provider=GOOGLE","taxido.pricing.google-routes.isolated-test=true")
                .run(c->assertThat(c).hasFailed());
    }
    @Test void isolatedGoogleWithEnabledBudgetStillRequiresApprovedCoverage() {
        when(usage.routesConfigured()).thenReturn(true);
        runner.withPropertyValues("spring.profiles.active=test","taxido.pricing.routing.provider=GOOGLE",
                "taxido.pricing.google-routes.isolated-test=true",
                "taxido.pricing.google-routes.endpoint=http://127.0.0.1:12345/directions/v2:computeRoutes")
                .run(c->assertThat(c).hasFailed());
    }
    @Test void liveGoogleStaysDisabledEvenWithCentralOptInAndTestProfile() {
        when(usage.routesConfigured()).thenReturn(true);
        runner.withPropertyValues("spring.profiles.active=test","taxido.pricing.routing.provider=GOOGLE",
                "taxido.pricing.google-routes.isolated-test=true","taxido.google.usage.paid-calls-enabled=true").run(c->{
            assertThat(c).hasNotFailed();
            assertThatThrownBy(()->c.getBean(RoutingProvider.class).ownedQuoteRoute(null,null))
                    .isInstanceOf(PricingException.class).hasMessage("Trusted routing is not configured.");
        });
    }

    @Test void localRoutesStartWithoutUsagePolicyOrCoverageApproval(@TempDir Path temp) throws Exception {
        var coverage=Files.writeString(temp.resolve("coverage.json"),"""
                {"cells":[{"regionCode":"TEST","municipalityCode":"TEST_CITY",
                "minLatitude":48,"maxLatitude":49,"minLongitude":17,"maxLongitude":18}]}
                """);
        runner.withPropertyValues(GOOGLE_PROVIDER,"spring.profiles.active=local","server.address=127.0.0.1",
                "taxido.pricing.google-routes.coverage-file="+coverage,
                "taxido.pricing.google-routes.api-key=isolated-test-no-access")
                .run(c->{
                    assertThat(c).hasNotFailed();
                    var routes=c.getBean(RoutingProvider.class);
                    assertThat(routes).isInstanceOf(GoogleRoutesRoutingProvider.class);
                    // Invalid request stops before transport, after the OWNED availability check.
                    assertThatThrownBy(()->routes.ownedQuoteRoute(null,null))
                            .isInstanceOf(PricingException.class).satisfies(failure->assertThat(((PricingException)failure).code()).isEqualTo("ROUTING_INVALID"));
                    verifyNoInteractions(usage,c.getBean(eu.taxido.backend.pricing.application.GoogleQuoteAdmission.class));
                });
    }

    @ParameterizedTest
    @ValueSource(strings={"spring.profiles.active=staging","spring.profiles.active=production",
            "spring.profiles.active=local,test","server.address=0.0.0.0"})
    void liveGoogleRequiresDedicatedLoopbackLocalProfile(String override) {
        when(usage.routesConfigured()).thenReturn(true);
        runner.withPropertyValues(GOOGLE_PROVIDER,"spring.profiles.active=local","server.address=127.0.0.1")
                .withPropertyValues(override).run(c->{
                    assertThat(c).hasNotFailed();
                    assertThatThrownBy(()->c.getBean(RoutingProvider.class).ownedQuoteRoute(null,null))
                            .isInstanceOf(PricingException.class).hasMessage("Trusted routing is not configured.");
                });
    }

    @Test void localGoogleDemoCannotUseOsrmForQuotes() {
        runner.withPropertyValues("spring.profiles.active=local","server.address=127.0.0.1",
                "taxido.pricing.routing.provider=OSRM")
                .run(c->assertThat(c).hasFailed());
    }
}
