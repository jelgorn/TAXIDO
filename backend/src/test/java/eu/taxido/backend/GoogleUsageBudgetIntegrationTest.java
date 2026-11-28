package eu.taxido.backend;

import java.nio.file.Path;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.UUID;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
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
        String historical="SELECT version,checksum FROM taxido.flyway_schema_history WHERE version IN ('46','47') ORDER BY version";
        var checksums=owner.queryForList(historical);
        var current=config.target("48").load();
        assertThat(current.migrate().migrationsExecuted).isEqualTo(1);
        current.validate();
        assertThat(current.info().current().getVersion().toString()).isEqualTo("48");
        assertThat(owner.queryForList(historical)).containsExactlyElementsOf(checksums);
        runtime=new JdbcTemplate(new DriverManagerDataSource(DB.getJdbcUrl(),"taxido_app",APP));
        assertThat(reserve("upgrade",2,2)).isTrue();
        var usageBefore=owner.queryForList("SELECT * FROM taxido.google_usage_counter WHERE billing_scope='upgrade'");
        owner.update("INSERT INTO taxido.identity_rate_limit VALUES ('GOOGLE_IP',decode(repeat('ab',32),'hex'),1,clock_timestamp()+interval '1 hour')");
        var v49=config.target("49").load();
        assertThat(v49.migrate().migrationsExecuted).isEqualTo(1);
        v49.validate();
        assertThat(v49.info().current().getVersion().toString()).isEqualTo("49");
        assertThat(owner.queryForList(historical)).containsExactlyElementsOf(checksums);
        assertThat(owner.queryForList("SELECT * FROM taxido.google_usage_counter WHERE billing_scope='upgrade'"))
                .containsExactlyInAnyOrderElementsOf(usageBefore);
        assertThat(owner.queryForObject("SELECT attempts FROM taxido.identity_rate_limit WHERE scope='GOOGLE_IP'",Integer.class)).isEqualTo(1);
    }

    @Test void dayMonthAndDriftingPolicyFailWithoutPartialWrites() {
        assertThat(reserve("daily",1,2)).isTrue();
        rejected("P4801",()->reserve("daily",1,2));
        assertThat(reserve("monthly",2,1)).isTrue();
        rejected("P4801",()->reserve("monthly",2,1));
        rejected("P4802",()->reserve("daily",2,2));
        rejected("P4802",()->reserve("monthly",2,2));
        assertThat(runtime.queryForList("SELECT reserved_units FROM taxido.google_usage_counter WHERE billing_scope IN ('daily','monthly')",Long.class))
                .containsExactly(1L,1L,1L,1L);
    }

    @Test void utcSelectsNewDayAndMonthEvenWithExhaustedClosedPeriods() {
        var utc=owner.queryForObject("SELECT (clock_timestamp() AT TIME ZONE 'UTC')::date",LocalDate.class);
        assertThat(utc).isNotNull();
        var month=utc.withDayOfMonth(1);
        for(var period:java.util.Map.of("DAY",utc.minusDays(1),"MONTH",month.minusMonths(1)).entrySet()) {
            owner.update("""
                    INSERT INTO taxido.google_usage_counter VALUES
                    ('rollover','ROUTES_HTTP_ATTEMPT',?,?,1,1,1,1)
                    """,period.getKey(),period.getValue());
        }
        var tx=new TransactionTemplate(new DataSourceTransactionManager(runtime.getDataSource()));
        tx.executeWithoutResult(status->{
            runtime.execute("SET LOCAL TIME ZONE 'Pacific/Kiritimati'");
            assertThat(reserve("rollover",1,1)).isTrue();
        });
        assertThat(runtime.queryForList("SELECT period_start FROM taxido.google_usage_counter WHERE billing_scope='rollover' AND period_kind='DAY' ORDER BY period_start",LocalDate.class))
                .containsExactly(utc.minusDays(1),utc);
        assertThat(runtime.queryForList("SELECT period_start FROM taxido.google_usage_counter WHERE billing_scope='rollover' AND period_kind='MONTH' ORDER BY period_start",LocalDate.class))
                .containsExactly(month.minusMonths(1),month);
    }

    @Test void aSingleDayCannotSpendMoreThanTheMonthlyAllocation() {
        for(int attempt=0;attempt<12;attempt++) assertThat(reserve("burst",50,12)).isTrue();
        rejected("P4801",()->reserve("burst",50,12));
        assertThat(runtime.queryForList("SELECT reserved_units FROM taxido.google_usage_counter WHERE billing_scope='burst'",Long.class))
                .containsExactly(12L,12L);
    }

    @Test void runtimeCanReserveButCannotRewriteOrDeleteCounters() {
        assertThat(reserve("grants",2,2)).isTrue();
        assertThat(owner.queryForObject("""
                SELECT EXISTS (
                    SELECT FROM pg_catalog.pg_proc p
                    CROSS JOIN LATERAL pg_catalog.aclexplode(p.proacl) a
                    WHERE p.oid='taxido.reserve_google_usage(text,text,text,bigint,bigint,bigint,bigint,bigint)'::regprocedure
                    AND a.grantee=0 AND a.privilege_type='EXECUTE'
                )
                """,Boolean.class)).isFalse();
        for(String command:new String[]{
                "UPDATE taxido.google_usage_counter SET reserved_units=0",
                "UPDATE taxido.google_usage_counter SET limit_units=999",
                "INSERT INTO taxido.google_usage_counter SELECT * FROM taxido.google_usage_counter",
                "DELETE FROM taxido.google_usage_counter",
                "TRUNCATE taxido.google_usage_counter",
                "ALTER TABLE taxido.google_usage_counter ADD COLUMN denied int"}) {
            rejected("42501",()->runtime.execute(command));
        }
        rejected("22023",()->runtime.queryForObject(RESERVE,Boolean.class,"grants","MATRIX_ELEMENT","OWNED",1L,2L,2L,0L,0L));
        assertThat(runtime.queryForList("SELECT reserved_units FROM taxido.google_usage_counter WHERE billing_scope='grants'",Long.class)).containsExactly(1L,1L);
    }

    private static Boolean reserve(String scope,long daily,long monthly) {
        return runtime.queryForObject(RESERVE,Boolean.class,scope,"ROUTES_HTTP_ATTEMPT","PUBLIC",1L,daily,monthly,daily,monthly);
    }

    private static void rejected(String state,org.assertj.core.api.ThrowableAssert.ThrowingCallable action) {
        assertThatThrownBy(action).isInstanceOfSatisfying(DataAccessException.class,
                failure->assertThat(((SQLException)failure.getMostSpecificCause()).getSQLState()).isEqualTo(state));
    }
}
