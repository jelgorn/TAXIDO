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

    /** Reports the assigned driver as physically standing at a stop, as a real GPS fix would before the ride step. */
    static void atPickup(JdbcTemplate db, UUID booking, Instant at) { standAt(db,booking,"PICKUP",at); }
    static void atDropoff(JdbcTemplate db, UUID booking, Instant at) { standAt(db,booking,"DROPOFF",at); }

    private static void standAt(JdbcTemplate db, UUID booking, String stop, Instant at) {
        UUID driver=db.queryForObject("SELECT driver_id FROM taxido.dispatch_capacity_reservation WHERE booking_id=? AND status='ACTIVE'",UUID.class,booking);
        db.update("DELETE FROM taxido.driver_current_location WHERE driver_id=?",driver);
        if(db.update("""
                INSERT INTO taxido.driver_current_location(driver_id,latitude,longitude,accuracy_meters,observed_at,received_at)
                SELECT ?,latitude,longitude,5,?,? FROM taxido.booking_stop WHERE booking_id=? AND kind=?
                """,driver,Timestamp.from(at),Timestamp.from(at),booking,stop)!=1) throw new IllegalStateException("Missing "+stop);
    }

    static void historicalAudit(JdbcTemplate db, UUID booking, UUID account, UUID driver, UUID reservation, Instant at) {
        db.update("""
                INSERT INTO taxido.booking_transition_audit(id,booking_id,operation,previous_state,new_state,actor_account_id,
                    actor_driver_id,reservation_id,occurred_at,actor_type,reason_code)
                VALUES (?,?,'ARRIVE','ASSIGNED','ARRIVED',?,?,?,?,'DRIVER','DRIVER_ARRIVED')
                """,UUID.randomUUID(),booking,account,driver,reservation,Timestamp.from(at));
    }
}
