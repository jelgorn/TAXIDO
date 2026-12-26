package eu.taxido.backend.payments.repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class PaymentHoldRepository {
    private final JdbcTemplate jdbc;
    public PaymentHoldRepository(JdbcTemplate jdbc) {this.jdbc=jdbc;}
    public record Hold(UUID booking,String reason,Instant deadline,String decision) { }

    public void open(UUID booking,String reason,Instant at,Instant deadline) {
        jdbc.update("INSERT INTO taxido.payment_hold(booking_id,reason,held_at,review_deadline) VALUES (?,?,?,?)",
                booking,reason,Timestamp.from(at),Timestamp.from(deadline));
    }
    public Optional<Hold> find(UUID booking) {
        return jdbc.query("SELECT reason,review_deadline,decision FROM taxido.payment_hold WHERE booking_id=?",
                (r,n)->new Hold(booking,r.getString(1),r.getTimestamp(2).toInstant(),r.getString(3)),booking).stream().findFirst();
    }
    public boolean decide(UUID booking,String decision,UUID actor,String note,Instant at) {
        return jdbc.update("UPDATE taxido.payment_hold SET decision=?,decided_at=?,decided_by=?,note=? WHERE booking_id=? AND decision IS NULL",
                decision,Timestamp.from(at),actor,note,booking)==1;
    }
    public List<UUID> expired(Instant now,int limit) {
        return jdbc.queryForList("SELECT booking_id FROM taxido.payment_hold WHERE decision IS NULL AND review_deadline<=? ORDER BY review_deadline LIMIT ?",
                UUID.class,Timestamp.from(now),limit);
    }
}
