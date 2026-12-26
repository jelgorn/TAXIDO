package eu.taxido.backend;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/** A ride that is expected to be charged must show that the Driver actually drove it. */
final class RideDriveFixture {
    private RideDriveFixture() { }
    /** Drives the assigned Driver to the pickup before ARRIVE. */
    static void toPickup(JdbcTemplate sql,UUID booking) {
        sql.update("DELETE FROM taxido.ride_current_location WHERE booking_id=?",booking);
        sql.update("DELETE FROM taxido.tracking_current_location WHERE booking_id=?",booking);
        sql.update("DELETE FROM taxido.driver_current_location WHERE driver_id IN (SELECT driver_id FROM taxido.dispatch_capacity_reservation WHERE booking_id=? AND status='ACTIVE')",booking);
        org.assertj.core.api.Assertions.assertThat(sql.update("""
                INSERT INTO taxido.driver_current_location(driver_id,latitude,longitude,accuracy_meters,observed_at,received_at)
                SELECT r.driver_id,s.latitude,s.longitude,10,r.created_at,r.created_at
                FROM taxido.booking_stop s JOIN taxido.dispatch_capacity_reservation r ON r.booking_id=s.booking_id AND r.status='ACTIVE'
                WHERE s.booking_id=? AND s.kind='PICKUP'
                """,booking)).isEqualTo(1);
    }
    /** Puts the assigned Driver's latest position at the drop-off, just after START. */
    static void toDestination(JdbcTemplate sql,UUID booking) {
        org.assertj.core.api.Assertions.assertThat(sql.update("""
                INSERT INTO taxido.driver_current_location(driver_id,latitude,longitude,accuracy_meters,observed_at,received_at)
                SELECT r.driver_id,s.latitude,s.longitude,10,b.started_at+interval '1 millisecond',b.started_at+interval '1 millisecond'
                FROM taxido.booking b
                JOIN taxido.booking_stop s ON s.booking_id=b.id AND s.kind='DROPOFF'
                JOIN taxido.dispatch_capacity_reservation r ON r.booking_id=b.id AND r.status='ACTIVE'
                WHERE b.id=?
                ON CONFLICT(driver_id) DO UPDATE SET latitude=EXCLUDED.latitude,longitude=EXCLUDED.longitude,
                    accuracy_meters=10,observed_at=EXCLUDED.observed_at,received_at=EXCLUDED.received_at
                """,booking)).isEqualTo(1);
    }
}
