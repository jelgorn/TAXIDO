package eu.taxido.backend;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

final class ArrivalFixture {
    static final Map<String,String> MANUAL=Map.of("mode","MANUAL");
    private ArrivalFixture() { }
    static Object body(String operation,Object other) {
        return "arrive".equals(operation)?MANUAL:other;
    }

    static void historicalAudit(JdbcTemplate db, UUID booking, UUID account, UUID driver, UUID reservation, Instant at) {
        db.update("""
                INSERT INTO taxido.booking_transition_audit(id,booking_id,operation,previous_state,new_state,actor_account_id,
                    actor_driver_id,reservation_id,occurred_at,actor_type,reason_code)
                VALUES (?,?,'ARRIVE','ASSIGNED','ARRIVED',?,?,?,?,'DRIVER','DRIVER_ARRIVED')
                """,UUID.randomUUID(),booking,account,driver,reservation,Timestamp.from(at));
    }
}
