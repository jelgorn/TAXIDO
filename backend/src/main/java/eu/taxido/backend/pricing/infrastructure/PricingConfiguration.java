package eu.taxido.backend.pricing.infrastructure;

import eu.taxido.backend.pricing.application.PricingException;
import eu.taxido.backend.pricing.application.GoogleCallBudget;
import eu.taxido.backend.pricing.domain.RoutingProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import java.nio.file.Path;
import tools.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

@Configuration(proxyBeanMethods=false)
@EnableConfigurationProperties({OsrmSettings.class,GoogleRoutesSettings.class,RoutingSettings.class})
@org.springframework.context.annotation.Import(GoogleCallBudget.class)
public class PricingConfiguration {
    @Bean @ConditionalOnMissingBean(RoutingProvider.class)
    RoutingProvider unavailableRouting(RoutingSettings routing,OsrmSettings osrm,GoogleRoutesSettings google,Environment environment,GoogleCallBudget sharedBudget) {
        var mapper=new ObjectMapper();
        return switch(routing.provider()) {
            case DISABLED -> request->{throw new PricingException(HttpStatus.SERVICE_UNAVAILABLE,"ROUTING_UNAVAILABLE","Trusted routing is not configured.");};
            case OSRM -> new OsrmRoutingProvider(osrm,new PilotCoverage(Path.of(osrm.coverageFile()),mapper),mapper);
            case GOOGLE -> {
                if(google.isolatedTest() && !environment.acceptsProfiles(Profiles.of("test","routes-stub"))) {
                    throw new IllegalArgumentException("Isolated Google Routes endpoints require an explicit test profile.");
                }
                yield new GoogleRoutesRoutingProvider(google,new PilotCoverage(Path.of(google.coverageFile()),mapper),mapper,sharedBudget);
            }
        };
    }
}
