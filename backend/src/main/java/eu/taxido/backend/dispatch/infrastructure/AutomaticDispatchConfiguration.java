package eu.taxido.backend.dispatch.infrastructure;

import java.time.Clock;
import java.util.List;
import eu.taxido.backend.dispatch.application.AutomaticDispatchSettings;
import eu.taxido.backend.dispatch.application.DriverPickupEtaProvider;
import eu.taxido.backend.pricing.application.GoogleCallBudget;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import tools.jackson.databind.ObjectMapper;

@Configuration(proxyBeanMethods=false)
@EnableConfigurationProperties({AutomaticDispatchSettings.class,OsrmDispatchSettings.class,eu.taxido.backend.dispatch.application.AutomaticOrchestrationSettings.class,
        eu.taxido.backend.dispatch.application.GeographicDiscoverySettings.class})
public class AutomaticDispatchConfiguration {
    @Bean DriverPickupEtaProvider pickupEtaProvider(AutomaticDispatchSettings settings,Clock clock,Environment environment,
            GoogleCallBudget budget,MeterRegistry metrics,OsrmDispatchSettings osrm) {
        if(settings.isolatedTest() && !environment.acceptsProfiles(Profiles.of("test"))) throw new IllegalArgumentException("Matrix stub requires the test profile");
        if(!settings.enabled() || settings.provider().equals("DISABLED")) return (pickup,candidates,deadline)->new DriverPickupEtaProvider.EtaBatch(DriverPickupEtaProvider.Outcome.PROVIDER_DISABLED,List.of());
        if(settings.provider().equals("OSRM")) return new OsrmTableEtaProvider(settings,osrm,clock,new ObjectMapper(),metrics);
        return new GoogleRouteMatrixEtaProvider(settings,clock,new ObjectMapper(),budget,metrics);
    }
}
