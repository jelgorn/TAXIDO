package eu.taxido.backend.pricing.infrastructure;

import eu.taxido.backend.pricing.application.PricingException;
import eu.taxido.backend.pricing.application.GoogleCallBudget;
import eu.taxido.backend.pricing.application.GoogleUsageBudget;
import eu.taxido.backend.pricing.application.GoogleUsageSettings;
import eu.taxido.backend.pricing.application.GoogleQuoteAdmission;
import eu.taxido.backend.pricing.application.GoogleUsageTelemetry;
import eu.taxido.backend.pricing.application.RoutingEnvironment;
import static eu.taxido.backend.pricing.application.GoogleUsageTelemetry.Unit.ROUTES_HTTP_ATTEMPT;
import java.nio.file.Path;
import eu.taxido.backend.pricing.domain.RoutingProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import tools.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.core.env.Environment;

@Configuration(proxyBeanMethods=false)
@EnableConfigurationProperties({GoogleRoutesSettings.class,RoutingSettings.class,GoogleUsageSettings.class})
@org.springframework.context.annotation.Import(GoogleCallBudget.class)
public class PricingConfiguration {
    @Bean @ConditionalOnMissingBean(RoutingProvider.class)
    RoutingProvider unavailableRouting(RoutingSettings routing,GoogleRoutesSettings google,Environment environment,
            GoogleCallBudget sharedBudget,GoogleUsageBudget usage,GoogleQuoteAdmission admission,GoogleUsageTelemetry telemetry) {
        if(google.isolatedTest() && !RoutingEnvironment.isolatedGoogleFixture(environment,"test")
                && !RoutingEnvironment.isolatedGoogleFixture(environment,"routes-stub")) {
            throw new IllegalArgumentException("Isolated Google Routes endpoints require an isolated test profile.");
        }
        RoutingProvider disabled=request->{throw new PricingException(HttpStatus.SERVICE_UNAVAILABLE,"ROUTING_UNAVAILABLE","Trusted routing is not configured.");};
        var mapper=new ObjectMapper();
        return switch(routing.provider()) {
            case DISABLED -> disabled;
            case GOOGLE -> {
                boolean local = RoutingEnvironment.localDevelopment(environment) && !google.isolatedTest();
                boolean enabled = google.isolatedTest()
                        ? !GoogleRoutesRoutingProvider.ENDPOINT.equals(google.endpoint())
                        : RoutingEnvironment.liveGoogleScopeApproved(environment,"routes-transient");
                if(!enabled || (!local && !usage.routesConfigured())) {
                    yield request->{telemetry.rejected(ROUTES_HTTP_ATTEMPT,"disabled");return disabled.route(request);};
                }
                boolean placesEnabled = (google.isolatedTest() || local
                        && environment.getProperty("TAXIDO_LOCAL_PLACES_BOOKING_APPROVED",Boolean.class,false)
                        && usage.routesConfigured() && usage.matrixConfigured())
                        && !environment.getProperty("taxido.dispatch.geography.zones-enabled",Boolean.class,false);
                var hostedCoverage=local || google.isolatedTest()?null:new PilotCoverage(Path.of(google.coverageFile()),mapper);
                yield new GoogleRoutesRoutingProvider(google,mapper,sharedBudget,usage,admission,telemetry,local,placesEnabled,
                        hostedCoverage==null?request->null:hostedCoverage::validateHosted);
            }
        };
    }
}
