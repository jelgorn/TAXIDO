package eu.taxido.backend.dispatch.application;

import java.time.Duration;
import eu.taxido.backend.drivers.application.DriverLocationPolicy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Reuses GPS value rules, without widening AD01 eligibility or changing its defaults. */
@Component
public record RideLocationPolicy(DriverLocationPolicy values) {
    @org.springframework.beans.factory.annotation.Autowired
    public RideLocationPolicy(
            @Value("${taxido.tracking.location.freshness:PT45S}") Duration freshness,
            @Value("${taxido.tracking.location.future-skew:PT2S}") Duration skew,
            @Value("${taxido.tracking.location.max-accuracy-meters:100}") double accuracy,
            @Value("${taxido.tracking.location.min-interval:PT10S}") Duration interval,
            @Value("${taxido.tracking.location.retention:PT5M}") Duration retention) {
        this(new DriverLocationPolicy(freshness,skew,accuracy,interval,retention));
        if(interval.compareTo(freshness)>=0) throw new IllegalArgumentException("Tracking interval must be shorter than freshness");
    }
}
