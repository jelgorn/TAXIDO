package eu.taxido.backend.identity.repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class ExternalIdentityRepository {
    private final JdbcTemplate jdbc;
    public ExternalIdentityRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    // Serialize the same provider subject before taking an account lock, including first creation.
    public void lockSubject(String subject) {
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?,721))", (rs, row) -> 0, "GOOGLE:" + subject);
    }

    public Optional<UUID> account(String subject) {
        return jdbc.query("SELECT account_id FROM taxido.identity_external_identity WHERE provider='GOOGLE' AND subject=?",
                (rs, row) -> rs.getObject(1, UUID.class), subject).stream().findFirst();
    }

    public Optional<String> subject(UUID account) {
        return jdbc.query("SELECT subject FROM taxido.identity_external_identity WHERE provider='GOOGLE' AND account_id=?",
                (rs, row) -> rs.getString(1), account).stream().findFirst();
    }

    public void insert(UUID account, String subject, Instant now) {
        jdbc.update("INSERT INTO taxido.identity_external_identity(provider,subject,account_id,created_at,last_authenticated_at) "
                + "VALUES ('GOOGLE',?,?,?,?)", subject, account, Timestamp.from(now), Timestamp.from(now));
    }

    public void authenticated(String subject, Instant now) {
        jdbc.update("UPDATE taxido.identity_external_identity SET last_authenticated_at=? WHERE provider='GOOGLE' AND subject=?",
                Timestamp.from(now), subject);
    }

    public void unlink(UUID account) {
        jdbc.update("DELETE FROM taxido.identity_external_identity WHERE provider='GOOGLE' AND account_id=?", account);
    }

    public void audit(UUID account, byte[] subjectHash, String event, Instant now) {
        jdbc.update("INSERT INTO taxido.identity_auth_method_audit(id,account_id,provider,subject_hash,event,occurred_at) "
                + "VALUES (?,?,'GOOGLE',?,?,?)", UUID.randomUUID(), account, subjectHash, event, Timestamp.from(now));
    }
}
