package eu.taxido.backend.bookings.application;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Limits and their reasons: docs/product/booking-rules.md, "Integrita jazdy". */
@ConfigurationProperties("taxido.rides.integrity")
public record RideIntegritySettings(@DefaultValue("500") int nearbyRadiusMeters,@DefaultValue("100") int stationaryRadiusMeters,
                                    @DefaultValue("50") int maxSpeedMetersPerSecond,@DefaultValue("30") int sampleMaxAgeSeconds) {
    public RideIntegritySettings {
        if(nearbyRadiusMeters<150 || nearbyRadiusMeters>2000 || stationaryRadiusMeters<50 || stationaryRadiusMeters>150
                || maxSpeedMetersPerSecond<40 || maxSpeedMetersPerSecond>100 || sampleMaxAgeSeconds<1 || sampleMaxAgeSeconds>60) {
            throw new IllegalArgumentException("Invalid ride integrity settings");
        }
    }
}
