package eu.taxido.backend;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import eu.taxido.backend.identity.infrastructure.TokenSecrets;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.dao.DataAccessException;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import static org.assertj.core.api.Assertions.*;

@Testcontainers
class GoPayFoundationIntegrationTest {
    private static final String APP=UUID.randomUUID().toString(),MIGRATION=UUID.randomUUID().toString();
    @Container static final PostgreSQLContainer POSTGRES=new PostgisTestContainer()
            .withDatabaseName("taxido_gopay_foundation").withUsername("test_bootstrap").withPassword(UUID.randomUUID().toString())
            .withEnv("TAXIDO_DB_APP_PASSWORD",APP).withEnv("TAXIDO_DB_MIGRATION_PASSWORD",MIGRATION)
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/00-bootstrap.sh").toAbsolutePath()),"/docker-entrypoint-initdb.d/00-bootstrap.sh")
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/bootstrap.sql").toAbsolutePath()),"/opt/taxido/bootstrap.sql");
    static JdbcTemplate owner,runtime;static TransactionTemplate transactions;static Flyway flyway;
    static final UUID CUSTOMER=UUID.randomUUID(),ADMIN=UUID.randomUUID(),PROFILE=UUID.randomUUID(),TARIFF=UUID.randomUUID(),HISTORY=UUID.randomUUID();
    static final Instant CREATED=Instant.now().minusSeconds(14*86400).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);static String historical;
    private static final UUID SECOND_ADMIN=UUID.randomUUID();
    private static final String RETENTION="/api/v1/admin/payment-intents/cleanup";
    private static final HistoricalEarningsFixture EARNINGS=new HistoricalEarningsFixture();
    private static UUID expiredDemo,rejectedDemo,recentDemo,uncertainDemo,claimedDemo,authorizedDemo;
    private static UUID cashQuoteDemo,approvedDemo,reconcileDemo,expiredGoPay,goPayOperation,sandboxBudget;
    private static UUID isolationDemo,missingCreate,revisionGap;
    private static final List<UUID> damagedIntents=new ArrayList<>();
    private static Session adminSession,secondAdminSession,expiredSession,customerSession;

    private record Session(UUID account,UUID id,String token) { }
    static Flyway migration(String target) {
        var config=Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION).defaultSchema("taxido").createSchemas(false).cleanDisabled(true);
        if(target!=null)config.target(target);return config.load();
    }
    @BeforeAll static void prepare() {
        migration("35").migrate();
        owner=new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION));
        runtime=new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(),"taxido_app",APP));
        transactions=new TransactionTemplate(new DataSourceTransactionManager(runtime.getDataSource()));
        for(UUID account:new UUID[]{CUSTOMER,ADMIN,SECOND_ADMIN}) {
            owner.update("INSERT INTO taxido.identity_account VALUES (?,?,'ACTIVE',?,?)",account,account+"@example.test",time(CREATED),time(CREATED));
            owner.update("INSERT INTO taxido.identity_credentials VALUES (?,'{pbkdf2@SpringSecurity_v5_8}SQL_FIXTURE_NOT_AUTHENTICATABLE')",account);
            owner.update("INSERT INTO taxido.identity_account_role VALUES (?,?)",account,account.equals(CUSTOMER)?"CUSTOMER":"ADMIN");
        }
        owner.update("INSERT INTO taxido.customer_profile(id,account_id,first_name,last_name,phone_number,created_at,updated_at) VALUES (?,?,'GoPay','Fixture','+421900000000',?,?)",PROFILE,CUSTOMER,time(CREATED),time(CREATED));
        owner.update("INSERT INTO taxido.pricing_tariff_version(id,version_number,service_type,vehicle_category,currency,algorithm,entry_fee_net,fixed_fee_net,per_minute_net,per_km_net,outside_per_km_net,minimum_net,vat_percent,valid_from,valid_until,status,created_by,created_at,activated_by,activated_at) VALUES (?,1,'TAXI','ECONOMY','EUR','LEGACY_KM_MIN_V1',0,0,0,1,2,0,23,?,?,'ACTIVE',?,?,?,?)",TARIFF,time(CREATED),time(CREATED.plusSeconds(86400)),ADMIN,time(CREATED),ADMIN,time(CREATED));
        UUID quote=quote();
        var tx=new TransactionTemplate(new DataSourceTransactionManager(owner.getDataSource()));
        tx.executeWithoutResult(s->{insertCash(owner,HISTORY,quote);owner.update("INSERT INTO taxido.booking_transition_audit(id,booking_id,operation,previous_state,new_state,actor_account_id,occurred_at) VALUES (?,?,'CREATE',NULL,'SEARCHING',?,?)",UUID.randomUUID(),HISTORY,CUSTOMER,time(CREATED));});
        historical=owner.queryForObject("SELECT to_jsonb(b)::text FROM taxido.booking b WHERE id=?",String.class,HISTORY);
        EARNINGS.seed(owner);
        tx.executeWithoutResult(s->{
            expiredDemo=legacy(quote(CREATED.minusSeconds(3600)),"EXPIRED");
            rejectedDemo=legacy(quote(),"RECONCILED_REJECTED");
            recentDemo=legacy(quote(Instant.now().minusSeconds(6*86400)),"EXPIRED");
            uncertainDemo=legacy(quote(),"UNCERTAIN_EXPIRED");
            claimedDemo=legacy(quote(),"CLAIMED");
            authorizedDemo=legacy(quote(),"AUTHORIZED_EXPIRED");
            cashQuoteDemo=legacy(quote,"EXPIRED");
            approvedDemo=legacy(quote(),"EXPIRED");
            reconcileDemo=legacy(quote(),"EXPIRED");
            isolationDemo=legacy(quote(CREATED.minusSeconds(7200)),"EXPIRED");
            missingCreate=legacy(quote(),"EXPIRED");
            revisionGap=legacy(quote(),"REJECTED");
            damagedIntents.addAll(List.of(missingCreate,revisionGap,
                    legacy(quote(),"EARLY_EXPIRE"),legacy(quote(),"RESULT_WITHOUT_START"),legacy(quote(),"WRONG_RESULT_KEY")));
        });
        // Simulate imported damage in the isolated V35 fixture and re-enable the historical guard before upgrading.
        tx.executeWithoutResult(s->{
            owner.execute("ALTER TABLE taxido.payment_intent_event DISABLE TRIGGER payment_intent_event_guard");
            owner.update("DELETE FROM taxido.payment_intent_event WHERE (intent_id=? AND revision=0) OR (intent_id=? AND revision=1)",
                    missingCreate,revisionGap);
            owner.execute("ALTER TABLE taxido.payment_intent_event ENABLE TRIGGER payment_intent_event_guard");
        });

        assertThat(migration("51").migrate().migrationsExecuted).isEqualTo(16);
        seedRetentionDependencies();
        var oldHistory=historyThroughV51();
        var oldFunctionAcl=retentionFunctionAcl();
        var oldIntents=intentHistory();
        flyway=migration(null);
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(10);
        flyway.validate();
        assertThat(flyway.info().current().getVersion().toString()).isEqualTo("61");
        assertThat(flyway.migrate().migrationsExecuted).isZero();
        assertThat(historyThroughV51()).isEqualTo(oldHistory);
        assertThat(retentionFunctionAcl()).isEqualTo(oldFunctionAcl);
        assertThat(intentHistory()).isEqualTo(oldIntents);
        assertThat(policyEnabled()).isFalse();
        assertThat(EARNINGS.fingerprint(owner)).isEqualTo(EARNINGS.beforeUpgrade);
    }
    static Timestamp time(Instant instant) {return Timestamp.from(instant);}
    static UUID quote() {return quote(CREATED);}
    static UUID quote(Instant created) {
        UUID id=UUID.randomUUID();
        created=created.truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        Instant expires=created.plusSeconds(90);
        String snapshot="{\"quoteId\":\""+id+"\",\"ownerAccountId\":\""+CUSTOMER+"\",\"tariff\":{\"id\":\""+TARIFF+"\",\"vehicleCategory\":\"ECONOMY\",\"serviceType\":\"TAXI\"},\"currency\":\"EUR\",\"createdAt\":\""+created+"\",\"expiresAt\":\""+expires+"\",\"breakdown\":{\"netTotal\":6,\"vatTotal\":1.38,\"grossTotal\":7.38}}";
        owner.update("INSERT INTO taxido.pricing_quote(id,owner_account_id,tariff_version_id,created_at,expires_at,currency,net_total,vat_total,gross_total,snapshot) VALUES (?,?,?,?,?,'EUR',6,1.38,7.38,?::jsonb)",id,CUSTOMER,TARIFF,time(created),time(expires),snapshot);return id;
    }
    static void insertCash(JdbcTemplate db,UUID booking,UUID quote) {
        db.update("INSERT INTO taxido.booking(id,customer_id,owner_account_id,quote_id,status,payment_method,created_at,contact_name,contact_phone,tariff_version_id,vehicle_category,currency,net_total,vat_total,gross_total,quote_snapshot,search_deadline) SELECT ?,?,?,id,'SEARCHING','CASH',created_at,'GoPay Fixture','+421900000000',tariff_version_id,'ECONOMY',currency,net_total,vat_total,gross_total,snapshot,created_at+interval '10 minutes' FROM taxido.pricing_quote WHERE id=?",booking,PROFILE,CUSTOMER,quote);
    }
    static byte[] randomKey() {byte[] key=new byte[32];new java.security.SecureRandom().nextBytes(key);return key;}
    static UUID intent() {
        UUID id=UUID.randomUUID(),quote=quote();
        transactions.executeWithoutResult(s->{
            runtime.update("INSERT INTO taxido.payment_intent(id,owner_account_id,quote_id,tariff_version_id,mode,amount,currency,status,created_at,expires_at,key_hash,adapter_reference) VALUES (?,?,?,?,'GOPAY',7.38,'EUR','PENDING_AUTHORIZATION',?,?,?,?)",id,CUSTOMER,quote,TARIFF,time(CREATED),time(CREATED.plusSeconds(90)),randomKey(),UUID.randomUUID());
            runtime.update("INSERT INTO taxido.payment_intent_event(id,intent_id,revision,operation,status,actor_account_id,occurred_at,key_hash,adapter_reference) SELECT ?,id,0,'CREATE',status,owner_account_id,created_at,key_hash,adapter_reference FROM taxido.payment_intent WHERE id=?",UUID.randomUUID(),id);
            runtime.update("INSERT INTO taxido.gopay_payment(intent_id,environment,merchant_goid,order_reference,owner_account_id,quote_id,tariff_version_id,amount_cents,currency,quote_expires_at) SELECT id,'SANDBOX',1234567890,id,owner_account_id,quote_id,tariff_version_id,amount_cents,currency,expires_at FROM taxido.payment_intent WHERE id=?",id);
        });return id;
    }
    static UUID operation(UUID intent,String kind) {
        UUID op=UUID.randomUUID();runtime.update("INSERT INTO taxido.gopay_operation(id,intent_id,kind,amount_cents,key_hash) VALUES (?,?,?,? ,?)",op,intent,kind,kind.equals("STATUS")?0:738,new byte[32]);return op;
    }

    private static UUID legacy(UUID quote,String scenario) {
        UUID id=UUID.randomUUID();
        owner.update("""
                INSERT INTO taxido.payment_intent(id,owner_account_id,quote_id,tariff_version_id,mode,amount,currency,
                    status,created_at,expires_at,key_hash,adapter_reference)
                SELECT ?,owner_account_id,id,tariff_version_id,'DEMO',gross_total,currency,
                    'PENDING_AUTHORIZATION',created_at,expires_at,?,? FROM taxido.pricing_quote WHERE id=?
                """,id,randomKey(),UUID.randomUUID(),quote);
        intentEvent(owner,id,"CREATE",null);
        if(!List.of("EXPIRED","EARLY_EXPIRE").contains(scenario)) {
            if(scenario.equals("CLAIMED")) {
                owner.update("UPDATE taxido.payment_intent SET status='UNKNOWN',revision=1,claim_id=?,claim_until=now()+interval '1 hour' WHERE id=?",
                        UUID.randomUUID(),id);
            } else {
                owner.update("UPDATE taxido.payment_intent SET status='UNKNOWN',revision=1 WHERE id=?",id);
            }
            intentEvent(owner,id,"AUTHORIZE_STARTED",null);
        }
        if(scenario.equals("CLAIMED")) {
            owner.update("UPDATE taxido.payment_intent SET revision=2 WHERE id=?",id);
            intentEvent(owner,id,"RECONCILE_STARTED",null);
        } else if(scenario.equals("REJECTED")) {
            owner.update("UPDATE taxido.payment_intent SET status='REJECTED',revision=2 WHERE id=?",id);
            intentEvent(owner,id,"AUTHORIZE_RESULT","REJECTED");
        } else if(List.of("RECONCILED_REJECTED","RESULT_WITHOUT_START","WRONG_RESULT_KEY").contains(scenario)) {
            byte[] reconcileKey=randomKey();
            int revision=2;
            if(!scenario.equals("RESULT_WITHOUT_START")) {
                owner.update("UPDATE taxido.payment_intent SET revision=2 WHERE id=?",id);
                intentEvent(owner,id,"AUTHORIZE_RESULT","UNKNOWN");
                owner.update("UPDATE taxido.payment_intent SET revision=3 WHERE id=?",id);
                intentEvent(owner,id,"RECONCILE_STARTED",null,reconcileKey,false);
                revision=4;
            }
            owner.update("UPDATE taxido.payment_intent SET status='REJECTED',revision=? WHERE id=?",revision,id);
            intentEvent(owner,id,"RECONCILE_RESULT","REJECTED",scenario.equals("WRONG_RESULT_KEY")?randomKey():reconcileKey,false);
        } else {
            owner.update("""
                    UPDATE taxido.payment_intent SET status='EXPIRED',revision=revision+1,
                      authorized_at=CASE WHEN ? THEN expires_at END WHERE id=?
                    """,scenario.equals("AUTHORIZED_EXPIRED"),id);
            if(scenario.equals("AUTHORIZED_EXPIRED")) intentEvent(owner,id,"AUTHORIZE_RESULT","SUCCESS");
            else intentEvent(owner,id,"EXPIRE",null,null,scenario.equals("EARLY_EXPIRE"));
        }
        return id;
    }

    private static void intentEvent(JdbcTemplate db,UUID intent,String operation,String outcome) {
        intentEvent(db,intent,operation,outcome,operation.equals("RECONCILE_STARTED")?randomKey():null,false);
    }

    private static void intentEvent(JdbcTemplate db,UUID intent,String operation,String outcome,byte[] key,boolean early) {
        db.update("""
                INSERT INTO taxido.payment_intent_event(id,intent_id,revision,operation,status,outcome,actor_account_id,
                    occurred_at,key_hash,adapter_reference)
                SELECT ?,id,revision,?,status,?,owner_account_id,
                    CASE WHEN ? OR status='PENDING_AUTHORIZATION' OR status='UNKNOWN' THEN created_at ELSE expires_at END,
                    coalesce(?::bytea,key_hash),adapter_reference FROM taxido.payment_intent WHERE id=?
                """,
                UUID.randomUUID(),operation,outcome,early,key,intent);
    }

    private static Session session(UUID account,boolean expired) {
        var tokens=new TokenSecrets();UUID id=UUID.randomUUID();String token=tokens.generate();
        Instant expiry=Instant.now().plusSeconds(expired?-60:3600);
        owner.update("INSERT INTO taxido.identity_session(id,account_id,token_hash,created_at,expires_at) VALUES (?,?,?,?,?)",
                id,account,tokens.hash(token),time(expiry.minusSeconds(7200)),time(expiry));
        return new Session(account,id,token);
    }

    private static void seedRetentionDependencies() {
        adminSession=session(ADMIN,false);secondAdminSession=session(SECOND_ADMIN,false);
        expiredSession=session(ADMIN,true);customerSession=session(CUSTOMER,false);
        expiredGoPay=intent();
        transactions.executeWithoutResult(tx->{
            runtime.update("UPDATE taxido.payment_intent SET status='EXPIRED',revision=1 WHERE id=?",expiredGoPay);
            intentEvent(runtime,expiredGoPay,"EXPIRE",null);
        });
        reproduceV51MixedBatch();
        sandboxBudget=UUID.randomUUID();
        owner.update("""
                INSERT INTO taxido.sandbox_financial_budget(id,merchant_goid,approval_reference,accounts,opens_at,closes_at,
                    max_intent_cents,max_intents_per_account,max_intents,max_total_cents)
                VALUES (?,1234567890,'RETENTION_FIXTURE_ONLY',ARRAY[?]::uuid[],now()-interval '1 hour',now()+interval '1 hour',1000,3,3,3000)
                """,sandboxBudget,CUSTOMER);
        goPayOperation=UUID.randomUUID();
        runtime.update("""
                INSERT INTO taxido.gopay_operation(id,intent_id,kind,amount_cents,requested_by,key_hash,approval_reference)
                VALUES (?,?,'CREATE',738,?,?,'RETENTION_FIXTURE_ONLY')
                """,goPayOperation,expiredGoPay,CUSTOMER,randomKey());
        assertThat(runtime.queryForObject("SELECT taxido.reserve_sandbox_financial_budget(?,'RETENTION_FIXTURE_ONLY',?)",
                Boolean.class,sandboxBudget,expiredGoPay)).isTrue();
        owner.update("""
                INSERT INTO taxido.sandbox_quote_approval(quote_id,budget_id,owner_account_id,amount_cents,approval_reference,expires_at,allow_capture,intent_id)
                SELECT quote_id,?,owner_account_id,738,'RETENTION_GOPAY_QUOTE',expires_at,false,id FROM taxido.payment_intent WHERE id=?
                """,sandboxBudget,expiredGoPay);
        owner.update("""
                INSERT INTO taxido.sandbox_quote_approval(quote_id,budget_id,owner_account_id,amount_cents,approval_reference,expires_at,allow_capture)
                SELECT quote_id,?,owner_account_id,738,'RETENTION_LEGACY_QUOTE',expires_at,false FROM taxido.payment_intent WHERE id=?
                """,sandboxBudget,approvedDemo);
        for(UUID intent:List.of(expiredGoPay,reconcileDemo)) runtime.update(
                "INSERT INTO taxido.gopay_reconcile_request(owner_account_id,intent_id,key_hash) VALUES (?,?,?)",CUSTOMER,intent,randomKey());
    }

    private static void enablePolicy(int batchSize) {
        owner.update("""
                UPDATE taxido.payment_intent_retention_policy
                SET enabled=true, retain_days=7, batch_size=?, approval_reference='RETENTION_FIXTURE_ONLY' WHERE id=1
                """,batchSize);
    }

    private static void disablePolicy() {
        owner.update("UPDATE taxido.payment_intent_retention_policy SET enabled=false,approval_reference=NULL,batch_size=50 WHERE id=1");
    }

    private static boolean policyEnabled() {
        return runtime.queryForObject("SELECT enabled FROM taxido.payment_intent_retention_policy WHERE id=1",Boolean.class);
    }

    private static int eventCount(UUID intent) {
        return runtime.queryForObject("SELECT count(*) FROM taxido.payment_intent_event WHERE intent_id=?",Integer.class,intent);
    }

    private static boolean intentExists(UUID intent) {
        return runtime.queryForObject("SELECT EXISTS(SELECT 1 FROM taxido.payment_intent WHERE id=?)",Boolean.class,intent);
    }

    private static int auditCount() {
        return runtime.queryForObject("SELECT count(*) FROM taxido.payment_intent_cleanup_audit",Integer.class);
    }

    private static List<java.util.Map<String,Object>> historyThroughV51() {
        return owner.queryForList("SELECT * FROM taxido.flyway_schema_history WHERE version::int<=51 ORDER BY installed_rank");
    }

    private static List<java.util.Map<String,Object>> retentionFunctionAcl() {
        return owner.queryForList("""
                SELECT oid,proowner,proacl::text,prosecdef,proconfig::text
                FROM pg_proc WHERE oid IN ('taxido.cleanup_payment_intents(uuid,uuid,bytea)'::regprocedure,
                    'taxido.reserve_staging_sandbox_quote(uuid,text,uuid)'::regprocedure) ORDER BY oid
                """);
    }

    private static List<String> eventHistory(UUID intent) {
        return runtime.queryForList("SELECT to_jsonb(e)::text FROM taxido.payment_intent_event e WHERE intent_id=? ORDER BY revision",String.class,intent);
    }

    private static int cleanupAsRuntime(Connection connection) throws SQLException {
        try(var cleanup=connection.prepareStatement("SELECT removed FROM taxido.cleanup_payment_intents(?,?,?)")) {
            cleanup.setObject(1,adminSession.account());
            cleanup.setObject(2,adminSession.id());
            cleanup.setBytes(3,randomKey());
            try(var result=cleanup.executeQuery()) {
                assertThat(result.next()).isTrue();
                return result.getInt(1);
            }
        }
    }

    private static void protectApprovalAcrossSnapshots() throws SQLException {
        try(var stale=runtime.getDataSource().getConnection();var current=runtime.getDataSource().getConnection()) {
            stale.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            current.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
            stale.setAutoCommit(false);
            current.setAutoCommit(false);
            for(var connection:List.of(stale,current)) {
                try(var snapshot=connection.createStatement()) {
                    snapshot.executeQuery("SELECT count(*) FROM taxido.sandbox_quote_approval").close();
                }
            }
            owner.update("""
                    INSERT INTO taxido.sandbox_quote_approval(quote_id,budget_id,owner_account_id,amount_cents,approval_reference,expires_at,allow_capture)
                    SELECT quote_id,?,owner_account_id,738,'RETENTION_ISOLATION_QUOTE',expires_at,false FROM taxido.payment_intent WHERE id=?
                    """,sandboxBudget,isolationDemo);
            assertThatThrownBy(()->cleanupAsRuntime(stale)).isInstanceOfSatisfying(SQLException.class,
                    failure->assertThat(failure.getSQLState()).isEqualTo("0A000"));
            stale.rollback();
            stale.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
            assertThatThrownBy(()->cleanupAsRuntime(stale)).isInstanceOfSatisfying(SQLException.class,
                    failure->assertThat(failure.getSQLState()).isEqualTo("0A000"));
            stale.rollback();
            assertThat(auditCount()).isZero();
            // Observe the actual candidate, then roll back this probe so HTTP can exercise the same data.
            assertThat(cleanupAsRuntime(current)).isOne();
            try(var statement=current.createStatement();var result=statement.executeQuery(
                    "SELECT intent_ids[1] FROM taxido.payment_intent_cleanup_audit")) {
                assertThat(result.next()).isTrue();
                assertThat(result.getObject(1,UUID.class)).isEqualTo(expiredDemo);
            }
            current.rollback();
            assertThat(auditCount()).isZero();
        }
    }

    private static String intentHistory() {
        return runtime.queryForObject("""
                SELECT jsonb_build_array(
                      (SELECT jsonb_agg(to_jsonb(i) ORDER BY i.id) FROM taxido.payment_intent i),
                      (SELECT jsonb_agg(to_jsonb(e) ORDER BY e.id) FROM taxido.payment_intent_event e),
                      (SELECT to_jsonb(p) FROM taxido.payment_intent_retention_policy p))::text
                """,String.class);
    }

    private static void reproduceV51MixedBatch() {
        assertThat(policyEnabled()).isFalse();
        var earlier=eventCount(expiredDemo);var provider=eventCount(expiredGoPay);
        enablePolicy(50);
        try {
            assertThatThrownBy(()->runtime.queryForMap("SELECT * FROM taxido.cleanup_payment_intents(?,?,?)",
                    ADMIN,adminSession.id(),randomKey()))
                    .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class)
                    .hasRootCauseInstanceOf(java.sql.SQLException.class)
                    .satisfies(e->assertThat(((java.sql.SQLException)e.getCause()).getSQLState()).isEqualTo("23503"))
                    .hasStackTraceContaining("gopay_payment_intent_id_fkey");
            assertThat(intentExists(expiredDemo)).isTrue();
            assertThat(intentExists(expiredGoPay)).isTrue();
            assertThat(eventCount(expiredDemo)).isEqualTo(earlier).isPositive();
            assertThat(eventCount(expiredGoPay)).isEqualTo(provider).isPositive();
            assertThat(auditCount()).isZero();
        } finally {disablePolicy();}
    }

    @Test void upgradedRuntimeCleansOnlyProvenLegacyFailuresThroughTheAdminEndpoint() throws Exception {
        try(var app=new SpringApplicationBuilder(TaxidoApplication.class).profiles("test").run(
                "--spring.datasource.url="+POSTGRES.getJdbcUrl(),"--spring.datasource.password="+APP,
                "--server.address=127.0.0.1","--server.port=0","--taxido.google.usage.paid-calls-enabled=false",
                "--taxido.payments.gopay.enabled=false","--taxido.payments.gopay.worker-enabled=false",
                "--taxido.payments.gopay.checkout-enabled=false","--taxido.pricing.routing.provider=DISABLED")) {
            int port=((WebServerApplicationContext)app).getWebServer().getPort();
            String key=UUID.randomUUID().toString();
            assertThat(cleanup(port,adminSession,key).statusCode()).isEqualTo(409);
            assertThat(auditCount()).isZero();
            var beforeDamage=damagedIntents.stream().map(GoPayFoundationIntegrationTest::eventHistory).toList();
            enablePolicy(1);
            try {
                assertThat(cleanup(port,customerSession,key).statusCode()).isEqualTo(403);
                assertThat(cleanup(port,expiredSession,key).statusCode()).isEqualTo(401);
                assertThat(auditCount()).isZero();
                for(Session denied:List.of(customerSession,expiredSession)) {
                    assertThatThrownBy(()->runtime.queryForMap("SELECT * FROM taxido.cleanup_payment_intents(?,?,?)",
                            denied.account(),denied.id(),randomKey()))
                            .isInstanceOf(DataAccessException.class)
                            .satisfies(e->assertThat(((java.sql.SQLException)e.getCause()).getSQLState()).isEqualTo("42501"));
                }
                for(String table:List.of("payment_intent","payment_intent_event","gopay_payment","payment_intent_cleanup_audit")) {
                    assertThatThrownBy(()->runtime.execute("DELETE FROM taxido."+table+" WHERE false"))
                            .isInstanceOf(DataAccessException.class);
                }
                protectApprovalAcrossSnapshots();

                try(var connection=owner.getDataSource().getConnection();var statement=connection.createStatement()) {
                    connection.setAutoCommit(false);
                    statement.execute("LOCK TABLE taxido.sandbox_quote_approval IN ROW EXCLUSIVE MODE");
                    assertThat(cleanup(port,adminSession,key).statusCode()).isEqualTo(503);
                    assertThat(intentExists(expiredDemo)).isTrue();
                    assertThat(auditCount()).isZero();
                    connection.rollback();
                }

                // Force a failure after the intent and its events were deleted inside the transaction.
                owner.execute("""
                        CREATE FUNCTION taxido.fail_test_cleanup_audit() RETURNS trigger LANGUAGE plpgsql
                        AS $$ BEGIN RAISE EXCEPTION 'Controlled cleanup audit failure'; END $$;
                        CREATE TRIGGER fail_test_cleanup_audit AFTER INSERT ON taxido.payment_intent_cleanup_audit
                        FOR EACH ROW EXECUTE FUNCTION taxido.fail_test_cleanup_audit()
                        """);
                try {
                    assertThat(cleanup(port,adminSession,key).statusCode()).isEqualTo(503);
                    assertThat(intentExists(expiredDemo)).isTrue();
                    assertThat(eventCount(expiredDemo)).isEqualTo(2);
                    assertThat(auditCount()).isZero();
                } finally {
                    owner.execute("DROP TRIGGER fail_test_cleanup_audit ON taxido.payment_intent_cleanup_audit");
                    owner.execute("DROP FUNCTION taxido.fail_test_cleanup_audit()");
                }

                var first=cleanup(port,adminSession,key);
                assertThat(first.statusCode()).isEqualTo(200);
                assertThat(removed(first)).isOne();
                assertThat(intentExists(expiredDemo)).isFalse();
                assertThat(eventCount(expiredDemo)).isZero();
                assertThat(intentExists(rejectedDemo)).isTrue();
                assertThat(cleanup(port,adminSession,key).body()).isEqualTo(first.body());

                // A concurrent FK writer pins the remaining candidate.
                try(var connection=runtime.getDataSource().getConnection()) {
                    connection.setAutoCommit(false);
                    try(var insert=connection.prepareStatement(
                            "INSERT INTO taxido.gopay_reconcile_request(owner_account_id,intent_id,key_hash) VALUES (?,?,?)")) {
                        insert.setObject(1,CUSTOMER);insert.setObject(2,rejectedDemo);insert.setBytes(3,randomKey());
                        assertThat(insert.executeUpdate()).isOne();
                    }
                    var skipped=cleanup(port,adminSession,UUID.randomUUID().toString());
                    assertThat(skipped.statusCode()).isEqualTo(200);
                    assertThat(removed(skipped)).isZero();
                    assertThat(intentExists(rejectedDemo)).isTrue();
                    connection.rollback();
                }

                var start=new CountDownLatch(1);
                try(var pool=Executors.newFixedThreadPool(2)) {
                    var a=pool.submit(()->{start.await();return cleanup(port,adminSession,UUID.randomUUID().toString());});
                    var b=pool.submit(()->{start.await();return cleanup(port,secondAdminSession,UUID.randomUUID().toString());});
                    start.countDown();
                    var one=a.get(15,TimeUnit.SECONDS);var two=b.get(15,TimeUnit.SECONDS);
                    assertThat(List.of(one.statusCode(),two.statusCode())).containsOnly(200);
                    assertThat(List.of(removed(one),removed(two))).containsExactlyInAnyOrder(1,0);
                }
                assertThat(intentExists(rejectedDemo)).isFalse();
                assertThat(eventCount(rejectedDemo)).isZero();
                for(UUID id:List.of(recentDemo,uncertainDemo,claimedDemo,authorizedDemo,cashQuoteDemo,approvedDemo,reconcileDemo,expiredGoPay,isolationDemo)) {
                    assertThat(intentExists(id)).as("protected intent %s",id).isTrue();
                    assertThat(eventCount(id)).isPositive();
                }
                assertThat(damagedIntents).allMatch(GoPayFoundationIntegrationTest::intentExists);
                assertThat(damagedIntents.stream().map(GoPayFoundationIntegrationTest::eventHistory).toList()).isEqualTo(beforeDamage);
                assertThat(runtime.queryForObject("SELECT status='UNKNOWN' AND claim_id IS NOT NULL FROM taxido.payment_intent WHERE id=?",
                        Boolean.class,claimedDemo)).isTrue();
                assertThat(runtime.queryForObject("SELECT state FROM taxido.gopay_operation WHERE id=?",String.class,goPayOperation)).isEqualTo("READY");
                assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.sandbox_financial_reservation WHERE intent_id=?",
                        Integer.class,expiredGoPay)).isOne();
                assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.sandbox_quote_approval WHERE budget_id=?",
                        Integer.class,sandboxBudget)).isEqualTo(3);
                assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.gopay_reconcile_request WHERE intent_id IN (?,?)",
                        Integer.class,reconcileDemo,expiredGoPay)).isEqualTo(2);
                assertThat(EARNINGS.fingerprint(owner)).isEqualTo(EARNINGS.beforeUpgrade);
                assertThat(auditCount()).isEqualTo(4);
                assertThat(runtime.queryForList("""
                        SELECT unnest(intent_ids) FROM taxido.payment_intent_cleanup_audit
                        WHERE approval_reference='RETENTION_FIXTURE_ONLY'
                          AND occurred_at-cutoff BETWEEN interval '7 days' AND interval '7 days 1 minute'
                        """,UUID.class)).containsExactlyInAnyOrder(expiredDemo,rejectedDemo);
            } finally {disablePolicy();}
        }
    }

    private static HttpResponse<String> cleanup(int port,Session session,String key) throws Exception {
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+RETENTION))
                .timeout(java.time.Duration.ofSeconds(10)).header("Content-Type","application/json")
                .header("Authorization","Bearer "+session.token()).header("Idempotency-Key",key)
                .POST(HttpRequest.BodyPublishers.ofString("{}")).build();
        return HttpClient.newHttpClient().send(request,HttpResponse.BodyHandlers.ofString());
    }

    private static int removed(HttpResponse<String> response) {
        return new tools.jackson.databind.ObjectMapper().readTree(response.body()).get("removed").asInt();
    }

    @Test void upgradePreservesCashVerbatimAndMakesItReadOnly() {
        assertThat(owner.queryForObject("SELECT (to_jsonb(b)-'quote_snapshot_schema_version')::text FROM taxido.booking b WHERE id=?",String.class,HISTORY)).isEqualTo(historical);
        assertThat(runtime.queryForObject("""
                SELECT b.quote_snapshot_schema_version=0 AND q.snapshot_schema_version=0
                FROM taxido.booking b JOIN taxido.pricing_quote q ON q.id=b.quote_id WHERE b.id=?
                """,Boolean.class,HISTORY)).isTrue();
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.legacy_cash_booking WHERE booking_id=?",Integer.class,HISTORY)).isEqualTo(1);
        assertThatThrownBy(()->runtime.update("UPDATE taxido.booking SET status='CANCELLED' WHERE id=?",HISTORY)).isInstanceOf(DataAccessException.class);
        assertThat(flyway.validateWithResult().validationSuccessful).isTrue();assertThat(flyway.migrate().migrationsExecuted).isZero();
    }
    @Test void bothRuntimeAndMigrationRoleCannotInsertNewCash() {
        UUID quote=quote();
        assertThatThrownBy(()->insertCash(runtime,UUID.randomUUID(),quote)).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(()->insertCash(owner,UUID.randomUUID(),quote)).isInstanceOf(DataAccessException.class);
    }
    @Test void exactCentsAndProviderBindingCannotBeRewrittenOrForged() {
        UUID id=intent();assertThat(runtime.queryForObject("SELECT amount_cents FROM taxido.gopay_payment WHERE intent_id=?",Long.class,id)).isEqualTo(738);
        assertThatThrownBy(()->runtime.update("UPDATE taxido.gopay_payment SET amount_cents=739 WHERE intent_id=?",id)).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(()->runtime.update("UPDATE taxido.gopay_payment SET provider_payment_id=30001,provider_state='AUTHORIZED',revision=revision+1 WHERE intent_id=?",id)).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(()->runtime.update("INSERT INTO taxido.gopay_audit(intent_id,revision,state) VALUES (?,99,'PAID')",id)).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(()->runtime.update("UPDATE taxido.gopay_audit SET state='PAID' WHERE intent_id=?",id)).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(()->runtime.update("DELETE FROM taxido.gopay_payment WHERE intent_id=?",id)).isInstanceOf(DataAccessException.class);
    }
    @Test void mutationClaimIsDurableAndUnknownCannotBeBlindlyRepeated() {
        UUID id=intent(),op=operation(id,"CREATE");
        runtime.update("UPDATE taxido.gopay_operation SET state='IN_FLIGHT',lease_token=?,lease_until=clock_timestamp()+interval '30 seconds',attempts=attempts+1,revision=revision+1 WHERE id=?",UUID.randomUUID(),op);
        runtime.update("UPDATE taxido.gopay_operation SET state='UNKNOWN',lease_token=NULL,lease_until=NULL,revision=revision+1 WHERE id=?",op);
        assertThatThrownBy(()->runtime.update("UPDATE taxido.gopay_operation SET state='READY',revision=revision+1 WHERE id=?",op)).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(()->operation(id,"CREATE")).isInstanceOf(DataAccessException.class);
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.gopay_audit WHERE operation_id=?",Integer.class,op)).isEqualTo(3);
        assertThatThrownBy(()->runtime.update("DELETE FROM taxido.gopay_operation WHERE id=?",op)).isInstanceOf(DataAccessException.class);
    }
    @Test void safeStatusReadsMayBeRequeuedButFinancialPostsMayNot() {
        UUID id=intent(),op=operation(id,"STATUS");
        runtime.update("UPDATE taxido.gopay_operation SET state='IN_FLIGHT',lease_token=?,lease_until=clock_timestamp()+interval '30 seconds',attempts=1,revision=1 WHERE id=?",UUID.randomUUID(),op);
        runtime.update("UPDATE taxido.gopay_operation SET state='UNKNOWN',lease_token=NULL,lease_until=NULL,revision=2 WHERE id=?",op);
        runtime.update("UPDATE taxido.gopay_operation SET state='READY',revision=3 WHERE id=?",op);
        assertThat(runtime.queryForObject("SELECT attempts FROM taxido.gopay_operation WHERE id=?",Integer.class,op)).isEqualTo(1);
    }
}
