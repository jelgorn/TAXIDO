package eu.taxido.backend.identity.application;

import java.time.Clock;
import java.time.Duration;
import java.util.UUID;
import java.util.function.Supplier;

import static eu.taxido.backend.identity.application.LoginSource.network;

import eu.taxido.backend.identity.infrastructure.TokenSecrets;
import eu.taxido.backend.identity.repository.AttemptRepository;
import eu.taxido.backend.identity.repository.IdentityRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class IdentityRateLimiter {

    private static final Duration QUARTER = Duration.ofMinutes(15);
    private static final Duration HOUR = Duration.ofHours(1);
    private static final Logger log = LoggerFactory.getLogger(IdentityRateLimiter.class);
    private final int mailsPerHour;
    private final IdentityRepository repository;
    private final AttemptRepository attempts;
    private final TokenSecrets tokens;
    private final TransactionTemplate transactions;
    private final Clock clock;

    public IdentityRateLimiter(IdentityRepository repository, AttemptRepository attempts, TokenSecrets tokens,
                               TransactionTemplate transactions, Clock clock,
                               @Value("${taxido.identity.mails-per-hour:300}") int mailsPerHour) {
        if (mailsPerHour < 1 || mailsPerHour > 9999) throw new IllegalArgumentException("Identity mail budget must be 1 to 9999 per hour");
        this.mailsPerHour = mailsPerHour;
        this.repository = repository;
        this.attempts = attempts;
        this.tokens = tokens;
        this.transactions = transactions;
        this.clock = clock;
    }

    /** Endpoints which act on an address somebody typed in. The budget belongs to the caller, never to that address. */
    public enum Operation {
        VERIFY(60, 15), COMPLETE(60, 10), RESET_REQUEST(20, 3);

        private final int perAddress;
        private final int perEmail;

        Operation(int perAddress, int perEmail) {
            this.perAddress = perAddress;
            this.perEmail = perEmail;
        }
    }

    /**
     * Every start and resend may cost one e-mail. The caps for the address and for the whole service hold however many
     * networks take part, and are the same for taken and free addresses. When the service budget runs low, single
     * networks get less of it, so that a few of them cannot use up the rest.
     */
    public void checkRegistration(String email, String address) {
        var level = new int[1];
        limit(() -> {
            var now = clock.instant();
            var all = attempts.attempts("REGISTER_ALL", tokens.hash("all"), now);
            if (all.attempts() >= mailsPerHour) return Duration.between(now, all.expiresAt());
            var refused = over("REGISTER_IP", network(address), QUARTER, all.attempts() * 2 < mailsPerHour ? 20 : 3);
            if (refused == null) refused = over("REGISTER_SOURCE", email + "\n" + network(address), HOUR, 3);
            if (refused == null) refused = over("REGISTER_ADDRESS_HOUR", email, HOUR, 10);
            if (refused == null) refused = over("REGISTER_ADDRESS_DAY", email, Duration.ofDays(1), 30);
            if (refused != null) return refused;
            // Counted last: everybody shares this row. Requests that passed the first look together are decided here.
            var used = attempts.count("REGISTER_ALL", tokens.hash("all"), now, now.plus(HOUR));
            level[0] = used.attempts();
            return used.attempts() > mailsPerHour ? Duration.between(now, used.expiresAt()) : null;
        });
        if (level[0] == (mailsPerHour + 1) / 2 || level[0] == mailsPerHour)
            log.warn("Security event REGISTRATION_MAIL_BUDGET used={} limit={}", level[0], mailsPerHour);
    }

    /** Somebody who already has an account is told so by mail at most once a day. */
    public boolean noticeDue(String email) {
        return attempts.attempts("REGISTER_NOTICE", tokens.hash(email), clock.instant()).attempts() == 0;
    }

    public void noticeSent(String email) {
        transactions.executeWithoutResult(status -> over("REGISTER_NOTICE", email, Duration.ofDays(1), 1));
    }

    /** Reset mail goes only to existing accounts, so its budget is spent and refused away from the request. */
    public boolean resetMailAvailable() {
        return attempts.attempts("RESET_MAIL_ALL", tokens.hash("all"), clock.instant()).attempts() < mailsPerHour;
    }

    public void resetMailClaimed() {
        var now = clock.instant();
        if (attempts.count("RESET_MAIL_ALL", tokens.hash("all"), now, now.plus(HOUR)).attempts() == mailsPerHour)
            log.warn("Security event RESET_MAIL_BUDGET limit={}", mailsPerHour);
    }

    public void check(Operation operation, String email, String address) {
        limit(() -> {
            var refused = over(operation + "_IP", network(address), QUARTER, operation.perAddress);
            return refused != null ? refused
                    : over(operation + "_SOURCE", email + "\n" + network(address), HOUR, operation.perEmail);
        });
    }

    /**
     * Every active device renews its session once in 15 minutes, so many people behind one address are normal.
     * 3000 leaves a threefold reserve for the target of 1000 drivers; only invalid tokens are limited tightly.
     */
    public void checkRefresh(String address) {
        limit(() -> {
            var now = clock.instant();
            var failures = attempts.attempts("REFRESH_FAILED_IP", tokens.hash(network(address)), now);
            return failures.attempts() >= 60 ? Duration.between(now, failures.expiresAt())
                    : over("REFRESH_IP", network(address), QUARTER, 3000);
        });
    }

    public void refreshFailed(String address) {
        transactions.executeWithoutResult(status -> over("REFRESH_FAILED_IP", network(address), QUARTER, 60));
    }

    public void checkGoogle(String address) {
        limit(() -> over("GOOGLE_IP", network(address), QUARTER, 60));
    }

    public void checkResetConfirm(String token, String address) {
        limit(() -> {
            var refused = over("RESET_CONFIRM_IP", network(address), QUARTER, 30);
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
