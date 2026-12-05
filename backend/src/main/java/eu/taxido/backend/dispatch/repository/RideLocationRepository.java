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
    public Optional<Sample> current(UUID booking) {return current(booking,0);}

    public Optional<Sample> current(UUID booking,long generation) {
        String sql=generation==0?"SELECT * FROM taxido.ride_current_location WHERE booking_id=?":
                "SELECT * FROM taxido.tracking_current_location WHERE booking_id=? AND generation=?";
        Object[] args=generation==0?new Object[]{booking}:new Object[]{booking,generation};
        return jdbc.query(sql,(rs,row)->new Sample(booking,
                rs.getObject("reservation_id",UUID.class),rs.getObject("driver_id",UUID.class),rs.getObject("source_session_id",UUID.class),
                rs.getDouble("latitude"),rs.getDouble("longitude"),rs.getDouble("accuracy_meters"),
                rs.getTimestamp("observed_at").toInstant(),rs.getTimestamp("received_at").toInstant()),args).stream().findFirst();
    }

    /** Account -> Booking -> Driver serializes writers, including when no location row exists yet. */
    public boolean upsert(Sample s,Duration interval,long generation) {
        String table=generation==0?"taxido.ride_current_location":"taxido.tracking_current_location";
        String generationColumn=generation==0?"":",generation";
        String generationValue=generation==0?"":",?";
        String generationGuard=generation==0?"":"AND current.generation=EXCLUDED.generation";
        var args=new java.util.ArrayList<Object>(java.util.List.of(s.bookingId(),s.reservationId(),s.driverId(),s.sourceSessionId(),
                s.latitude(),s.longitude(),s.accuracyMeters(),Timestamp.from(s.observedAt()),Timestamp.from(s.receivedAt())));
        if (generation!=0) args.add(generation);
        args.add(interval.toNanos()/1000);
        return jdbc.update("""
                INSERT INTO %s AS current(booking_id,reservation_id,driver_id,source_session_id,latitude,longitude,accuracy_meters,observed_at,received_at%s)
                VALUES (?,?,?,?,?,?,?,?,?%s) ON CONFLICT(booking_id) DO UPDATE SET source_session_id=EXCLUDED.source_session_id,
                    latitude=EXCLUDED.latitude,longitude=EXCLUDED.longitude,accuracy_meters=EXCLUDED.accuracy_meters,
                    observed_at=EXCLUDED.observed_at,received_at=EXCLUDED.received_at
                WHERE EXCLUDED.reservation_id=current.reservation_id AND EXCLUDED.driver_id=current.driver_id
                    AND EXCLUDED.observed_at>current.observed_at
                    AND EXCLUDED.received_at>=current.received_at+(? * interval '1 microsecond')
                    %s
                """.formatted(table,generationColumn,generationValue,generationGuard),args.toArray())==1;
    }

    public int removeBefore(Instant cutoff) {
        int removed=0;
        for (String table : java.util.List.of("taxido.ride_current_location","taxido.tracking_current_location")) {
            removed+=jdbc.update("""
                    DELETE FROM %s WHERE booking_id IN (
                        SELECT booking_id FROM %s WHERE received_at<? ORDER BY received_at,booking_id
                        LIMIT 500 FOR UPDATE SKIP LOCKED)
                    """.formatted(table,table),Timestamp.from(cutoff));
        }
        return removed;
    }
}
