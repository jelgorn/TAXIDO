package eu.taxido.backend.identity.application;

import java.time.Clock;
import java.time.Duration;
import java.util.UUID;

import eu.taxido.backend.identity.infrastructure.TokenSecrets;
import eu.taxido.backend.identity.repository.IdentityRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class IdentityRateLimiter {

    private final IdentityRepository repository;
    private final TokenSecrets tokens;
    private final TransactionTemplate transactions;
    private final Clock clock;

    public IdentityRateLimiter(IdentityRepository repository, TokenSecrets tokens,
                               TransactionTemplate transactions, Clock clock) {
        this.repository = repository;
        this.tokens = tokens;
        this.transactions = transactions;
        this.clock = clock;
    }

    public void check(String operation, String email, String address) {
        boolean allowed = Boolean.TRUE.equals(transactions.execute(status -> {
            var now = clock.instant();
            int ipLimit = switch (operation) {
                case "REGISTER" -> 20;
                case "LOGIN", "REAUTH" -> 30;
                case "VERIFY" -> 60;
                case "RESET_REQUEST" -> 20;
                default -> throw new IllegalArgumentException("Unknown identity operation");
            };
            if (repository.consumeLimit(operation + "_IP", tokens.hash(address), now,
                    now.plus(Duration.ofMinutes(15))) > ipLimit) {
                return false;
            }
            int emailLimit = switch (operation) {
                case "REGISTER" -> 3;
                case "LOGIN", "REAUTH" -> 5;
                case "RESET_REQUEST" -> 3;
                case "VERIFY" -> 5;
                default -> 10;
            };
            var window = operation.equals("REGISTER") || operation.equals("RESET_REQUEST") || operation.equals("VERIFY")
                    ? Duration.ofHours(1) : Duration.ofMinutes(15);
            return repository.consumeLimit(operation + "_EMAIL", tokens.hash(email), now,
                    now.plus(window)) <= emailLimit;
        }));
        // Throw only after commit so rejected attempts do not roll back the counters.
        if (!allowed) {
            throw new IdentityException(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED",
                    "Too many attempts. Try again later.");
        }
    }

    public void checkRefresh(String address) {
        boolean allowed = Boolean.TRUE.equals(transactions.execute(status -> {
            var now = clock.instant();
            return repository.consumeLimit("REFRESH_IP", tokens.hash(address), now,
                    now.plus(Duration.ofMinutes(15))) <= 60;
        }));
        if (!allowed) {
            throw new IdentityException(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED", "Too many attempts. Try again later.");
        }
    }

    public void checkGoogle(String address) {
        boolean allowed = Boolean.TRUE.equals(transactions.execute(status -> {
            var now = clock.instant();
            return repository.consumeLimit("GOOGLE_IP", tokens.hash(address), now, now.plus(Duration.ofMinutes(15))) <= 60;
        }));
        if (!allowed) throw new IdentityException(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED", "Too many attempts. Try again later.");
    }

    public boolean admitGoogleQuote(UUID accountId, int limit, Duration window) {
        if (accountId == null || limit < 1 || limit >= 10000 || window == null
                || window.compareTo(Duration.ofSeconds(1)) < 0 || window.compareTo(Duration.ofHours(1)) > 0) {
            throw new IllegalArgumentException("Invalid Google quote admission policy");
        }
        byte[] subject = tokens.hash("google-quote-account:" + accountId);
        return Boolean.TRUE.equals(transactions.execute(status -> {
            var now = repository.boundedRateLimitTime();
            return repository.consumeLimit("GOOGLE_QUOTE_ACCOUNT", subject, now, now.plus(window)) <= limit;
        }));
    }

    public void checkResetConfirm(String token, String address) {
        boolean allowed = Boolean.TRUE.equals(transactions.execute(status -> {
            var now = clock.instant();
            var expiry = now.plus(Duration.ofMinutes(15));
            if (repository.consumeLimit("RESET_CONFIRM_IP", tokens.hash(address), now, expiry) > 30) return false;
            return repository.consumeLimit("RESET_CONFIRM_TOKEN", tokens.hash(token), now, expiry) <= 10;
        }));
        if (!allowed) {
            throw new IdentityException(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED", "Too many attempts. Try again later.");
        }
    }
}
