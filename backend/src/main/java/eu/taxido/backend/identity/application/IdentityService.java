package eu.taxido.backend.identity.application;

import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import eu.taxido.backend.identity.domain.Account;
import eu.taxido.backend.identity.domain.AuthenticatedIdentity;
import eu.taxido.backend.identity.domain.SessionTransport;
import eu.taxido.backend.identity.infrastructure.TokenSecrets;
import eu.taxido.backend.identity.infrastructure.VerificationCodes;
import eu.taxido.backend.identity.repository.IdentityRepository;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class IdentityService {

    private static final Duration TOKEN_TTL = Duration.ofMinutes(15);

    private final IdentityRepository repository;
    private final PasswordEncoder passwords;
    private final TokenSecrets tokens;
    private final IdentityRateLimiter limiter;
    private final TransactionTemplate transactions;
    private final Clock clock;
    private final String dummyPasswordHash;
    private final RefreshSessionService refresh;
    private final VerificationCodes codes;

    public IdentityService(IdentityRepository repository, PasswordEncoder passwords, TokenSecrets tokens,
                           IdentityRateLimiter limiter, TransactionTemplate transactions, Clock clock,
                           RefreshSessionService refresh, VerificationCodes codes) {
        this.repository = repository;
        this.passwords = passwords;
        this.tokens = tokens;
        this.limiter = limiter;
        this.transactions = transactions;
        this.clock = clock;
        this.dummyPasswordHash = passwords.encode(tokens.generate());
        this.refresh = refresh;
        this.codes = codes;
    }

    /** Returns the new account, or empty when the address is already taken. Never expose the difference. */
    public java.util.Optional<UUID> register(String email, String password, String address) {
        codes.requireAvailable();
        email = Account.normalizeEmail(email);
        limiter.check("REGISTER", email, address);
        // Also perform password work for duplicates, without replacing their credentials.
        String passwordHash = passwords.encode(password);
        String normalizedEmail = email;
        UUID id = UUID.randomUUID();
        boolean created = Boolean.TRUE.equals(transactions.execute(status -> {
            boolean inserted = repository.insertAccount(id, normalizedEmail, passwordHash, clock.instant());
            queueVerification(normalizedEmail);
            return inserted;
        }));
        return created ? java.util.Optional.of(id) : java.util.Optional.empty();
    }

    public void resendVerification(String email, String address) {
        codes.requireAvailable();
        String normalized=Account.normalizeEmail(email);
        // Shared with registration: changing endpoint never resets the email/IP sending budget.
        limiter.check("REGISTER",normalized,address);
        transactions.executeWithoutResult(status -> queueVerification(normalized));
    }

    private void queueVerification(String email) {
        var account=repository.lockAccount(email);
        if(account.isEmpty() || account.get().state()!=Account.State.PENDING_VERIFICATION || !account.get().hasPassword()) return;
        var now=clock.instant();
        var challenge=repository.lockChallenge(account.get().id());
        if(challenge.isEmpty() || !challenge.get().windowExpiresAt().isAfter(now)) {
            repository.replaceChallenge(account.get().id(),tokens.hash(tokens.generate()),now,now.plusSeconds(600));
        } else {
            var current=challenge.get();
            if(current.consumedAt()==null && current.failedAttempts()<5 && current.sendAttempts()<3
                    && !current.lastRequestedAt().plusSeconds(60).isAfter(now)
                    && (current.issuedAt()==null || !current.issuedAt().plusSeconds(60).isAfter(now))) {
                repository.queueChallenge(current.id(),now);
            }
        }
    }

    public void verifyEmail(String email, String code, String address) {
        codes.requireAvailable();
        String normalizedEmail = Account.normalizeEmail(email);
        limiter.check("VERIFY", normalizedEmail, address);
        boolean verified = Boolean.TRUE.equals(transactions.execute(status -> {
            var now = clock.instant();
            var account = repository.lockAccount(normalizedEmail);
            if (account.isEmpty() || account.get().state() != Account.State.PENDING_VERIFICATION) {
                return false;
            }
            var challenge = repository.lockChallenge(account.get().id());
            if (challenge.isEmpty()) {
                return false;
            }
            var current = challenge.get();
            if (current.consumedAt() != null || current.issuedAt()==null || !current.expiresAt().isAfter(now)
                    || current.failedAttempts() >= 5) {
                return false;
            }
            if (!MessageDigest.isEqual(current.tokenHash(), codes.hash(account.get().id(),current.id(),code))) {
                repository.recordVerificationFailure(current.id());
                return false;
            }
            repository.verifyAccount(account.get().id(), current.id(), now);
            return true;
        }));
        if (!verified) {
            throw new IdentityException(HttpStatus.BAD_REQUEST, "INVALID_VERIFICATION",
                    "Verification is invalid or no longer available.");
        }
    }

    public LoginResult login(String email, String password, String address) {
        return login(email, password, address, SessionTransport.MOBILE);
    }

    public LoginResult login(String email, String password, String address, SessionTransport transport) {
        return login(email, password, address, transport, false);
    }

    public LoginResult login(String email, String password, String address, SessionTransport transport, boolean resumeVerification) {
        String normalizedEmail = Account.normalizeEmail(email);
        limiter.check("LOGIN", normalizedEmail, address);
        var result = transactions.execute(status -> {
            var account = repository.lockAccount(normalizedEmail);
            boolean matches = passwords.matches(password,
                    account.map(Account::passwordHash).orElse(dummyPasswordHash));
            if (matches && account.isPresent() && account.get().hasPassword()
                    && account.get().state() == Account.State.PENDING_VERIFICATION && resumeVerification) {
                return new LoginResult(null, null, null, null, null);
            }
            if (!matches || account.isEmpty() || !account.get().hasPassword() || account.get().state() != Account.State.ACTIVE) {
                return null;
            }
            return issueSession(account.get().id(), transport);
        });
        if (result == null) {
            throw new IdentityException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS",
                    "Unable to sign in with these credentials.");
        }
        if (result.token() == null) {
            throw new IdentityException(HttpStatus.FORBIDDEN, "EMAIL_VERIFICATION_REQUIRED", "Verify your email before signing in.");
        }
        return result;
    }

    public void correctPendingEmail(String email, String password, String newEmail, String address) {
        codes.requireAvailable();
        String original = Account.normalizeEmail(email), replacement = Account.normalizeEmail(newEmail);
        limiter.check("LOGIN", original, address);
        limiter.check("REGISTER", replacement, address);
        transactions.execute(status -> {
            var account = repository.lockAccount(original);
            boolean matches = passwords.matches(password, account.map(Account::passwordHash).orElse(dummyPasswordHash));
            if (!matches || account.isEmpty() || !account.get().hasPassword()
                    || account.get().state() != Account.State.PENDING_VERIFICATION) return false;
            var challenge = repository.lockChallenge(account.get().id());
            var now = clock.instant();
            if (challenge.isPresent() && challenge.get().windowExpiresAt().isAfter(now)
                    && (challenge.get().failedAttempts() >= 5 || challenge.get().sendAttempts() >= 3)) return false;
            if (!repository.correctPendingEmail(account.get().id(), replacement)) return false;
            // Preserve the account's attempt/send window; editing the address cannot reset its budget.
            if (challenge.isEmpty() || !challenge.get().windowExpiresAt().isAfter(now)) {
                queueVerification(replacement);
            } else {
                var current = challenge.get();
                var next = current.lastRequestedAt().plusSeconds(60);
                if (current.issuedAt() != null && current.issuedAt().plusSeconds(60).isAfter(next)) next = current.issuedAt().plusSeconds(60);
                repository.queueChallenge(current.id(), next.isAfter(now) ? next : now);
            }
            return true;
        });
    }

    /** Trusted identity proof from the validated OIDC flow only; never exposed as an HTTP command. */
    public LoginResult loginVerifiedAccount(UUID accountId) {
        return transactions.execute(status -> {
            var account = repository.lockAccount(accountId);
            if (account.isEmpty() || account.get().state() != Account.State.ACTIVE) {
                throw new IdentityException(HttpStatus.UNAUTHORIZED, "ACCOUNT_NOT_ELIGIBLE", "Account is not available.");
            }
            return issueSession(accountId, SessionTransport.WEB);
        });
    }

    private LoginResult issueSession(UUID account, SessionTransport transport) {
        var now = clock.instant();
        String token = tokens.generate();
        var expiresAt = now.plus(TOKEN_TTL);
        var credential = refresh.start(account, transport, now);
        repository.insertSession(UUID.randomUUID(), account, credential.familyId(), tokens.hash(token), now, expiresAt);
        return new LoginResult(token, expiresAt, credential.token(), credential.expiresAt(), account);
    }

    public void reauthenticate(AuthenticatedIdentity actor, String password, String address) {
        limiter.check("REAUTH", actor.email(), address);
        boolean valid = Boolean.TRUE.equals(transactions.execute(status -> {
            var account = repository.lockAccount(actor.accountId());
            boolean matches = passwords.matches(password, account.map(Account::passwordHash).orElse(dummyPasswordHash));
            return matches && account.isPresent() && account.get().hasPassword()
                    && account.get().state() == Account.State.ACTIVE
                    && repository.hasActiveSession(actor.accountId(), actor.sessionId(), clock.instant());
        }));
        if (!valid) throw new IdentityException(HttpStatus.UNAUTHORIZED, "REAUTH_REQUIRED", "Confirm your current sign-in method.");
    }

    public void logout(AuthenticatedIdentity identity) {
        refresh.logout(identity);
    }

    public record LoginResult(String token, Instant expiresAt, String refreshToken, Instant refreshExpiresAt,UUID accountId) {
        @Override
        public String toString() {
            return "LoginResult[expiresAt=" + expiresAt + "]";
        }
    }
}
