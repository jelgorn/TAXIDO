package eu.taxido.backend.dispatch.application;

import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public record TrackingGrantPolicy(boolean enabled,Duration lease,Duration renewal) {
    @org.springframework.beans.factory.annotation.Autowired
    public TrackingGrantPolicy(@Value("${taxido.tracking.grant.enabled:false}") boolean enabled,
            @Value("${taxido.tracking.grant.lease:PT45S}") Duration lease,
            @Value("${taxido.tracking.grant.renewal:PT15S}") Duration renewal) {
        if (renewal.getNano()!=0 || lease.getNano()!=0 || renewal.compareTo(Duration.ofSeconds(1))<0 || lease.compareTo(renewal.multipliedBy(2))<0
                || lease.compareTo(Duration.ofMinutes(2))>0) {
            throw new IllegalArgumentException("Invalid tracking grant lease and renewal intervals");
        }
        this.enabled=enabled;
        this.lease=lease;
        this.renewal=renewal;
    }
}
