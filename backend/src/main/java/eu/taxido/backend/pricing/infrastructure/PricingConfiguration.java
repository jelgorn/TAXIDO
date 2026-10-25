package eu.taxido.backend.pricing.infrastructure;

import eu.taxido.backend.pricing.application.PricingException;
import eu.taxido.backend.pricing.domain.RoutingProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import java.nio.file.Path;
import tools.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;

@Configuration(proxyBeanMethods=false)
@EnableConfigurationProperties(OsrmSettings.class)
public class PricingConfiguration {
    @Bean @ConditionalOnMissingBean(RoutingProvider.class)
    RoutingProvider unavailableRouting(OsrmSettings settings) {
        if(settings.enabled()) {
            var mapper=new ObjectMapper();
            return new OsrmRoutingProvider(settings,new PilotCoverage(Path.of(settings.coverageFile()),mapper),mapper);
        }
        return request->{throw new PricingException(HttpStatus.SERVICE_UNAVAILABLE,"ROUTING_UNAVAILABLE","Trusted routing is not configured.");};
    }
}
