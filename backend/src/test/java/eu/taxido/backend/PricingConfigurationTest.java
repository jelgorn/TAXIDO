package eu.taxido.backend;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import eu.taxido.backend.identity.application.IdentityAccountAccess;
import eu.taxido.backend.pricing.application.PricingException;
import eu.taxido.backend.pricing.application.PublicAvailability;
import eu.taxido.backend.pricing.application.QuoteService;
import eu.taxido.backend.pricing.domain.RoutingProvider;
import eu.taxido.backend.pricing.infrastructure.GoogleRoutesRoutingProvider;
import eu.taxido.backend.pricing.infrastructure.PricingConfiguration;
import eu.taxido.backend.pricing.repository.PricingRepository;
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
    private final ApplicationContextRunner runner=new ApplicationContextRunner()
            .withInitializer(c->c.getBeanFactory().setConversionService(ApplicationConversionService.getSharedInstance()))
            .withBean(eu.taxido.backend.pricing.application.QuoteRateLimiter.class,()->mock(eu.taxido.backend.pricing.application.QuoteRateLimiter.class))
            .withBean(eu.taxido.backend.pricing.application.GoogleUsageTelemetry.class,()->mock(eu.taxido.backend.pricing.application.GoogleUsageTelemetry.class))
            .withBean(eu.taxido.backend.pricing.application.PricedOffers.class,()->mock(eu.taxido.backend.pricing.application.PricedOffers.class))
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
    @Test void isolatedModeNeverReachesTheRealGoogleEndpoint() {
        runner.withPropertyValues("spring.profiles.active=test",GOOGLE_PROVIDER,"taxido.pricing.google-routes.isolated-test=true",
                "taxido.pricing.google-routes.api-key=isolated-test-no-access").run(c->assertThat(c).hasFailed());
    }
    @ParameterizedTest @ValueSource(strings={"spring.profiles.active=local","spring.profiles.active=staging","spring.profiles.active=production"})
    void aValidKeyIsTheOnlyActivationStepInEveryEnvironment(String profile) {
        runner.withPropertyValues(GOOGLE_PROVIDER,profile,"taxido.pricing.google-routes.api-key=isolated-test-no-access").run(c->{
            assertThat(c).hasNotFailed();
            var routes=c.getBean(RoutingProvider.class);
            assertThat(routes).isInstanceOf(GoogleRoutesRoutingProvider.class);
            assertThat(routes.supportsPlaces()).isTrue();
        });
    }
    @Test void googleWithoutAKeyFailsStartup() {
        runner.withPropertyValues(GOOGLE_PROVIDER).run(c->assertThat(c).hasFailed());
    }

    @Test void localGoogleDemoCannotUseOsrmForQuotes() {
        runner.withPropertyValues("spring.profiles.active=local","server.address=127.0.0.1",
                "taxido.pricing.routing.provider=OSRM")
                .run(c->assertThat(c).hasFailed());
    }
}
