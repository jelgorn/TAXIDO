package eu.taxido.backend.dispatch.repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class RideEvidenceRepository {
    private final JdbcTemplate jdbc;
    public RideEvidenceRepository(JdbcTemplate jdbc) {this.jdbc=jdbc;}
    public record Evidence(Double pickupProximity,Double destinationProximity,Double moved,Instant observedAfterStart) {
        public static final Evidence NONE=new Evidence(null,null,null,null);
    }
    /** Keeps the closest and farthest values ever seen. Null arguments leave a column as it is. */
    public void add(UUID booking,Evidence e) {
        jdbc.update("""
                INSERT INTO taxido.ride_evidence AS r(booking_id,pickup_proximity_meters,destination_proximity_meters,moved_meters,observed_after_start_at)
                VALUES (?,?,?,?,?) ON CONFLICT(booking_id) DO UPDATE SET
                    pickup_proximity_meters=LEAST(r.pickup_proximity_meters,EXCLUDED.pickup_proximity_meters),
                    destination_proximity_meters=LEAST(r.destination_proximity_meters,EXCLUDED.destination_proximity_meters),
                    moved_meters=GREATEST(r.moved_meters,EXCLUDED.moved_meters),
                    observed_after_start_at=GREATEST(r.observed_after_start_at,EXCLUDED.observed_after_start_at)
                """,booking,e.pickupProximity(),e.destinationProximity(),e.moved(),
                e.observedAfterStart()==null?null:Timestamp.from(e.observedAfterStart()));
    }
    public Evidence find(UUID booking) {
        return jdbc.query("SELECT * FROM taxido.ride_evidence WHERE booking_id=?",(r,n)->new Evidence(
                (Double)r.getObject("pickup_proximity_meters"),(Double)r.getObject("destination_proximity_meters"),
                (Double)r.getObject("moved_meters"),
                Optional.ofNullable(r.getTimestamp("observed_after_start_at")).map(Timestamp::toInstant).orElse(null)),booking)
                .stream().findFirst().orElse(Evidence.NONE);
    }
}
