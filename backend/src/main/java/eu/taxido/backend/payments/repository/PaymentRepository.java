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
    public static String authorizedBookingsSql() {return "SELECT booking_id FROM taxido.payment_record WHERE method='CARD' AND authorized_at IS NOT NULL";}
    private final JdbcTemplate jdbc;
    public PaymentRepository(JdbcTemplate jdbc) {this.jdbc=jdbc;}
    public Optional<PaymentView> find(UUID booking,boolean lock) {
        return jdbc.query("SELECT * FROM taxido.payment_record WHERE booking_id=?"+(lock?" FOR UPDATE":""),(rs,row)->new PaymentView(rs.getObject("id",UUID.class),booking,rs.getString("method"),rs.getString("mode"),rs.getString("status"),rs.getBigDecimal("amount"),rs.getString("currency"),rs.getTimestamp("created_at").toInstant(),rs.getTimestamp("authorized_at")==null?null:rs.getTimestamp("authorized_at").toInstant(),rs.getTimestamp("settled_at")==null?null:rs.getTimestamp("settled_at").toInstant()),booking).stream().findFirst();
    }
    public void insert(PaymentView p,UUID quote,UUID tariff) {insert(p,quote,tariff,null);}
    public void insert(PaymentView p,UUID quote,UUID tariff,UUID intent) {
        jdbc.update("INSERT INTO taxido.payment_record(id,booking_id,method,mode,quote_id,tariff_version_id,amount,currency,status,created_at,intent_id) VALUES (?,?,?,'DEMO',?,?,?,?,'UNSETTLED',?,?)",p.paymentId(),p.bookingId(),p.method(),quote,tariff,p.amount(),p.currency(),Timestamp.from(p.createdAt()),intent);
    }
    public void update(PaymentView p,String status,Instant now) {
        jdbc.update("UPDATE taxido.payment_record SET status=?,revision=revision+1,authorized_at=CASE WHEN ?='DEMO_AUTHORIZED' THEN ? ELSE authorized_at END,settled_at=CASE WHEN ?='DEMO_SUCCEEDED' THEN ? ELSE settled_at END WHERE id=?",status,status,Timestamp.from(now),status,Timestamp.from(now),p.paymentId());
    }
    public UUID event(UUID payment,String operation,String status,UUID actor,byte[] key,Instant now,UUID reference) {return event(payment,operation,status,actor,key,now,reference,operation.equals("CREATE")?"INTERNAL_UAT":"DEMO_ADAPTER");}
    public UUID event(UUID payment,String operation,String status,UUID actor,byte[] key,Instant now,UUID reference,String source) {
        UUID id=UUID.randomUUID();
        jdbc.update("INSERT INTO taxido.payment_event(id,payment_id,revision,operation,status,actor_account_id,source,key_hash,occurred_at,adapter_reference) SELECT ?,id,revision,?,?,?, ?,?,?,? FROM taxido.payment_record WHERE id=?",id,operation,status,actor,source,key,Timestamp.from(now),reference,payment);
        return id;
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
    public boolean authorized(UUID booking) {return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM taxido.payment_record WHERE booking_id=? AND method='CARD' AND authorized_at IS NOT NULL)",Boolean.class,booking));}
}
