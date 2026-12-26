package eu.taxido.backend;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.*;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import eu.taxido.backend.bookings.application.DispatchPickup;
import eu.taxido.backend.dispatch.application.*;
import eu.taxido.backend.drivers.repository.DriverLocationRepository;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import static org.assertj.core.api.Assertions.*;

@Testcontainers
class SpatialGeographyIntegrationTest {
    static final String IMAGE=PostgisTestContainer.IMAGE;
    static final String APP=UUID.randomUUID().toString(),MIGRATION=UUID.randomUUID().toString();
    static final Instant NOW=GeographicDriverDiscoveryIntegrationTest.NOW;
    @Container static final PostgreSQLContainer POSTGRES=container();
    static PostgreSQLContainer container() {
        return new PostgisTestContainer().withDatabaseName("taxido_geo_isolated").withUsername("bootstrap").withPassword(UUID.randomUUID().toString())
                .withEnv("TAXIDO_DB_APP_PASSWORD",APP).withEnv("TAXIDO_DB_MIGRATION_PASSWORD",MIGRATION)
                .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/00-bootstrap.sh").toAbsolutePath()),"/docker-entrypoint-initdb.d/00-bootstrap.sh")
                .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/bootstrap.sql").toAbsolutePath()),"/opt/taxido/bootstrap.sql");
    }
    static JdbcTemplate owner,runtime;
    static HikariDataSource pool;
    static String originalSamples;
    static Flyway core(String url,String target) {
        var config=Flyway.configure().dataSource(url,"taxido_migration",MIGRATION).defaultSchema("taxido").createSchemas(false);
        if(target!=null) config.target(target);
        return config.load();
    }
    static Flyway optional(String url,String kind) {
        return Flyway.configure().dataSource(url,"taxido_migration",MIGRATION).defaultSchema("taxido").createSchemas(false)
                .locations("classpath:db/"+kind).table("flyway_"+kind+"_schema_history").baselineOnMigrate(true).baselineVersion("0").load();
    }
    static JdbcTemplate migrationJdbc(String url) {return new JdbcTemplate(new DriverManagerDataSource(url,"taxido_migration",MIGRATION));}
    @BeforeAll static void migrate() throws Exception {
        core(POSTGRES.getJdbcUrl(),"32").migrate();
        owner=migrationJdbc(POSTGRES.getJdbcUrl());seed(200);originalSamples=samples(owner);
        command("pg_dump","-U","bootstrap","-d",POSTGRES.getDatabaseName(),"-Fc","-f","/tmp/before-postgis.dump");
        assertThat(core(POSTGRES.getJdbcUrl(),null).migrate().migrationsExecuted).isEqualTo(48);
        assertThat(samples(owner)).isEqualTo(originalSamples);
        var config=new HikariConfig();config.setJdbcUrl(POSTGRES.getJdbcUrl());config.setUsername("taxido_app");config.setPassword(APP);
        config.setSchema("taxido");config.setMaximumPoolSize(8);pool=new HikariDataSource(config);runtime=new JdbcTemplate(pool);
    }
    @AfterAll static void closePool() {if(pool!=null) pool.close();}
    @BeforeEach void prepare() {
        owner.execute("TRUNCATE taxido.identity_account CASCADE");owner.execute("TRUNCATE taxido.vehicle CASCADE");
        owner.execute("DELETE FROM taxido.dispatch_operating_zone");seed(200);
    }
    static void seed(int population) {GeographicDriverDiscoveryIntegrationTest.owner=owner;GeographicDriverDiscoveryIntegrationTest.seed(population);}
    static String samples(JdbcTemplate jdbc) {
        return jdbc.queryForObject("SELECT jsonb_agg(jsonb_build_array(driver_id,latitude,longitude,accuracy_meters,observed_at,received_at) ORDER BY driver_id)::text FROM taxido.driver_current_location",String.class);
    }
    static GeographicDriverDiscovery discovery(boolean zones) {
        return new GeographicDriverDiscovery(runtime,GeographicDriverDiscoveryIntegrationTest.LOCATION,Ad02Settings.settings(Map.of()),
                Clock.fixed(NOW,ZoneOffset.UTC),new GeographicDiscoverySettings(zones),
                new eu.taxido.backend.dispatch.application.ArrivalSettings(100,30,50),null,null);
    }
    static DispatchPickup pickup(double lat,double lng) {
        return new DispatchPickup(UUID.randomUUID(),"ECONOMY",0,BigDecimal.valueOf(lat),BigDecimal.valueOf(lng),NOW.plusSeconds(600));
    }
    static void command(String... command) throws Exception {
        var result=POSTGRES.execInContainer(command);assertThat(result.getExitCode()).as("disposable database command").isZero();
    }
    static String restored(String name) throws Exception {
        command("createdb","-U","bootstrap",name);
        command("pg_restore","-U","bootstrap","-d",name,"/tmp/before-postgis.dump");
        return POSTGRES.getJdbcUrl().replace(POSTGRES.getDatabaseName(),name);
    }
    @Test void backupRestoreAndEveryOptionalHistoryUpgradePreserveSamples() throws Exception {
        for(String variant:List.of("core32","core33","spatial","h3","both")) {
            String url=restored("restore_"+variant);var db=migrationJdbc(url);
            if(!variant.equals("core32")) core(url,"33").migrate();
            if(variant.equals("spatial") || variant.equals("both")) optional(url,"spatial").migrate();
            if(variant.equals("h3") || variant.equals("both")) optional(url,"h3").migrate();
            String before=samples(db);
            assertThat(before).isEqualTo(originalSamples);
            String history=db.queryForObject("SELECT md5(string_agg(version||':'||checksum,',' ORDER BY installed_rank)) FROM taxido.flyway_schema_history",String.class);
            int expected=variant.equals("core32")?48:47;
            assertThat(core(url,null).migrate().migrationsExecuted).isEqualTo(expected);
            assertThat(samples(db)).isEqualTo(before);
            assertThat(core(url,null).validateWithResult().validationSuccessful).isTrue();
            assertThat(core(url,null).migrate().migrationsExecuted).isZero();
            assertThat(db.queryForObject("SELECT count(*) FROM information_schema.columns WHERE table_schema='taxido' AND table_name='driver_current_location' AND column_name LIKE 'h3%'",Integer.class)).isZero();
            assertThat(db.queryForObject("SELECT count(*) FROM pg_indexes WHERE schemaname='taxido' AND indexname='driver_current_location_h3_idx'",Integer.class)).isZero();
            if(variant.equals("spatial") || variant.equals("both")) assertThat(optional(url,"spatial").validateWithResult().validationSuccessful).isTrue();
            if(variant.equals("h3") || variant.equals("both")) assertThat(optional(url,"h3").validateWithResult().validationSuccessful).isTrue();
            assertThat(db.queryForObject("SELECT md5(string_agg(version||':'||checksum,',' ORDER BY installed_rank)) FROM taxido.flyway_schema_history WHERE version::int<="+(variant.equals("core32")?32:33),String.class)).isEqualTo(history);
        }
    }
    @Test void freshBootstrapUsesMigrationRoleAndGeneratedGeography() throws Exception {
        command("createdb","-U","bootstrap","geo_fresh_isolated");
        command("psql","-U","bootstrap","-d","geo_fresh_isolated","-v","ON_ERROR_STOP=1","-c",
                "CREATE SCHEMA taxido AUTHORIZATION taxido_migration; GRANT USAGE ON SCHEMA taxido TO taxido_app;");
        command("psql","-U","bootstrap","-d","geo_fresh_isolated","-v","ON_ERROR_STOP=1","-f","/opt/taxido/provision-postgis.sql");
        String url=POSTGRES.getJdbcUrl().replace(POSTGRES.getDatabaseName(),"geo_fresh_isolated");
        assertThat(core(url,null).migrate().migrationsExecuted).isEqualTo(MigrationCatalog.total());
        assertThat(core(url,null).validateWithResult().validationSuccessful).isTrue();
        assertThat(migrationJdbc(url).queryForObject("SELECT count(*) FROM taxido.dispatch_operating_zone",Integer.class)).isZero();
        var app=new JdbcTemplate(new DriverManagerDataSource(url,"taxido_app",APP));
        var discovery=new eu.taxido.backend.dispatch.repository.DispatchDiscoveryRepository(app);
        discovery.requireGeography();
        migrationJdbc(url).execute("DROP INDEX taxido.driver_current_location_geo_idx");
        assertThatThrownBy(discovery::requireGeography).isInstanceOf(IllegalStateException.class).hasMessageContaining("valid driver GiST index");
    }
    @Test void prerequisitesMissingStopMigrationWithoutPartialCleanup() throws Exception {
        String url=restored("geo_missing_prerequisite");
        core(url,"33").migrate();
        var bootstrap=new JdbcTemplate(new DriverManagerDataSource(url,"bootstrap",POSTGRES.getPassword()));
        bootstrap.execute("DROP EXTENSION postgis");
        assertThatThrownBy(()->core(url,null).migrate()).hasMessageContaining("PostGIS prerequisite missing");
        assertThat(migrationJdbc(url).queryForObject("SELECT count(*) FROM information_schema.columns WHERE table_schema='taxido' AND table_name='driver_current_location' AND column_name='h3_cell'",Integer.class)).isEqualTo(1);
        assertThat(samples(migrationJdbc(url))).isEqualTo(originalSamples);
    }
    @Test void indexedDiscoveryMatchesUnboundedExactPostgisOracle() {
        for(double[] coordinates:List.of(new double[]{48.123456,17.123456},new double[]{48.7164,21.2611},new double[]{49.2232,18.7394}))
            for(int radius:List.of(5000,10000,20000)) {
                var p=pickup(coordinates[0],coordinates[1]);
                var actual=discovery(false).nearest(p,radius,List.of()).stream().map(DriverPickupEtaProvider.LocationSnapshot::driverId).toList();
                var expected=runtime.query("SELECT driver_id FROM taxido.driver_current_location WHERE taxido_geo.ST_Distance(geo_point,taxido_geo.ST_SetSRID(taxido_geo.ST_MakePoint(?,?),4326)::taxido_geo.geography,false)<=?+accuracy_meters ORDER BY geo_point OPERATOR(taxido_geo.<->) taxido_geo.ST_SetSRID(taxido_geo.ST_MakePoint(?,?),4326)::taxido_geo.geography,driver_id LIMIT 5",
                        (rs,row)->rs.getObject(1,UUID.class),coordinates[1],coordinates[0],radius,coordinates[1],coordinates[0]);
                assertThat(actual).isEqualTo(expected);
                assertThat(Collections.disjoint(discovery(false).nearest(p,radius,actual).stream().map(DriverPickupEtaProvider.LocationSnapshot::driverId).toList(),actual)).isTrue();
            }
    }
    @Test void generatedPointAndRuntimePermissionsPreserveGpsAuthority() {
        var repository=new DriverLocationRepository(runtime);var id=GeographicDriverDiscoveryIntegrationTest.id(1);
        var time=NOW.plusNanos(1000);assertThat(repository.upsert(new DriverLocationRepository.Sample(id,48.15,17.11,10,time,time))).isTrue();
        assertThat(owner.queryForObject("SELECT taxido_geo.ST_X(geo_point::taxido_geo.geometry) FROM taxido.driver_current_location WHERE driver_id=?",Double.class,id)).isEqualTo(17.11);
        assertThat(owner.queryForObject("SELECT taxido_geo.ST_Y(geo_point::taxido_geo.geometry) FROM taxido.driver_current_location WHERE driver_id=?",Double.class,id)).isEqualTo(48.15);
        assertThat(repository.upsert(new DriverLocationRepository.Sample(id,48,17,10,NOW,NOW))).isFalse();
        assertThatThrownBy(()->runtime.update("UPDATE taxido.driver_current_location SET geo_point=NULL WHERE driver_id=?",id)).isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(()->runtime.execute("CREATE EXTENSION hstore")).isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(()->runtime.execute("DELETE FROM taxido.dispatch_operating_zone")).isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThat(runtime.queryForObject("SELECT rolsuper FROM pg_roles WHERE rolname=current_user",Boolean.class)).isFalse();
    }
    @Test void concurrentSamplesRetainOnlyNewestAcceptedPoint() throws Exception {
        var id=GeographicDriverDiscoveryIntegrationTest.id(1);var repository=new DriverLocationRepository(runtime);
        try(var executor=Executors.newFixedThreadPool(4)) {
            var tasks=new ArrayList<Future<?>>();
            for(int i=1;i<=40;i++) {int n=i;tasks.add(executor.submit(()->repository.upsert(new DriverLocationRepository.Sample(id,48+n*.00001,17,10,NOW.plusNanos(n*1000L),NOW))));}
            for(var task:tasks) task.get(10,TimeUnit.SECONDS);
        }
        var latest=repository.current(id).orElseThrow();assertThat(latest.observedAt()).isEqualTo(NOW.plusNanos(40000));
        assertThat(owner.queryForObject("SELECT taxido_geo.ST_Y(geo_point::taxido_geo.geometry) FROM taxido.driver_current_location WHERE driver_id=?",Double.class,id)).isEqualTo(latest.latitude());
    }
    static void zone(String code,String purpose,double west,double east) {
        owner.update("INSERT INTO taxido.dispatch_operating_zone(id,code,city_code,purpose,boundary) VALUES (?,?,'BA',?,taxido_geo.ST_Multi(taxido_geo.ST_MakeEnvelope(?,48.0,?,48.3,4326)))",UUID.randomUUID(),code,purpose,west,east);
    }
    static void activate(String code) {owner.update("UPDATE taxido.dispatch_operating_zone SET status='APPROVED',approval_reference='SYNTHETIC_TEST_ONLY',active=true WHERE code=?",code);}
    @Test void independentZonesIncludeBoundariesAndDraftCannotActivateWithoutApproval() {
        zone("BA_CUSTOMER","CUSTOMER",17.0,17.2);zone("BA_DRIVER","DRIVER",17.12,17.13);
        owner.execute("UPDATE taxido.driver_current_location SET longitude=17.12,observed_at=observed_at+interval '1 microsecond' WHERE driver_id='00000000-0000-0000-0000-000000000001'");
        var p=pickup(48.123456,17.123456);
        assertThat(discovery(true).nearest(p,20000,List.of())).isEmpty();
        assertThatThrownBy(()->owner.execute("UPDATE taxido.dispatch_operating_zone SET active=true")).isInstanceOf(org.springframework.dao.DataAccessException.class);
        activate("BA_CUSTOMER");activate("BA_DRIVER");
        assertThat(discovery(true).nearest(p,20000,List.of())).isNotEmpty().allSatisfy(row->assertThat(row.longitude()).isBetween(17.12,17.13));
        assertThat(discovery(true).nearest(pickup(48.123456,17.2),20000,List.of())).isNotEmpty();
        assertThat(discovery(true).nearest(pickup(48.123456,17.200001),20000,List.of())).isEmpty();
        owner.execute("UPDATE taxido.dispatch_operating_zone SET active=false");
        assertThat(discovery(false).nearest(p,20000,List.of())).hasSize(5);
    }
}
