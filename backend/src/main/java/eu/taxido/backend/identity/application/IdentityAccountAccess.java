package eu.taxido.backend.identity.application;

import java.util.UUID;
import java.time.Clock;
import java.time.Instant;

import eu.taxido.backend.identity.domain.Account;
import eu.taxido.backend.identity.domain.AccountRole;
import eu.taxido.backend.identity.domain.AuthenticatedIdentity;
import eu.taxido.backend.identity.repository.IdentityRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Public account eligibility boundary for domain modules; never exposes credentials or persistence. */
@Service
public class IdentityAccountAccess {

    private final IdentityRepository identities;
    private final Clock clock;

    public IdentityAccountAccess(IdentityRepository identities, Clock clock) {
        this.identities = identities;
        this.clock = clock;
    }

    public boolean isActiveCustomer(UUID accountId) {
        return identities.isActiveCustomer(accountId);
    }

    /** Minimal payer contact for server-owned payment creation; never supplied by a client payload. */
    @Transactional(propagation = Propagation.MANDATORY)
    public String paymentEmail(UUID accountId) {
        requireActiveCustomer(accountId);
        return identities.lockAccount(accountId).orElseThrow(this::forbidden).email();
    }

    public void requireActiveCustomer(UUID accountId) {
        if (!isActiveCustomer(accountId)) throw forbidden();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void lockActiveCustomer(UUID accountId) {
        var account = identities.lockAccount(accountId);
        if (account.isEmpty() || account.get().state() != Account.State.ACTIVE
                || !identities.roles(accountId).contains(AccountRole.CUSTOMER)) throw forbidden();
    }

    /** Quote creation serializes Identity writers while allowing tariff actor FK KEY SHARE checks. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockActiveCustomerForQuote(UUID accountId) {
        var account = identities.lockAccountWithoutKeyUpdate(accountId);
        if (account.isEmpty() || account.get().state() != Account.State.ACTIVE
                || !identities.roles(accountId).contains(AccountRole.CUSTOMER)) throw forbidden();
    }

    private IdentityException forbidden() {
        return new IdentityException(HttpStatus.FORBIDDEN, "FORBIDDEN", "An active customer account is required.");
    }

    /** Internal provenance for ride GPS; never exposes a credential. */
    public UUID currentSessionId() {
        requireAuthenticatedAccount();
        return ((AuthenticatedIdentity)SecurityContextHolder.getContext().getAuthentication().getPrincipal()).sessionId();
    }
    public boolean activeDriverSession(UUID accountId,UUID sessionId) {
        return identities.isActiveDriver(accountId) && identities.hasActiveSession(accountId,sessionId,clock.instant());
    }

    public record SessionScope(UUID account, UUID session, AccountRole role) { }

    @Transactional(propagation=Propagation.MANDATORY)
    public Instant lockSessionExpiry(SessionScope scope) {
        return identities.lockSessionExpiry(scope.account(),scope.session(),scope.role()).orElseThrow(()->
                new IdentityException(HttpStatus.FORBIDDEN,"FORBIDDEN","An active account session is required."));
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public Instant lockDriverSessionExpiry(UUID account,UUID session) {
        return lockSessionExpiry(new SessionScope(account,session,AccountRole.DRIVER));
    }

    @Transactional(readOnly=true,timeout=3)
    public java.util.Set<SessionScope> liveSessions(java.util.List<SessionScope> scopes) {
        return identities.liveSessions(scopes,clock.instant());
    }

    public boolean isActiveDriver(UUID accountId) { return identities.isActiveDriver(accountId); }

    /** Device routing follows the refresh family, not the short-lived access token. */
    public UUID requireMobileFamily() {
        UUID account=requireAuthenticatedAccount();
        var actor=(AuthenticatedIdentity)SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        return identities.mobileFamily(account,actor.sessionId(),clock.instant()).orElseThrow(()->
                new IdentityException(HttpStatus.FORBIDDEN,"MOBILE_SESSION_REQUIRED","A mobile bearer session is required."));
    }
    public boolean activeMobileDriver(UUID accountId,UUID familyId) {
        return familyId!=null && isActiveDriver(accountId) && identities.activeMobileFamily(accountId,familyId,clock.instant());
    }
    public boolean activeMobileCustomer(UUID accountId,UUID familyId) {
        return familyId!=null && isActiveCustomer(accountId) && identities.activeMobileFamily(accountId,familyId,clock.instant());
    }

    /** Live server-side identity boundary for scoped domain permissions, without a new global role. */
    public UUID requireAuthenticatedAccount() {
        var authentication=SecurityContextHolder.getContext().getAuthentication();
        if (authentication==null || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof AuthenticatedIdentity actor)
                || !identities.hasActiveSession(actor.accountId(),actor.sessionId(),clock.instant())) {
            throw new IdentityException(HttpStatus.FORBIDDEN,"FORBIDDEN","An active account session is required.");
        }
        return actor.accountId();
    }
    public boolean isAdministrator() {
        UUID id=requireAuthenticatedAccount();
        var authentication=SecurityContextHolder.getContext().getAuthentication();
        return authentication.getAuthorities().stream().anyMatch(a->a.getAuthority().equals("ROLE_ADMIN"))
                && identities.roles(id).contains(AccountRole.ADMIN);
    }
    @Transactional(propagation=Propagation.MANDATORY)
    public void lockVerifiedAccount(UUID id) {
        var target=identities.lockAccount(id);
        if (target.isEmpty() || target.get().state()!=Account.State.ACTIVE) {
            throw new IdentityException(HttpStatus.BAD_REQUEST,"ACCOUNT_NOT_ELIGIBLE","An existing verified active account is required.");
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void provisionDriverRole(UUID accountId) {
        UUID actor = requireAdministrator();
        var target = identities.lockAccount(accountId);
        if (target.isEmpty() || target.get().state() != Account.State.ACTIVE) {
            throw new IdentityException(HttpStatus.BAD_REQUEST, "ACCOUNT_NOT_ELIGIBLE", "An existing verified active account is required.");
        }
        identities.grantDriverRole(accountId, actor, clock.instant());
    }

    /** The database requires a completed self-registration. The role alone grants no right to drive. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void grantRegisteredDriverRole(UUID accountId) {
        identities.grantRegisteredDriverRole(accountId, clock.instant());
    }

    /** The caller's own sign-in e-mail. */
    public String ownEmail() {
        return identities.email(requireAuthenticatedAccount()).orElseThrow(this::forbidden);
    }

    public void requireActiveDriver(UUID accountId) {
        if (!isActiveDriver(accountId)) {
            throw new IdentityException(HttpStatus.FORBIDDEN, "FORBIDDEN", "An active driver account is required.");
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void lockDriverAccount(UUID accountId) {
        lockExistingAccount(accountId);
        requireActiveDriver(accountId);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void lockExistingAccount(UUID accountId) {
        if (identities.lockAccount(accountId).isEmpty()) {
            throw new IdentityException(HttpStatus.FORBIDDEN, "FORBIDDEN", "An existing account is required.");
        }
    }
    /** Serializes eligibility writers without blocking FK KEY SHARE checks in administrative audits. */
    @Transactional(propagation=Propagation.MANDATORY)
    public void lockExistingAccountForDispatch(UUID accountId) {
        if(identities.lockAccountWithoutKeyUpdate(accountId).isEmpty()) throw new IdentityException(HttpStatus.FORBIDDEN,"FORBIDDEN","An existing account is required.");
    }

    /** Privileged internal use cases require a real, live ADMIN principal, not a caller-supplied actor ID. */
    public UUID requireAdministrator() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof AuthenticatedIdentity actor)
                || authentication.getAuthorities().stream().noneMatch(authority -> authority.getAuthority().equals("ROLE_ADMIN"))
                || !identities.hasActiveSession(actor.accountId(), actor.sessionId(), clock.instant())
                || !identities.roles(actor.accountId()).contains(AccountRole.ADMIN)) {
            throw new IdentityException(HttpStatus.FORBIDDEN, "FORBIDDEN", "An active administrator session is required.");
        }
        return actor.accountId();
    }
}
