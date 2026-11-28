package eu.taxido.backend.notifications.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import eu.taxido.backend.notifications.application.PushEventType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class PushRepository {
    private final JdbcTemplate jdbc;
    public PushRepository(JdbcTemplate jdbc) {this.jdbc=jdbc;}
    public record Device(UUID id,UUID account,UUID driver,UUID family,UUID installation,UUID context,long generation,
            String tokenHash,byte[] ciphertext,Instant lastSeen,boolean revoked,boolean notificationsEnabled,String applicationId,String environment,String installationSecretHash) {
        @Override public String toString() {return "Device[redacted]";}
    }
    private Device mapDevice(ResultSet rs,int row) throws SQLException {
        return new Device(rs.getObject("id",UUID.class),rs.getObject("account_id",UUID.class),rs.getObject("driver_id",UUID.class),
                rs.getObject("family_id",UUID.class),rs.getObject("installation_id",UUID.class),rs.getObject("context_id",UUID.class),
                rs.getLong("generation"),rs.getString("token_hash"),rs.getBytes("token_ciphertext"),rs.getTimestamp("last_seen_at").toInstant(),rs.getTimestamp("revoked_at")!=null,rs.getBoolean("notifications_enabled"),rs.getString("application_id"),rs.getString("environment"),rs.getString("installation_secret_hash"));
    }
    public void registrationLock() {
        jdbc.execute("SET LOCAL lock_timeout='2s'");
        // Low-volume registrations serialize only with other registrations, never with Dispatch.
        jdbc.queryForObject("SELECT pg_advisory_xact_lock(26012601)",Object.class);
    }
    public Optional<Device> installation(String app,String environment,UUID installation) {
        return jdbc.query("SELECT * FROM taxido.mobile_device_registration WHERE application_id=? AND environment=? AND installation_id=?",this::mapDevice,app,environment,installation).stream().findFirst();
    }
    public Optional<Device> token(String hash) {
        return jdbc.query("SELECT * FROM taxido.mobile_device_registration WHERE token_hash=? AND revoked_at IS NULL",this::mapDevice,hash).stream().findFirst();
    }
    public Optional<Device> device(UUID id) {return jdbc.query("SELECT * FROM taxido.mobile_device_registration WHERE id=?",this::mapDevice,id).stream().findFirst();}
    public List<Device> devices(UUID account,String app,String environment) {
        return jdbc.query("SELECT * FROM taxido.mobile_device_registration WHERE account_id=? AND application_id=? AND environment=? AND revoked_at IS NULL",this::mapDevice,account,app,environment);
    }
    public void save(UUID id,UUID account,UUID driver,UUID family,String app,String environment,UUID installation,UUID context,long generation,String hash,byte[] ciphertext,boolean notificationsEnabled,String installationSecretHash) {
        jdbc.update("""
                INSERT INTO taxido.mobile_device_registration(id,account_id,driver_id,family_id,application_id,environment,installation_id,context_id,generation,token_hash,token_ciphertext,notifications_enabled,installation_secret_hash)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT(id) DO UPDATE SET account_id=excluded.account_id,driver_id=excluded.driver_id,
                family_id=excluded.family_id,context_id=excluded.context_id,generation=excluded.generation,token_hash=excluded.token_hash,
                token_ciphertext=excluded.token_ciphertext,notifications_enabled=excluded.notifications_enabled,revoked_at=NULL,updated_at=clock_timestamp(),last_seen_at=clock_timestamp()
                """,id,account,driver,family,app,environment,installation,context,generation,hash,ciphertext,notificationsEnabled,installationSecretHash);
    }
    public void revoke(UUID id,long generation) {
        jdbc.update("UPDATE taxido.mobile_device_registration SET revoked_at=clock_timestamp(),updated_at=clock_timestamp(),token_ciphertext=? WHERE id=? AND generation=? AND revoked_at IS NULL",new byte[30],id,generation);
    }
    public void offerEvent(PushEventType type,UUID offer,UUID driver,Instant expiresAt,String applicationId,String environment) {
        UUID event=UUID.randomUUID();
        int created=jdbc.update("""
                INSERT INTO taxido.push_event(id,offer_id,driver_id,event_type,expires_at)
                VALUES (?,?,?,?,?) ON CONFLICT(offer_id,event_type) DO NOTHING
                """,event,offer,driver,type.name(),Timestamp.from(expiresAt));
        if(created==1 && applicationId!=null) fanOut(event,null,driver,applicationId,environment);
    }
    public void bookingEvent(PushEventType type,UUID booking,UUID account,UUID driver,UUID reservation,Instant expiresAt,String applicationId,String environment) {
        UUID event=UUID.randomUUID();
        int created=jdbc.update("""
                INSERT INTO taxido.push_event(id,booking_id,recipient_account_id,driver_id,reservation_id,event_type,expires_at)
                VALUES (?,?,?,?,?,?,?) ON CONFLICT(booking_id,event_type) DO NOTHING
                """,event,booking,account,driver,reservation,type.name(),Timestamp.from(expiresAt));
        if(created==1 && applicationId!=null) fanOut(event,account,driver,applicationId,environment);
    }
    private void fanOut(UUID event,UUID account,UUID driver,String applicationId,String environment) {
        jdbc.update("""
                INSERT INTO taxido.push_delivery(id,event_id,registration_id,registration_generation)
                SELECT gen_random_uuid(),?,id,generation FROM taxido.mobile_device_registration
                WHERE (driver_id=? OR (driver_id IS NULL AND account_id=?))
                    AND application_id=? AND environment=? AND revoked_at IS NULL AND notifications_enabled
                    AND last_seen_at>clock_timestamp()-interval '30 days'
                """,event,driver,account,applicationId,environment);
    }
    public record Claim(UUID id,UUID owner,long generation,int attempts,UUID event,PushEventType type,UUID offer,UUID booking,UUID account,UUID driver,
            UUID registration,long registrationGeneration,Instant createdAt,Instant expiresAt) { }
    public Optional<Claim> claim(UUID owner,Duration lease) {
        var rows=jdbc.query("""
                WITH candidate AS (
                    SELECT id FROM taxido.push_delivery WHERE (status='PENDING' AND next_attempt_at<=clock_timestamp()
                    OR status='CLAIMED' AND lease_until<=clock_timestamp()) ORDER BY next_attempt_at,id LIMIT 1 FOR UPDATE SKIP LOCKED
                ), claimed AS (
                    UPDATE taxido.push_delivery d SET status='CLAIMED',claim_owner=?,generation=generation+1,
                    lease_until=clock_timestamp()+(? * interval '1 millisecond'),updated_at=clock_timestamp()
                    FROM candidate c WHERE d.id=c.id RETURNING d.*
                ) SELECT c.*,e.offer_id,e.booking_id,e.recipient_account_id,e.driver_id,e.event_type,e.created_at,e.expires_at
                  FROM claimed c JOIN taxido.push_event e ON e.id=c.event_id
                """,(rs,row)->new Claim(rs.getObject("id",UUID.class),owner,rs.getLong("generation"),rs.getInt("attempts"),rs.getObject("event_id",UUID.class),
                PushEventType.valueOf(rs.getString("event_type")),rs.getObject("offer_id",UUID.class),rs.getObject("booking_id",UUID.class),
                rs.getObject("recipient_account_id",UUID.class),rs.getObject("driver_id",UUID.class),rs.getObject("registration_id",UUID.class),rs.getLong("registration_generation"),
                rs.getTimestamp("created_at").toInstant(),rs.getTimestamp("expires_at").toInstant()),owner,lease.toMillis());
        return rows.stream().findFirst();
    }
    public boolean owned(Claim c) {return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM taxido.push_delivery WHERE id=? AND claim_owner=? AND generation=? AND lease_until>clock_timestamp())",Boolean.class,c.id(),c.owner(),c.generation()));}
    public boolean reserve(Claim c,Duration interval) {
        if(!owned(c)) return false;
        int updated=jdbc.update("UPDATE taxido.push_pacing SET next_send_at=clock_timestamp()+(? * interval '1 millisecond') WHERE id=1 AND next_send_at<=clock_timestamp()",interval.toMillis());
        if(updated==0) return false;
        return jdbc.update("UPDATE taxido.push_delivery SET attempts=attempts+1 WHERE id=? AND claim_owner=? AND generation=? AND lease_until>clock_timestamp()",c.id(),c.owner(),c.generation())==1;
    }
    public void finish(Claim c,String status,String outcome,Duration delay) {
        jdbc.update("""
                UPDATE taxido.push_delivery SET status=?,outcome=?,claim_owner=NULL,lease_until=NULL,
                next_attempt_at=clock_timestamp()+(? * interval '1 millisecond'),updated_at=clock_timestamp()
                WHERE id=? AND claim_owner=? AND generation=? AND lease_until>clock_timestamp()
                """,status,outcome,delay.toMillis(),c.id(),c.owner(),c.generation());
    }
    public void cooldown(Duration delay) {jdbc.update("UPDATE taxido.push_pacing SET next_send_at=GREATEST(next_send_at,clock_timestamp()+(? * interval '1 millisecond')) WHERE id=1",delay.toMillis());}
    public int cleanup() {return jdbc.queryForObject("SELECT taxido.cleanup_mobile_push()",Integer.class);}
    public long count(String kind) {
        return switch(kind) {
            case "registered" -> jdbc.queryForObject("SELECT count(*) FROM taxido.mobile_device_registration WHERE revoked_at IS NULL",Long.class);
            case "revoked" -> jdbc.queryForObject("SELECT count(*) FROM taxido.mobile_device_registration WHERE revoked_at IS NOT NULL",Long.class);
            case "pending" -> jdbc.queryForObject("SELECT count(*) FROM taxido.push_delivery WHERE status='PENDING'",Long.class);
            case "claimed" -> jdbc.queryForObject("SELECT count(*) FROM taxido.push_delivery WHERE status='CLAIMED'",Long.class);
            default -> throw new IllegalArgumentException("Unknown push gauge");
        };
    }
}
