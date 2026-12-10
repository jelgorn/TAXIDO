package eu.taxido.backend.dispatch.infrastructure;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import eu.taxido.backend.bookings.application.DispatchPickup;
import eu.taxido.backend.dispatch.application.AutomaticDispatchSettings;
import eu.taxido.backend.dispatch.application.DriverPickupEtaProvider;
import eu.taxido.backend.pricing.application.GoogleCallBudget;
import eu.taxido.backend.pricing.application.GoogleUsageBudget;
import eu.taxido.backend.pricing.application.GoogleUsageTelemetry;
import eu.taxido.backend.pricing.application.RoutingEnvironment;
import static eu.taxido.backend.pricing.application.GoogleUsageTelemetry.Unit.MATRIX_ELEMENT;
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
            GoogleCallBudget budget,MeterRegistry metrics,OsrmDispatchSettings osrm,GoogleUsageBudget usage,GoogleUsageTelemetry telemetry) {
        if(settings.isolatedTest() && !environment.acceptsProfiles(Profiles.of("test"))) throw new IllegalArgumentException("Matrix stub requires the test profile");
        if(settings.enabled() && settings.provider().equals("OSRM")) {
            RoutingEnvironment.requireIsolatedOsrm(environment);
            return new OsrmTableEtaProvider(settings,osrm,clock,new ObjectMapper(),metrics);
        }
        if(settings.enabled() && settings.provider().equals("GOOGLE")) {
            boolean enabled = settings.isolatedTest()
                    ? !GoogleRouteMatrixEtaProvider.ENDPOINT.equals(settings.endpoint())
                    : RoutingEnvironment.liveGoogleScopeApproved(environment,"matrix-transient");
            if(enabled && usage.matrixConfigured()) {
                if(!settings.isolatedTest() && !settings.routingPreference().equals("TRAFFIC_AWARE")) {
                    throw new IllegalArgumentException("Live Google Matrix requires the approved Pro SKU.");
                }
                return new GoogleRouteMatrixEtaProvider(settings,clock,new ObjectMapper(),budget,metrics,usage,telemetry);
            }
        }
        return new DriverPickupEtaProvider() {
            @Override public boolean dispatchEnabled() {return false;}
            @Override public EtaBatch estimate(DispatchPickup pickup,List<LocationSnapshot> candidates,Instant deadline) {
                if(settings.enabled() && settings.provider().equals("GOOGLE")) telemetry.rejected(MATRIX_ELEMENT,"disabled");
                return new EtaBatch(Outcome.PROVIDER_DISABLED,List.of());
            }
            @Override public EtaBatch estimate(DispatchPickup pickup,List<LocationSnapshot> candidates,Instant deadline,AttemptBudget budget) {
                return estimate(pickup,candidates,deadline);
            }
        };
    }
}
