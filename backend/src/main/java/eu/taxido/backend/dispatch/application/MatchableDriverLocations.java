package eu.taxido.backend.dispatch.application;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import eu.taxido.backend.drivers.application.DriverLocationDiscovery;
import eu.taxido.backend.drivers.application.DriverLocationPolicy;
import eu.taxido.backend.dispatch.repository.DispatchDiscoveryRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;

/** Internal AD02 input. No HTTP controller, no ETA/ranking, no authorization of a later offer. */
@Service
@Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
public class MatchableDriverLocations {
    private final JdbcTemplate jdbc;
    private final DriverLocationPolicy policy;
    private final Clock clock;
    public MatchableDriverLocations(JdbcTemplate jdbc,DriverLocationPolicy policy,Clock clock) {this.jdbc=jdbc;this.policy=policy;this.clock=clock;}
    public List<Candidate> page(String category,UUID after,int limit) {
        if(limit<1 || limit>100) throw new IllegalArgumentException("Location page limit must be between 1 and 100");
        Instant now=clock.instant();
        String query="SELECT c.*,l.latitude,l.longitude,l.accuracy_meters,l.observed_at,l.received_at FROM ("
                +DispatchDiscoveryRepository.availableRelationSql()+") c JOIN ("+DriverLocationDiscovery.freshRelationSql()+") l ON l.driver_id=c.driver_id "
                +(after==null?"":"WHERE c.driver_id>? ")+"ORDER BY c.driver_id LIMIT ?";
        var cutoff=Timestamp.from(now.minus(policy.freshness()));
        Object[] arguments=after==null?new Object[]{category,cutoff,cutoff,Timestamp.from(now),Timestamp.from(now.plus(policy.futureSkew())),policy.maxAccuracyMeters(),limit}
                :new Object[]{category,cutoff,cutoff,Timestamp.from(now),Timestamp.from(now.plus(policy.futureSkew())),policy.maxAccuracyMeters(),after,limit};
        var rows=jdbc.query(query,(rs,row)->new Candidate(rs.getObject("driver_id",UUID.class),rs.getObject("vehicle_id",UUID.class),rs.getString("category"),
                rs.getObject("fleet_id",UUID.class),rs.getDouble("latitude"),rs.getDouble("longitude"),rs.getDouble("accuracy_meters"),
                rs.getTimestamp("observed_at").toInstant(),rs.getTimestamp("received_at").toInstant()),arguments);
        Instant returnedAt=clock.instant();
        return rows.stream().filter(c->policy.expiresAt(c.observedAt(),c.receivedAt()).isAfter(returnedAt)
                && !c.receivedAt().isAfter(returnedAt) && !c.observedAt().isAfter(returnedAt.plus(policy.futureSkew()))).toList();
    }
    public record Candidate(UUID driverId,UUID vehicleId,String vehicleCategory,UUID fleetId,double latitude,double longitude,double accuracyMeters,Instant observedAt,Instant receivedAt) {
        @Override public String toString() {return "MatchableDriverLocation[redacted]";}
    }
}
