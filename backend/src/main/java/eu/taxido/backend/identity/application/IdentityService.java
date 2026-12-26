package eu.taxido.backend.identity.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import eu.taxido.backend.identity.domain.Account;
import eu.taxido.backend.identity.domain.AccountRole;
import eu.taxido.backend.identity.domain.AuthenticatedIdentity;
import eu.taxido.backend.identity.domain.SessionTransport;
import eu.taxido.backend.identity.infrastructure.TokenSecrets;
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
    private final TransactionTemplate transactions;
    private final Clock clock;
    private final String dummyPasswordHash;
    private final RefreshSessionService refresh;
    private final PasswordAttempts attempts;

    public IdentityService(IdentityRepository repository, PasswordEncoder passwords, TokenSecrets tokens,
                           TransactionTemplate transactions, Clock clock, RefreshSessionService refresh, PasswordAttempts attempts) {
        this.repository = repository;
        this.passwords = passwords;
        this.tokens = tokens;
        this.transactions = transactions;
        this.clock = clock;
        this.dummyPasswordHash = passwords.encode(tokens.generate());
        this.refresh = refresh;
        this.attempts = attempts;
    }

    public LoginResult login(String email, String password, String address) {
        return login(email, password, LoginSource.of(address), SessionTransport.MOBILE);
    }

    public LoginResult login(String email, String password, LoginSource source, SessionTransport transport) {
        String normalizedEmail = Account.normalizeEmail(email);
        var result = transactions.execute(status -> {
            attempts.serialize(normalizedEmail);
            var account = repository.lockAccount(normalizedEmail);
            var attempt = attempts.admit(normalizedEmail, account.map(Account::id).orElse(null), source);
            boolean matches = passwords.matches(password,
                    account.map(Account::passwordHash).orElse(dummyPasswordHash));
            boolean admin = account.isPresent() && repository.roles(account.get().id()).contains(AccountRole.ADMIN);
            var state = matches && account.isPresent() && account.get().hasPassword() ? account.get().state() : null;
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
        return result;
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

    LoginResult issueSession(UUID account, SessionTransport transport, String device) {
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
