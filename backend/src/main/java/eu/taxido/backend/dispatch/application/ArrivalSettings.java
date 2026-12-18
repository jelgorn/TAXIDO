package eu.taxido.backend.dispatch.application;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("taxido.dispatch.arrival")
public record ArrivalSettings(@DefaultValue("100") int radiusMeters,@DefaultValue("30") int maxAgeSeconds,
                              @DefaultValue("50") int maxAccuracyMeters) {
    public ArrivalSettings {
        if(radiusMeters<50 || radiusMeters>150 || maxAgeSeconds<1 || maxAgeSeconds>30
                || maxAccuracyMeters<1 || maxAccuracyMeters>50) {
            throw new IllegalArgumentException("Invalid driver arrival geography settings");
        }
    }
}
