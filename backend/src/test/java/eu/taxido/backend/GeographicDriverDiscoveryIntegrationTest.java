package eu.taxido.backend;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import eu.taxido.backend.bookings.application.DispatchPickup;
import eu.taxido.backend.dispatch.application.GeographicDriverDiscovery;
import eu.taxido.backend.dispatch.application.DriverPickupEtaProvider.LocationSnapshot;
import eu.taxido.backend.drivers.application.DriverLocationPolicy;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.*;

/** Synthetic SQL-only geo correctness/plan benchmark. Separate from the HTTP-only AD02 lifecycle evidence. */
@Testcontainers
class GeographicDriverDiscoveryIntegrationTest {
    static final String APP=UUID.randomUUID().toString(),MIGRATION=UUID.randomUUID().toString();
    static final Instant NOW=Instant.parse("2026-10-26T12:00:00Z");
    static final UUID ADMIN=UUID.fromString("ffffffff-ffff-ffff-ffff-000000000001");
    @Container static final PostgreSQLContainer POSTGRES=new PostgisTestContainer()
            .withDatabaseName("ad02_geo_benchmark").withUsername("bootstrap").withPassword(UUID.randomUUID().toString())
            .withEnv("TAXIDO_DB_APP_PASSWORD",APP).withEnv("TAXIDO_DB_MIGRATION_PASSWORD",MIGRATION)
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/00-bootstrap.sh").toAbsolutePath()),"/docker-entrypoint-initdb.d/00-bootstrap.sh")
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/bootstrap.sql").toAbsolutePath()),"/opt/taxido/bootstrap.sql");
    static JdbcTemplate owner,runtime;GeographicDriverDiscovery geo;MutableClock clock;
    static final DriverLocationPolicy LOCATION=new DriverLocationPolicy(Duration.ofSeconds(30),Duration.ofSeconds(2),100,Duration.ofSeconds(2),Duration.ofMinutes(5));
    @BeforeAll static void migrate() {
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION).defaultSchema("taxido").createSchemas(false).load().migrate();
        owner=new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION));
        runtime=new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(),"taxido_app",APP));
    }
    @BeforeEach void prepare() {
        owner.execute("TRUNCATE taxido.identity_account CASCADE");owner.execute("TRUNCATE taxido.vehicle CASCADE");clock=new MutableClock();
        geo=new GeographicDriverDiscovery(runtime,LOCATION,Ad02Settings.settings(Map.of()),clock,new eu.taxido.backend.dispatch.application.GeographicDiscoverySettings(
                false),new eu.taxido.backend.dispatch.application.ArrivalSettings(100,30,50),null);seed(200);
    }
    DispatchPickup pickup(double lat,double lng) {return new DispatchPickup(UUID.randomUUID(),"ECONOMY",0,BigDecimal.valueOf(lat),BigDecimal.valueOf(lng),NOW.plusSeconds(600));}
    @Test void fullRelationTopKIncludesClosestUuidAtEndAndDoesNotUseUuidPage() {
        owner.update("UPDATE taxido.driver_current_location SET latitude=48.1235,longitude=17.1235,observed_at=?,received_at=? WHERE driver_id=?",Timestamp.from(NOW.plusSeconds(1)),Timestamp.from(NOW.plusSeconds(1)),id(200));clock.now=NOW.plusSeconds(1);
        var rows=geo.nearest(pickup(48.123456,17.123456),20000,List.of());assertThat(rows).hasSize(5);assertThat(rows.getFirst().driverId()).isEqualTo(id(200));
        var excludes=rows.stream().map(LocationSnapshot::driverId).toList();assertThat(geo.nearest(pickup(48.123456,17.123456),20000,excludes)).hasSize(5).noneMatch(c->excludes.contains(c.driverId()));
        assertThat(runtime.queryForObject("SELECT current_user",String.class)).isEqualTo("taxido_app");
        assertThat(runtime.queryForObject("SELECT count(*) FROM pg_extension WHERE extname='postgis'",Integer.class)).isEqualTo(1);
    }
    @ParameterizedTest @ValueSource(ints={-1,0,2,5})
    void freshnessCutoffIsInclusiveForReserveAndAppliesBeforeLimit(int reserve) {
        geo=new GeographicDriverDiscovery(runtime,LOCATION,Ad02Settings.settings(Map.of(
                "gps-freshness-reserve-seconds",Integer.toString(reserve))),clock,
                new eu.taxido.backend.dispatch.application.GeographicDiscoverySettings(false),
                new eu.taxido.backend.dispatch.application.ArrivalSettings(100,30,50),null);
        owner.execute("DELETE FROM taxido.driver_current_location");
        int[] ages={30,29,25,20,15,10,5,0};
        for(int i=0;i<ages.length;i++) insertLocation(i+1,48.123456+i*.00001,17.123456,10,NOW.minusSeconds(ages[i]));
        var pickup=pickup(48.123456,17.123456);
        int maximumAge=reserve<0?29:15-reserve;
        var expected=java.util.stream.IntStream.range(0,ages.length).filter(i->ages[i]<=maximumAge)
                .limit(5).mapToObj(i->id(i+1)).toList();
        assertThat(geo.nearest(pickup,5000,List.of())).extracting(LocationSnapshot::driverId).containsExactlyElementsOf(expected);
        owner.execute("DELETE FROM taxido.driver_current_location");
        insertLocation(1,48.123456,17.123456,10,NOW.minusSeconds(maximumAge));
        for(int i=2;i<=7;i++) insertLocation(i,48.123456+i*.00001,17.123456,10,NOW);
        var rows=geo.nearest(pickup,5000,List.of());
        assertThat(rows).hasSize(5);
        assertThat(rows.getFirst().driverId()).isEqualTo(id(1));
        clock.now=NOW.plusSeconds(reserve<0?1:0).plusNanos(1000);
        assertThat(geo.nearest(pickup,5000,List.of())).hasSize(5).noneMatch(row->row.driverId().equals(id(1)));
    }
    @ParameterizedTest @ValueSource(ints={5000,10000,20000})
    void radiusIncludesAccuracyEnvelopeAndRejectsOutsideBoundary(int radius) {
        owner.execute("DELETE FROM taxido.driver_current_location");
        double center=48.123456;double boundary=center+Math.toDegrees(radius/6371000.0);
        insertLocation(1,boundary,17.123456,1,NOW);insertLocation(2,center+Math.toDegrees((radius+2)/6371000.0),17.123456,1,NOW);
        assertThat(geo.nearest(pickup(center,17.123456),radius,List.of())).extracting(LocationSnapshot::driverId).containsExactly(id(1));
    }
    @ParameterizedTest @ValueSource(strings={"DATELINE","NORTH","SOUTH","LONGITUDE_180"})
    void antimeridianAndPolesAreGeographicallyCorrect(String region) {
        owner.execute("DELETE FROM taxido.driver_current_location");
        double lat=region.equals("NORTH")?90:region.equals("SOUTH")?-90:0;
        double pickupLng=region.equals("LONGITUDE_180")?180:179.999;
        insertLocation(1,lat,-179.999,10,NOW);insertLocation(2,lat==0?1:lat,0,10,NOW);
        var rows=geo.nearest(pickup(lat,pickupLng),5000,List.of());assertThat(rows).extracting(LocationSnapshot::driverId).contains(id(1));
        if(lat==0) assertThat(rows).hasSize(1);
    }
    @Test void staleInaccurateCategoryOfflineAndInactiveAccountsAreRemovedBySharedRelations() {
        owner.execute("DELETE FROM taxido.driver_current_location");
        insertLocation(1,48.1235,17.1235,10,NOW.minusSeconds(30));insertLocation(2,48.1235,17.1235,101,NOW);
        insertLocation(3,48.1235,17.1235,10,NOW);insertLocation(4,48.1235,17.1235,10,NOW);insertLocation(5,48.1235,17.1235,10,NOW);
        owner.update("UPDATE taxido.vehicle SET category='BUSINESS' WHERE id=md5('vehicle3')::uuid");
        owner.update("UPDATE taxido.driver_profile SET online=false WHERE id=?",id(4));
        owner.update("DELETE FROM taxido.identity_account_role WHERE account_id=md5('account5')::uuid");
        assertThat(geo.nearest(pickup(48.123456,17.123456),5000,List.of())).isEmpty();
        assertThat(publicCandidate()).isFalse();
    }
    boolean publicCandidate() {return new eu.taxido.backend.dispatch.repository.DispatchDiscoveryRepository(runtime)
            .publicCandidate(48.123456,17.123456,"ECONOMY",clock.instant(),LOCATION,20000,false);}
    @Test void publicAggregateUsesNoBookingAndRejectsStaleOrUnavailableVehicles() {
        assertThat(publicCandidate()).isTrue();
        owner.update("UPDATE taxido.vehicle SET active=false");assertThat(publicCandidate()).isFalse();
        owner.update("UPDATE taxido.vehicle SET active=true");assertThat(publicCandidate()).isTrue();
        clock.now=NOW.plusSeconds(30);assertThat(publicCandidate()).isFalse();
    }
    @Test void publicAggregateRejectsFleetMismatchAndInactiveFleet() {
        owner.execute("DELETE FROM taxido.driver_current_location");insertLocation(1,48.123456,17.123456,10,NOW);
        UUID fleet=UUID.randomUUID();owner.update("INSERT INTO taxido.fleet VALUES (?,'Synthetic',true,?,?)",fleet,Timestamp.from(NOW),Timestamp.from(NOW));
        owner.update("INSERT INTO taxido.fleet_driver_affiliation(id,fleet_id,driver_id,started_by,started_at) VALUES (?,?,?,?,?)",UUID.randomUUID(),fleet,id(1),ADMIN,Timestamp.from(NOW));
        assertThat(publicCandidate()).isFalse();
        owner.update("INSERT INTO taxido.fleet_vehicle_affiliation(id,fleet_id,vehicle_id,started_by,started_at) VALUES (?,?,md5('vehicle1')::uuid,?,?)",UUID.randomUUID(),fleet,ADMIN,Timestamp.from(NOW));
        assertThat(publicCandidate()).isTrue();owner.update("UPDATE taxido.fleet SET active=false WHERE id=?",fleet);assertThat(publicCandidate()).isFalse();
    }
    @Test void expirationWhileSqlRunsIsFilteredAfterQuery() {
        var slowClock=new Clock() {
            int reads;public ZoneId getZone() {return ZoneOffset.UTC;}public Clock withZone(ZoneId zone) {return this;}
            public Instant instant() {return reads++==0?NOW:NOW.plusSeconds(30);}
        };
        var slow=new GeographicDriverDiscovery(runtime,LOCATION,Ad02Settings.settings(Map.of()),slowClock,new eu.taxido.backend.dispatch.application.GeographicDiscoverySettings(
                false),new eu.taxido.backend.dispatch.application.ArrivalSettings(100,30,50),null);
        assertThat(slow.nearest(pickup(48.123456,17.123456),20000,List.of())).isEmpty();
    }
    @Test void reproducibleBenchmarkReportsActualPlansRowsMemoryAndLatency() throws Exception {
        var results=new ArrayList<Map<String,Object>>();var mapper=new ObjectMapper();
        for(int population:List.of(100,200,1000,10000)) {
            owner.execute("TRUNCATE taxido.identity_account CASCADE");owner.execute("TRUNCATE taxido.vehicle CASCADE");seed(population);owner.execute("ANALYZE");
            String plan=runtime.queryForObject("EXPLAIN (ANALYZE,BUFFERS,FORMAT JSON) "+eu.taxido.backend.dispatch.repository.DispatchDiscoveryRepository.geographicSql(0,false),String.class,arguments(pickup(48.123456,17.123456),20000));
            var root=mapper.readTree(plan).get(0);var rows=geo.nearest(pickup(48.123456,17.123456),20000,List.of());assertThat(rows).hasSize(5);
            results.add(Map.of("population",population,"returned",rows.size(),"executionMs",root.get("Execution Time").asDouble(),"planningMs",root.get("Planning Time").asDouble(),"plan",sanitize(root.get("Plan"))));
        }
        Files.writeString(Path.of("target/ad02-geo-benchmark.json"),mapper.writerWithDefaultPrettyPrinter().writeValueAsString(results));
    }
    static Map<String,Object> sanitize(JsonNode node) {
        var result=new LinkedHashMap<String,Object>();
        for(String key:List.of("Node Type","Actual Rows","Actual Loops","Index Name","Sort Method","Sort Space Used","Sort Space Type","Shared Hit Blocks","Shared Read Blocks","Peak Memory Usage"))
            if(node.has(key)) result.put(key,node.get(key).isString()?node.get(key).asString():node.get(key).asDouble());
        if(node.has("Plans")) {var children=new ArrayList<Map<String,Object>>();for(var child:node.get("Plans")) children.add(sanitize(child));result.put("Plans",children);}return result;
    }
    static Object[] arguments(DispatchPickup p,int radius) {return new Object[]{p.longitude().doubleValue(),p.latitude().doubleValue(),Timestamp.from(NOW.minusSeconds(30)),Timestamp.from(NOW.minusSeconds(30)),Timestamp.from(NOW),Timestamp.from(NOW.plusSeconds(2)),100,radius+100,"ECONOMY",p.bookingId(),radius,5};}
    static UUID id(int i) {return new UUID(0,i);}
    static void insertLocation(int id,double lat,double lng,double accuracy,Instant at) {owner.update("INSERT INTO taxido.driver_current_location(driver_id,latitude,longitude,accuracy_meters,observed_at,received_at) VALUES (?,?,?,?,?,?)",id(id),lat,lng,accuracy,Timestamp.from(at),Timestamp.from(at));}
    static void seed(int count) {
        owner.update("INSERT INTO taxido.identity_account VALUES (?,?,'ACTIVE',?,?)",ADMIN,"synthetic-admin@example.test",Timestamp.from(NOW),Timestamp.from(NOW));
        owner.update("INSERT INTO taxido.identity_account SELECT md5('account'||i)::uuid,'synthetic-'||i||'@example.test','ACTIVE',?,? FROM generate_series(1,?) i",Timestamp.from(NOW),Timestamp.from(NOW),count);
        owner.update("INSERT INTO taxido.identity_account_role SELECT md5('account'||i)::uuid,'DRIVER' FROM generate_series(1,?) i",count);
        owner.update("INSERT INTO taxido.driver_profile(id,account_id,approval_status,online,approved_by,approved_at,created_at,updated_at) SELECT ('00000000-0000-0000-0000-'||lpad(to_hex(i),12,'0'))::uuid,md5('account'||i)::uuid,'APPROVED',true,?,?,?,? FROM generate_series(1,?) i",ADMIN,Timestamp.from(NOW),Timestamp.from(NOW),Timestamp.from(NOW),count);
        owner.update("INSERT INTO taxido.vehicle(id,registration_number,brand,model,passenger_capacity,category,approval_status,active,approved_by,approved_at,created_at,updated_at) SELECT md5('vehicle'||i)::uuid,'S'||lpad(i::text,8,'0'),'Synthetic','Benchmark',4,'ECONOMY','APPROVED',true,?,?,?,? FROM generate_series(1,?) i",ADMIN,Timestamp.from(NOW),Timestamp.from(NOW),Timestamp.from(NOW),count);
        owner.update("INSERT INTO taxido.driver_vehicle_assignment(id,driver_id,vehicle_id,assigned_by,assigned_at) SELECT md5('assignment'||i)::uuid,('00000000-0000-0000-0000-'||lpad(to_hex(i),12,'0'))::uuid,md5('vehicle'||i)::uuid,?,? FROM generate_series(1,?) i",ADMIN,Timestamp.from(NOW),count);
        owner.update("INSERT INTO taxido.driver_current_location(driver_id,latitude,longitude,accuracy_meters,observed_at,received_at) SELECT ('00000000-0000-0000-0000-'||lpad(to_hex(i),12,'0'))::uuid,48.123456+(i%100)*0.0001,17.2,10,?,? FROM generate_series(1,?) i",Timestamp.from(NOW),Timestamp.from(NOW),count);
    }
    static final class MutableClock extends Clock {Instant now=NOW;public ZoneId getZone() {return ZoneOffset.UTC;}public Clock withZone(ZoneId zone) {return this;}public Instant instant() {return now;}}
}
