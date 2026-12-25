package eu.taxido.backend.pricing.infrastructure;

import eu.taxido.backend.pricing.application.PricingException;
import eu.taxido.backend.pricing.application.GoogleUsageTelemetry;
import eu.taxido.backend.pricing.application.QuoteRateLimiter;
import eu.taxido.backend.pricing.application.RoutingEnvironment;
import eu.taxido.backend.pricing.domain.RoutingProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import tools.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.core.env.Environment;

@Configuration(proxyBeanMethods=false)
@EnableConfigurationProperties({GoogleRoutesSettings.class,RoutingSettings.class})
public class PricingConfiguration {
    @Bean @ConditionalOnMissingBean(RoutingProvider.class)
    RoutingProvider unavailableRouting(RoutingSettings routing,GoogleRoutesSettings google,Environment environment,
            QuoteRateLimiter rateLimiter,GoogleUsageTelemetry telemetry) {
        if(google.isolatedTest() && !RoutingEnvironment.isolatedGoogleFixture(environment,"test")
                && !RoutingEnvironment.isolatedGoogleFixture(environment,"routes-stub")) {
            throw new IllegalArgumentException("Isolated Google Routes endpoints require an isolated test profile.");
        }
        RoutingProvider disabled=request->{throw new PricingException(HttpStatus.SERVICE_UNAVAILABLE,"ROUTING_UNAVAILABLE","Trusted routing is not configured.");};
        var mapper=new ObjectMapper();
        return switch(routing.provider()) {
            case DISABLED -> disabled;
            case GOOGLE -> new GoogleRoutesRoutingProvider(google,mapper,rateLimiter,telemetry,
                    !environment.getProperty("taxido.dispatch.geography.zones-enabled",Boolean.class,false));
        };
    }
}
