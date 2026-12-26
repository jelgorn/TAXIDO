package eu.taxido.backend.operations.application;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Recovery thresholds. None of them ever finishes, cancels or charges a started ride. */
@ConfigurationProperties("taxido.recovery")
public record RecoveryPolicy(
        @DefaultValue("PT2M") Duration unreachableAfter,
        @DefaultValue("PT10M") Duration releaseAssignedAfter,
        @DefaultValue("PT15M") Duration releaseArrivedAfter,
        @DefaultValue("PT5M") Duration signalLostAfter,
        @DefaultValue("PT45M") Duration pickupOverdueAfter,
        @DefaultValue("PT4H") Duration rideOverdueAfter) {
    public RecoveryPolicy {
        for(var value:new Duration[]{unreachableAfter,releaseAssignedAfter,releaseArrivedAfter,signalLostAfter,pickupOverdueAfter,rideOverdueAfter})
            if(value.isNegative() || value.compareTo(Duration.ofSeconds(1))<0 || value.compareTo(Duration.ofDays(2))>0)
                throw new IllegalArgumentException("Recovery thresholds must be between one second and two days");
        if(releaseAssignedAfter.compareTo(unreachableAfter)<0 || releaseArrivedAfter.compareTo(unreachableAfter)<0)
            throw new IllegalArgumentException("A driver must be reported unreachable before the assignment is released");
    }
}
