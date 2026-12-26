package eu.taxido.backend.identity.application;

import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import eu.taxido.backend.identity.application.IdentityRateLimiter.Operation;
import eu.taxido.backend.identity.domain.Account;
import eu.taxido.backend.identity.domain.AccountRole;
import eu.taxido.backend.identity.domain.AuthenticatedIdentity;
import eu.taxido.backend.identity.domain.SessionTransport;
import eu.taxido.backend.identity.infrastructure.TokenSecrets;
import eu.taxido.backend.identity.infrastructure.VerificationCodes;
import eu.taxido.backend.identity.repository.IdentityRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class IdentityService {

    private static final Logger log = LoggerFactory.getLogger(IdentityService.class);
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
    private final PasswordAttempts attempts;

    public IdentityService(IdentityRepository repository, PasswordEncoder passwords, TokenSecrets tokens,
                           IdentityRateLimiter limiter, TransactionTemplate transactions, Clock clock,
                           RefreshSessionService refresh, VerificationCodes codes, PasswordAttempts attempts) {
        this.repository = repository;
        this.passwords = passwords;
        this.tokens = tokens;
        this.limiter = limiter;
        this.transactions = transactions;
        this.clock = clock;
        this.dummyPasswordHash = passwords.encode(tokens.generate());
        this.refresh = refresh;
        this.codes = codes;
        this.attempts = attempts;
    }

    /** Returns the new account, or empty when the address is already taken. Never expose the difference. */
    public Optional<UUID> register(String email, String password, String address) {
        codes.requireAvailable();
        email = Account.normalizeEmail(email);
        limiter.check(Operation.REGISTER, email, address);
        // Also perform password work for duplicates, without replacing their credentials.
        String passwordHash = passwords.encode(password);
        String normalizedEmail = email;
        UUID id = UUID.randomUUID();
        boolean created = Boolean.TRUE.equals(transactions.execute(status -> {
            boolean inserted = repository.insertAccount(id, normalizedEmail, passwordHash, clock.instant());
            queueVerification(normalizedEmail);
            return inserted;
        }));
        return created ? Optional.of(id) : Optional.empty();
    }

    public void resendVerification(String email, String address) {
        codes.requireAvailable();
        String normalized=Account.normalizeEmail(email);
        // Shared with registration: changing endpoint never resets the email/IP sending budget.
        limiter.check(Operation.REGISTER,normalized,address);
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
            if(current.consumedAt()==null && !current.exhausted() && current.sendAttempts()<3
                    && !current.lastRequestedAt().plusSeconds(60).isAfter(now)
                    && (current.issuedAt()==null || !current.issuedAt().plusSeconds(60).isAfter(now))) {
                repository.queueChallenge(current.id(),now);
            }
        }
    }

    public void verifyEmail(String email, String code, String address) {
        codes.requireAvailable();
        String normalizedEmail = Account.normalizeEmail(email);
        limiter.check(Operation.VERIFY, normalizedEmail, address);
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
                    || current.exhausted()) {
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
        return login(email, password, LoginSource.of(address), SessionTransport.MOBILE, false);
    }

    public LoginResult login(String email, String password, LoginSource source, SessionTransport transport) {
        return login(email, password, source, transport, false);
    }

    public LoginResult login(String email, String password, LoginSource source, SessionTransport transport, boolean resumeVerification) {
        String normalizedEmail = Account.normalizeEmail(email);
        var result = transactions.execute(status -> {
            attempts.serialize(normalizedEmail);
            var account = repository.lockAccount(normalizedEmail);
            var attempt = attempts.admit(normalizedEmail, account.map(Account::id).orElse(null), source);
            boolean matches = passwords.matches(password,
                    account.map(Account::passwordHash).orElse(dummyPasswordHash));
            boolean admin = account.isPresent() && repository.roles(account.get().id()).contains(AccountRole.ADMIN);
            var state = matches && account.isPresent() && account.get().hasPassword() ? account.get().state() : null;
            if (state == Account.State.PENDING_VERIFICATION && resumeVerification) {
                attempt.accepted();
                return new LoginResult(null, null, null, null, null, null);
            }
            if (state != Account.State.ACTIVE) {
                attempt.failed();
                if (admin) log.warn("Security event ADMIN_LOGIN_FAILED account={}", account.get().id());
                return null;
            }
            if (admin) log.info("Security event ADMIN_LOGIN account={}", account.get().id());
            return issueSession(account.get().id(), transport, attempt.succeeded());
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

    public void correctPendingEmail(String email, String password, String newEmail, LoginSource source) {
        codes.requireAvailable();
        String original = Account.normalizeEmail(email), replacement = Account.normalizeEmail(newEmail);
        limiter.check(Operation.REGISTER, replacement, source.address());
        transactions.execute(status -> {
            attempts.serialize(original);
            var account = repository.lockAccount(original);
            if (!passwordAccepted(original, password, account, source)
                    || account.get().state() != Account.State.PENDING_VERIFICATION) return false;
            var challenge = repository.lockChallenge(account.get().id());
            var now = clock.instant();
            if (challenge.isPresent() && challenge.get().windowExpiresAt().isAfter(now)
                    && (challenge.get().exhausted() || challenge.get().sendAttempts() >= 3)) return false;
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
            return issueSession(accountId, SessionTransport.WEB, null);
        });
    }

    /** Counts the attempt. True only for an existing account with this password. */
    private boolean passwordAccepted(String email, String password, Optional<Account> account, LoginSource source) {
        var attempt = attempts.admit(email, account.map(Account::id).orElse(null), source);
        boolean matches = passwords.matches(password, account.map(Account::passwordHash).orElse(dummyPasswordHash))
                && account.isPresent() && account.get().hasPassword();
        if (matches) attempt.accepted();
        else attempt.failed();
        return matches;
    }

    private LoginResult issueSession(UUID account, SessionTransport transport, String device) {
        var now = clock.instant();
        String token = tokens.generate();
        var expiresAt = now.plus(TOKEN_TTL);
        var credential = refresh.start(account, transport, now);
        repository.insertSession(UUID.randomUUID(), account, credential.familyId(), tokens.hash(token), now, expiresAt);
        return new LoginResult(token, expiresAt, credential.token(), credential.expiresAt(), account, device);
    }

    public void reauthenticate(AuthenticatedIdentity actor, String password, LoginSource source) {
        boolean valid = Boolean.TRUE.equals(transactions.execute(status -> {
            attempts.serialize(actor.email());
            var account = repository.lockAccount(actor.accountId());
            return passwordAccepted(actor.email(), password, account, source)
                    && account.get().state() == Account.State.ACTIVE
                    && repository.hasActiveSession(actor.accountId(), actor.sessionId(), clock.instant());
        }));
        if (!valid) throw new IdentityException(HttpStatus.UNAUTHORIZED, "REAUTH_REQUIRED", "Confirm your current sign-in method.");
    }

    public void logout(AuthenticatedIdentity identity) {
        refresh.logout(identity);
    }

    public record LoginResult(String token, Instant expiresAt, String refreshToken, Instant refreshExpiresAt, UUID accountId, String device) {
        @Override
        public String toString() {
            return "LoginResult[expiresAt=" + expiresAt + "]";
        }
    }
}
