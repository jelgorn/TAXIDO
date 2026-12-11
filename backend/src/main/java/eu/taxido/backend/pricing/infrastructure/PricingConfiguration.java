package eu.taxido.backend.pricing.infrastructure;

import eu.taxido.backend.pricing.application.PricingException;
import eu.taxido.backend.pricing.application.GoogleCallBudget;
import eu.taxido.backend.pricing.application.GoogleUsageBudget;
import eu.taxido.backend.pricing.application.GoogleUsageSettings;
import eu.taxido.backend.pricing.application.GoogleQuoteAdmission;
import eu.taxido.backend.pricing.application.GoogleUsageTelemetry;
import eu.taxido.backend.pricing.application.RoutingEnvironment;
import static eu.taxido.backend.pricing.application.GoogleUsageTelemetry.Unit.ROUTES_HTTP_ATTEMPT;
import eu.taxido.backend.pricing.domain.RoutingProvider;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import java.nio.file.Path;
import tools.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.core.env.Environment;

@Configuration(proxyBeanMethods=false)
@EnableConfigurationProperties({OsrmSettings.class,GoogleRoutesSettings.class,RoutingSettings.class,GoogleUsageSettings.class})
@org.springframework.context.annotation.Import(GoogleCallBudget.class)
public class PricingConfiguration {
    @Bean @ConditionalOnMissingBean(RoutingProvider.class)
    RoutingProvider unavailableRouting(RoutingSettings routing,OsrmSettings osrm,GoogleRoutesSettings google,Environment environment,
            GoogleCallBudget sharedBudget,GoogleUsageBudget usage,GoogleQuoteAdmission admission,GoogleUsageTelemetry telemetry,
            ObjectProvider<MeterRegistry> metrics) {
        if(google.isolatedTest() && !RoutingEnvironment.isolatedGoogleFixture(environment,"test")
                && !RoutingEnvironment.isolatedGoogleFixture(environment,"routes-stub")) {
            throw new IllegalArgumentException("Isolated Google Routes endpoints require an isolated test profile.");
        }
        RoutingProvider disabled=request->{throw new PricingException(HttpStatus.SERVICE_UNAVAILABLE,"ROUTING_UNAVAILABLE","Trusted routing is not configured.");};
        var mapper=new ObjectMapper();
        return switch(routing.provider()) {
            case DISABLED -> disabled;
            case OSRM -> {
                RoutingEnvironment.requireIsolatedOsrm(environment);
                yield new OsrmRoutingProvider(osrm,new PilotCoverage(Path.of(osrm.coverageFile()),mapper),mapper,metrics.getObject());
            }
            case GOOGLE -> {
                boolean enabled = google.isolatedTest()
                        ? !GoogleRoutesRoutingProvider.ENDPOINT.equals(google.endpoint())
                        : RoutingEnvironment.liveGoogleScopeApproved(environment,"routes-transient");
                if(!enabled || !usage.routesConfigured()) {
                    yield request->{telemetry.rejected(ROUTES_HTTP_ATTEMPT,"disabled");return disabled.route(request);};
                }
                yield new GoogleRoutesRoutingProvider(google,new PilotCoverage(Path.of(google.coverageFile()),mapper),mapper,sharedBudget,usage,admission,telemetry);
            }
        };
    }
}
