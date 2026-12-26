package eu.taxido.backend.identity.repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import eu.taxido.backend.identity.domain.SessionTransport;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class RefreshSessionRepository {

    private final JdbcTemplate jdbc;

    public RefreshSessionRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insertFamily(UUID id, UUID accountId, SessionTransport transport, Instant now, Instant expiry) {
        jdbc.update("""
                INSERT INTO taxido.identity_refresh_family(id, account_id, transport, created_at, expires_at)
                VALUES (?, ?, ?, ?, ?)
                """, id, accountId, transport.name(), Timestamp.from(now), Timestamp.from(expiry));
    }

    public UUID insertCredential(UUID family, byte[] hash, Instant now, Instant expiry) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO taxido.identity_refresh_credential(id, family_id, token_hash, created_at, expires_at)
                VALUES (?, ?, ?, ?, ?)
                """, id, family, hash, Timestamp.from(now), Timestamp.from(expiry));
        return id;
    }

    public Optional<Credential> credential(byte[] hash) {
        return jdbc.query("""
                SELECT c.id, c.family_id, f.account_id, c.expires_at, c.consumed_at, c.attempt_hash,
                    CASE WHEN s.consumed_at IS NULL THEN s.id END AS unused_successor
                FROM taxido.identity_refresh_credential c JOIN taxido.identity_refresh_family f ON f.id = c.family_id
                LEFT JOIN taxido.identity_refresh_credential s ON s.id = c.successor_id
                WHERE c.token_hash = ?
                """, (rs, row) -> new Credential(rs.getObject("id", UUID.class),
                rs.getObject("family_id", UUID.class), rs.getObject("account_id", UUID.class),
                rs.getTimestamp("expires_at").toInstant(), rs.getTimestamp("consumed_at") != null,
                rs.getBytes("attempt_hash"), rs.getObject("unused_successor", UUID.class)), hash)
                .stream().findFirst();
    }

    public boolean lockActiveAccount(UUID account) {
        return jdbc.query("SELECT state = 'ACTIVE' AND email_verified_at IS NOT NULL "
                        + "FROM taxido.identity_account WHERE id = ? FOR UPDATE",
                (rs, row) -> rs.getBoolean(1), account).stream().findFirst().orElse(false);
    }

    public Optional<Family> lockFamily(UUID id) {
        return jdbc.query("SELECT transport, expires_at, revoked_at FROM taxido.identity_refresh_family "
                        + "WHERE id = ? FOR UPDATE", (rs, row) -> new Family(
                        SessionTransport.valueOf(rs.getString("transport")), rs.getTimestamp("expires_at").toInstant(),
                        rs.getTimestamp("revoked_at") != null), id).stream().findFirst();
    }

    public Optional<UUID> familyForSession(UUID session, UUID account) {
        return jdbc.query("SELECT family_id FROM taxido.identity_session WHERE id = ? AND account_id = ? "
                        + "AND family_id IS NOT NULL", (rs, row) -> rs.getObject(1, UUID.class), session, account)
                .stream().findFirst();
    }

    public void consume(UUID credential, Instant now) {
        jdbc.update("UPDATE taxido.identity_refresh_credential SET consumed_at = ? WHERE id = ?",
                Timestamp.from(now), credential);
    }

    public void succeed(UUID credential, UUID successor, byte[] attempt) {
        jdbc.update("UPDATE taxido.identity_refresh_credential SET successor_id = ?, attempt_hash = ? WHERE id = ?",
                successor, attempt, credential);
    }

    public void revoke(UUID family, Instant now) {
        jdbc.update("UPDATE taxido.identity_refresh_family SET revoked_at = ? WHERE id = ? AND revoked_at IS NULL",
                Timestamp.from(now), family);
        revokeAccess(family, now);
    }

    public void revokeAccess(UUID family, Instant now) {
        jdbc.update("UPDATE taxido.identity_session SET revoked_at = ? WHERE family_id = ? AND revoked_at IS NULL",
                Timestamp.from(now), family);
    }

    public void revokeAll(UUID account, Instant now) {
        jdbc.update("UPDATE taxido.identity_refresh_family SET revoked_at = ? "
                + "WHERE account_id = ? AND revoked_at IS NULL", Timestamp.from(now), account);
        jdbc.update("UPDATE taxido.identity_session SET revoked_at = ? "
                + "WHERE account_id = ? AND revoked_at IS NULL", Timestamp.from(now), account);
    }

    public record Credential(UUID id, UUID familyId, UUID accountId, Instant expiresAt, boolean consumed,
            byte[] attempt, UUID unusedSuccessor) { }
    public record Family(SessionTransport transport, Instant expiresAt, boolean revoked) { }
}
