package eu.taxido.backend.pricing.application;

import java.util.UUID;

import eu.taxido.backend.identity.application.IdentityRateLimiter;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;

@Component
public class GoogleQuoteAdmission {
    private final IdentityRateLimiter identity;
    private final GoogleUsageSettings settings;
    private final GoogleUsageTelemetry telemetry;

    public GoogleQuoteAdmission(IdentityRateLimiter identity, GoogleUsageSettings settings, GoogleUsageTelemetry telemetry) {
        this.identity = identity;
        this.settings = settings;
        this.telemetry = telemetry;
    }

    public void admit(UUID account) {
        var policy = settings.ownedQuote();
        if (account == null || !policy.valid()) {
            telemetry.account("unavailable");
            throw unavailable();
        }
        boolean allowed;
        try {
            allowed = identity.admitGoogleQuote(account, policy.maxRequests(), policy.window());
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
