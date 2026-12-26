package eu.taxido.backend.identity.repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import eu.taxido.backend.identity.domain.Account;
import eu.taxido.backend.identity.domain.AccountRole;
import eu.taxido.backend.identity.domain.AuthenticatedIdentity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class IdentityRepository {

    private final JdbcTemplate jdbc;

    public IdentityRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Only for an address whose owner has just proved it. */
    public boolean insertAccount(UUID id, String email, String passwordHash, Instant now) {
        if (!insertExternalAccount(id, email, now)) return false;
        jdbc.update("INSERT INTO taxido.identity_credentials VALUES (?, ?)", id, passwordHash);
        return true;
    }

    public Optional<Account> lockAccount(String email) {
        var id = jdbc.query("SELECT id FROM taxido.identity_account WHERE email_normalized = ? FOR UPDATE",
                (rs, row) -> rs.getObject(1, UUID.class), email).stream().findFirst();
        return id.flatMap(this::readLockedAccount);
    }

    public boolean insertExternalAccount(UUID id, String email, Instant now) {
        int inserted = jdbc.update("""
                INSERT INTO taxido.identity_account(id,email_normalized,state,created_at,email_verified_at)
                VALUES (?,?,'ACTIVE',?,?) ON CONFLICT (email_normalized) DO NOTHING
                """, id, email, ts(now), ts(now));
        if (inserted == 0) return false;
        // Role is deliberately a server constant, never a request parameter.
        jdbc.query("SELECT taxido.grant_customer_role(?)", (rs, row) -> 0, id);
        return true;
    }

    public boolean isActiveCustomer(UUID accountId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM taxido.identity_account a
                JOIN taxido.identity_account_role r ON r.account_id=a.id
                WHERE a.id=? AND a.state='ACTIVE' AND a.email_verified_at IS NOT NULL AND r.role='CUSTOMER')
                """, Boolean.class, accountId));
    }

    public boolean isActiveDriver(UUID accountId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM taxido.identity_account a
                JOIN taxido.identity_account_role r ON r.account_id=a.id
                WHERE a.id=? AND a.state='ACTIVE' AND a.email_verified_at IS NOT NULL AND r.role='DRIVER')
                """, Boolean.class, accountId));
    }

    public void grantDriverRole(UUID accountId, UUID actor, Instant now) {
        jdbc.query("SELECT taxido.grant_driver_role(?,?,?)", (rs, row) -> 0, accountId, actor, ts(now));
    }

    public void grantRegisteredDriverRole(UUID accountId, Instant now) {
        jdbc.query("SELECT taxido.grant_registered_driver_role(?,?)", (rs, row) -> 0, accountId, ts(now));
    }

    public java.util.Optional<String> email(UUID accountId) {
        return jdbc.queryForList("SELECT email_normalized FROM taxido.identity_account WHERE id=?", String.class, accountId).stream().findFirst();
    }

    public boolean hasActiveSession(UUID accountId, UUID sessionId, Instant now) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM taxido.identity_session s JOIN taxido.identity_account a ON a.id=s.account_id
                WHERE s.id=? AND s.account_id=? AND s.revoked_at IS NULL AND s.expires_at>?
                    AND a.state='ACTIVE' AND a.email_verified_at IS NOT NULL)
                """, Boolean.class, sessionId, accountId, ts(now)));
    }

    public Optional<Instant> lockSessionExpiry(UUID account, UUID session, AccountRole role) {
        // Identity writers lock account before family/session. Concurrent readers can share both locks.
        var locked = jdbc.query("SELECT id FROM taxido.identity_account WHERE id=? FOR SHARE",
                (rs,n)->rs.getObject(1,UUID.class),account);
        if (locked.isEmpty()) return Optional.empty();
        return jdbc.query("""
                SELECT s.expires_at FROM taxido.identity_session s
                JOIN taxido.identity_account a ON a.id=s.account_id
                JOIN taxido.identity_account_role r ON r.account_id=a.id
                WHERE s.id=? AND s.account_id=? AND r.role=? AND s.revoked_at IS NULL
                  AND a.state='ACTIVE' AND a.email_verified_at IS NOT NULL AND s.expires_at>clock_timestamp()
                FOR SHARE OF s
                """,(rs,n)->rs.getTimestamp(1).toInstant(),session,account,role.name()).stream().findFirst();
    }

    public java.util.Set<eu.taxido.backend.identity.application.IdentityAccountAccess.SessionScope> liveSessions(
            java.util.List<eu.taxido.backend.identity.application.IdentityAccountAccess.SessionScope> scopes, Instant now) {
        if (scopes.isEmpty()) return java.util.Set.of();
        return new java.util.HashSet<>(jdbc.query(connection -> {
            var statement=connection.prepareStatement("""
                    SELECT sc.account,sc.session,sc.role
                    FROM unnest(?::uuid[], ?::uuid[], ?::text[]) AS sc(account,session,role)
                    JOIN taxido.identity_session s ON s.id=sc.session AND s.account_id=sc.account
                    JOIN taxido.identity_account a ON a.id=sc.account
                    JOIN taxido.identity_account_role r ON r.account_id=sc.account AND r.role=sc.role
                    WHERE s.revoked_at IS NULL AND s.expires_at>?
                      AND a.state='ACTIVE' AND a.email_verified_at IS NOT NULL
                    """);
            statement.setArray(1,connection.createArrayOf("uuid",scopes.stream().map(s->s.account()).toArray()));
            statement.setArray(2,connection.createArrayOf("uuid",scopes.stream().map(s->s.session()).toArray()));
            statement.setArray(3,connection.createArrayOf("text",scopes.stream().map(s->s.role().name()).toArray()));
            statement.setTimestamp(4,ts(now));
            return statement;
        }, (rs,n)->new eu.taxido.backend.identity.application.IdentityAccountAccess.SessionScope(
                rs.getObject(1,UUID.class),rs.getObject(2,UUID.class),AccountRole.valueOf(rs.getString(3)))));
    }

    public java.util.Optional<UUID> mobileFamily(UUID accountId,UUID sessionId,Instant now) {
        return jdbc.query("""
                SELECT f.id FROM taxido.identity_refresh_family f JOIN taxido.identity_session s ON s.family_id=f.id
                WHERE s.id=? AND s.account_id=? AND s.revoked_at IS NULL AND s.expires_at>?
                  AND f.transport='MOBILE' AND f.revoked_at IS NULL AND f.expires_at>?
                """,(rs,row)->rs.getObject(1,UUID.class),sessionId,accountId,ts(now),ts(now)).stream().findFirst();
    }
    public boolean activeMobileFamily(UUID accountId,UUID familyId,Instant now) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM taxido.identity_refresh_family WHERE id=? AND account_id=?
                    AND transport='MOBILE' AND revoked_at IS NULL AND expires_at>?)
                """,Boolean.class,familyId,accountId,ts(now)));
    }

    public Optional<Account> lockAccount(UUID id) {
        return jdbc.query("SELECT id FROM taxido.identity_account WHERE id = ? FOR UPDATE",
                (rs, row) -> rs.getObject(1, UUID.class), id).stream().findFirst().flatMap(this::readLockedAccount);
    }

    public Optional<Account> lockAccountWithoutKeyUpdate(UUID id) {
        return jdbc.query("SELECT id FROM taxido.identity_account WHERE id = ? FOR NO KEY UPDATE",
                (rs,row)->rs.getObject(1,UUID.class),id).stream().findFirst().flatMap(this::readLockedAccount);
    }

    private Optional<Account> readLockedAccount(UUID id) {
        // A separate READ COMMITTED statement sees a password changed while waiting for the account lock.
        return jdbc.query("""
                SELECT a.id, a.email_normalized, a.state, c.password_hash FROM taxido.identity_account a
                LEFT JOIN taxido.identity_credentials c ON c.account_id = a.id WHERE a.id = ?
                """, (rs, row) -> new Account(rs.getObject("id", UUID.class), rs.getString("email_normalized"),
                Account.State.valueOf(rs.getString("state")), rs.getString("password_hash")), id).stream().findFirst();
    }

    public void insertSession(UUID id, UUID accountId, UUID familyId, byte[] tokenHash, Instant now, Instant expiry) {
        jdbc.update("""
                INSERT INTO taxido.identity_session(id, account_id, family_id, token_hash, created_at, expires_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """, id, accountId, familyId, tokenHash, ts(now), ts(expiry));
    }

    public Optional<AuthenticatedIdentity> authenticate(byte[] tokenHash, Instant now) {
        var result = jdbc.query("""
                SELECT s.id, a.id AS account_id, a.email_normalized
                FROM taxido.identity_session s JOIN taxido.identity_account a ON a.id = s.account_id
                WHERE s.token_hash = ? AND s.revoked_at IS NULL AND s.expires_at > ?
                    AND a.state = 'ACTIVE' AND a.email_verified_at IS NOT NULL
                """, (rs, row) -> new AuthenticatedIdentity(rs.getObject("account_id", UUID.class),
                rs.getObject("id", UUID.class), rs.getString("email_normalized"), Set.of()),
                tokenHash, ts(now)).stream().findFirst();
        return result.map(identity -> new AuthenticatedIdentity(identity.accountId(), identity.sessionId(),
                identity.email(), roles(identity.accountId())));
    }

    public Set<AccountRole> roles(UUID accountId) {
        return jdbc.query("SELECT role FROM taxido.identity_account_role WHERE account_id = ?",
                (rs, row) -> AccountRole.valueOf(rs.getString(1)), accountId)
                .stream().collect(Collectors.toUnmodifiableSet());
    }

    public void revokeSession(AuthenticatedIdentity identity, Instant now) {
        jdbc.update("""
                UPDATE taxido.identity_session SET revoked_at = ?
                WHERE id = ? AND account_id = ? AND revoked_at IS NULL
                """, ts(now), identity.sessionId(), identity.accountId());
    }

    public Instant boundedRateLimitTime() {
        jdbc.queryForObject("SELECT set_config('lock_timeout','2s',true)", String.class);
        jdbc.queryForObject("SELECT set_config('statement_timeout','3s',true)", String.class);
        return jdbc.queryForObject("SELECT clock_timestamp()", (rs, row) -> rs.getTimestamp(1).toInstant());
    }

    public void cleanup(Instant now) {
        jdbc.update("DELETE FROM taxido.identity_rate_limit WHERE expires_at < ?",
                ts(now.minusSeconds(86400)));
        jdbc.update("DELETE FROM taxido.identity_known_device WHERE expires_at < ?", ts(now));
        jdbc.update("DELETE FROM taxido.identity_refresh_family WHERE expires_at < ?",
                ts(now.minusSeconds(7 * 86400)));
        jdbc.update("DELETE FROM taxido.identity_session WHERE expires_at < ?",
                ts(now.minusSeconds(7 * 86400)));
    }

    private static Timestamp ts(Instant value) {
        return Timestamp.from(value);
    }
}
