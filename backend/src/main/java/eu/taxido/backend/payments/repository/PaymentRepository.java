package eu.taxido.backend.payments.repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import eu.taxido.backend.payments.application.PaymentView;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class PaymentRepository {
    public static String authorizedBookingsSql() {return "SELECT p.booking_id FROM taxido.payment_record p JOIN taxido.gopay_payment g ON g.intent_id=p.intent_id WHERE p.method='CARD' AND p.mode='GOPAY' AND p.status='AUTHORIZED' AND g.provider_state='AUTHORIZED' AND g.authorized_at IS NOT NULL AND g.captured_at IS NULL AND g.voided_at IS NULL AND g.disposition='OPEN'";}
    private final JdbcTemplate jdbc;
    public PaymentRepository(JdbcTemplate jdbc) {this.jdbc=jdbc;}
    public Optional<PaymentView> find(UUID booking,boolean lock) {
        // Bound records store recognition at binding; the intent retains the original authorization time.
        return jdbc.query("SELECT p.*,g.environment,CASE WHEN p.authorized_at IS NOT NULL THEN COALESCE(i.authorized_at,p.authorized_at) END AS authorization_occurred_at FROM taxido.payment_record p LEFT JOIN taxido.payment_intent i ON i.id=p.intent_id LEFT JOIN taxido.gopay_payment g ON g.intent_id=p.intent_id WHERE p.booking_id=?"+(lock?" FOR UPDATE OF p":""),(rs,row)->new PaymentView(rs.getObject("id",UUID.class),booking,rs.getString("method"),rs.getString("mode"),rs.getString("status"),rs.getBigDecimal("amount"),rs.getString("currency"),rs.getTimestamp("created_at").toInstant(),rs.getTimestamp("authorization_occurred_at")==null?null:rs.getTimestamp("authorization_occurred_at").toInstant(),rs.getTimestamp("settled_at")==null?null:rs.getTimestamp("settled_at").toInstant(),rs.getString("environment")),booking).stream().findFirst();
    }
    public Optional<UUID> boundIntent(UUID booking) {return jdbc.query("SELECT intent_id FROM taxido.payment_record WHERE booking_id=? AND mode='GOPAY'",(r,n)->r.getObject(1,UUID.class),booking).stream().findFirst();}
    public void bind(eu.taxido.backend.bookings.application.BookingPaymentAccess.Snapshot b,eu.taxido.backend.payments.application.AuthorizedIntentAccess.Authorization authorization,Instant now) {
        UUID payment=UUID.randomUUID();
        jdbc.update("INSERT INTO taxido.payment_record(id,booking_id,method,mode,quote_id,tariff_version_id,amount,currency,status,created_at,intent_id) VALUES (?,?,'CARD','GOPAY',?,?,?,?,'UNSETTLED',?,?)",payment,b.id(),b.quoteId(),b.tariffVersionId(),b.amount(),b.currency(),Timestamp.from(now),authorization.intentId());
        event(payment,"CREATE","UNSETTLED",b.owner(),authorization.reference(),now);
        jdbc.update("UPDATE taxido.payment_record SET status='AUTHORIZED',authorized_at=?,revision=1 WHERE id=?",Timestamp.from(now),payment);
        event(payment,"AUTHORIZE","AUTHORIZED",b.owner(),authorization.reference(),now);
    }
    /** Projects a verified effect or initial uncertainty onto the receipt already locked by the caller. */
    public boolean financial(PaymentView payment,String status,UUID owner,UUID reference,Instant at) {
        boolean allowed=switch(status) {
            case "CAPTURED","VOIDED" -> payment.status().equals("AUTHORIZED")
                    || payment.status().equals("RECONCILIATION_REQUIRED") && payment.settledAt()==null;
            case "REFUNDED" -> payment.status().equals("CAPTURED")
                    || payment.status().equals("RECONCILIATION_REQUIRED") && payment.settledAt()!=null;
            case "RECONCILIATION_REQUIRED" -> payment.status().equals("AUTHORIZED");
            default -> throw new IllegalArgumentException("Invalid GoPay financial status");
        };
        if(!allowed)return false;
        revise(payment,status,at);
        event(payment.paymentId(),status.equals("CAPTURED")?"CAPTURE":status.equals("VOIDED")?"VOID":status.equals("REFUNDED")?"REFUND":"RECONCILE",status,owner,reference,at);
        return true;
    }
    /** Repairs the legacy CAPTURED -> RECONCILIATION_REQUIRED projection using its original event. */
    public void restoreCapture(PaymentView payment,UUID owner,Instant at) {
        UUID reference=jdbc.queryForObject("""
                SELECT adapter_reference FROM taxido.payment_event
                WHERE payment_id=? AND source='GOPAY' AND operation='CAPTURE' AND status='CAPTURED'
                ORDER BY revision LIMIT 1
                """,UUID.class,payment.paymentId());
        revise(payment,"CAPTURED",at);
        event(payment.paymentId(),"RECONCILE","CAPTURED",owner,reference,at);
    }
    private void revise(PaymentView payment,String status,Instant at) {
        if(jdbc.update("UPDATE taxido.payment_record SET status=?,settled_at=CASE WHEN ?='CAPTURED' AND settled_at IS NULL THEN ? ELSE settled_at END,revision=revision+1 WHERE id=? AND mode='GOPAY'",status,status,Timestamp.from(at),payment.paymentId())!=1)
            throw new IllegalStateException("Missing verified GoPay payment");
    }
    private void event(UUID payment,String operation,String status,UUID owner,UUID reference,Instant at) {
        String identity=operation.equals("RECONCILE") && status.equals("CAPTURED")
                ?"RECONCILE:CAPTURED:"+payment:operation+":"+reference;
        byte[] key;
        try {key=java.security.MessageDigest.getInstance("SHA-256").digest(identity.getBytes(java.nio.charset.StandardCharsets.UTF_8));}
        catch(java.security.NoSuchAlgorithmException impossible) {throw new IllegalStateException(impossible);}
        jdbc.update("INSERT INTO taxido.payment_event(id,payment_id,revision,operation,status,actor_account_id,source,key_hash,occurred_at,adapter_reference) SELECT ?,id,revision,?,?,?,'GOPAY',?,?,? FROM taxido.payment_record WHERE id=?",UUID.randomUUID(),operation,status,owner,key,Timestamp.from(at),reference,payment);
    }
    public record Event(UUID payment,String operation,String status,UUID reference) { }
    public Optional<Event> replay(UUID actor,byte[] key) {
        return jdbc.query("SELECT payment_id,operation,status,adapter_reference FROM taxido.payment_event WHERE actor_account_id=? AND key_hash=?",(rs,row)->new Event(rs.getObject(1,UUID.class),rs.getString(2),rs.getString(3),rs.getObject(4,UUID.class)),actor,key).stream().findFirst();
    }
    public Event latest(UUID payment) {return jdbc.queryForObject("SELECT payment_id,operation,status,adapter_reference FROM taxido.payment_event WHERE payment_id=? ORDER BY revision DESC LIMIT 1",(rs,row)->new Event(rs.getObject(1,UUID.class),rs.getString(2),rs.getString(3),rs.getObject(4,UUID.class)),payment);}
    public record Settlement(UUID eventId,Instant occurredAt) { }
    public Settlement settlement(UUID payment) {
        return jdbc.queryForObject("SELECT id,occurred_at FROM taxido.payment_event WHERE payment_id=? AND status='DEMO_SUCCEEDED'",(rs,row)->new Settlement(rs.getObject(1,UUID.class),rs.getTimestamp(2).toInstant()),payment);
    }
    public int recent(UUID actor,Instant since) {return jdbc.queryForObject("SELECT count(*) FROM taxido.payment_event WHERE actor_account_id=? AND occurred_at>=?",Integer.class,actor,Timestamp.from(since));}
    public boolean authorized(UUID booking) {return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM ("+authorizedBookingsSql()+") p WHERE booking_id=?)",Boolean.class,booking));}
}
