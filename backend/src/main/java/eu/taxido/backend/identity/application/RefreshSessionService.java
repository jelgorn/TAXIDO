package eu.taxido.backend.identity.application;

import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import eu.taxido.backend.identity.domain.AuthenticatedIdentity;
import eu.taxido.backend.identity.domain.SessionTransport;
import eu.taxido.backend.identity.infrastructure.TokenSecrets;
import eu.taxido.backend.identity.repository.IdentityRepository;
import eu.taxido.backend.identity.repository.RefreshSessionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class RefreshSessionService {

    private static final Logger log = LoggerFactory.getLogger(RefreshSessionService.class);
    private final RefreshSessionRepository refresh;
    private final IdentityRepository identities;
    private final TokenSecrets tokens;
    private final TransactionTemplate transactions;
    private final Clock clock;
    private final Duration tokenTtl;
    private final Duration absoluteTtl;

    public RefreshSessionService(RefreshSessionRepository refresh, IdentityRepository identities, TokenSecrets tokens,
            TransactionTemplate transactions, Clock clock,
            @Value("${taxido.identity.refresh.token-ttl:P7D}") Duration tokenTtl,
            @Value("${taxido.identity.refresh.absolute-ttl:P30D}") Duration absoluteTtl) {
        if (tokenTtl.isNegative() || tokenTtl.isZero() || absoluteTtl.compareTo(tokenTtl) < 0) {
            throw new IllegalArgumentException("Refresh TTL must be positive and no greater than the absolute TTL");
        }
        this.refresh = refresh;
        this.identities = identities;
        this.tokens = tokens;
        this.transactions = transactions;
        this.clock = clock;
        this.tokenTtl = tokenTtl;
        this.absoluteTtl = absoluteTtl;
    }

    // Called inside the password-login transaction while the account is locked.
    public RefreshResult start(UUID account, SessionTransport transport, Instant now) {
        UUID family = UUID.randomUUID();
        refresh.insertFamily(family, account, transport, now, now.plus(absoluteTtl));
        return issue(family, now, now.plus(absoluteTtl));
    }

    public SessionResult rotate(String token, SessionTransport transport) {
        return rotate(token, transport, null);
    }

    /**
     * @param attempt a secret the client made up and stored before sending this one-use token. When the response is
     *     lost, the same token with the same secret replaces the undelivered successor. A used token without it, or
     *     after its successor was used, is still a replay and ends the whole session.
     */
    public SessionResult rotate(String token, SessionTransport transport, String attempt) {
        byte[] attemptHash = attempt == null || !attempt.matches("[A-Za-z0-9_-]{43}") ? null : tokens.hash("attempt:" + attempt);
        var result = transactions.execute(status -> {
            var found = refresh.credential(tokens.hash(token));
            if (found.isEmpty()) return null;
            var first = found.get();
            // All login/refresh/logout/global revoke paths lock account before family.
            boolean active = refresh.lockActiveAccount(first.accountId());
            var family = refresh.lockFamily(first.familyId());
            if (family.isEmpty() || family.get().transport() != transport) return null;
            var now = clock.instant();
            if (family.get().revoked()) return null;
            // Re-read after the account lock: another refresh may have consumed this verifier.
            var current = refresh.credential(tokens.hash(token)).orElseThrow();
            boolean lostResponse = current.consumed() && attemptHash != null && current.attempt() != null
                    && MessageDigest.isEqual(current.attempt(), attemptHash) && current.unusedSuccessor() != null;
            if (!active || current.consumed() && !lostResponse || !family.get().expiresAt().isAfter(now)) {
                if (current.consumed()) log.warn("Security event REFRESH_REUSED account={} family={}", first.accountId(), first.familyId());
                refresh.revoke(first.familyId(), now);
                return null; // Commit replay revocation before returning the generic 401.
            }
            if (!current.expiresAt().isAfter(now)) return null;
            refresh.consume(lostResponse ? current.unusedSuccessor() : current.id(), now);
            refresh.revokeAccess(first.familyId(), now);
            UUID session = UUID.randomUUID();
            String access = tokens.generate();
            Instant accessExpiry = now.plus(Duration.ofMinutes(15));
            identities.insertSession(session, first.accountId(), first.familyId(), tokens.hash(access), now, accessExpiry);
            var next = issue(first.familyId(), now, family.get().expiresAt());
            refresh.succeed(current.id(), next.id(), attemptHash);
            return new SessionResult(access, accessExpiry, next.token(), next.expiresAt());
        });
        if (result == null) throw invalidRefresh();
        return result;
    }

    public void logout(AuthenticatedIdentity identity) {
        transactions.executeWithoutResult(status -> {
            refresh.lockActiveAccount(identity.accountId());
            var family = refresh.familyForSession(identity.sessionId(), identity.accountId());
            if (family.isPresent()) {
                refresh.lockFamily(family.get());
                refresh.revoke(family.get(), clock.instant());
            } else {
                identities.revokeSession(identity, clock.instant()); // Pre-V3 access-only session.
            }
        });
    }

    public void logoutWithRefresh(String token, SessionTransport transport) {
        boolean revoked = Boolean.TRUE.equals(transactions.execute(status -> {
            var found = refresh.credential(tokens.hash(token));
            if (found.isEmpty()) return false;
            refresh.lockActiveAccount(found.get().accountId());
            var family = refresh.lockFamily(found.get().familyId());
            if (family.isEmpty() || family.get().transport() != transport) return false;
            refresh.revoke(found.get().familyId(), clock.instant());
            return true;
        }));
        if (!revoked) throw invalidRefresh();
    }

    // Joins the password-reset transaction; deliberately not a public global-logout HTTP endpoint.
    public void revokeAllForAccount(UUID account) {
        transactions.executeWithoutResult(status -> {
            refresh.lockActiveAccount(account);
            refresh.revokeAll(account, clock.instant());
        });
    }

    private RefreshResult issue(UUID family, Instant now, Instant absoluteExpiry) {
        Instant expiry = now.plus(tokenTtl).isBefore(absoluteExpiry) ? now.plus(tokenTtl) : absoluteExpiry;
        String token = tokens.generate();
        UUID id = refresh.insertCredential(family, tokens.hash(token), now, expiry);
        return new RefreshResult(id, family, token, expiry);
    }

    private IdentityException invalidRefresh() {
        return new IdentityException(HttpStatus.UNAUTHORIZED, "INVALID_REFRESH", "Unable to refresh this session.");
    }

    public record RefreshResult(UUID id, UUID familyId, String token, Instant expiresAt) {
        @Override public String toString() { return "RefreshResult[expiresAt=" + expiresAt + "]"; }
    }
    public record SessionResult(String token, Instant expiresAt, String refreshToken, Instant refreshExpiresAt) {
        @Override public String toString() { return "SessionResult[expiresAt=" + expiresAt + "]"; }
    }
}
