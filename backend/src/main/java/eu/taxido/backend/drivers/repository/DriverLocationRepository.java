package eu.taxido.backend.drivers.repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class DriverLocationRepository {
    private final JdbcTemplate jdbc;
    public DriverLocationRepository(JdbcTemplate jdbc) {this.jdbc=jdbc;}
    public record Sample(UUID driverId,double latitude,double longitude,double accuracyMeters,Instant observedAt,Instant receivedAt) {
        @Override public String toString() {return "DriverLocation[redacted]";}
    }
    public Optional<Sample> current(UUID id) {
        return current(id,false);
    }
    public Optional<Sample> lockCurrent(UUID id) {return current(id,true);}
    private Optional<Sample> current(UUID id,boolean lock) {
        return jdbc.query("SELECT * FROM taxido.driver_current_location WHERE driver_id=?"+(lock?" FOR UPDATE":""),(rs,row)->new Sample(id,rs.getDouble("latitude"),rs.getDouble("longitude"),
                rs.getDouble("accuracy_meters"),rs.getTimestamp("observed_at").toInstant(),rs.getTimestamp("received_at").toInstant()),id).stream().findFirst();
    }
    public boolean upsert(Sample sample) {
        return jdbc.update("""
                INSERT INTO taxido.driver_current_location(driver_id,latitude,longitude,accuracy_meters,observed_at,received_at) VALUES (?,?,?,?,?,?)
                ON CONFLICT(driver_id) DO UPDATE SET latitude=EXCLUDED.latitude,longitude=EXCLUDED.longitude,accuracy_meters=EXCLUDED.accuracy_meters,
                    observed_at=EXCLUDED.observed_at,received_at=EXCLUDED.received_at
                WHERE EXCLUDED.observed_at>taxido.driver_current_location.observed_at AND EXCLUDED.received_at>=taxido.driver_current_location.received_at
                """,sample.driverId(),sample.latitude(),sample.longitude(),sample.accuracyMeters(),Timestamp.from(sample.observedAt()),Timestamp.from(sample.receivedAt()))==1;
    }
    public int removeBefore(Instant cutoff) {
        return jdbc.update("""
                DELETE FROM taxido.driver_current_location WHERE driver_id IN (
                    SELECT driver_id FROM taxido.driver_current_location WHERE received_at<? ORDER BY received_at,driver_id LIMIT 500 FOR UPDATE SKIP LOCKED)
                """,Timestamp.from(cutoff));
    }
    /** Drivers-owned relation. Bind observed/received cutoffs, now, future limit, accuracy limit, in that order. */
    public static String freshRelationSql() {
        return "SELECT * FROM taxido.driver_current_location WHERE observed_at>? AND received_at>? AND received_at<=? AND observed_at<=? AND accuracy_meters<=?";
    }
    public static String currentRelationSql() {return "SELECT driver_id,latitude,longitude FROM taxido.driver_current_location";}
    public static String arrivalRelationSql() {
        return "SELECT geo_point,observed_at,received_at,accuracy_meters FROM taxido.driver_current_location WHERE driver_id=?";
    }
}
