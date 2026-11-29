package eu.taxido.backend;

import java.nio.file.Path;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.UUID;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

import static org.assertj.core.api.Assertions.*;

@Testcontainers
class GoogleUsageBudgetIntegrationTest {
    private static final String APP=UUID.randomUUID().toString(), MIGRATION=UUID.randomUUID().toString();
    private static final String RESERVE="SELECT taxido.reserve_google_usage(?,?,?,?,?,?,?,?)";
    @Container static final PostgreSQLContainer DB=new PostgisTestContainer()
            .withDatabaseName("taxido_finops_test").withUsername("test_bootstrap").withPassword(UUID.randomUUID().toString())
            .withEnv("TAXIDO_DB_APP_PASSWORD",APP).withEnv("TAXIDO_DB_MIGRATION_PASSWORD",MIGRATION)
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/00-bootstrap.sh").toAbsolutePath()),"/docker-entrypoint-initdb.d/00-bootstrap.sh")
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/bootstrap.sql").toAbsolutePath()),"/opt/taxido/bootstrap.sql");
    private static JdbcTemplate runtime, owner;

    @BeforeAll static void migrateExistingV47Database() {
        var config=Flyway.configure().dataSource(DB.getJdbcUrl(),"taxido_migration",MIGRATION).defaultSchema("taxido").createSchemas(false);
        var v47=config.target("47").load();
        assertThat(v47.migrate().migrationsExecuted).isEqualTo(47);
        owner=new JdbcTemplate(new DriverManagerDataSource(DB.getJdbcUrl(),"taxido_migration",MIGRATION));
        String historical="SELECT version,checksum FROM taxido.flyway_schema_history WHERE version::int<=47 ORDER BY version::int";
        var checksums=owner.queryForList(historical);
        var current=config.target("48").load();
        assertThat(current.migrate().migrationsExecuted).isEqualTo(1);
        current.validate();
        assertThat(current.info().current().getVersion().toString()).isEqualTo("48");
        assertThat(owner.queryForList(historical)).containsExactlyElementsOf(checksums);
        runtime=new JdbcTemplate(new DriverManagerDataSource(DB.getJdbcUrl(),"taxido_app",APP));
        assertThat(runtime.queryForObject(RESERVE,Boolean.class,"upgrade","ROUTES_HTTP_ATTEMPT","PUBLIC",1L,2L,2L,2L,2L)).isTrue();
        var usageBefore=owner.queryForList("SELECT * FROM taxido.google_usage_counter WHERE billing_scope='upgrade'");
        owner.update("INSERT INTO taxido.identity_rate_limit VALUES ('GOOGLE_IP',decode(repeat('ab',32),'hex'),1,clock_timestamp()+interval '1 hour')");
        var v49=config.target("49").load();
        assertThat(v49.migrate().migrationsExecuted).isEqualTo(1);
        v49.validate();
        assertThat(v49.info().current().getVersion().toString()).isEqualTo("49");
        assertThat(owner.queryForList(historical)).containsExactlyElementsOf(checksums);
        assertThat(owner.queryForList("SELECT * FROM taxido.google_usage_counter WHERE billing_scope='upgrade'"))
                .containsExactlyInAnyOrderElementsOf(usageBefore);
        owner.update("INSERT INTO taxido.identity_rate_limit VALUES ('GOOGLE_QUOTE_ACCOUNT',decode(repeat('cd',32),'hex'),3,clock_timestamp()+interval '1 hour')");
        var v49Checksums=owner.queryForList("SELECT version,checksum FROM taxido.flyway_schema_history ORDER BY installed_rank");
        var v50=config.target("50").load();
        assertThat(v50.migrate().migrationsExecuted).isEqualTo(1);
        v50.validate();
        assertThat(owner.queryForList("SELECT version,checksum FROM taxido.flyway_schema_history WHERE version IS DISTINCT FROM '50' ORDER BY installed_rank"))
                .containsExactlyElementsOf(v49Checksums);
        assertThat(owner.queryForList("SELECT * FROM taxido.google_usage_counter WHERE billing_scope='upgrade'"))
                .containsExactlyInAnyOrderElementsOf(usageBefore);
        rejected("P4802",()->reserve("upgrade",2,2));
        owner.update("UPDATE taxido.google_billing_policy SET approved_scope='taxido-test' WHERE approved_scope IS NULL");
        assertThat(owner.queryForObject("SELECT blocked_month=billing_month FROM taxido.google_usage_period",Boolean.class)).isTrue();
        rejected("P4802",()->reserve("taxido-test",2,2));
        assertThat(owner.queryForList("SELECT * FROM taxido.google_usage_counter")).containsExactlyInAnyOrderElementsOf(usageBefore);
        owner.execute("CREATE TABLE taxido.test_google_clock (observed_at timestamptz NOT NULL)");
        var definition=owner.queryForObject("SELECT pg_get_viewdef('taxido.google_usage_period'::regclass)",String.class);
        owner.execute("CREATE OR REPLACE VIEW taxido.google_usage_period AS "+definition.replace("clock_timestamp()", "(SELECT observed_at FROM taxido.test_google_clock)"));
        assertThat(owner.queryForObject("SELECT attempts FROM taxido.identity_rate_limit WHERE scope='GOOGLE_IP'",Integer.class)).isEqualTo(1);
        assertThat(owner.queryForObject("SELECT attempts FROM taxido.identity_rate_limit WHERE scope='GOOGLE_QUOTE_ACCOUNT'",Integer.class)).isEqualTo(3);
    }

    @BeforeEach void freshCountersInFutureMonth() {
        owner.update("DELETE FROM taxido.google_usage_counter WHERE billing_scope='taxido-test'");
        owner.update("DELETE FROM taxido.test_google_clock");
        owner.update("INSERT INTO taxido.test_google_clock VALUES ('2099-03-02T12:00:00Z')");
    }

    @Test void dayMonthAndDriftingPolicyFailWithoutPartialWrites() {
        assertThat(reserve("taxido-test",1,2)).isEqualTo(LocalDate.of(2099,3,1));
        rejected("P4801",()->reserve("taxido-test",1,2));
        rejected("P4802",()->reserve("taxido-test",2,2));
        rejected("P4802",()->reserve("wrong-scope",1,2));
        assertThat(usage()).containsExactly(1L,1L);
        clockAt("2099-03-03T00:00:00Z");
        assertThat(reserve("taxido-test",1,2)).isEqualTo(LocalDate.of(2099,3,1));
        clockAt("2099-03-04T00:00:00Z");
        rejected("P4801",()->reserve("taxido-test",1,2));
        assertThat(usage()).containsExactly(1L,1L,2L);
    }

    @Test void utcDayAndPacificMonthResetIndependentlyInSummerAndWinter() {
        var repository=new eu.taxido.backend.pricing.repository.GoogleUsageRepository(runtime);
        var tx=new TransactionTemplate(new DataSourceTransactionManager(runtime.getDataSource()));
        for(var boundary:java.util.List.of("2099-07-01T07:00:00Z","2099-12-01T08:00:00Z")) {
            var reset=java.time.Instant.parse(boundary);
            var utcDay=LocalDate.parse(boundary.substring(0,10));
            clockAt(reset.minusSeconds(2).toString());
            var before=tx.execute(status->{
                runtime.execute("SET LOCAL TIME ZONE 'Pacific/Kiritimati'");
                return reserve("taxido-test",3,1);
            });
            assertThat(before).isEqualTo(utcDay.minusMonths(1));
            assertThat(repository.currentMonth("taxido-test",before,null)).isTrue();
            clockAt(reset.minusMillis(500).toString());
            assertThat(repository.currentMonth("taxido-test",before,null)).isFalse();
            clockAt(boundary);
            assertThat(repository.currentMonth("taxido-test",before,null)).isFalse();
            assertThat(reserve("taxido-test",3,1)).isEqualTo(utcDay);
            assertThat(repository.current("taxido-test")).anySatisfy(row->{
                assertThat(row.period()).isEqualTo("DAY");
                assertThat(row.reserved()).isEqualTo(2);
            });
        }
    }

    @Test void aSingleDayCannotSpendMoreThanTheMonthlyAllocation() {
        for(int attempt=0;attempt<12;attempt++) assertThat(reserve("taxido-test",50,12)).isNotNull();
        rejected("P4801",()->reserve("taxido-test",50,12));
        assertThat(usage()).containsExactly(12L,12L);
    }

    private static void clockAt(String instant) {
        owner.update("UPDATE taxido.test_google_clock SET observed_at=?::timestamptz",instant);
    }

    private static java.util.List<Long> usage() {
        return runtime.queryForList("SELECT reserved_units FROM taxido.google_usage_counter WHERE billing_scope='taxido-test' ORDER BY period_kind,period_start",Long.class);
    }

    @Test void runtimeCanReserveButCannotRewriteOrDeleteCounters() {
        assertThat(reserve("taxido-test",2,2)).isNotNull();
        assertThat(owner.queryForObject("""
                SELECT EXISTS (
                    SELECT FROM pg_catalog.pg_proc p
                    CROSS JOIN LATERAL pg_catalog.aclexplode(p.proacl) a
                    WHERE p.oid='taxido.reserve_google_usage(text,text,text,bigint,bigint,bigint,bigint,bigint)'::regprocedure
                    AND a.grantee=0 AND a.privilege_type='EXECUTE'
                )
                """,Boolean.class)).isFalse();
        for(String command:new String[]{
                "INSERT INTO taxido.google_billing_policy (id,approved_scope) VALUES (2,'other')",
                "UPDATE taxido.google_billing_policy SET approved_scope='other'",
                "DELETE FROM taxido.google_billing_policy",
                "UPDATE taxido.google_usage_counter SET reserved_units=0",
                "UPDATE taxido.google_usage_counter SET limit_units=999",
                "INSERT INTO taxido.google_usage_counter SELECT * FROM taxido.google_usage_counter",
                "DELETE FROM taxido.google_usage_counter",
                "TRUNCATE taxido.google_usage_counter",
                "ALTER TABLE taxido.google_usage_counter ADD COLUMN denied int"}) {
            rejected("42501",()->runtime.execute(command));
        }
        rejected("22023",()->runtime.queryForObject(RESERVE,LocalDate.class,"taxido-test","MATRIX_ELEMENT","OWNED",1L,2L,2L,0L,0L));
        rejected("P4802",()->owner.update("UPDATE taxido.google_billing_policy SET approved_scope='other'"));
        assertThat(usage()).containsExactly(1L,1L);
    }

    private static LocalDate reserve(String scope,long daily,long monthly) {
        return runtime.queryForObject(RESERVE,LocalDate.class,scope,"ROUTES_HTTP_ATTEMPT","PUBLIC",1L,daily,monthly,daily,monthly);
    }

    private static void rejected(String state,org.assertj.core.api.ThrowableAssert.ThrowingCallable action) {
        assertThatThrownBy(action).isInstanceOfSatisfying(DataAccessException.class,
                failure->assertThat(((SQLException)failure.getMostSpecificCause()).getSQLState()).isEqualTo(state));
    }
}
