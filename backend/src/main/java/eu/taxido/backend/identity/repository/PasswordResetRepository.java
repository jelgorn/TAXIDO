package eu.taxido.backend.identity.repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class PasswordResetRepository {

    private final JdbcTemplate jdbc;

    public PasswordResetRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Challenge> findByHash(byte[] hash) {
        return findByHash(hash, false);
    }

    public Optional<Challenge> lockByHash(byte[] hash) {
        return findByHash(hash, true);
    }

    private Optional<Challenge> findByHash(byte[] hash, boolean lock) {
        return jdbc.query("SELECT * FROM taxido.identity_password_reset WHERE token_hash=? AND purpose='PASSWORD_RESET'"
                        + (lock ? " FOR UPDATE" : ""),
                (rs, row) -> new Challenge(rs.getObject("id", UUID.class), rs.getObject("account_id", UUID.class),
                        rs.getTimestamp("expires_at").toInstant(), rs.getTimestamp("consumed_at") != null,
                        rs.getInt("failed_attempts")), hash).stream().findFirst();
    }

    public boolean createIfAvailable(UUID account, byte[] placeholder, Instant now, Instant expiry) {
        // Caller holds the Account lock. Replace an expired/consumed challenge with a new identity.
        jdbc.update("DELETE FROM taxido.identity_password_reset WHERE account_id=? AND (expires_at<=? OR consumed_at IS NOT NULL)",
                account, ts(now));
        return jdbc.update("""
                INSERT INTO taxido.identity_password_reset(id, account_id, token_hash, created_at, expires_at, next_attempt_at,last_requested_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (account_id) DO UPDATE SET token_hash=EXCLUDED.token_hash,
                    next_attempt_at=EXCLUDED.next_attempt_at,last_requested_at=EXCLUDED.last_requested_at
                WHERE identity_password_reset.last_requested_at<=EXCLUDED.last_requested_at-interval '60 seconds'
                    AND identity_password_reset.next_attempt_at IS NULL
                    AND identity_password_reset.send_attempts<3 AND identity_password_reset.failed_attempts<5
                """, UUID.randomUUID(), account, placeholder, ts(now), ts(expiry), ts(now), ts(now)) == 1;
    }

    public void fail(UUID id) {
        jdbc.update("UPDATE taxido.identity_password_reset SET failed_attempts=failed_attempts+1 "
                + "WHERE id=? AND failed_attempts<5", id);
    }

    public void changePasswordAndConsume(UUID account, String hash, Instant now) {
        jdbc.update("UPDATE taxido.identity_credentials SET password_hash=? WHERE account_id=?", hash, account);
        jdbc.update("UPDATE taxido.identity_password_reset SET consumed_at=?, next_attempt_at=NULL "
                + "WHERE account_id=? AND consumed_at IS NULL", ts(now), account);
        jdbc.update("INSERT INTO taxido.identity_password_reset_notice(id, account_id, created_at, next_attempt_at) "
                + "VALUES (?, ?, ?, ?)", UUID.randomUUID(), account, ts(now), ts(now));
    }

    public Optional<Delivery> claimReset(byte[] hash, Instant now) {
        var result = jdbc.query("""
                SELECT r.id, a.email_normalized FROM taxido.identity_password_reset r
                JOIN taxido.identity_account a ON a.id=r.account_id
                WHERE r.consumed_at IS NULL AND r.failed_attempts<5 AND r.send_attempts<3
                    AND r.expires_at>? AND r.next_attempt_at<=? AND a.state='ACTIVE' AND a.email_verified_at IS NOT NULL
                ORDER BY r.next_attempt_at, r.id LIMIT 1 FOR UPDATE OF r SKIP LOCKED
                """, (rs, row) -> new Delivery(rs.getObject("id", UUID.class), rs.getString("email_normalized")),
                ts(now), ts(now)).stream().findFirst();
        result.ifPresent(value -> jdbc.update("UPDATE taxido.identity_password_reset SET token_hash=?, "
                        + "send_attempts=send_attempts+1, next_attempt_at=? WHERE id=?",
                hash, ts(now.plusSeconds(60)), value.id()));
        return result;
    }

    public void resetDelivered(UUID id, byte[] hash) {
        jdbc.update("UPDATE taxido.identity_password_reset SET next_attempt_at=NULL WHERE id=? AND token_hash=?",
                id, hash);
    }

    public Optional<Delivery> claimNotice(Instant now) {
        var result = jdbc.query("""
                SELECT n.id, a.email_normalized FROM taxido.identity_password_reset_notice n
                JOIN taxido.identity_account a ON a.id=n.account_id
                WHERE n.delivered_at IS NULL AND n.send_attempts<3 AND n.next_attempt_at<=?
                ORDER BY n.next_attempt_at, n.id LIMIT 1 FOR UPDATE OF n SKIP LOCKED
                """, (rs, row) -> new Delivery(rs.getObject("id", UUID.class), rs.getString("email_normalized")),
                ts(now)).stream().findFirst();
        result.ifPresent(value -> jdbc.update("UPDATE taxido.identity_password_reset_notice "
                + "SET send_attempts=send_attempts+1, next_attempt_at=? WHERE id=?", ts(now.plusSeconds(60)), value.id()));
        return result;
    }

    public void noticeDelivered(UUID id, Instant now) {
        jdbc.update("UPDATE taxido.identity_password_reset_notice SET delivered_at=? WHERE id=?", ts(now), id);
    }

    public void cleanup(Instant now) {
        jdbc.update("DELETE FROM taxido.identity_password_reset WHERE expires_at<?", ts(now.minusSeconds(86400)));
        jdbc.update("DELETE FROM taxido.identity_password_reset_notice WHERE created_at<?", ts(now.minusSeconds(7 * 86400)));
    }

    private static Timestamp ts(Instant value) { return Timestamp.from(value); }

    public record Challenge(UUID id, UUID accountId, Instant expiresAt, boolean consumed, int failures) { }
    public record Delivery(UUID id, String email) { }
}
