package eu.taxido.backend.payments.repository;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import eu.taxido.backend.payments.application.PaymentIntentView;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class PaymentIntentRepository {
    private final JdbcTemplate jdbc;
    public PaymentIntentRepository(JdbcTemplate jdbc) {this.jdbc=jdbc;}
    public record Intent(UUID id,UUID owner,UUID quote,UUID tariff,BigDecimal amount,String currency,String status,
            Instant created,Instant expires,Instant authorized,UUID booking,byte[] key,UUID reference,int revision,UUID claim,Instant claimUntil) {
        public PaymentIntentView view() {return new PaymentIntentView(id,quote,"CARD","DEMO",amount,currency,status,created,expires,authorized,booking,revision);}
        @Override public String toString() {return "Intent[redacted]";}
    }
    private Intent map(ResultSet r,int row) throws SQLException {
        return new Intent(r.getObject("id",UUID.class),r.getObject("owner_account_id",UUID.class),r.getObject("quote_id",UUID.class),r.getObject("tariff_version_id",UUID.class),r.getBigDecimal("amount"),r.getString("currency"),r.getString("status"),r.getTimestamp("created_at").toInstant(),r.getTimestamp("expires_at").toInstant(),time(r,"authorized_at"),r.getObject("booking_id",UUID.class),r.getBytes("key_hash"),r.getObject("adapter_reference",UUID.class),r.getInt("revision"),r.getObject("claim_id",UUID.class),time(r,"claim_until"));
    }
    private static Instant time(ResultSet r,String field) throws SQLException {var t=r.getTimestamp(field);return t==null?null:t.toInstant();}
    public Optional<Intent> own(UUID id,UUID owner,boolean lock) {return jdbc.query("SELECT * FROM taxido.payment_intent WHERE id=? AND owner_account_id=?"+(lock?" FOR UPDATE":""),this::map,id,owner).stream().findFirst();}
    public Optional<Intent> byKey(UUID owner,byte[] key) {return jdbc.query("SELECT * FROM taxido.payment_intent WHERE owner_account_id=? AND key_hash=?",this::map,owner,key).stream().findFirst();}
    public void insert(UUID id,UUID owner,UUID quote,UUID tariff,BigDecimal amount,String currency,Instant now,Instant expires,byte[] key) {
        jdbc.update("INSERT INTO taxido.payment_intent(id,owner_account_id,quote_id,tariff_version_id,amount,currency,status,created_at,expires_at,key_hash,adapter_reference) VALUES (?,?,?,?,?,?,'PENDING_AUTHORIZATION',?,?,?,?)",id,owner,quote,tariff,amount,currency,Timestamp.from(now),Timestamp.from(expires),key,UUID.randomUUID());
    }
    public void change(Intent i,String status,Instant authorized,UUID booking,UUID claim,Instant claimUntil) {
        jdbc.update("UPDATE taxido.payment_intent SET status=?,authorized_at=?,booking_id=?,claim_id=?,claim_until=?,revision=revision+1 WHERE id=?",status,authorized==null?null:Timestamp.from(authorized),booking,claim,claimUntil==null?null:Timestamp.from(claimUntil),i.id());
    }
    public void event(Intent i,String operation,String outcome,byte[] key,Instant now) {
        jdbc.update("INSERT INTO taxido.payment_intent_event(id,intent_id,revision,operation,status,outcome,actor_account_id,occurred_at,key_hash,adapter_reference) SELECT ?,id,revision,?,status,?,owner_account_id,?,?,adapter_reference FROM taxido.payment_intent WHERE id=?",UUID.randomUUID(),operation,outcome,Timestamp.from(now),key,i.id());
    }
    public int recentReconciliations(UUID owner,Instant since) {return jdbc.queryForObject("SELECT count(*) FROM taxido.payment_intent_event WHERE actor_account_id=? AND operation='RECONCILE_STARTED' AND occurred_at>=?",Integer.class,owner,Timestamp.from(since));}
    public boolean requested(UUID id,String operation,byte[] key) {return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM taxido.payment_intent_event WHERE intent_id=? AND operation=? AND key_hash=?)",Boolean.class,id,operation,key));}
    public int recent(UUID owner,Instant since) {return jdbc.queryForObject("SELECT count(*) FROM taxido.payment_intent WHERE owner_account_id=? AND created_at>=?",Integer.class,owner,Timestamp.from(since));}
    public record Backlog(String status,long count,Instant oldestCreatedAt) { }
    public java.util.List<Backlog> backlog() {return jdbc.query("SELECT status,count(*) AS total,min(created_at) AS oldest FROM taxido.payment_intent GROUP BY status ORDER BY status",(r,n)->new Backlog(r.getString("status"),r.getLong("total"),r.getTimestamp("oldest").toInstant()));}
    public record Cleanup(UUID batchId,int removed) { }
    public Cleanup cleanup(UUID actor,UUID session,byte[] key) {return jdbc.queryForObject("SELECT * FROM taxido.cleanup_payment_intents(?,?,?)",(r,n)->new Cleanup(r.getObject("batch_id",UUID.class),r.getInt("removed")),actor,session,key);}
    public boolean retentionEnabled() {return Boolean.TRUE.equals(jdbc.queryForObject("SELECT enabled FROM taxido.payment_intent_retention_policy WHERE id=1",Boolean.class));}
    public boolean conflictingQuote(UUID quote) {return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM taxido.payment_intent WHERE quote_id=? AND status NOT IN ('REJECTED','EXPIRED'))",Boolean.class,quote));}
}
