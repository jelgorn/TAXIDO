package eu.taxido.backend.identity.repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Registrations in progress. Nothing here is an account and nothing here can sign anybody in. */
@Repository
public class RegistrationRepository {

    public static final int MAX_FAILURES = 5;
    public static final int MAX_SENDS = 5;
    private final JdbcTemplate jdbc;

    public RegistrationRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(UUID id, String email, byte[] sessionHash, Instant now, Instant expiresAt) {
        jdbc.update("""
                INSERT INTO taxido.identity_registration
                    (id, email_normalized, session_hash, created_at, expires_at, requested_at, next_attempt_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, id, email, sessionHash, ts(now), ts(expiresAt), ts(now), ts(now));
    }

    public Optional<Registration> find(byte[] sessionHash) { return find(sessionHash, ""); }

    public Optional<Registration> lock(byte[] sessionHash) { return find(sessionHash, " FOR UPDATE"); }

    private Optional<Registration> find(byte[] sessionHash, String lock) {
        return jdbc.query("SELECT * FROM taxido.identity_registration WHERE session_hash = ? AND completed_at IS NULL" + lock,
                (rs, row) -> new Registration(rs.getObject("id", UUID.class), rs.getString("email_normalized"),
                        rs.getTimestamp("expires_at").toInstant(), rs.getTimestamp("requested_at").toInstant(),
                        rs.getInt("send_attempts"), rs.getInt("failed_attempts"),
                        rs.getBytes("code_hash"), instant(rs.getTimestamp("code_expires_at")),
                        rs.getBytes("grant_hash"), instant(rs.getTimestamp("grant_expires_at"))),
                sessionHash).stream().findFirst();
    }

    /** The delivered code stays valid until the next one is really on its way. */
    public void requestCode(UUID id, Instant now) {
        jdbc.update("UPDATE taxido.identity_registration SET requested_at = ?, next_attempt_at = ?, "
                + "grant_hash = NULL, grant_expires_at = NULL WHERE id = ?", ts(now), ts(now), id);
    }

    public void recordFailure(UUID id) {
        jdbc.update("UPDATE taxido.identity_registration SET failed_attempts = failed_attempts + 1 WHERE id = ?", id);
    }

    /** Uses the code up and replaces it by the right to finish. */
    public void grant(UUID id, byte[] grantHash, Instant expiresAt) {
        jdbc.update("""
                UPDATE taxido.identity_registration SET code_hash = NULL, code_expires_at = NULL, next_attempt_at = NULL,
                    grant_hash = ?, grant_expires_at = ? WHERE id = ?
                """, grantHash, ts(expiresAt), id);
    }

    public void complete(UUID id, Instant now) {
        jdbc.update("UPDATE taxido.identity_registration SET completed_at = ?, grant_hash = NULL, grant_expires_at = NULL, "
                + "next_attempt_at = NULL WHERE id = ?", ts(now), id);
    }

    /** Whether the address has an account is looked up only here, away from the request and its response time. */
    public Optional<Delivery> claim(Instant now) {
        var delivery = jdbc.query("""
                SELECT r.id, r.email_normalized,
                    EXISTS (SELECT 1 FROM taxido.identity_account a WHERE a.email_normalized = r.email_normalized) AS taken
                FROM taxido.identity_registration r
                WHERE r.next_attempt_at <= ? AND r.expires_at > ? AND r.failed_attempts < ? AND r.send_attempts < ?
                    AND r.completed_at IS NULL AND r.grant_hash IS NULL
                ORDER BY r.next_attempt_at, r.id LIMIT 1 FOR UPDATE OF r SKIP LOCKED
                """, (rs, row) -> new Delivery(rs.getObject("id", UUID.class), rs.getString("email_normalized"), rs.getBoolean("taken")),
                ts(now), ts(now), MAX_FAILURES, MAX_SENDS).stream().findFirst();
        delivery.ifPresent(value -> jdbc.update("UPDATE taxido.identity_registration SET send_attempts = send_attempts + 1, "
                + "next_attempt_at = CASE WHEN send_attempts + 1 < ? THEN ?::timestamptz END WHERE id = ?",
                MAX_SENDS, ts(now.plusSeconds(60)), value.id()));
        return delivery;
    }

    public void issueCode(UUID id, byte[] codeHash, Instant expiresAt) {
        jdbc.update("UPDATE taxido.identity_registration SET code_hash = ?, code_expires_at = ? WHERE id = ?",
                codeHash, ts(expiresAt), id);
    }

    /** Skipped when the owner has asked again meanwhile. */
    public void delivered(UUID id, Instant claimedAt) {
        jdbc.update("UPDATE taxido.identity_registration SET next_attempt_at = NULL WHERE id = ? AND requested_at <= ?",
                id, ts(claimedAt));
    }

    public void cleanup(Instant now) {
        jdbc.update("DELETE FROM taxido.identity_registration WHERE expires_at < ?", ts(now.minusSeconds(3600)));
    }

    private static Timestamp ts(Instant value) { return Timestamp.from(value); }
    private static Instant instant(Timestamp value) { return value == null ? null : value.toInstant(); }

    public record Registration(UUID id, String email, Instant expiresAt, Instant requestedAt, int sends, int failures,
                               byte[] codeHash, Instant codeExpiresAt, byte[] grantHash, Instant grantExpiresAt) {
        @Override public String toString() { return "Registration[id=" + id + "]"; }
    }
    public record Delivery(UUID id, String email, boolean taken) {
        @Override public String toString() { return "Delivery[redacted]"; }
    }
}
