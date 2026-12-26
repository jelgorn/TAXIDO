package eu.taxido.backend.bookings.application;

import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** How long a customer has to decide about a replacement driver before the booking expires and the hold is released. */
@Component
public class RecoverySettings {
    private final Duration replacementDecisionTimeout;
    public RecoverySettings(@Value("${taxido.recovery.replacement-decision-timeout:PT10M}") Duration replacementDecisionTimeout) {
        if(replacementDecisionTimeout.compareTo(Duration.ofSeconds(1))<0 || replacementDecisionTimeout.compareTo(Duration.ofHours(1))>0)
            throw new IllegalArgumentException("Replacement decision timeout must be between one second and one hour");
        this.replacementDecisionTimeout=replacementDecisionTimeout;
    }
    public Duration replacementDecisionTimeout() {return replacementDecisionTimeout;}
}
