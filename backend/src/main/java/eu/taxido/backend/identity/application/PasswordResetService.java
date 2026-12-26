package eu.taxido.backend.identity.application;

import java.time.Clock;
import java.time.Duration;

import eu.taxido.backend.identity.domain.Account;
import eu.taxido.backend.identity.infrastructure.TokenSecrets;
import eu.taxido.backend.identity.infrastructure.PasswordResetLinks;
import eu.taxido.backend.identity.repository.IdentityRepository;
import eu.taxido.backend.identity.repository.PasswordResetRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class PasswordResetService {

    private static final Logger log = LoggerFactory.getLogger(PasswordResetService.class);
    private final PasswordResetRepository resets;
    private final IdentityRepository identities;
    private final RefreshSessionService sessions;
    private final IdentityRateLimiter limiter;
    private final TokenSecrets tokens;
    private final PasswordEncoder passwords;
    private final TransactionTemplate transactions;
    private final Clock clock;
    private final Duration ttl;
    private final String dummyHash;
    private final PasswordResetLinks links;
    private final PasswordAttempts attempts;

    public PasswordResetService(PasswordResetRepository resets, IdentityRepository identities,
            RefreshSessionService sessions, IdentityRateLimiter limiter, TokenSecrets tokens,
            PasswordEncoder passwords, TransactionTemplate transactions, Clock clock,
            @Value("${taxido.identity.password-reset.token-ttl:PT15M}") Duration ttl, PasswordResetLinks links,
            PasswordAttempts attempts) {
        if (ttl.isNegative() || ttl.isZero()) throw new IllegalArgumentException("Password reset TTL must be positive");
        this.resets = resets;
        this.identities = identities;
        this.sessions = sessions;
        this.limiter = limiter;
        this.tokens = tokens;
        this.passwords = passwords;
        this.transactions = transactions;
        this.clock = clock;
        this.ttl = ttl;
        this.links = links;
        this.attempts = attempts;
        this.dummyHash = passwords.encode(tokens.generate());
    }

    public void request(String email, String address) {
        links.requireAvailable();
        String normalized = Account.normalizeEmail(email);
        limiter.check(IdentityRateLimiter.Operation.RESET_REQUEST, normalized, address);
        // Same password work for existing, unknown and ineligible addresses; SMTP stays outside HTTP.
        passwords.matches(tokens.generate(), dummyHash);
        transactions.executeWithoutResult(status -> {
            var account = identities.lockAccount(normalized);
            if (account.isPresent() && account.get().state() == Account.State.ACTIVE && account.get().hasPassword()) {
                var now = clock.instant();
                resets.createIfAvailable(account.get().id(), tokens.hash(tokens.generate()), now, now.plus(ttl));
            }
        });
        log.info("Password reset request processed"); // No email, token, IP or account-existence outcome.
    }

    /** @return the token by which this device is recognised at its next sign-in. */
    public String confirm(String token, String newPassword, String address) {
        limiter.checkResetConfirm(token, address);
        String passwordHash = passwords.encode(newPassword);
        String device = transactions.execute(status -> {
            byte[] hash = tokens.hash(token);
            var candidate = resets.findByHash(hash);
            if (candidate.isEmpty()) return null;
            var account = identities.lockAccount(candidate.get().accountId());
            if (account.isEmpty() || account.get().state() != Account.State.ACTIVE || !account.get().hasPassword()) return null;
            var locked = resets.lockByHash(hash);
            var now = clock.instant();
            if (locked.isEmpty() || locked.get().consumed() || locked.get().failures() >= 5
                    || !locked.get().expiresAt().isAfter(now)) return null;
            if (passwords.matches(newPassword, account.get().passwordHash())) {
                resets.fail(locked.get().id());
                return null;
            }
            resets.changePasswordAndConsume(account.get().id(), passwordHash, now);
            // REQUIRED joins this same transaction; account is already locked, matching login/refresh order.
            sessions.revokeAllForAccount(account.get().id());
            return attempts.resetTo(account.get().id(), account.get().email(), address);
        });
        if (device == null) {
            log.info("Password reset confirmation rejected");
            throw new IdentityException(HttpStatus.BAD_REQUEST, "INVALID_RESET", "Password reset is invalid or no longer available.");
        }
        log.info("Password reset completed; account sessions revoked");
        return device;
    }
}
