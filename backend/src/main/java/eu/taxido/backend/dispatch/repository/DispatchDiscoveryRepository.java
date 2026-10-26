package eu.taxido.backend.dispatch.repository;

import java.util.List;
import java.util.UUID;
import eu.taxido.backend.drivers.application.DriverDispatchDiscovery;
import eu.taxido.backend.drivers.application.DriverLocationDiscovery;
import eu.taxido.backend.drivers.application.DispatchCandidateSnapshot;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class DispatchDiscoveryRepository {
    private final JdbcTemplate jdbc;
    public DispatchDiscoveryRepository(JdbcTemplate jdbc) {this.jdbc=jdbc;}
    public List<DispatchCandidateSnapshot> page(String category,UUID after,int limit) {
        return jdbc.query(sql(after!=null),(rs,row)->new DispatchCandidateSnapshot(rs.getObject("driver_id",UUID.class),
                rs.getObject("vehicle_id",UUID.class),rs.getString("category"),rs.getObject("fleet_id",UUID.class),true),
                after==null?new Object[]{category,limit+1}:new Object[]{category,after,limit+1});
    }
    public static String sql(boolean cursor) {
        return "SELECT c.driver_id,c.vehicle_id,c.category,c.fleet_id FROM ("+availableRelationSql()+") c "
                +(cursor?"WHERE c.driver_id>? ":"")+"ORDER BY c.driver_id ASC LIMIT ?";
    }
    /** Geography over the complete eligible relation BEFORE LIMIT; longitude delta is periodic across the dateline. */
    public static String geographicSql(int excluded) {
        return "WITH pickup AS (SELECT radians(?::double precision) lat,radians(?::double precision) lng), ranked AS ("
                +"SELECT c.*,l.latitude,l.longitude,l.accuracy_meters,l.observed_at,l.received_at,6371000*2*asin(sqrt(least(1.0,greatest(0.0,power(sin((radians(l.latitude)-p.lat)/2),2)"
                +"+cos(p.lat)*cos(radians(l.latitude))*power(sin((radians(l.longitude)-p.lng)/2),2))))) AS aerial_meters FROM ("
                +availableRelationSql()+") c JOIN ("+DriverLocationDiscovery.freshRelationSql()+") l ON l.driver_id=c.driver_id CROSS JOIN pickup p "
                +"WHERE NOT EXISTS (SELECT 1 FROM taxido.dispatch_offer o WHERE o.booking_id=? AND o.driver_id=c.driver_id) AND l.latitude BETWEEN ? AND ? "
                +(excluded==0?"":"AND c.driver_id NOT IN ("+String.join(",",java.util.Collections.nCopies(excluded,"?"))+") ")
                +") SELECT * FROM ranked WHERE aerial_meters<=?+accuracy_meters ORDER BY aerial_meters,driver_id LIMIT ?";
    }
    /** Shared operational + capacity relation, never a ranking or command authorization. Category is the bind. */
    public static String availableRelationSql() {
        return "SELECT c.* FROM ("+DriverDispatchDiscovery.eligibleRelationSql()+") c WHERE "
                +"NOT EXISTS (SELECT 1 FROM taxido.dispatch_capacity_reservation r WHERE r.driver_id=c.driver_id AND r.status='ACTIVE') "
                +"AND NOT EXISTS (SELECT 1 FROM taxido.dispatch_capacity_reservation r WHERE r.vehicle_id=c.vehicle_id AND r.status='ACTIVE') ";
    }
}
