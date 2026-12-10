package eu.taxido.backend;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.CoreErrorCode;
import org.flywaydb.core.api.MigrationState;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.assertThat;

/** Test-classpath fixture for the isolated restore drill. Prints digests and metadata only. */
public final class StagingDbRestoreFixture {
    public static void main(String[] args) throws Exception {
        String url=System.getenv("D2_TEST_JDBC");
        if (url==null || !url.matches("jdbc:postgresql://(?:127\\.0\\.0\\.1|localhost):[0-9]+/taxido_d2_staging\\?sslmode=verify-full&sslrootcert=.+"))
            throw new IllegalArgumentException("Disposable loopback TLS DB only");
        int version=Integer.parseInt(args[1]);
        var source=new DriverManagerDataSource(url,"taxido_migration",System.getenv("D2_TEST_MIGRATION_PASSWORD"));
        var db=new JdbcTemplate(source);
        Path migrations=Path.of("backend/src/main/resources/db/migration").toAbsolutePath();
        var flyway=Flyway.configure().dataSource(source).defaultSchema("taxido").schemas("taxido")
                .createSchemas(false).cleanDisabled(true).ignoreMigrationPatterns("versioned:pending")
                .locations("filesystem:"+migrations);
        switch (args[0]) {
            case "seed" -> {
                assertThat(flyway.target("35").load().migrate().migrationsExecuted).isEqualTo(35);
                new HistoricalEarningsFixture().seed(db);
                assertThat(flyway.target("52").load().migrate().migrationsExecuted).isEqualTo(17);
                seedOperation(source, db);
            }
            case "v58" -> {
                assertThat(flyway.target("58").load().migrate().migrationsExecuted).isEqualTo(6);
                assertThat(db.update("""
                        INSERT INTO taxido.tracking_authority(booking_id,generation)
                        SELECT id,2 FROM taxido.booking WHERE status='COMPLETED'
                        """)).isPositive();
            }
            case "reject-checksum" -> rejectChangedMigration(source, migrations);
            case "reject-v62" -> {
                flyway.target("61").load().migrate();
                org.assertj.core.api.Assertions.assertThatThrownBy(()->flyway.target("62").load().migrate())
                        .hasMessageContaining("V62 requires V2 snapshots");
                System.out.println("V2_ONLY_REJECTION=PASS");
            }
            case "verify" -> { }
            default -> throw new IllegalArgumentException("Unknown drill action");
        }
        var validator=flyway.target(Integer.toString(version)).load();
        validator.validate();
        assertThat(validator.info().applied()).hasSize(version).allSatisfy(migration->
                assertThat(migration.getState()).isEqualTo(MigrationState.SUCCESS));
        System.out.println("MIGRATIONS="+java.util.Arrays.stream(validator.info().applied())
                .map(migration->migration.getVersion()+":"+migration.getChecksum())
                .collect(java.util.stream.Collectors.joining(",")));
        System.out.println("HISTORY="+db.queryForObject("""
                SELECT encode(sha256(convert_to(string_agg(
                    format('%s:%s:%s:%s',installed_rank,version,checksum,success), ',' ORDER BY installed_rank),
                    'UTF8')),'hex') FROM taxido.flyway_schema_history
                """,String.class));
        System.out.println("POSTGRES="+db.queryForObject("SHOW server_version_num",String.class));
        System.out.println("POSTGIS="+db.queryForObject("SELECT extversion FROM pg_extension WHERE extname='postgis'",String.class));
        System.out.println("ROLES="+db.queryForObject("""
                WITH roles AS (SELECT * FROM pg_roles WHERE rolname IN
                    ('taxido_migration','taxido_app','taxido_role_writer','taxido_admin_provisioner')),
                attributes AS (
                    SELECT rolname||':'||jsonb_build_array(rolcanlogin, rolsuper, rolcreatedb,
                        rolcreaterole, rolreplication, rolbypassrls, rolinherit)::text AS contract FROM roles
                    UNION ALL
                    SELECT pg_get_userbyid(roleid)||':'||pg_get_userbyid(member)||':'||
                        jsonb_build_array(admin_option,inherit_option,set_option)::text
                    FROM pg_auth_members WHERE roleid IN (SELECT oid FROM roles) OR member IN (SELECT oid FROM roles))
                SELECT encode(sha256(convert_to(string_agg(contract,',' ORDER BY contract),'UTF8')),'hex') FROM attributes
                """,String.class));
        if (version>=58) {
            var runtime=new JdbcTemplate(new DriverManagerDataSource(url,"taxido_app",System.getenv("D2_TEST_APP_PASSWORD")));
            assertThat(runtime.queryForObject("""
                    SELECT current_user='taxido_app' AND session_user=current_user
                        AND EXISTS (SELECT FROM pg_stat_ssl WHERE pid=pg_backend_pid() AND ssl)
                    """,Boolean.class)).isTrue();
            boolean directDelete=runtime.queryForObject("""
                    SELECT has_table_privilege('taxido.tracking_current_location','DELETE')
                    """,Boolean.class);
            assertThat(directDelete).isEqualTo(version==58);
            System.out.println("TRACKING_DIRECT_DELETE="+directDelete);
        }
        if (version>=60) {
            assertThat(db.queryForObject("SELECT count(*) FROM taxido.pricing_tariff_version WHERE set_member",Integer.class)).isZero();
            assertThat(db.queryForObject("""
                    SELECT count(*) FROM taxido.sandbox_commission_policy
                    WHERE (version,rate) IN ((1,0.10),(2,0.05))
                    """,Integer.class)).isEqualTo(2);
        }
        var digest=MessageDigest.getInstance("SHA-256");
        for (String table:db.queryForList("""
                SELECT tablename FROM pg_tables WHERE schemaname='taxido'
                    AND tablename NOT IN ('flyway_schema_history') ORDER BY tablename
                """,String.class)) {
            if (!table.matches("[a-z_][a-z0-9_]*")) throw new AssertionError("Unexpected table name");
            // SQL rows remain in PostgreSQL. Sort canonical JSON values and hash their per-row hashes.
            String json=table.equals("pricing_tariff_version")?"(to_jsonb(row)-'set_member')::text":"to_jsonb(row)::text";
            String check=db.queryForObject("""
                    SELECT count(*)||':'||encode(sha256(convert_to(coalesce(string_agg(
                        encode(sha256(convert_to(%s,'UTF8')),'hex'), '' ORDER BY %s COLLATE "C"),''),
                        'UTF8')),'hex')
                    FROM taxido.%s row
                    """.formatted(json,json,table),String.class);
            System.out.println("DATA "+table+"="+check);
            digest.update((table+"="+check+"\n").getBytes(StandardCharsets.UTF_8));
        }
        assertThat(db.queryForObject("""
                SELECT count(*) FROM taxido.driver_earning e
                JOIN taxido.booking b ON b.id=e.booking_id
                JOIN taxido.pricing_quote q ON q.id=b.quote_id
                JOIN taxido.payment_record p ON p.booking_id=b.id
                WHERE e.gross_amount=b.gross_total AND b.gross_total=q.gross_total
                  AND p.amount=q.gross_total AND e.currency=b.currency AND b.currency=q.currency AND p.currency=q.currency
                  AND e.driver_earning+e.platform_commission=e.gross_amount
                  AND (b.payment_intent_id IS NULL OR EXISTS(
                    SELECT FROM taxido.payment_intent i WHERE i.id=b.payment_intent_id
                        AND p.intent_id=i.id AND i.quote_id=q.id AND i.amount=q.gross_total AND i.currency=q.currency))
                """,Integer.class)).isPositive().isEqualTo(db.queryForObject("SELECT count(*) FROM taxido.driver_earning",Integer.class));
        assertThat(db.queryForObject("""
                SELECT count(*) FROM taxido.gopay_operation o
                JOIN taxido.gopay_payment p ON p.intent_id=o.intent_id
                JOIN taxido.payment_intent i ON i.id=p.intent_id
                WHERE p.amount_cents=i.amount_cents AND o.amount_cents=p.amount_cents AND o.key_hash IS NOT NULL
                """,Integer.class)).isOne();
        System.out.println("DATA_DIGEST="+HexFormat.of().formatHex(digest.digest()));
    }

    private static void rejectChangedMigration(DriverManagerDataSource source, Path migrations) throws Exception {
        var scratch=Files.createTempDirectory("taxido-db66-checksum-");
        try {
            try (var files=Files.list(migrations)) {
                for (var file : files.toList()) Files.copy(file, scratch.resolve(file.getFileName()));
            }
            Files.writeString(scratch.resolve("V58__tracking_invalidation_privileges.sql"),
                    "\n-- Controlled checksum divergence\n", java.nio.file.StandardOpenOption.APPEND);
            var incompatible=Flyway.configure().dataSource(source).defaultSchema("taxido").schemas("taxido")
                    .createSchemas(false).cleanDisabled(true).locations("filesystem:"+scratch).load();
            var validation=incompatible.validateWithResult();
            assertThat(validation.validationSuccessful).isFalse();
            assertThat(validation.invalidMigrations).anySatisfy(migration->{
                assertThat(migration.version).isEqualTo("58");
                assertThat(migration.errorDetails.errorCode).isEqualTo(CoreErrorCode.CHECKSUM_MISMATCH);
            });
            org.assertj.core.api.Assertions.assertThatThrownBy(incompatible::migrate)
                    .isInstanceOf(org.flywaydb.core.api.exception.FlywayValidateException.class);
            assertThat(incompatible.info().current().getVersion().getVersion()).isEqualTo("58");
            System.out.println("CHECKSUM_REJECTION=PASS");
        } finally {
            try (var files=Files.list(scratch)) {
                for (var file : files.toList()) Files.delete(file);
            }
            Files.delete(scratch);
        }
    }

    private static void seedOperation(DriverManagerDataSource source, JdbcTemplate db) {
        var quote=UUID.randomUUID();
        var intent=UUID.randomUUID();
        new TransactionTemplate(new DataSourceTransactionManager(source)).executeWithoutResult(status->{
            db.update("""
                    INSERT INTO taxido.pricing_quote(id,owner_account_id,tariff_version_id,created_at,expires_at,
                        currency,net_total,vat_total,gross_total,snapshot)
                    SELECT ?,owner_account_id,tariff_version_id,created_at,expires_at,currency,net_total,vat_total,
                        gross_total,jsonb_set(snapshot,'{quoteId}',to_jsonb(?::uuid))
                    FROM taxido.pricing_quote ORDER BY id LIMIT 1
                    """,quote,quote);
            db.update("""
                    INSERT INTO taxido.payment_intent(id,owner_account_id,quote_id,tariff_version_id,mode,amount,
                        currency,status,created_at,expires_at,key_hash,adapter_reference)
                    SELECT ?,owner_account_id,id,tariff_version_id,'GOPAY',gross_total,currency,
                        'PENDING_AUTHORIZATION',created_at,expires_at,?,? FROM taxido.pricing_quote WHERE id=?
                    """,intent,GoPayFoundationIntegrationTest.randomKey(),UUID.randomUUID(),quote);
            db.update("""
                    INSERT INTO taxido.payment_intent_event(id,intent_id,revision,operation,status,actor_account_id,
                        occurred_at,key_hash,adapter_reference)
                    SELECT ?,id,0,'CREATE',status,owner_account_id,created_at,key_hash,adapter_reference
                    FROM taxido.payment_intent WHERE id=?
                    """,UUID.randomUUID(),intent);
            db.update("""
                    INSERT INTO taxido.gopay_payment(intent_id,environment,merchant_goid,order_reference,owner_account_id,
                        quote_id,tariff_version_id,amount_cents,currency,quote_expires_at)
                    SELECT id,'SANDBOX',1234567890,id,owner_account_id,quote_id,tariff_version_id,amount_cents,currency,expires_at
                    FROM taxido.payment_intent WHERE id=?
                    """,intent);
            db.update("""
                    INSERT INTO taxido.gopay_operation(id,intent_id,kind,amount_cents,key_hash)
                    SELECT ?,id,'CREATE',amount_cents,? FROM taxido.payment_intent WHERE id=?
                    """,UUID.randomUUID(),GoPayFoundationIntegrationTest.randomKey(),intent);
        });
    }
}
