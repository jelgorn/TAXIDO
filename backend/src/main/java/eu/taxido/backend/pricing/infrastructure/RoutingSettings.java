package eu.taxido.backend.pricing.infrastructure;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("taxido.pricing.routing")
public record RoutingSettings(@DefaultValue("DISABLED") Provider provider) {
    public enum Provider {DISABLED,GOOGLE,OSRM}
}
