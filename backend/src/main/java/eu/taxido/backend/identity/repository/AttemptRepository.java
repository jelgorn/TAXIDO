package eu.taxido.backend.identity.repository;

import java.nio.ByteBuffer;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class AttemptRepository {

    private static final Attempts NONE = new Attempts(0, null, null);
    private final JdbcTemplate jdbc;

    public AttemptRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void lockEmail(byte[] email) {
        jdbc.query("SELECT pg_advisory_xact_lock(?)", (rs, row) -> 0, ByteBuffer.wrap(email).getLong());
    }

    public Attempts attempts(String scope, byte[] subject, Instant now) {
        return jdbc.query("SELECT attempts, expires_at, retry_at FROM taxido.identity_rate_limit "
                        + "WHERE scope = ? AND subject_hash = ? AND expires_at > ?", AttemptRepository::read,
                scope, subject, Timestamp.from(now)).stream().findFirst().orElse(NONE);
    }

    public Attempts count(String scope, byte[] subject, Instant now, Instant expiresAt) {
        return jdbc.queryForObject("""
                INSERT INTO taxido.identity_rate_limit AS r(scope, subject_hash, attempts, expires_at)
                VALUES (?, ?, 1, ?)
                ON CONFLICT (scope, subject_hash) DO UPDATE SET
                    attempts = CASE WHEN r.expires_at <= ? THEN 1 ELSE LEAST(r.attempts + 1, 10000) END,
                    expires_at = CASE WHEN r.expires_at <= ? THEN EXCLUDED.expires_at ELSE r.expires_at END
                RETURNING attempts, expires_at, retry_at
                """, AttemptRepository::read, scope, subject, Timestamp.from(expiresAt), Timestamp.from(now), Timestamp.from(now));
    }

    public void delay(String scope, byte[] subject, Instant retryAt, Instant expiresAt) {
        jdbc.update("UPDATE taxido.identity_rate_limit SET retry_at = ?, expires_at = ? WHERE scope = ? AND subject_hash = ?",
                retryAt == null ? null : Timestamp.from(retryAt), Timestamp.from(expiresAt), scope, subject);
    }

    public void clear(String scope, byte[] subject) {
        jdbc.update("DELETE FROM taxido.identity_rate_limit WHERE scope = ? AND subject_hash = ?", scope, subject);
    }

    public boolean knownDevice(UUID account, byte[] token, Instant now) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM taxido.identity_known_device "
                + "WHERE token_hash = ? AND account_id = ? AND expires_at > ?)", Boolean.class, token, account, Timestamp.from(now)));
    }

    public void rememberDevice(UUID account, byte[] token, Instant now, Instant expiresAt) {
        jdbc.update("""
                INSERT INTO taxido.identity_known_device(token_hash, account_id, created_at, expires_at) VALUES (?, ?, ?, ?)
                ON CONFLICT (token_hash) DO UPDATE SET expires_at = EXCLUDED.expires_at
                """, token, account, Timestamp.from(now), Timestamp.from(expiresAt));
        // Clients that never return their token must not grow the table; ten devices are plenty for one person.
        jdbc.update("""
                DELETE FROM taxido.identity_known_device WHERE token_hash IN (SELECT token_hash
                    FROM taxido.identity_known_device WHERE account_id = ? ORDER BY expires_at DESC, token_hash OFFSET 10)
                """, account);
    }

    public void forgetDevices(UUID account) {
        jdbc.update("DELETE FROM taxido.identity_known_device WHERE account_id = ?", account);
    }

    private static Attempts read(ResultSet rs, int row) throws SQLException {
        var retry = rs.getTimestamp("retry_at");
        return new Attempts(rs.getInt("attempts"), rs.getTimestamp("expires_at").toInstant(), retry == null ? null : retry.toInstant());
    }

    public record Attempts(int attempts, Instant expiresAt, Instant retryAt) { }
}
