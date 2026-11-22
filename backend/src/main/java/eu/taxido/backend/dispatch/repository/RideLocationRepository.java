package eu.taxido.backend.dispatch.repository;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class RideLocationRepository {
    private final JdbcTemplate jdbc;
    public RideLocationRepository(JdbcTemplate jdbc) {this.jdbc=jdbc;}
    public record Sample(UUID bookingId,UUID reservationId,UUID driverId,UUID sourceSessionId,double latitude,double longitude,
                         double accuracyMeters,Instant observedAt,Instant receivedAt) {
        @Override public String toString() {return "RideLocation[redacted]";}
    }
    public Instant now() {return jdbc.queryForObject("SELECT clock_timestamp()",(rs,row)->rs.getTimestamp(1).toInstant());}
    public Optional<Sample> current(UUID booking) {
        return jdbc.query("SELECT * FROM taxido.ride_current_location WHERE booking_id=?",(rs,row)->new Sample(booking,
                rs.getObject("reservation_id",UUID.class),rs.getObject("driver_id",UUID.class),rs.getObject("source_session_id",UUID.class),
                rs.getDouble("latitude"),rs.getDouble("longitude"),rs.getDouble("accuracy_meters"),
                rs.getTimestamp("observed_at").toInstant(),rs.getTimestamp("received_at").toInstant()),booking).stream().findFirst();
    }
    /** Account -> Booking -> Driver serializes writers, including when no location row exists yet. */
    public boolean upsert(Sample s,Duration interval) {
        return jdbc.update("""
                INSERT INTO taxido.ride_current_location(booking_id,reservation_id,driver_id,source_session_id,latitude,longitude,accuracy_meters,observed_at,received_at)
                VALUES (?,?,?,?,?,?,?,?,?) ON CONFLICT(booking_id) DO UPDATE SET source_session_id=EXCLUDED.source_session_id,
                    latitude=EXCLUDED.latitude,longitude=EXCLUDED.longitude,accuracy_meters=EXCLUDED.accuracy_meters,
                    observed_at=EXCLUDED.observed_at,received_at=EXCLUDED.received_at
                WHERE EXCLUDED.reservation_id=taxido.ride_current_location.reservation_id AND EXCLUDED.driver_id=taxido.ride_current_location.driver_id
                    AND EXCLUDED.observed_at>taxido.ride_current_location.observed_at
                    AND EXCLUDED.received_at>=taxido.ride_current_location.received_at+(? * interval '1 microsecond')
                """,s.bookingId(),s.reservationId(),s.driverId(),s.sourceSessionId(),s.latitude(),s.longitude(),s.accuracyMeters(),
                Timestamp.from(s.observedAt()),Timestamp.from(s.receivedAt()),interval.toNanos()/1000)==1;
    }
    public int removeBefore(Instant cutoff) {
        return jdbc.update("""
                DELETE FROM taxido.ride_current_location WHERE booking_id IN (
                    SELECT booking_id FROM taxido.ride_current_location WHERE received_at<? ORDER BY received_at,booking_id
                    LIMIT 500 FOR UPDATE SKIP LOCKED)
                """,Timestamp.from(cutoff));
    }
}
