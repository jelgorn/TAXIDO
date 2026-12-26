package eu.taxido.backend.identity.application;

import java.time.Clock;
import java.time.Duration;
import java.util.UUID;
import java.util.function.Supplier;

import eu.taxido.backend.identity.infrastructure.TokenSecrets;
import eu.taxido.backend.identity.repository.AttemptRepository;
import eu.taxido.backend.identity.repository.IdentityRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class IdentityRateLimiter {

    private static final Duration QUARTER = Duration.ofMinutes(15);
    private final IdentityRepository repository;
    private final AttemptRepository attempts;
    private final TokenSecrets tokens;
    private final TransactionTemplate transactions;
    private final Clock clock;

    public IdentityRateLimiter(IdentityRepository repository, AttemptRepository attempts, TokenSecrets tokens,
                               TransactionTemplate transactions, Clock clock) {
        this.repository = repository;
        this.attempts = attempts;
        this.tokens = tokens;
        this.transactions = transactions;
        this.clock = clock;
    }

    /** Endpoints which act on an address somebody typed in. The budget belongs to the caller, never to that address. */
    public enum Operation {
        REGISTER(20, 3), VERIFY(60, 5), RESET_REQUEST(20, 3);

        private final int perAddress;
        private final int perEmail;

        Operation(int perAddress, int perEmail) {
            this.perAddress = perAddress;
            this.perEmail = perEmail;
        }
    }

    public void check(Operation operation, String email, String address) {
        limit(() -> {
            var refused = over(operation + "_IP", address, QUARTER, operation.perAddress);
            return refused != null ? refused
                    : over(operation + "_SOURCE", email + "\n" + address, Duration.ofHours(1), operation.perEmail);
        });
    }

    /**
     * Every active device renews its session once in 15 minutes, so many people behind one address are normal.
     * 3000 leaves a threefold reserve for the target of 1000 drivers; only invalid tokens are limited tightly.
     */
    public void checkRefresh(String address) {
        limit(() -> {
            var now = clock.instant();
            var failures = attempts.attempts("REFRESH_FAILED_IP", tokens.hash(address), now);
            return failures.attempts() >= 60 ? Duration.between(now, failures.expiresAt())
                    : over("REFRESH_IP", address, QUARTER, 3000);
        });
    }

    public void refreshFailed(String address) {
        transactions.executeWithoutResult(status -> over("REFRESH_FAILED_IP", address, QUARTER, 60));
    }

    public void checkGoogle(String address) {
        limit(() -> over("GOOGLE_IP", address, QUARTER, 60));
    }

    public void checkResetConfirm(String token, String address) {
        limit(() -> {
            var refused = over("RESET_CONFIRM_IP", address, QUARTER, 30);
            return refused != null ? refused : over("RESET_CONFIRM_TOKEN", token, QUARTER, 10);
        });
    }

    private Duration over(String scope, String subject, Duration window, int limit) {
        var now = clock.instant();
        var current = attempts.count(scope, tokens.hash(subject), now, now.plus(window));
        return current.attempts() > limit ? Duration.between(now, current.expiresAt()) : null;
    }

    private void limit(Supplier<Duration> check) {
        var retryAfter = transactions.execute(status -> check.get());
        // Throw only after commit so rejected attempts do not roll back the counters.
        if (retryAfter != null) throw IdentityException.rateLimited(retryAfter);
    }

    public boolean admitGoogleQuote(UUID accountId, int limit, Duration window) {
        if (accountId == null || limit < 1 || limit >= 10000 || window == null
                || window.compareTo(Duration.ofSeconds(1)) < 0 || window.compareTo(Duration.ofHours(1)) > 0) {
            throw new IllegalArgumentException("Invalid Google quote admission policy");
        }
        byte[] subject = tokens.hash("google-quote-account:" + accountId);
        return Boolean.TRUE.equals(transactions.execute(status -> {
            var now = repository.boundedRateLimitTime();
            return attempts.count("GOOGLE_QUOTE_ACCOUNT", subject, now, now.plus(window)).attempts() <= limit;
        }));
    }
}
