package eu.taxido.backend.pricing.application;

import java.time.Duration;
import java.util.UUID;

import eu.taxido.backend.identity.application.IdentityRateLimiter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;

/** Per-account abuse protection for routed quotes, not a Google spending quota. */
@Component
public class QuoteRateLimiter {
    private final IdentityRateLimiter identity;
    private final GoogleUsageTelemetry telemetry;
    private final int maximum;
    private final Duration window;

    public QuoteRateLimiter(IdentityRateLimiter identity, GoogleUsageTelemetry telemetry,
            @Value("${taxido.pricing.quote-rate-limit.max-requests:5}") int maximum,
            @Value("${taxido.pricing.quote-rate-limit.window:PT60S}") Duration window) {
        if (maximum < 1 || maximum >= 10000 || window == null
                || window.compareTo(Duration.ofSeconds(1)) < 0 || window.compareTo(Duration.ofHours(1)) > 0) {
            throw new IllegalArgumentException("Invalid quote rate limit");
        }
        this.identity = identity;
        this.telemetry = telemetry;
        this.maximum = maximum;
        this.window = window;
    }

    public void admit(UUID account) {
        if (account == null) {
            telemetry.account("unavailable");
            throw unavailable();
        }
        boolean allowed;
        try {
            allowed = identity.admitGoogleQuote(account, maximum, window);
        } catch (DataAccessException | TransactionException failure) {
            telemetry.account("unavailable");
            throw unavailable();
        }
        telemetry.account(allowed ? "allowed" : "limit");
        if (!allowed) {
            throw new PricingException(HttpStatus.TOO_MANY_REQUESTS, "ROUTING_RATE_LIMITED", "Routing request limit reached. Try again later.");
        }
    }

    private static PricingException unavailable() {
        return new PricingException(HttpStatus.SERVICE_UNAVAILABLE, "ROUTING_UNAVAILABLE", "Trusted routing is unavailable.");
    }
}
