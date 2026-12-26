package eu.taxido.backend;

import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.assertj.core.api.Assertions.*;

/** Restore genuine synthetic V1 payment and earning rows into a disposable V59 schema before upgrading. */
final class SandboxCommissionMigrationFixture {
    private static final String DATABASE="pricing_v59_restore";

    static void verifyUpgrade(FullRideTestEnvironment env,UUID booking) throws Exception {
        var source=(DriverManagerDataSource)env.sql.getDataSource();
        var postgres=env.postgres;
        var sourceName=postgres.getDatabaseName();
        String url=postgres.getJdbcUrl().replace(sourceName,DATABASE);
        var target=new JdbcTemplate(new DriverManagerDataSource(url,source.getUsername(),source.getPassword()));
        var flyway=Flyway.configure().dataSource(target.getDataSource()).defaultSchema("taxido").createSchemas(false);
        command(postgres,"createdb","-U",postgres.getUsername(),"-O","taxido_migration",DATABASE);
        PostgisTestContainer.provision(postgres,DATABASE);
        target.execute("CREATE SCHEMA taxido AUTHORIZATION taxido_migration");
        target.execute("GRANT USAGE ON SCHEMA taxido TO taxido_app");
        assertThat(flyway.target("59").load().migrate().migrationsExecuted).isEqualTo(59);
        var tables=target.queryForList("""
                SELECT quote_ident(tablename) FROM pg_tables WHERE schemaname='taxido'
                    AND tablename<>'flyway_schema_history'
                """,String.class);
        target.execute("TRUNCATE "+String.join(",",tables.stream().map(t->"taxido."+t).toList()));

        // Admit the current synthetic row shapes in this historical schema for the commission replay.
        target.execute("""
                ALTER TABLE taxido.pricing_quote DROP CONSTRAINT pricing_quote_snapshot_schema_check,
                    ADD CONSTRAINT pricing_quote_snapshot_schema_check CHECK (snapshot_schema_version=2);
                ALTER TABLE taxido.booking DROP CONSTRAINT booking_quote_snapshot_schema_check,
                    ADD CONSTRAINT booking_quote_snapshot_schema_check CHECK (quote_snapshot_schema_version=2);
                ALTER TABLE taxido.booking_creation_idempotency DROP CONSTRAINT booking_response_snapshot_schema_check,
                    ADD CONSTRAINT booking_response_snapshot_schema_check CHECK (response_snapshot_schema_version=2);
                ALTER TABLE taxido.booking_stop ALTER COLUMN latitude DROP NOT NULL, ALTER COLUMN longitude DROP NOT NULL;
                ALTER TABLE taxido.pricing_tariff_version DROP CONSTRAINT pricing_tariff_version_vehicle_category_check,
                    ADD CONSTRAINT pricing_tariff_version_vehicle_category_check CHECK (vehicle_category IN ('ECONOMY','BUSINESS','FIRST_CLASS','XXL'));
                ALTER TABLE taxido.dispatch_offer DROP CONSTRAINT dispatch_offer_route_preview_check,
                    ADD CONSTRAINT dispatch_offer_route_preview_check CHECK (route_preview='[]'::jsonb);
                ALTER TABLE taxido.booking ADD COLUMN assignment_attempt integer, ADD COLUMN replacement_pending boolean;
                ALTER TABLE taxido.automatic_dispatch_state ADD COLUMN attempt integer;
                """);
        // Restore matching table shapes, then copy only the columns V59 knew.
        command(postgres,"pg_dump","-U",postgres.getUsername(),"-d",sourceName,"--data-only","--schema=taxido",
                "--exclude-table=taxido.flyway_schema_history","--exclude-table=taxido.sandbox_commission_policy",
                "--exclude-table=taxido.pricing_tariff_version","--exclude-table=taxido.pricing_quote",
                "--exclude-table=taxido.pricing_quote_route","--exclude-table=taxido.gopay_operation",
                "--exclude-table=taxido.gopay_review_request","--exclude-table=taxido.sandbox_financial_budget",
                "--exclude-table=taxido.booking_transition_audit","--exclude-table=taxido.booking_stop",
                "--exclude-table=taxido.driver_registration","--exclude-table=taxido.driver_registration_file",
                "--exclude-table=taxido.ride_incident","--exclude-table=taxido.operations_audit",
                "--exclude-table=taxido.identity_known_device","--exclude-table=taxido.identity_registration","--exclude-table=taxido.identity_rate_limit",
                "--exclude-table=taxido.identity_refresh_credential","--exclude-table=taxido.ride_evidence","--exclude-table=taxido.payment_hold",
                "--exclude-table=taxido.lost_reservation",
                "--disable-triggers","--file=/tmp/pricing-v59-data.sql");
        command(postgres,"psql","-X","-q","-U",postgres.getUsername(),"-d",DATABASE,"-v","ON_ERROR_STOP=1",
                "--single-transaction","-f","/tmp/pricing-v59-data.sql");
        // V80 adds these again; drop the restore-only copies first.
        target.execute("ALTER TABLE taxido.booking DROP COLUMN assignment_attempt, DROP COLUMN replacement_pending");
        target.execute("ALTER TABLE taxido.automatic_dispatch_state DROP COLUMN attempt");
        copyV59Columns(postgres,sourceName,target,"pricing_tariff_version");
        copyV59Columns(postgres,sourceName,target,"pricing_quote");
        copyV59Columns(postgres,sourceName,target,"gopay_operation");
        copyV59Columns(postgres,sourceName,target,"sandbox_financial_budget");
        copyV59Columns(postgres,sourceName,target,"booking_transition_audit");
        copyV59Columns(postgres,sourceName,target,"booking_stop");
        // This finance-only restore excludes the matching route and models V62's unavailable stops.
        target.update("UPDATE taxido.booking_stop SET latitude=NULL,longitude=NULL,name=NULL,formatted_address=NULL,place_id=NULL,source='UNKNOWN'");

        String before=fingerprint(target,booking);
        assertThat(before).isNotNull().isEqualTo(fingerprint(env.sql,booking));
        String oldArrival=arrivalReceipt(env.sql,booking);
        assertThat(oldArrival).isNotNull().isEqualTo(arrivalReceipt(target,booking));
        var latest=flyway.target("latest").load();
        assertThat(latest.migrate().migrationsExecuted).isEqualTo(23);
        latest.validate();
        assertThat(fingerprint(target,booking)).isEqualTo(before);
        assertThat(arrivalReceipt(target,booking)).isEqualTo(oldArrival);
        assertThat(target.queryForObject("""
                SELECT arrival_mode IS NULL AND arrival_geography IS NULL AND arrival_radius_meters IS NULL
                FROM taxido.booking_transition_audit WHERE booking_id=? AND operation='ARRIVE'
                """,Boolean.class,booking)).isTrue();
        var runtime=new JdbcTemplate(new DriverManagerDataSource(url,"taxido_app",
                env.app.getEnvironment().getRequiredProperty("spring.datasource.password")));
        assertThat(runtime.queryForObject("SELECT policy_version FROM taxido.sandbox_earning_read WHERE booking_id=?",
                Integer.class,booking)).isEqualTo(1);
        assertThat(runtime.queryForList("SELECT rate FROM taxido.sandbox_commission_policy ORDER BY version",java.math.BigDecimal.class))
                .usingElementComparator(java.math.BigDecimal::compareTo)
                .containsExactly(new java.math.BigDecimal("0.10"),new java.math.BigDecimal("0.05"));
        assertThatThrownBy(()->runtime.update("UPDATE taxido.sandbox_commission_policy SET rate=0.10 WHERE version=2"))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(()->target.update("UPDATE taxido.sandbox_earning_terms SET policy_version=2 WHERE booking_id=?",booking))
                .isInstanceOf(DataAccessException.class);
    }

    private static void copyV59Columns(org.testcontainers.postgresql.PostgreSQLContainer postgres,String sourceName,
                                       JdbcTemplate target,String table) throws Exception {
        String columns=String.join(",",target.queryForList("""
                SELECT quote_ident(column_name) FROM information_schema.columns
                WHERE table_schema='taxido' AND table_name=? AND is_generated='NEVER' ORDER BY ordinal_position
                """,String.class,table));
        String copy="\\copy taxido."+table+"("+columns+")";
        String file="'/tmp/v59-"+table+"'";
        command(postgres,"psql","-X","-q","-U",postgres.getUsername(),"-d",sourceName,"-v","ON_ERROR_STOP=1","-c",copy+" TO "+file);
        if(table.equals("gopay_operation") || table.equals("booking_transition_audit")) {
            command(postgres,"psql","-X","-q","-U",postgres.getUsername(),"-d",DATABASE,"-v","ON_ERROR_STOP=1","--single-transaction",
                    "-c","ALTER TABLE taxido."+table+" DISABLE TRIGGER ALL","-c",copy+" FROM "+file,
                    "-c","ALTER TABLE taxido."+table+" ENABLE TRIGGER ALL");
        } else command(postgres,"psql","-X","-q","-U",postgres.getUsername(),"-d",DATABASE,"-v","ON_ERROR_STOP=1","-c",copy+" FROM "+file);
    }

    private static String arrivalReceipt(JdbcTemplate db,UUID booking) {
        return db.queryForObject("""
                SELECT (to_jsonb(a)-'arrival_mode'-'arrival_geography'-'arrival_radius_meters'-'attempt')::text
                FROM taxido.booking_transition_audit a WHERE booking_id=? AND operation='ARRIVE'
                """,String.class,booking);
    }

    private static String fingerprint(JdbcTemplate db,UUID booking) {
        return db.queryForObject("""
                SELECT jsonb_build_array(to_jsonb(t),to_jsonb(e),to_jsonb(r))::text
                FROM taxido.sandbox_earning_terms t JOIN taxido.sandbox_driver_earning e USING(booking_id)
                JOIN taxido.sandbox_earning_read r USING(booking_id) WHERE t.booking_id=?
                """,String.class,booking);
    }

    private static void command(org.testcontainers.postgresql.PostgreSQLContainer postgres,String... args) throws Exception {
        var result=postgres.execInContainer(args);
        assertThat(result.getExitCode()).as("disposable PostgreSQL command %s",args[0]).isZero();
    }

    private SandboxCommissionMigrationFixture() { }
}
