package eu.taxido.backend.identity.application;

import java.time.Clock;
import java.util.UUID;

import eu.taxido.backend.identity.domain.Account;
import eu.taxido.backend.identity.domain.AuthenticatedIdentity;
import eu.taxido.backend.identity.infrastructure.TokenSecrets;
import eu.taxido.backend.identity.repository.ExternalIdentityRepository;
import eu.taxido.backend.identity.repository.IdentityRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class GoogleIdentityService {
    private final ExternalIdentityRepository external;
    private final IdentityRepository accounts;
    private final IdentityService identity;
    private final RefreshSessionService sessions;
    private final TransactionTemplate transactions;
    private final TokenSecrets tokens;
    private final Clock clock;

    public GoogleIdentityService(ExternalIdentityRepository external, IdentityRepository accounts, IdentityService identity,
            RefreshSessionService sessions, TransactionTemplate transactions, TokenSecrets tokens, Clock clock) {
        this.external = external; this.accounts = accounts; this.identity = identity; this.sessions = sessions;
        this.transactions = transactions; this.tokens = tokens; this.clock = clock;
    }

    /** Only invoked with claims from Spring's successfully validated OIDC ID token. */
    public IdentityService.LoginResult login(String subject, String email) {
        requireSubject(subject);
        return transactions.execute(status -> {
            external.lockSubject(subject);
            var bound = external.account(subject);
            UUID account;
            if (bound.isPresent()) {
                account = bound.get();
                active(account);
                // Unlink may have completed while waiting on the account lock.
                if (!external.account(subject).filter(account::equals).isPresent()) throw conflict();
            } else {
                String normalized = Account.normalizeEmail(email);
                if (normalized == null || normalized.length() > 254 || !normalized.matches("[\\x21-\\x7E]+") || !normalized.matches("[^@]+@[^@]+")) {
                    throw new IdentityException(HttpStatus.BAD_REQUEST, "GOOGLE_EMAIL_UNSUPPORTED", "Email cannot be used for a new account.");
                }
                account = UUID.randomUUID();
                // Never adopt an existing account on email collision, including pending/disabled accounts.
                if (!accounts.insertExternalAccount(account, normalized, clock.instant())) {
                    throw new IdentityException(HttpStatus.CONFLICT, "GOOGLE_LINK_REQUIRED", "Sign in with the existing method and explicitly link Google.");
                }
                external.insert(account, subject, clock.instant());
                audit(account, subject, "ACCOUNT_CREATED");
            }
            external.authenticated(subject, clock.instant());
            audit(account, subject, "LOGIN");
            return identity.loginVerifiedAccount(account);
        });
    }

    public void link(String subject, AuthenticatedIdentity actor) {
        requireSubject(subject);
        transactions.executeWithoutResult(status -> {
            external.lockSubject(subject);
            requireSession(actor);
            var owner = external.account(subject);
            if (owner.isPresent() || external.subject(actor.accountId()).isPresent()) throw conflict();
            external.insert(actor.accountId(), subject, clock.instant());
            audit(actor.accountId(), subject, "LINKED");
        });
    }

    public IdentityService.LoginResult unlink(AuthenticatedIdentity actor, String password, LoginSource source) {
        // Password setup for Google-only accounts is deliberately not smuggled into password reset.
        if (!methods(actor).password()) throw new IdentityException(HttpStatus.CONFLICT, "LAST_LOGIN_METHOD", "Keep another working sign-in method before disconnecting Google.");
        identity.reauthenticate(actor, password, source);
        return transactions.execute(status -> {
            var account = requireSession(actor);
            if (!account.hasPassword()) throw new IdentityException(HttpStatus.CONFLICT, "LAST_LOGIN_METHOD", "Keep another working sign-in method.");
            var subject = external.subject(actor.accountId()).orElseThrow(GoogleIdentityService::conflict);
            external.unlink(actor.accountId());
            audit(actor.accountId(), subject, "UNLINKED");
            // Sessions established using a removed provider must not remain usable. Keep this fresh password proof signed in.
            sessions.revokeAllForAccount(actor.accountId());
            return identity.loginVerifiedAccount(actor.accountId());
        });
    }

    public Methods methods(AuthenticatedIdentity actor) {
        return transactions.execute(status -> {
            var account = requireSession(actor);
            return new Methods(account.hasPassword(), external.subject(actor.accountId()).isPresent());
        });
    }

    private Account requireSession(AuthenticatedIdentity actor) {
        var account = active(actor.accountId());
        if (!accounts.hasActiveSession(actor.accountId(), actor.sessionId(), clock.instant())) {
            throw new IdentityException(HttpStatus.UNAUTHORIZED, "REAUTH_REQUIRED", "Sign in again before linking.");
        }
        return account;
    }

    private Account active(UUID id) {
        return accounts.lockAccount(id).filter(account -> account.state() == Account.State.ACTIVE)
                .orElseThrow(() -> new IdentityException(HttpStatus.UNAUTHORIZED, "ACCOUNT_NOT_ELIGIBLE", "Account is not available."));
    }

    private void audit(UUID account, String subject, String event) { external.audit(account, tokens.hash("GOOGLE:" + subject), event, clock.instant()); }
    private static void requireSubject(String subject) {
        if (subject == null || !subject.matches("[\\x21-\\x7E]{1,255}")) throw new IdentityException(HttpStatus.BAD_REQUEST, "GOOGLE_INVALID_IDENTITY", "Google identity is invalid.");
    }
    private static IdentityException conflict() { return new IdentityException(HttpStatus.CONFLICT, "GOOGLE_LINK_CONFLICT", "Google is already linked or the method changed."); }
    public record Methods(boolean password, boolean google) { }
}
