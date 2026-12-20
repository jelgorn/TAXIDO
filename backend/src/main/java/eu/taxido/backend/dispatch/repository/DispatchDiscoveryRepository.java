package eu.taxido.backend.dispatch.repository;

import java.util.UUID;
import eu.taxido.backend.drivers.application.DriverDispatchDiscovery;
import eu.taxido.backend.drivers.application.DriverLocationDiscovery;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class DispatchDiscoveryRepository {
    private final JdbcTemplate jdbc;
    public DispatchDiscoveryRepository(JdbcTemplate jdbc) {this.jdbc=jdbc;}
    /** The ordered spatial stream keeps eligibility lookups incremental. LIMIT applies after all filters. */
    public static String geographicSql(int excluded,boolean zones) {
        return geographicSql(excluded,zones,false);
    }
    public static String geographicSql(int excluded,boolean zones,boolean gpsReserveEnabled) {
        return "WITH pickup AS (SELECT taxido_geo.ST_SetSRID(taxido_geo.ST_MakePoint(?::double precision,?::double precision),4326)::taxido_geo.geography point) "
                +"SELECT c.*,l.latitude,l.longitude,l.accuracy_meters,l.observed_at,l.received_at,l.aerial_meters "
                +"FROM pickup p CROSS JOIN LATERAL (SELECT fresh.*,geo_point OPERATOR(taxido_geo.<->) p.point AS aerial_meters FROM ("+DriverLocationDiscovery.freshRelationSql()+") fresh "
                +"WHERE taxido_geo.ST_DWithin(geo_point,p.point,?,false) "
                +(gpsReserveEnabled?"AND observed_at>=? AND received_at>=? ":"")
                +"ORDER BY geo_point OPERATOR(taxido_geo.<->) p.point,driver_id OFFSET 0) l "
                +"CROSS JOIN LATERAL (SELECT * FROM ("+availableRelationSql()+") eligible WHERE eligible.driver_id=l.driver_id OFFSET 0) c "
                +"WHERE NOT EXISTS (SELECT 1 FROM taxido.dispatch_offer o WHERE o.booking_id=? AND o.driver_id=c.driver_id) "
                +"AND NOT EXISTS (SELECT 1 FROM taxido.dispatch_offer o WHERE o.status='OFFERED' AND (o.driver_id=c.driver_id OR o.vehicle_id=c.vehicle_id)) "
                +(zones?"AND "+zonePredicate("l.longitude","l.latitude","DRIVER")+" AND EXISTS (SELECT 1 FROM taxido.dispatch_operating_zone z WHERE z.active AND z.status='APPROVED' AND z.purpose='CUSTOMER' AND taxido_geo.ST_Covers(z.boundary,p.point::taxido_geo.geometry)) ":"")
                +(excluded==0?"":"AND c.driver_id NOT IN ("+String.join(",",java.util.Collections.nCopies(excluded,"?"))+") ")
                +"AND taxido_geo.ST_DWithin(l.geo_point,p.point,?+l.accuracy_meters,false) "
                +"ORDER BY l.aerial_meters,l.driver_id LIMIT ?";
    }
    private static String zonePredicate(String lng,String lat,String purpose) {
        return "EXISTS (SELECT 1 FROM taxido.dispatch_operating_zone z WHERE z.active AND z.status='APPROVED' AND z.purpose='"+purpose
                +"' AND taxido_geo.ST_Covers(z.boundary,taxido_geo.ST_SetSRID(taxido_geo.ST_MakePoint("+lng+","+lat+"),4326)))";
    }
    public boolean zonesAllow(UUID driver,double latitude,double longitude) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM ("+DriverLocationDiscovery.currentRelationSql()
                +") l WHERE l.driver_id=? AND "+zonePredicate("l.longitude","l.latitude","DRIVER")+" AND "
                +zonePredicate("?","?","CUSTOMER")+")",Boolean.class,driver,longitude,latitude));
    }
    public void requireGeography() {
        boolean ready=Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT current_setting('server_version_num')::int BETWEEN 170000 AND 179999
                    AND EXISTS (SELECT 1 FROM pg_extension e JOIN pg_namespace n ON n.oid=e.extnamespace WHERE e.extname='postgis' AND n.nspname='taxido_geo')
                    AND EXISTS (SELECT 1 FROM pg_index i JOIN pg_class c ON c.oid=i.indexrelid JOIN pg_am a ON a.oid=c.relam
                        JOIN pg_attribute col ON col.attrelid=i.indrelid AND col.attnum=i.indkey[0]
                        WHERE i.indexrelid=to_regclass('taxido.driver_current_location_geo_idx')
                          AND i.indrelid=to_regclass('taxido.driver_current_location')
                          AND i.indisvalid AND i.indisready AND a.amname='gist' AND i.indpred IS NULL
                          AND col.attname='geo_point' AND col.attgenerated='s' AND col.atttypid=to_regtype('taxido_geo.geography'))
                    AND EXISTS (SELECT 1 FROM pg_trigger WHERE tgrelid=to_regclass('taxido.dispatch_offer')
                        AND tgname='dispatch_offer_automatic_only' AND tgenabled IN ('O','A'))
                """,Boolean.class));
        if(!ready) throw new IllegalStateException("PostGIS prerequisite missing: PostgreSQL 17, postgis in taxido_geo, a valid driver GiST index and core migrations through V35 are required; no geographic fallback exists");
        jdbc.queryForObject("SELECT count(*) FROM taxido.dispatch_operating_zone",Long.class);
    }
    public static String availableRelationSql() {
        return "SELECT c.* FROM ("+DriverDispatchDiscovery.eligibleRelationSql()+") c WHERE "
                +"NOT EXISTS (SELECT 1 FROM taxido.dispatch_capacity_reservation r WHERE r.driver_id=c.driver_id AND r.status='ACTIVE') "
                +"AND NOT EXISTS (SELECT 1 FROM taxido.dispatch_capacity_reservation r WHERE r.vehicle_id=c.vehicle_id AND r.status='ACTIVE') ";
    }
    public boolean publicCandidate(double lat,double lng,String category,java.time.Instant now,
            eu.taxido.backend.drivers.application.DriverLocationPolicy policy,int radius,boolean zones) {
        var cutoff=java.sql.Timestamp.from(now.minus(policy.freshness()));
        // The same bounded spatial path is used for public availability and booking discovery.
        Object[] args={lng,lat,cutoff,cutoff,java.sql.Timestamp.from(now),java.sql.Timestamp.from(now.plus(policy.futureSkew())),
                policy.maxAccuracyMeters(),radius+policy.maxAccuracyMeters(),category,null,radius,1};
        return Boolean.TRUE.equals(jdbc.query(connection->{var statement=connection.prepareStatement(geographicSql(0,zones));statement.setQueryTimeout(1);
            for(int i=0;i<args.length;i++) statement.setObject(i+1,args[i]);return statement;},(org.springframework.jdbc.core.ResultSetExtractor<Boolean>)rs->rs.next()));
    }
}
