package eu.taxido.backend.pricing.application;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("taxido.google.usage")
public record GoogleUsageSettings(@DefaultValue("false") boolean paidCallsEnabled, String billingScope,
        @DefaultValue Routes routes, @DefaultValue Matrix matrix, @DefaultValue OwnedQuote ownedQuote) {
    public record OwnedQuote(@DefaultValue("5") int maxRequests, @DefaultValue("PT60S") Duration window) {
        boolean valid() {
            return maxRequests >= 1 && maxRequests < 10000 && window != null
                    && window.compareTo(Duration.ofSeconds(1)) >= 0 && window.compareTo(Duration.ofHours(1)) <= 0;
        }
    }
    public record Routes(Long dailyLimit, Long monthlyLimit, Long dailyOwnedReserve, Long monthlyOwnedReserve) {
        boolean valid() {
            return dailyLimit != null && monthlyLimit != null && dailyOwnedReserve != null && monthlyOwnedReserve != null
                    && dailyOwnedReserve >= 0 && dailyOwnedReserve <= dailyLimit
                    && monthlyOwnedReserve >= 0 && monthlyOwnedReserve <= monthlyLimit;
        }
    }

    public record Matrix(Long dailyElementLimit, Long monthlyElementLimit) {
        boolean valid() {
            return dailyElementLimit != null && monthlyElementLimit != null
                    && dailyElementLimit >= 0 && monthlyElementLimit >= 0;
        }
    }

    boolean configured() {
        return paidCallsEnabled && billingScope != null && billingScope.matches("[a-z][a-z0-9-]{0,62}");
    }
}
