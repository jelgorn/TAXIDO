package eu.taxido.backend;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import eu.taxido.backend.identity.application.IdentityAccountAccess;
import eu.taxido.backend.pricing.application.GoogleUsageBudget;
import eu.taxido.backend.pricing.application.PricingException;
import eu.taxido.backend.pricing.application.PublicAvailability;
import eu.taxido.backend.pricing.application.QuoteService;
import eu.taxido.backend.pricing.domain.RouteRequest;
import eu.taxido.backend.pricing.domain.RoutingProvider;
import eu.taxido.backend.pricing.infrastructure.GoogleRoutesRoutingProvider;
import eu.taxido.backend.pricing.infrastructure.OsrmRoutingProvider;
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
    @Test void explicitOsrmUsesMetricsWithoutConsultingGoogle(@TempDir Path temp) throws Exception {
        var coverage=Files.writeString(temp.resolve("coverage.json"),"""
                {"approvalReference":"A3_TEST_ONLY","cells":[{"regionCode":"TEST","municipalityCode":"TEST_CITY",
                "minLatitude":48,"maxLatitude":49,"minLongitude":17,"maxLongitude":18}]}
                """);
        runner.withBean(MeterRegistry.class,SimpleMeterRegistry::new)
                .withPropertyValues("spring.profiles.active=local","taxido.pricing.routing.provider=OSRM","taxido.pricing.osrm.base-url=http://127.0.0.1:15000",
                        "taxido.pricing.osrm.allowed-addresses=127.0.0.1","taxido.pricing.osrm.allow-loopback=true",
                        "taxido.pricing.osrm.coverage-file="+coverage)
                .run(c->{
                    assertThat(c).hasNotFailed();
                    assertThat(c.getBean(RoutingProvider.class)).isInstanceOf(OsrmRoutingProvider.class);
                    assertThatThrownBy(()->c.getBean(RoutingProvider.class).route(null)).isInstanceOf(PricingException.class);
                    assertThat(c.getBean(MeterRegistry.class).get("taxido.pricing.routing.duration")
                            .tags("provider","osrm","outcome","ROUTING_INVALID").timer().count()).isEqualTo(1);
                    verifyNoInteractions(usage);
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

    @Test void localDemoWiresGoogleButRejectsV2QuoteBeforeBudgetOrTransport(@TempDir Path temp) throws Exception {
        when(usage.routesConfigured()).thenReturn(true);
        var coverage=Files.writeString(temp.resolve("coverage.json"),"""
                {"approvalReference":"OFFLINE_WIRING_TEST","cells":[{"regionCode":"TEST","municipalityCode":"TEST_CITY",
                "minLatitude":48,"maxLatitude":49,"minLongitude":17,"maxLongitude":18}]}
                """);
        runner.withPropertyValues(GOOGLE_PROVIDER,"spring.profiles.active=local","server.address=127.0.0.1",
                "TAXIDO_LOCAL_GOOGLE_DEMO=confirm-local-google-demo","TAXIDO_LOCAL_GOOGLE_APPROVED_SCOPE=routes-transient",
                "taxido.pricing.google-routes.coverage-file="+coverage,
                "taxido.pricing.google-routes.api-key=isolated-test-no-access")
                .run(c->{
                    assertThat(c).hasNotFailed();
                    var provider=c.getBean(RoutingProvider.class);
                    assertThat(provider).isInstanceOf(GoogleRoutesRoutingProvider.class);
                    var request=new RouteRequest(
                            new RouteRequest.Point(new BigDecimal("48.1"),new BigDecimal("17.1")),
                            new RouteRequest.Point(new BigDecimal("48.2"),new BigDecimal("17.2")),List.of());
                    org.mockito.Mockito.clearInvocations(usage);
                    assertThatThrownBy(()->provider.ownedQuoteRoute(request,UUID.randomUUID()))
                            .isInstanceOfSatisfying(PricingException.class,
                                    failure->assertThat(failure.code()).isEqualTo("ROUTING_UNAVAILABLE"));
                    verifyNoInteractions(usage,c.getBean(eu.taxido.backend.pricing.application.GoogleQuoteAdmission.class));
                    org.mockito.Mockito.verify(c.getBean(eu.taxido.backend.pricing.application.GoogleUsageTelemetry.class))
                            .rejected(eu.taxido.backend.pricing.application.GoogleUsageTelemetry.Unit.ROUTES_HTTP_ATTEMPT,"quote_storage_unapproved");
                });
    }

    @ParameterizedTest
    @ValueSource(strings={"spring.profiles.active=staging","spring.profiles.active=production",
            "spring.profiles.active=local,test","server.address=0.0.0.0","TAXIDO_LOCAL_GOOGLE_DEMO=false",
            "TAXIDO_LOCAL_GOOGLE_APPROVED_SCOPE=","TAXIDO_LOCAL_GOOGLE_APPROVED_SCOPE=matrix-transient"})
    void liveGoogleRequiresExplicitLoopbackLocalDemo(String override) {
        when(usage.routesConfigured()).thenReturn(true);
        runner.withPropertyValues(GOOGLE_PROVIDER,"spring.profiles.active=local","server.address=127.0.0.1",
                "TAXIDO_LOCAL_GOOGLE_DEMO=confirm-local-google-demo","TAXIDO_LOCAL_GOOGLE_APPROVED_SCOPE=routes-transient")
                .withPropertyValues(override).run(c->{
                    assertThat(c).hasNotFailed();
                    assertThatThrownBy(()->c.getBean(RoutingProvider.class).ownedQuoteRoute(null,null))
                            .isInstanceOf(PricingException.class).hasMessage("Trusted routing is not configured.");
                });
    }

    @Test void localGoogleDemoCannotUseOsrmForQuotes() {
        runner.withPropertyValues("spring.profiles.active=local","server.address=127.0.0.1",
                "TAXIDO_LOCAL_GOOGLE_DEMO=confirm-local-google-demo","taxido.pricing.routing.provider=OSRM")
                .run(c->assertThat(c).getFailure().hasRootCauseMessage("OSRM requires an isolated local or test runtime."));
    }
}
