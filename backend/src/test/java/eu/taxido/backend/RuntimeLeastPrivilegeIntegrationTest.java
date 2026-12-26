package eu.taxido.backend;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import eu.taxido.backend.identity.infrastructure.LocalAdminBootstrap;
import eu.taxido.backend.identity.repository.IdentityRepository;
import eu.taxido.backend.identity.repository.PasswordResetRepository;
import eu.taxido.backend.identity.repository.RefreshSessionRepository;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.fail;

@Testcontainers
class RuntimeLeastPrivilegeIntegrationTest {
    private static final String APP=UUID.randomUUID().toString(),MIGRATION=UUID.randomUUID().toString(),PROVISION=UUID.randomUUID().toString();
    private static final Instant CREATED=Instant.parse("2026-10-24T10:00:00Z");
    private static final List<String> DATA=List.of("application_metadata","identity_account","identity_credentials","identity_account_role","identity_session","identity_refresh_family","identity_refresh_credential","identity_rate_limit","identity_password_reset","identity_password_reset_notice","identity_role_grant_audit");
    @Container static final PostgreSQLContainer POSTGRES=new PostgisTestContainer()
            .withDatabaseName("taxido_privilege_local").withUsername("test_bootstrap").withPassword(UUID.randomUUID().toString())
            .withEnv("TAXIDO_DB_APP_PASSWORD",APP).withEnv("TAXIDO_DB_MIGRATION_PASSWORD",MIGRATION)
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/00-bootstrap.sh").toAbsolutePath()),"/docker-entrypoint-initdb.d/00-bootstrap.sh")
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/bootstrap.sql").toAbsolutePath()),"/opt/taxido/bootstrap.sql")
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/prepare-v20-roles.sql").toAbsolutePath()),"/tmp/prepare-v20.sql");
    private static SingleConnectionDataSource ownerSource;
    private static JdbcTemplate owner;
    private static Flyway flyway;
    private static String legacyBefore,legacyAfter;
    private static boolean codeSchema;
    private UUID admin,target,family,session,credential;
    private static Flyway migration(String target) {var c=Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION).defaultSchema("taxido").createSchemas(false);if(target!=null)c.target(target);return c.load();}
    @BeforeAll static void migrate()throws Exception {
        assertThat(migration("19").migrate().migrationsExecuted).isEqualTo(19);
        ownerSource=new SingleConnectionDataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION,true);owner=new JdbcTemplate(ownerSource);
        var legacy=new RuntimeLeastPrivilegeIntegrationTest();legacy.fixture();legacyBefore=legacy.data();
        // Reproduce an actual pre-F04 role bootstrap, not just an old Flyway target with new roles.
        try(var c=DriverManager.getConnection(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword())) {
            sql(c,"REVOKE taxido_role_writer FROM taxido_migration");sql(c,"REVOKE CONNECT ON DATABASE taxido_privilege_local FROM taxido_admin_provisioner");
            sql(c,"DROP ROLE taxido_role_writer");sql(c,"DROP ROLE taxido_admin_provisioner");
        }
        String before;try(var c=runtime()){before=catalog(c);}
        Files.writeString(Path.of("target/f04-v19-effective-acl.json"),before);
        assertThatThrownBy(()->migration(null).migrate()).hasMessageContaining("prepare-v20-roles.sql");
        assertThat(migration("19").info().current().getVersion().toString()).isEqualTo("19");
        try(var c=runtime()){assertThat(catalog(c)).isEqualTo(before);}
        assertThat(POSTGRES.execInContainer("psql","-X","-v","ON_ERROR_STOP=1","-U",POSTGRES.getUsername(),"-d",POSTGRES.getDatabaseName(),"--set=db_name="+POSTGRES.getDatabaseName(),"-f","/tmp/prepare-v20.sql").getExitCode()).isZero();
        // The V19->V20 preservation assertion predates V22's intentional invalidation of legacy email proofs.
        flyway=migration("20");assertThat(flyway.migrate().migrationsExecuted).isEqualTo(1);legacyAfter=legacy.data();
        assertThat(migration("57").migrate().migrationsExecuted).isEqualTo(37);
        var v57 = owner.queryForObject("SELECT checksum FROM taxido.flyway_schema_history WHERE version='57'", Integer.class);
        flyway=migration(null);assertThat(flyway.migrate().migrationsExecuted).isEqualTo(25);codeSchema=true;
        assertThat(owner.queryForObject("SELECT checksum FROM taxido.flyway_schema_history WHERE version='57'", Integer.class)).isEqualTo(v57);
        try(var c=DriverManager.getConnection(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword())) {
            sql(c,"CREATE ROLE taxido_test_provisioner LOGIN PASSWORD '"+PROVISION+"' NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS IN ROLE taxido_admin_provisioner");
        }
        try(var c=runtime()){Files.writeString(Path.of("target/f04-v20-effective-acl.json"),catalog(c));}
        try(var c=DriverManager.getConnection(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION)){
            sql(c,"SET ROLE taxido_role_writer");Files.writeString(Path.of("target/f04-writer-effective-acl.json"),catalog(c));
        }
        try(var c=DriverManager.getConnection(POSTGRES.getJdbcUrl(),"taxido_test_provisioner",PROVISION)){
            Files.writeString(Path.of("target/f04-provisioning-effective-acl.json"),catalog(c));
        }
    }
    @AfterAll static void close(){if(ownerSource!=null)ownerSource.destroy();}
    @Test void validatesCandidateMigrationsOnDisposableDatabaseReadOnly() {
        String url=POSTGRES.getJdbcUrl();
        String readOnly=url+(url.contains("?")?"&":"?")+"options=-c%20default_transaction_read_only%3Don";
        var source=new org.springframework.jdbc.datasource.DriverManagerDataSource(readOnly,"taxido_migration",MIGRATION);
        var jdbc=new JdbcTemplate(source);
        assertThat(jdbc.queryForObject("SHOW transaction_read_only",String.class)).isEqualTo("on");
        var validator=Flyway.configure().dataSource(source).defaultSchema("taxido").createSchemas(false).load();
        assertThat(validator.validateWithResult().validationSuccessful).isTrue();
        assertThat(validator.info().pending()).isEmpty();
        assertThat(validator.info().current().getVersion()).isEqualTo(flyway.info().current().getVersion());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM taxido.flyway_schema_history WHERE NOT success",Long.class)).isZero();
    }
    @BeforeEach void fixture()throws Exception {
        owner.execute("TRUNCATE taxido.identity_account CASCADE");owner.execute("TRUNCATE taxido.identity_rate_limit");if(codeSchema)owner.execute("TRUNCATE taxido.identity_registration");
        admin=account("ADMIN","ACTIVE");target=account("CUSTOMER","ACTIVE");family=UUID.randomUUID();session=UUID.randomUUID();credential=UUID.randomUUID();
        try(var c=runtime()){c.setAutoCommit(false);
            sql(c,"INSERT INTO taxido.identity_refresh_family(id,account_id,transport,created_at,expires_at) VALUES (?,?,'MOBILE',?,?)",family,target,ts(CREATED),ts(CREATED.plusSeconds(86400)));
            sql(c,"INSERT INTO taxido.identity_session(id,account_id,family_id,token_hash,created_at,expires_at) VALUES (?,?,?,?,?,?)",session,target,family,hash(1),ts(CREATED),ts(CREATED.plusSeconds(900)));
            sql(c,"INSERT INTO taxido.identity_refresh_credential(id,family_id,token_hash,created_at,expires_at) VALUES (?,?,?,?,?)",credential,family,hash(2),ts(CREATED),ts(CREATED.plusSeconds(3600)));
            if(codeSchema) sql(c,"INSERT INTO taxido.identity_registration(id,email_normalized,session_hash,created_at,expires_at,requested_at,next_attempt_at) VALUES (?,?,?,?,?,?,?)",UUID.randomUUID(),"new@example.test",hash(3),ts(CREATED),ts(CREATED.plusSeconds(3600)),ts(CREATED),ts(CREATED));
            sql(c,"INSERT INTO taxido.identity_password_reset(id,account_id,token_hash,created_at,expires_at,next_attempt_at) VALUES (?,?,?,?,?,?)",UUID.randomUUID(),target,hash(4),ts(CREATED),ts(CREATED.plusSeconds(900)),ts(CREATED));
            sql(c,"INSERT INTO taxido.identity_password_reset_notice(id,account_id,created_at,next_attempt_at) VALUES (?,?,?,?)",UUID.randomUUID(),target,ts(CREATED),ts(CREATED));
            sql(c,"INSERT INTO taxido.identity_rate_limit VALUES ('LOGIN_IP',?,1,?)",hash(5),ts(CREATED.plusSeconds(900)));c.commit();
        }
    }
    private UUID account(String role,String state) {
        UUID id=UUID.randomUUID();owner.update("INSERT INTO taxido.identity_account VALUES (?,?,?,?,?)",id,id+"@example.test",state,ts(CREATED),state.equals("ACTIVE")?ts(CREATED):null);
        owner.update("INSERT INTO taxido.identity_credentials VALUES (?,'{pbkdf2@SpringSecurity_v5_8}SQL_ONLY_FIXTURE')",id);
        if(role!=null)owner.update("INSERT INTO taxido.identity_account_role VALUES (?,?)",id,role);return id;
    }
    private static byte[] hash(int value){byte[] result=new byte[32];Arrays.fill(result,(byte)value);return result;}
    private static Timestamp ts(Instant at){return Timestamp.from(at);}
    private static Connection runtime()throws SQLException{return DriverManager.getConnection(POSTGRES.getJdbcUrl(),"taxido_app",APP);}
    private static JdbcTemplate jdbc(Connection c){return new JdbcTemplate(new SingleConnectionDataSource(c,true));}
    private static void sql(Connection c,String text,Object... args)throws SQLException {try(var s=c.prepareStatement(text)){for(int i=0;i<args.length;i++)s.setObject(i+1,args[i]);s.execute();}}
    private static String catalog(Connection c)throws Exception {try(var stream=RuntimeLeastPrivilegeIntegrationTest.class.getResourceAsStream("/security/runtime-permissions.sql")){return jdbc(c).queryForObject(new String(stream.readAllBytes(),StandardCharsets.UTF_8),String.class);}}
    private String data(){return DATA.stream().map(t->owner.queryForObject("SELECT jsonb_agg(to_jsonb(t) ORDER BY to_jsonb(t)::text)::text FROM taxido."+t+" t",String.class)).toList().toString();}
    @FunctionalInterface interface Write {void run(Connection c)throws Exception;}
    private void denied(String state,Write action)throws Exception {
        String before=data();try(var c=runtime()){c.setAutoCommit(false);assertThat(jdbc(c).queryForObject("SELECT current_user",String.class)).isEqualTo("taxido_app");
            try{action.run(c);c.commit();fail("Forbidden runtime operation committed");}catch(SQLException e){assertThat(e.getSQLState()).isEqualTo(state);c.rollback();}}
        assertThat(data()).isEqualTo(before);
    }
    static Stream<Arguments> immutableColumns(){return Stream.of(
            new String[]{"identity_account","id,email_normalized,created_at"},new String[]{"identity_credentials","account_id"},
            new String[]{"identity_session","id,account_id,family_id,token_hash,created_at,expires_at"},
            new String[]{"identity_refresh_family","id,account_id,transport,created_at,expires_at"},
            new String[]{"identity_refresh_credential","id,family_id,token_hash,created_at,expires_at"},
            new String[]{"identity_registration","id,email_normalized,session_hash,created_at,expires_at"},new String[]{"identity_rate_limit","scope,subject_hash"},
            new String[]{"identity_password_reset","id,account_id,purpose,created_at,expires_at"},
            new String[]{"identity_password_reset_notice","id,account_id,created_at"})
            .flatMap(row->Arrays.stream(row[1].split(",")).map(column->Arguments.of(row[0],column)));}
    @ParameterizedTest @MethodSource("immutableColumns")
    void immutableIdentityColumnCannotBeUpdated(String table,String column)throws Exception {denied("42501",c->sql(c,"UPDATE taxido."+table+" SET "+column+"="+column));}
    static Stream<Arguments> mutableColumns(){return Stream.of(
            new String[]{"identity_account","state,email_verified_at"},new String[]{"identity_credentials","password_hash"},
            new String[]{"identity_session","revoked_at"},new String[]{"identity_refresh_family","revoked_at"},new String[]{"identity_refresh_credential","consumed_at,attempt_hash,successor_id"},
            new String[]{"identity_registration","requested_at,next_attempt_at,send_attempts,code_hash,code_expires_at,failed_attempts,grant_hash,grant_expires_at,completed_at"},
            new String[]{"identity_rate_limit","attempts,expires_at,retry_at"},new String[]{"identity_password_reset","token_hash,consumed_at,failed_attempts,send_attempts,next_attempt_at"},
            new String[]{"identity_password_reset_notice","send_attempts,next_attempt_at,delivered_at"})
            .flatMap(row->Arrays.stream(row[1].split(",")).map(column->Arguments.of(row[0],column)));}
    @ParameterizedTest @MethodSource("mutableColumns")
    void onlyRequiredMutableColumnsRemainWritable(String table,String column)throws Exception {String before=data();try(var c=runtime()){c.setAutoCommit(false);sql(c,"UPDATE taxido."+table+" SET "+column+"="+column);c.commit();}assertThat(data()).isEqualTo(before);}
    @ParameterizedTest @ValueSource(strings={"INSERT INTO taxido.application_metadata VALUES ('forbidden','value')","UPDATE taxido.application_metadata SET metadata_value='forbidden'","DELETE FROM taxido.application_metadata"})
    void metadataIsReadOnly(String statement)throws Exception {denied("42501",c->sql(c,statement));}
    @ParameterizedTest @ValueSource(strings={"INSERT","UPDATE","DELETE","AUDIT_INSERT","AUDIT_UPDATE","AUDIT_DELETE","AUDIT_TRUNCATE"})
    void runtimeCannotWriteRolesOrGrantAuditDirectly(String operation)throws Exception {denied("42501",c->{switch(operation){
        case "INSERT"->sql(c,"INSERT INTO taxido.identity_account_role VALUES (?,'ADMIN')",target);
        case "UPDATE"->sql(c,"UPDATE taxido.identity_account_role SET role='ADMIN' WHERE account_id=?",target);
        case "DELETE"->sql(c,"DELETE FROM taxido.identity_account_role WHERE account_id=?",target);
        case "AUDIT_INSERT"->sql(c,"INSERT INTO taxido.identity_role_grant_audit VALUES (?,?,'ADMIN',NULL,'LOCAL_BOOTSTRAP',?)",UUID.randomUUID(),target,ts(CREATED));
        case "AUDIT_UPDATE"->sql(c,"UPDATE taxido.identity_role_grant_audit SET source=source");
        case "AUDIT_DELETE"->sql(c,"DELETE FROM taxido.identity_role_grant_audit");default->sql(c,"TRUNCATE taxido.identity_role_grant_audit");}});}
    @ParameterizedTest @ValueSource(strings={"SET ROLE taxido_migration","SET ROLE taxido_role_writer","SET ROLE taxido_admin_provisioner","GRANT taxido_admin_provisioner TO taxido_app","ALTER FUNCTION taxido.bootstrap_initial_admin(text) SECURITY INVOKER","DROP FUNCTION taxido.grant_customer_role(uuid)","CREATE FUNCTION taxido.f04_bad() RETURNS int LANGUAGE sql AS 'SELECT 1'","CREATE TEMP TABLE identity_account_role(account_id uuid,role text)","SELECT taxido.bootstrap_initial_admin('missing@example.test')"})
    void runtimeCannotEscapeIntoProvisioningOrDefinerOwnership(String statement)throws Exception {denied("42501",c->sql(c,statement));}
    @Test void catalogConfirmsEffectivePrivilegeBoundary()throws Exception {
        try(var c=runtime()) {var j=jdbc(c);
            assertThat(j.queryForObject("SELECT count(*) FROM pg_class WHERE relnamespace='taxido'::regnamespace AND relkind='r' AND (has_table_privilege(current_user,oid,'UPDATE') OR has_table_privilege(current_user,oid,'TRUNCATE') OR has_table_privilege(current_user,oid,'REFERENCES') OR has_table_privilege(current_user,oid,'TRIGGER'))",Integer.class)).isZero();
            assertThat(j.queryForObject("SELECT has_schema_privilege(current_user,'taxido','CREATE') OR has_schema_privilege(current_user,'public','CREATE') OR has_database_privilege(current_user,current_database(),'TEMP')",Boolean.class)).isFalse();
            assertThat(j.queryForList("SELECT proname FROM pg_proc WHERE pronamespace='taxido'::regnamespace AND has_function_privilege(current_user,oid,'EXECUTE') ORDER BY proname",String.class)).containsExactly("abort_assigned_booking","booking_lifecycle_violation","cleanup_payment_intents","expire_booking_places","expire_temporary_places","grant_customer_role","grant_driver_role","grant_registered_driver_role","release_assignment","remove_expired_tracking_points","reserve_sandbox_financial_budget","reserve_staging_sandbox_quote","resume_replacement_search");
            assertThat(j.queryForObject("SELECT count(*) FROM pg_proc p CROSS JOIN LATERAL aclexplode(coalesce(p.proacl,acldefault('f',p.proowner))) a WHERE p.pronamespace='taxido'::regnamespace AND a.grantee=0 AND a.privilege_type='EXECUTE'",Integer.class)).isZero();
            assertThat(j.queryForObject("SELECT count(*) FROM pg_proc WHERE pronamespace='taxido'::regnamespace AND prosecdef AND (pg_get_userbyid(proowner)<>CASE WHEN oid IN ('taxido.invalidate_tracking_source()'::regprocedure,'taxido.clear_tracking_point()'::regprocedure,'taxido.remove_expired_tracking_points(timestamptz)'::regprocedure,'taxido.abort_assigned_booking(uuid,uuid,uuid,timestamptz)'::regprocedure,'taxido.cleanup_payment_intents(uuid,uuid,bytea)'::regprocedure,'taxido.audit_gopay_change()'::regprocedure,'taxido.capture_customer_ride_snapshot()'::regprocedure,'taxido.capture_realtime_change()'::regprocedure,'taxido.capture_realtime_refund_recovery()'::regprocedure,'taxido.capture_realtime_rating()'::regprocedure,'taxido.capture_realtime_offer_dependency()'::regprocedure,'taxido.reserve_sandbox_financial_budget(uuid,text,uuid)'::regprocedure,'taxido.reserve_staging_sandbox_quote(uuid,text,uuid)'::regprocedure,'taxido.clear_terminal_places()'::regprocedure,'taxido.expire_booking_places()'::regprocedure,'taxido.expire_temporary_places()'::regprocedure,'taxido.release_assignment(uuid,uuid,timestamptz)'::regprocedure,'taxido.resume_replacement_search(uuid,timestamptz)'::regprocedure,'taxido.capture_realtime_incident()'::regprocedure) THEN 'taxido_migration' ELSE 'taxido_role_writer' END OR proconfig IS DISTINCT FROM CASE WHEN oid IN ('taxido.invalidate_tracking_source()'::regprocedure,'taxido.clear_tracking_point()'::regprocedure,'taxido.remove_expired_tracking_points(timestamptz)'::regprocedure) THEN ARRAY['search_path=pg_catalog, pg_temp'] WHEN oid IN ('taxido.reserve_sandbox_financial_budget(uuid,text,uuid)'::regprocedure,'taxido.reserve_staging_sandbox_quote(uuid,text,uuid)'::regprocedure,'taxido.clear_terminal_places()'::regprocedure,'taxido.expire_booking_places()'::regprocedure,'taxido.expire_temporary_places()'::regprocedure) THEN ARRAY['search_path=pg_catalog'] ELSE ARRAY['search_path=pg_catalog, taxido, pg_temp'] END)",Integer.class)).isZero();
            assertThat(j.queryForObject("""
                    SELECT has_table_privilege('taxido.pricing_quote_route','INSERT')
                        AND has_table_privilege('taxido.pricing_quote_route','SELECT')
                        AND NOT has_table_privilege('taxido.pricing_quote_route','UPDATE, DELETE')
                        AND has_table_privilege('taxido.booking_route_stop','SELECT')
                    """,Boolean.class)).isTrue();
            assertThat(j.queryForObject("SELECT count(*) FROM pg_roles WHERE rolname IN ('taxido_app','taxido_role_writer','taxido_admin_provisioner') AND (rolsuper OR rolcreatedb OR rolcreaterole OR rolreplication OR rolbypassrls)",Integer.class)).isZero();
            assertThat(j.queryForObject("SELECT has_schema_privilege('taxido_role_writer','taxido','CREATE')",Boolean.class)).isFalse();
            assertThat(j.queryForObject("SELECT has_table_privilege('taxido_role_writer','taxido.identity_credentials','SELECT') OR has_table_privilege('taxido_role_writer','taxido.identity_session','SELECT') OR has_table_privilege('taxido_role_writer','taxido.identity_account','UPDATE') OR has_column_privilege('taxido_role_writer','taxido.identity_account','email_normalized','UPDATE')",Boolean.class)).isFalse();
            assertThat(j.queryForObject("SELECT has_column_privilege('taxido_role_writer','taxido.identity_account','state','UPDATE') AND has_table_privilege('taxido_role_writer','taxido.identity_account_role','INSERT') AND has_table_privilege('taxido_role_writer','taxido.identity_role_grant_audit','INSERT')",Boolean.class)).isTrue();
        }
        assertThat(legacyAfter).isEqualTo(legacyBefore);assertThat(flyway.info().current().getVersion().toString()).isEqualTo(MigrationCatalog.latest());assertThat(flyway.migrate().migrationsExecuted).isZero();assertThat(flyway.validateWithResult().validationSuccessful).isTrue();
    }
    @Test void customerRoleFunctionCannotBeRedirectedToAdminBySessionVariables()throws Exception {
        UUID pending=account(null,"ACTIVE");try(var c=runtime()){c.setAutoCommit(false);sql(c,"SET LOCAL search_path=pg_temp,public");sql(c,"SET LOCAL taxido.requested_role='ADMIN'");sql(c,"SELECT taxido.grant_customer_role(?)",pending);c.commit();}
        assertThat(owner.queryForList("SELECT role FROM taxido.identity_account_role WHERE account_id=?",String.class,pending)).containsExactly("CUSTOMER");
    }
    @Test void driverGrantIsAuditedAtomicAndIdempotent()throws Exception {
        try(var c=runtime()){c.setAutoCommit(false);sql(c,"SELECT taxido.grant_driver_role(?,?,?)",target,admin,ts(CREATED.plusSeconds(1)));sql(c,"SELECT taxido.grant_driver_role(?,?,?)",target,admin,ts(CREATED.plusSeconds(2)));c.commit();}
        assertThat(owner.queryForObject("SELECT count(*) FROM taxido.identity_role_grant_audit WHERE target_account_id=? AND role='DRIVER' AND actor_account_id=? AND source='ADMIN_ONBOARDING'",Integer.class,target,admin)).isEqualTo(1);
    }
    @Test void driverGrantRejectsNonAdminActor()throws Exception {denied("42501",c->sql(c,"SELECT taxido.grant_driver_role(?,?,?)",target,target,ts(CREATED.plusSeconds(1))));}
    @Test void driverGrantAuditFailureRollsBackRole()throws Exception {
        owner.execute("REVOKE INSERT ON taxido.identity_role_grant_audit FROM taxido_role_writer");
        try{denied("42501",c->sql(c,"SELECT taxido.grant_driver_role(?,?,?)",target,admin,ts(CREATED.plusSeconds(1))));}
        finally{owner.execute("GRANT INSERT ON taxido.identity_role_grant_audit TO taxido_role_writer");}
    }
    @Test void driverGrantRevalidatesAdminRoleAfterWaitingForTargetAccount()throws Exception {
        try(var blocker=DriverManager.getConnection(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION);var pool=java.util.concurrent.Executors.newSingleThreadExecutor()){
            blocker.setAutoCommit(false);sql(blocker,"SELECT id FROM taxido.identity_account WHERE id=? FOR UPDATE",target);
            int pid=jdbc(blocker).queryForObject("SELECT pg_backend_pid()",Integer.class);
            var pending=pool.submit(()->{try(var c=runtime()){c.setAutoCommit(false);try{sql(c,"SELECT taxido.grant_driver_role(?,?,?)",target,admin,ts(CREATED.plusSeconds(1)));c.commit();return "unexpected grant";}catch(SQLException e){c.rollback();return e.getSQLState();}}});
            try{
                boolean blocked=false;long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(8);
                while(System.nanoTime()<deadline){blocked=Boolean.TRUE.equals(owner.queryForObject("SELECT EXISTS (SELECT 1 FROM pg_stat_activity WHERE datname=current_database() AND ?=ANY(pg_blocking_pids(pid)))",Boolean.class,pid));if(blocked)break;java.util.concurrent.locks.LockSupport.parkNanos(java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(10));}
                assertThat(blocked).isTrue();owner.update("DELETE FROM taxido.identity_account_role WHERE account_id=? AND role='ADMIN'",admin);
            }finally{blocker.commit();}
            assertThat(pending.get(10,java.util.concurrent.TimeUnit.SECONDS)).isEqualTo("42501");
        }
        assertThat(owner.queryForObject("SELECT count(*) FROM taxido.identity_role_grant_audit",Integer.class)).isZero();
        assertThat(owner.queryForList("SELECT role FROM taxido.identity_account_role WHERE account_id=?",String.class,target)).containsExactly("CUSTOMER");
    }
    @Test void resetReplacementCreatesNewImmutableIdentityAndStillConsumesRevokes()throws Exception {
        UUID old=owner.queryForObject("SELECT id FROM taxido.identity_password_reset",UUID.class);
        try(var c=runtime()){c.setAutoCommit(false);var j=jdbc(c);var resets=new PasswordResetRepository(j);var refresh=new RefreshSessionRepository(j);Instant now=CREATED.plusSeconds(1800);
            assertThat(resets.createIfAvailable(target,hash(8),now,now.plusSeconds(900))).isTrue();var delivery=resets.claimReset(hash(9),now).orElseThrow();resets.resetDelivered(delivery.id(),hash(9));
            resets.changePasswordAndConsume(target,"{pbkdf2@SpringSecurity_v5_8}SQL_REPLACEMENT_FIXTURE",now.plusSeconds(1));refresh.revokeAll(target,now.plusSeconds(1));c.commit();}
        assertThat(owner.queryForObject("SELECT id FROM taxido.identity_password_reset",UUID.class)).isNotEqualTo(old);assertThat(owner.queryForObject("SELECT revoked_at IS NOT NULL FROM taxido.identity_session",Boolean.class)).isTrue();
    }
    @Test void registrationFromCodeToAccountRemainsWritable()throws Exception {
        UUID created=UUID.randomUUID();try(var c=runtime()){c.setAutoCommit(false);var j=jdbc(c);var registrations=new eu.taxido.backend.identity.repository.RegistrationRepository(j);
            var delivery=registrations.claim(CREATED).orElseThrow();registrations.issueCode(delivery.id(),hash(8),CREATED.plusSeconds(600));registrations.delivered(delivery.id(),CREATED);
            registrations.recordFailure(delivery.id());registrations.requestCode(delivery.id(),CREATED.plusSeconds(60));registrations.grant(delivery.id(),hash(9),CREATED.plusSeconds(900));
            registrations.complete(delivery.id(),CREATED.plusSeconds(2));assertThat(new IdentityRepository(j).insertAccount(created,delivery.email(),"{pbkdf2@SpringSecurity_v5_8}SQL_ONLY_FIXTURE",CREATED.plusSeconds(2))).isTrue();c.commit();}
        assertThat(owner.queryForObject("SELECT state='ACTIVE' AND email_verified_at IS NOT NULL FROM taxido.identity_account WHERE id=?",Boolean.class,created)).isTrue();
        assertThat(owner.queryForList("SELECT role FROM taxido.identity_account_role WHERE account_id=?",String.class,created)).containsExactly("CUSTOMER");
    }
    @Test void realTechnicalCleanupAndRateLimitUpsertRetainRequiredPrivileges()throws Exception {
        try(var c=runtime()){c.setAutoCommit(false);var j=jdbc(c);var ids=new IdentityRepository(j);
            var attempts=new eu.taxido.backend.identity.repository.AttemptRepository(j);
            assertThat(attempts.count("LOGIN_IP",hash(5),CREATED.plusSeconds(1),CREATED.plusSeconds(901)).attempts()).isEqualTo(2);
            attempts.delay("LOGIN_IP",hash(5),CREATED.plusSeconds(60),CREATED.plusSeconds(901));attempts.rememberDevice(target,hash(9),CREATED,CREATED.plusSeconds(900));
            attempts.rememberDevice(target,hash(9),CREATED,CREATED.plusSeconds(1800));assertThat(attempts.knownDevice(target,hash(9),CREATED.plusSeconds(1000))).isTrue();
            ids.cleanup(CREATED.plusSeconds(40L*86400));new eu.taxido.backend.identity.repository.RegistrationRepository(j).cleanup(CREATED.plusSeconds(40L*86400));new PasswordResetRepository(j).cleanup(CREATED.plusSeconds(40L*86400));c.commit();}
        for(String t:List.of("identity_session","identity_refresh_family","identity_refresh_credential","identity_registration","identity_rate_limit","identity_known_device","identity_password_reset","identity_password_reset_notice"))assertThat(owner.queryForObject("SELECT count(*) FROM taxido."+t,Integer.class)).isZero();
        assertThat(owner.queryForObject("SELECT count(*) FROM taxido.identity_account",Integer.class)).isEqualTo(2);
    }
    private Map<String,String> provisioningEnvironment(int port){return Map.of("TAXIDO_LOCAL_ADMIN_BOOTSTRAP","confirm-local-initial-admin","TAXIDO_LOCAL_ADMIN_EMAIL",target+"@example.test","TAXIDO_DB_NAME",POSTGRES.getDatabaseName(),"TAXIDO_DB_PORT",Integer.toString(port),"TAXIDO_ADMIN_PROVISIONING_USERNAME","taxido_test_provisioner","TAXIDO_ADMIN_PROVISIONING_PASSWORD",PROVISION);}
    @Test void isolatedLocalBootstrapGrantsOnlyFirstAdminWithAudit()throws Exception {
        owner.execute("DELETE FROM taxido.identity_account_role WHERE role='ADMIN'");
        try (var loopback = new LoopbackTestDatabase(POSTGRES.getHost(), POSTGRES.getMappedPort(5432))) {
            assertThat(LocalAdminBootstrap.bootstrap(provisioningEnvironment(loopback.port()))).isEqualTo(target);
            assertThat(owner.queryForObject("SELECT count(*) FROM taxido.identity_role_grant_audit WHERE role='ADMIN' AND source='LOCAL_BOOTSTRAP' AND actor_account_id IS NULL",Integer.class)).isEqualTo(1);
            assertThatThrownBy(()->LocalAdminBootstrap.bootstrap(provisioningEnvironment(loopback.port()))).isInstanceOf(IllegalStateException.class);
        }
        try(var c=DriverManager.getConnection(POSTGRES.getJdbcUrl(),"taxido_test_provisioner",PROVISION)){
            assertThatThrownBy(()->sql(c,"INSERT INTO taxido.identity_account_role VALUES (?,'ADMIN')",admin)).isInstanceOf(SQLException.class).extracting(e->((SQLException)e).getSQLState()).isEqualTo("42501");
            assertThatThrownBy(()->sql(c,"SET ROLE taxido_role_writer")).isInstanceOf(SQLException.class).extracting(e->((SQLException)e).getSQLState()).isEqualTo("42501");
            assertThatThrownBy(()->sql(c,"SET ROLE taxido_migration")).isInstanceOf(SQLException.class).extracting(e->((SQLException)e).getSQLState()).isEqualTo("42501");
            assertThat(jdbc(c).queryForObject("SELECT has_table_privilege(current_user,'taxido.identity_credentials','SELECT') OR has_table_privilege(current_user,'taxido.identity_account_role','INSERT')",Boolean.class)).isFalse();
            assertThat(jdbc(c).queryForObject("SELECT has_function_privilege(current_user,'taxido.grant_driver_role(uuid,uuid,timestamp with time zone)','EXECUTE')",Boolean.class)).isFalse();
        }
    }
    @Test void provisioningFunctionRefusesNonLocalDatabaseWithoutRelyingOnJavaValidation()throws Exception {
        String name="f04_nonlocal_"+UUID.randomUUID().toString().replace("-","");
        String url="jdbc:postgresql://"+POSTGRES.getHost()+":"+POSTGRES.getMappedPort(5432)+"/"+name;
        try(var bootstrap=DriverManager.getConnection(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword())){
            sql(bootstrap,"CREATE DATABASE "+name+" OWNER taxido_migration");
            PostgisTestContainer.provision(POSTGRES,name);
            try{
                sql(bootstrap,"REVOKE ALL ON DATABASE "+name+" FROM PUBLIC");sql(bootstrap,"GRANT CONNECT ON DATABASE "+name+" TO taxido_app,taxido_migration,taxido_admin_provisioner");
                try(var c=DriverManager.getConnection(url,"taxido_migration",MIGRATION)){sql(c,"CREATE SCHEMA taxido AUTHORIZATION taxido_migration");sql(c,"GRANT USAGE ON SCHEMA taxido TO taxido_app");}
                Flyway.configure().dataSource(url,"taxido_migration",MIGRATION).defaultSchema("taxido").createSchemas(false).load().migrate();
                try(var c=DriverManager.getConnection(url,"taxido_test_provisioner",PROVISION)){
                    assertThatThrownBy(()->sql(c,"SELECT taxido.bootstrap_initial_admin('missing@example.test')")).isInstanceOf(SQLException.class).extracting(e->((SQLException)e).getSQLState()).isEqualTo("55000");
                }
            }finally{sql(bootstrap,"DROP DATABASE "+name);}
        }
    }
}
