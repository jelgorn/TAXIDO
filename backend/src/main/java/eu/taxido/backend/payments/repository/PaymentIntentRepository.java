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
    private static final String RESOLVED="i.status IN ('REJECTED','EXPIRED') AND (i.mode='DEMO' OR g.disposition='OPEN' AND g.captured_at IS NULL AND (g.authorized_at IS NULL OR g.voided_at IS NOT NULL) AND NOT EXISTS(SELECT 1 FROM taxido.gopay_operation o WHERE o.intent_id=i.id AND o.kind<>'STATUS' AND o.state IN ('READY','IN_FLIGHT','UNKNOWN','REVIEW')))";
    private static final String SELECT="SELECT i.*,g.checkout_url,g.environment,g.provider_state,("+RESOLVED+") AS checkout_resolved FROM taxido.payment_intent i LEFT JOIN taxido.gopay_payment g ON g.intent_id=i.id ";
    public record Intent(UUID id,UUID owner,UUID quote,UUID tariff,BigDecimal amount,String currency,String status,
            Instant created,Instant expires,Instant authorized,UUID booking,byte[] key,UUID reference,int revision,UUID claim,Instant claimUntil,String mode,String gwUrl,String environment,String providerState,boolean checkoutResolved) {
        public PaymentIntentView view() {return new PaymentIntentView(id,quote,"CARD",mode,amount,currency,status,created,expires,authorized,booking,revision,gwUrl,environment,providerState,checkoutResolved);}
        @Override public String toString() {return "Intent[redacted]";}
    }
    private Intent map(ResultSet r,int row) throws SQLException {
        return new Intent(r.getObject("id",UUID.class),r.getObject("owner_account_id",UUID.class),r.getObject("quote_id",UUID.class),r.getObject("tariff_version_id",UUID.class),r.getBigDecimal("amount"),r.getString("currency"),r.getString("status"),r.getTimestamp("created_at").toInstant(),r.getTimestamp("expires_at").toInstant(),time(r,"authorized_at"),r.getObject("booking_id",UUID.class),r.getBytes("key_hash"),r.getObject("adapter_reference",UUID.class),r.getInt("revision"),r.getObject("claim_id",UUID.class),time(r,"claim_until"),r.getString("mode"),r.getString("checkout_url"),r.getString("environment"),r.getString("provider_state"),r.getBoolean("checkout_resolved"));
    }
    private static Instant time(ResultSet r,String field) throws SQLException {var t=r.getTimestamp(field);return t==null?null:t.toInstant();}
    public Optional<Intent> own(UUID id,UUID owner,boolean lock) {return jdbc.query(SELECT+"WHERE i.id=? AND i.owner_account_id=?"+(lock?" FOR UPDATE OF i":""),this::map,id,owner).stream().findFirst();}
    public java.util.List<PaymentIntentView> realtimeIntents(UUID owner,int limit) {
        return jdbc.query(SELECT+"WHERE i.owner_account_id=? ORDER BY i.created_at DESC,i.id DESC LIMIT ?",
                (r,n)->map(r,n).view(),owner,limit);
    }
    private static final String PENDING_PROVIDER="""
            SELECT intent_id FROM taxido.gopay_payment WHERE disposition<>'OPEN'
               OR (authorized_at IS NOT NULL AND captured_at IS NULL AND voided_at IS NULL)
            """;
    private static final String PENDING_OPERATIONS="""
            SELECT intent_id FROM taxido.gopay_operation WHERE state IN ('READY','IN_FLIGHT','UNKNOWN','REVIEW')
            """;

    /** Payment-owned read relation for dispatch to intersect with its own reservation attribution. */
    public static String recoveryBookingRelation() {
        return "SELECT i.booking_id FROM taxido.payment_intent i JOIN ("+PENDING_PROVIDER+" UNION "
                +PENDING_OPERATIONS+" AND kind IN ('CAPTURE','VOID','REFUND')) pending ON pending.intent_id=i.id"
                +" WHERE i.booking_id IS NOT NULL";
    }

    public java.util.List<PaymentIntentView> activeIntents(UUID owner,java.util.List<UUID> activeBookings,int limit) {
        String candidates="""
                SELECT id FROM taxido.payment_intent WHERE owner_account_id=? AND mode='GOPAY'
                   AND status IN ('PENDING_AUTHORIZATION','UNKNOWN','AUTHORIZED')
                UNION
                """+PENDING_PROVIDER+" UNION "+PENDING_OPERATIONS+" AND kind<>'STATUS'";
        var args=new java.util.ArrayList<Object>();
        args.add(owner);
        args.add(owner);
        if (!activeBookings.isEmpty()) {
            candidates+=" UNION SELECT id FROM taxido.payment_intent WHERE booking_id IN ("
                    +String.join(",",java.util.Collections.nCopies(activeBookings.size(),"?"))+")";
            args.addAll(activeBookings);
        }
        args.add(limit);
        return jdbc.query(SELECT+"WHERE i.owner_account_id=? AND i.mode='GOPAY' AND i.id IN ("+candidates+")"
                +" AND (i.booking_id IS NOT NULL OR ("+RESOLVED+") IS NOT TRUE)"
                +" ORDER BY i.created_at DESC,i.id DESC LIMIT ?",(r,n)->map(r,n).view(),args.toArray());
    }
    public Optional<Intent> byKey(UUID owner,byte[] key) {return jdbc.query(SELECT+"WHERE i.owner_account_id=? AND i.key_hash=?",this::map,owner,key).stream().findFirst();}
    public java.util.List<UUID> bindingCandidates() {
        return jdbc.query("""
                SELECT i.id FROM taxido.payment_intent i WHERE i.mode='GOPAY' AND i.status='AUTHORIZED'
                  AND NOT EXISTS(SELECT 1 FROM taxido.gopay_operation o WHERE o.intent_id=i.id AND o.kind='STATUS' AND o.state='REVIEW')
                ORDER BY i.authorized_at,i.id LIMIT 16
                """,(r,n)->r.getObject(1,UUID.class));
    }
    public Optional<Intent> byId(UUID id) {return jdbc.query(SELECT+"WHERE i.id=?",this::map,id).stream().findFirst();}
    public boolean unresolvedCheckout(UUID owner) {return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM taxido.payment_intent i LEFT JOIN taxido.gopay_payment g ON g.intent_id=i.id WHERE i.owner_account_id=? AND i.mode='GOPAY' AND i.booking_id IS NULL AND NOT ("+RESOLVED+"))",Boolean.class,owner));}
    public void insert(UUID id,UUID owner,UUID quote,UUID tariff,BigDecimal amount,String currency,Instant now,Instant expires,byte[] key) {
        jdbc.update("INSERT INTO taxido.payment_intent(id,owner_account_id,quote_id,tariff_version_id,mode,amount,currency,status,created_at,expires_at,key_hash,adapter_reference) VALUES (?,?,?,?,'GOPAY',?,?,'PENDING_AUTHORIZATION',?,?,?,?)",id,owner,quote,tariff,amount,currency,Timestamp.from(now),Timestamp.from(expires),key,UUID.randomUUID());
    }
    public void change(Intent i,String status,Instant authorized,UUID booking,UUID claim,Instant claimUntil) {
        if(!i.mode().equals("GOPAY"))throw new IllegalStateException("Historical intents are read only");
        jdbc.update("UPDATE taxido.payment_intent SET status=?,authorized_at=?,booking_id=?,claim_id=?,claim_until=?,revision=revision+1 WHERE id=?",status,stamp(authorized),booking,claim,stamp(claimUntil),i.id());
    }
    private static Timestamp stamp(Instant time) {return time==null?null:Timestamp.from(time);}
    public void event(Intent i,String operation,String outcome,byte[] key,Instant time) {
        jdbc.update("INSERT INTO taxido.payment_intent_event(id,intent_id,revision,operation,status,outcome,actor_account_id,occurred_at,key_hash,adapter_reference) SELECT ?,id,revision,?,status,?,owner_account_id,?,?,adapter_reference FROM taxido.payment_intent WHERE id=?",UUID.randomUUID(),operation,outcome,Timestamp.from(time),key,i.id());
    }
    public boolean verifiedAuthorization(UUID id) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM taxido.gopay_payment p JOIN taxido.gopay_observation o ON o.intent_id=p.intent_id JOIN taxido.gopay_operation op ON op.id=o.operation_id WHERE p.intent_id=? AND p.authorized_at IS NOT NULL AND p.provider_state='AUTHORIZED' AND p.disposition='OPEN' AND p.captured_at IS NULL AND p.voided_at IS NULL AND o.id=p.last_observation_id AND o.provider_state='AUTHORIZED' AND op.kind='STATUS')",Boolean.class,id));
    }
    public Optional<UUID> reconciliationRequest(UUID owner,byte[] key) {return jdbc.query("SELECT intent_id FROM taxido.gopay_reconcile_request WHERE owner_account_id=? AND key_hash=?",(r,n)->r.getObject(1,UUID.class),owner,key).stream().findFirst();}
    public int recentRequests(UUID owner) {return jdbc.queryForObject("SELECT count(*) FROM taxido.gopay_reconcile_request WHERE owner_account_id=? AND created_at>=clock_timestamp()-interval '1 minute'",Integer.class,owner);}
    public void reconciliationRequest(UUID owner,UUID intent,byte[] key) {jdbc.update("INSERT INTO taxido.gopay_reconcile_request(owner_account_id,intent_id,key_hash) VALUES (?,?,?)",owner,intent,key);}
    public int recentReconciliations(UUID owner,Instant since) {return jdbc.queryForObject("SELECT count(*) FROM taxido.payment_intent_event WHERE actor_account_id=? AND operation='RECONCILE_STARTED' AND occurred_at>=?",Integer.class,owner,Timestamp.from(since));}
    public boolean requested(UUID id,String operation,byte[] key) {return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM taxido.payment_intent_event WHERE intent_id=? AND operation=? AND key_hash=?)",Boolean.class,id,operation,key));}
    public int recent(UUID owner,Instant since) {return jdbc.queryForObject("SELECT count(*) FROM taxido.payment_intent WHERE owner_account_id=? AND created_at>=?",Integer.class,owner,Timestamp.from(since));}
    public Optional<SandboxBudget> eligibleSandboxBudget(UUID budget,String approval,long merchant,UUID owner) {
        return jdbc.query("""
                SELECT b.id,b.approval_reference FROM taxido.sandbox_financial_budget b
                WHERE b.id=coalesce(?,b.id) AND b.approval_reference=coalesce(?,b.approval_reference)
                  AND b.merchant_goid=? AND ?=ANY(b.accounts)
                  AND b.closed_at IS NULL AND clock_timestamp()>=b.opens_at AND clock_timestamp()<b.closes_at
                  AND b.reserved_intents<b.max_intents AND b.reserved_cents<b.max_total_cents
                  AND (b.max_intents_per_utc_day IS NULL OR (SELECT count(*) FROM taxido.sandbox_financial_reservation d
                       WHERE d.budget_id=b.id AND d.reserved_at>=date_trunc('day',statement_timestamp(),'UTC'))<b.max_intents_per_utc_day)
                  AND (SELECT count(*) FROM taxido.sandbox_financial_reservation r
                       WHERE r.budget_id=b.id AND r.owner_account_id=?)<b.max_intents_per_account
                """,(row,index)->new SandboxBudget(row.getObject("id",UUID.class),row.getString("approval_reference")),
                budget,approval,merchant,owner,owner).stream().findFirst();
    }
    public record SandboxBudget(UUID id,String reference) { }
    public boolean reserveSandboxBudget(UUID budget,String approval,UUID intent) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT taxido.reserve_sandbox_financial_budget(?,?,?)",
                Boolean.class,budget,approval,intent));
    }
    public boolean reserveStagingSandboxQuote(UUID budget,String approval,UUID intent) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT taxido.reserve_staging_sandbox_quote(?,?,?)",
                Boolean.class,budget,approval,intent));
    }
    public record Backlog(String status,long count,Instant oldestCreatedAt) { }
    public java.util.List<Backlog> backlog() {return jdbc.query("SELECT status,count(*) AS total,min(created_at) AS oldest FROM taxido.payment_intent GROUP BY status ORDER BY status",(r,n)->new Backlog(r.getString("status"),r.getLong("total"),r.getTimestamp("oldest").toInstant()));}
    public record Cleanup(UUID batchId,int removed) { }
    public Cleanup cleanup(UUID actor,UUID session,byte[] key) {return jdbc.queryForObject("SELECT * FROM taxido.cleanup_payment_intents(?,?,?)",(r,n)->new Cleanup(r.getObject("batch_id",UUID.class),r.getInt("removed")),actor,session,key);}
    public boolean retentionEnabled() {return Boolean.TRUE.equals(jdbc.queryForObject("SELECT enabled FROM taxido.payment_intent_retention_policy WHERE id=1",Boolean.class));}
    public boolean conflictingQuote(UUID quote) {return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM taxido.payment_intent WHERE quote_id=? AND status NOT IN ('REJECTED','EXPIRED'))",Boolean.class,quote));}
}
