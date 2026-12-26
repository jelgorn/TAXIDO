package eu.taxido.backend.identity.application;

import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import eu.taxido.backend.identity.application.IdentityRateLimiter.Operation;
import eu.taxido.backend.identity.application.IdentityService.LoginResult;
import eu.taxido.backend.identity.domain.Account;
import eu.taxido.backend.identity.domain.SessionTransport;
import eu.taxido.backend.identity.infrastructure.TokenSecrets;
import eu.taxido.backend.identity.infrastructure.VerificationCodes;
import eu.taxido.backend.identity.repository.AttemptRepository;
import eu.taxido.backend.identity.repository.IdentityRepository;
import eu.taxido.backend.identity.repository.RegistrationRepository;
import eu.taxido.backend.identity.repository.RegistrationRepository.Registration;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * E-mail address first, account last. A code can be used only together with the secret of the registration it was
 * sent for, so nobody else can spend, replace or guess it. Until the address is proved there is no account, no
 * password and no answer that would tell whether the address already has one.
 */
@Service
public class RegistrationService {

    static final Duration SESSION_TTL = Duration.ofHours(1);
    static final Duration CODE_TTL = Duration.ofMinutes(10);
    static final Duration GRANT_TTL = Duration.ofMinutes(15);
    static final Duration RESEND_AFTER = Duration.ofSeconds(60);

    private final RegistrationRepository registrations;
    private final IdentityRepository accounts;
    private final IdentityService identity;
    private final AttemptRepository counters;
    private final PasswordAttempts attempts;
    private final IdentityRateLimiter limiter;
    private final VerificationCodes codes;
    private final TokenSecrets tokens;
    private final PasswordEncoder passwords;
    private final TransactionTemplate transactions;
    private final Clock clock;

    public RegistrationService(RegistrationRepository registrations, IdentityRepository accounts, IdentityService identity,
                               AttemptRepository counters, PasswordAttempts attempts, IdentityRateLimiter limiter,
                               VerificationCodes codes, TokenSecrets tokens, PasswordEncoder passwords,
                               TransactionTemplate transactions, Clock clock) {
        this.registrations = registrations; this.accounts = accounts; this.identity = identity;
        this.counters = counters; this.attempts = attempts; this.limiter = limiter; this.codes = codes;
        this.tokens = tokens; this.passwords = passwords; this.transactions = transactions; this.clock = clock;
    }

    public Secret start(String email, String address) {
        codes.requireAvailable();
        String normalized = Account.normalizeEmail(email);
        limiter.checkRegistration(normalized, address);
        String token = tokens.generate();
        var now = clock.instant();
        var expiresAt = now.plus(SESSION_TTL);
        transactions.executeWithoutResult(status ->
                registrations.insert(UUID.randomUUID(), normalized, session(token), now, expiresAt));
        return new Secret(token, expiresAt);
    }

    public void resend(String token, String email, String address) {
        codes.requireAvailable();
        String normalized = Account.normalizeEmail(email);
        // Same budget as start. Checked before it is spent, so an impatient tap costs nothing.
        resendable(registrations.find(session(token)), normalized);
        limiter.checkRegistration(normalized, address);
        transactions.executeWithoutResult(status -> registrations.requestCode(
                resendable(registrations.lock(session(token)), normalized).id(), clock.instant()));
    }

    private Registration resendable(Optional<Registration> found, String email) {
        var now = clock.instant();
        var registration = found.filter(value -> value.email().equals(email) && value.expiresAt().isAfter(now)
                && value.failures() < RegistrationRepository.MAX_FAILURES && value.sends() < RegistrationRepository.MAX_SENDS)
                .orElseThrow(RegistrationService::invalidRegistration);
        var wait = Duration.between(now, registration.requestedAt().plus(RESEND_AFTER));
        if (wait.isPositive()) throw IdentityException.rateLimited(wait);
        return registration;
    }

    public Secret verify(String token, String email, String code, String address) {
        codes.requireAvailable();
        String normalized = Account.normalizeEmail(email);
        limiter.check(Operation.VERIFY, normalized, address);
        String grant = tokens.generate();
        var expiresAt = transactions.execute(status -> {
            var now = clock.instant();
            var found = registrations.lock(session(token)).filter(value -> value.email().equals(normalized)
                    && value.expiresAt().isAfter(now) && value.failures() < RegistrationRepository.MAX_FAILURES);
            if (found.isEmpty()) return null;
            var registration = found.get();
            boolean matches = registration.codeHash() != null && registration.codeExpiresAt().isAfter(now)
                    && MessageDigest.isEqual(registration.codeHash(), codes.hash(registration.id(), normalized, code));
            if (!matches) {
                registrations.recordFailure(registration.id());
                return null;
            }
            registrations.grant(registration.id(), completion(grant), now.plus(GRANT_TTL));
            return now.plus(GRANT_TTL);
        });
        // Thrown after commit, so that the wrong code stays counted.
        if (expiresAt == null) throw new IdentityException(HttpStatus.BAD_REQUEST, "INVALID_VERIFICATION",
                "Verification is invalid or no longer available.");
        return new Secret(grant, expiresAt);
    }

    /** Creates the account and signs it in. Never touches an account that already exists. */
    public LoginResult complete(String token, String completionToken, String email, String password, String address,
                                SessionTransport transport) {
        String normalized = Account.normalizeEmail(email);
        limiter.check(Operation.COMPLETE, normalized, address);
        // Password hashing is expensive, so it is done only for a proved address, and outside the transaction.
        granted(registrations.find(session(token)), completionToken, normalized);
        String passwordHash = passwords.encode(password);
        var result = transactions.execute(status -> {
            var registration = granted(registrations.lock(session(token)), completionToken, normalized);
            var now = clock.instant();
            registrations.complete(registration.id(), now);
            UUID account = UUID.randomUUID();
            // Waits for a concurrent registration of the same address; the unique address decides.
            if (!accounts.insertAccount(account, normalized, passwordHash, now)) return null;
            // Failures counted for the address before it had an account were not about this password.
            counters.clear("LOGIN_FAILED_ACCOUNT", tokens.hash(normalized));
            return identity.issueSession(account, transport, attempts.remember(account));
        });
        // The mailbox has been proved, so its owner may learn about the account.
        if (result == null) throw new IdentityException(HttpStatus.CONFLICT, "EMAIL_ALREADY_REGISTERED",
                "An account with this email already exists.");
        return result;
    }

    private Registration granted(Optional<Registration> found, String completionToken, String email) {
        return found.filter(value -> value.email().equals(email) && value.grantHash() != null
                        && value.grantExpiresAt().isAfter(clock.instant())
                        && MessageDigest.isEqual(value.grantHash(), completion(completionToken)))
                .orElseThrow(RegistrationService::invalidRegistration);
    }

    // The prefixes keep the two secrets apart from each other and from every other token.
    private byte[] session(String token) { return tokens.hash("registration:" + token); }
    private byte[] completion(String token) { return tokens.hash("registration-completion:" + token); }

    private static IdentityException invalidRegistration() {
        return new IdentityException(HttpStatus.BAD_REQUEST, "INVALID_REGISTRATION", "Registration is invalid or no longer available.");
    }

    public record Secret(String token, Instant expiresAt) {
        @Override public String toString() { return "Secret[expiresAt=" + expiresAt + "]"; }
    }
}
