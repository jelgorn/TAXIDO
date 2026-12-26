package eu.taxido.backend;

import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import eu.taxido.backend.payments.repository.GoPayOperationRepository;
import eu.taxido.backend.payments.repository.PaymentIntentRepository;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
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
class GoPayRecoveryMigrationIntegrationTest {
    private static final String APP=UUID.randomUUID().toString(),MIGRATION=UUID.randomUUID().toString();
    @Container
    static final PostgreSQLContainer POSTGRES=new PostgisTestContainer()
            .withDatabaseName("taxido_gopay_recovery").withUsername("test_bootstrap").withPassword(UUID.randomUUID().toString())
            .withEnv("TAXIDO_DB_APP_PASSWORD",APP).withEnv("TAXIDO_DB_MIGRATION_PASSWORD",MIGRATION)
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/00-bootstrap.sh").toAbsolutePath()),"/docker-entrypoint-initdb.d/00-bootstrap.sh")
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/bootstrap.sql").toAbsolutePath()),"/opt/taxido/bootstrap.sql");

    @Test void upgradesExistingUnknownsWithoutRewritingFinancialEvidence() {
        String url=POSTGRES.getJdbcUrl();
        var upgrade=Flyway.configure().dataSource(url,"taxido_migration",MIGRATION).defaultSchema("taxido").createSchemas(false);
        assertThat(upgrade.target("63").load().migrate().migrationsExecuted).isEqualTo(63);
        var owner=new JdbcTemplate(new DriverManagerDataSource(url,"taxido_migration",MIGRATION));
        var runtime=new JdbcTemplate(new DriverManagerDataSource(url,"taxido_app",APP));
        UUID account=UUID.randomUUID(),tariff=UUID.randomUUID();
        owner.update("INSERT INTO taxido.identity_account(id,email_normalized,state,created_at,email_verified_at) VALUES (?,?,'ACTIVE',now(),now())",account,"recovery-fixture@example.test");
        owner.update("""
                INSERT INTO taxido.pricing_tariff_version(id,version_number,service_type,vehicle_category,currency,algorithm,
                    entry_fee_net,fixed_fee_net,per_minute_net,per_km_net,outside_per_km_net,minimum_net,vat_percent,
                    valid_from,valid_until,status,created_by,created_at,activated_by,activated_at,set_member)
                VALUES (?,1,'TAXI','ECONOMY','EUR','LEGACY_KM_MIN_V1',0,0,0,1,2,0,23,now()-interval '1 day',
                    now()+interval '1 day','ACTIVE',?,now(),?,now(),false)
                """,tariff,account,account);
        var missing=legacyOperation(runtime,account,tariff,false,"UNKNOWN");
        var known=legacyOperation(runtime,account,tariff,true,"FINISHED");
        var preserved=java.util.List.of(legacyOperation(runtime,account,tariff,false,"READY"),
                legacyOperation(runtime,account,tariff,false,"IN_FLIGHT"),legacyOperation(runtime,account,tariff,false,"REVIEW"));
        var oldOperations=preserved.stream().map(id->owner.queryForObject("""
                SELECT to_jsonb(o)::text FROM taxido.gopay_operation o WHERE intent_id=?
                """,String.class,id)).toList();
        String observation=owner.queryForObject("SELECT to_jsonb(o)::text FROM taxido.gopay_observation o WHERE intent_id=?",String.class,known);
        var snapshots=owner.queryForList("SELECT snapshot::text FROM taxido.pricing_quote ORDER BY id",String.class);
        var latest=upgrade.target(org.flywaydb.core.api.MigrationVersion.LATEST).load();
        // Force a failure after the first DDL statements in the disposable V63 schema.
        owner.execute("CREATE TABLE taxido.gopay_review_request (fixture integer)");
        assertThatThrownBy(latest::migrate).hasMessageContaining("V64__bounded_gopay_recovery.sql");
        assertThat(latest.info().current().getVersion().toString()).isEqualTo("63");
        assertThat(owner.queryForObject("""
                SELECT count(*) FROM information_schema.columns WHERE table_schema='taxido'
                    AND table_name='gopay_operation' AND column_name='send_certainty'
                """,Integer.class)).isZero();
        assertThat(owner.queryForObject("SELECT state FROM taxido.gopay_operation WHERE intent_id=?",String.class,missing)).isEqualTo("UNKNOWN");
        owner.execute("DROP TABLE taxido.gopay_review_request");
        assertThat(latest.migrate().migrationsExecuted).isEqualTo(16);
        latest.validate();
        assertThat(latest.migrate().migrationsExecuted).isZero();
        assertThat(runtime.queryForObject("SELECT state||':'||send_certainty||':'||review_reason FROM taxido.gopay_operation WHERE intent_id=?",String.class,missing))
                .isEqualTo("REVIEW:POSSIBLY_SENT:MISSING_PROVIDER_ID");
        assertThat(runtime.queryForObject("SELECT disposition FROM taxido.gopay_payment WHERE intent_id=?",String.class,missing)).isEqualTo("REVIEW");
        assertThat(runtime.queryForObject("""
                SELECT state='READY' AND attempts=1 AND recovery_attempts=0 AND recovery_deadline>clock_timestamp()
                FROM taxido.gopay_operation WHERE intent_id=? AND kind='STATUS'
                """,Boolean.class,known)).isTrue();
        assertThat(runtime.queryForObject("SELECT state FROM taxido.gopay_operation WHERE intent_id=? AND kind='CREATE'",String.class,known)).isEqualTo("FINISHED");
        assertThat(runtime.queryForObject("SELECT to_jsonb(o)::text FROM taxido.gopay_observation o WHERE intent_id=?",String.class,known)).isEqualTo(observation);
        assertThat(owner.queryForList("SELECT snapshot::text FROM taxido.pricing_quote ORDER BY id",String.class)).isEqualTo(snapshots);
        assertThat(preserved.stream().map(id->owner.queryForObject("""
                SELECT (to_jsonb(o)-ARRAY['send_certainty','recovery_deadline','recovery_attempts','review_reason'])::text
                FROM taxido.gopay_operation o WHERE intent_id=?
                """,String.class,id)).toList()).isEqualTo(oldOperations);
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.payment_record",Integer.class)).isZero();
        assertThat(runtime.queryForObject("""
                SELECT has_table_privilege('taxido.gopay_review_request','SELECT')
                    AND NOT has_table_privilege('taxido.gopay_review_request','DELETE,TRUNCATE')
                    AND NOT has_column_privilege('taxido.gopay_review_request','candidate_payment_id','UPDATE')
                """,Boolean.class)).isTrue();
    }

    private static UUID legacyOperation(JdbcTemplate db,UUID account,UUID tariff,boolean known,String state) {
        UUID id=UUID.randomUUID(),quote=UUID.randomUUID(),create=UUID.randomUUID(),lease=UUID.randomUUID();
        var now=Instant.now().truncatedTo(ChronoUnit.MICROS);
        var expires=now.plusSeconds(90);
        var key=GoPayFoundationIntegrationTest.randomKey();
        String snapshot="""
                {"quoteId":"%s","ownerAccountId":"%s","tariff":{"id":"%s","vehicleCategory":"ECONOMY","serviceType":"TAXI"},
                 "currency":"EUR","createdAt":"%s","expiresAt":"%s","breakdown":{"netTotal":6,"vatTotal":1.38,"grossTotal":7.38}}
                """.formatted(quote,account,tariff,now,expires);
        new TransactionTemplate(new DataSourceTransactionManager(db.getDataSource())).executeWithoutResult(tx->{
            db.update("""
                    INSERT INTO taxido.pricing_quote(id,owner_account_id,tariff_version_id,created_at,expires_at,currency,
                        net_total,vat_total,gross_total,snapshot)
                    VALUES (?,?,?,?,?,'EUR',6,1.38,7.38,?::jsonb)
                    """,quote,account,tariff,Timestamp.from(now),Timestamp.from(expires),snapshot);
            var intents=new PaymentIntentRepository(db);
            intents.insert(id,account,quote,tariff,new java.math.BigDecimal("7.38"),"EUR",now,expires,key);
            var intent=intents.byId(id).orElseThrow();
            intents.event(intent,"CREATE",null,key,now);
            new GoPayOperationRepository(db).insert(intent,"SANDBOX",1234567890L);
            db.update("INSERT INTO taxido.gopay_operation(id,intent_id,kind,amount_cents,key_hash) VALUES (?,?,'CREATE',738,?)",create,id,key);
            if(state.equals("READY"))return;
            intents.change(intent,"UNKNOWN",null,null,null,null);
            intents.event(intent,"AUTHORIZE_STARTED",null,key,now);
            claimV63(db,create,lease);
            if(known) {
                UUID observation=UUID.randomUUID(),status=UUID.randomUUID();
                db.update("""
                        INSERT INTO taxido.gopay_observation(id,intent_id,operation_id,lease_token,environment,merchant_goid,
                            provider_payment_id,order_reference,amount_cents,currency,provider_state,observed_at)
                        VALUES (?,?,?,?,'SANDBOX',1234567890,3000000999,?,738,'EUR','CREATED',?)
                        """,observation,id,create,lease,id,Timestamp.from(now));
                db.update("""
                        UPDATE taxido.gopay_payment SET provider_payment_id=3000000999,provider_state='CREATED',
                            last_observation_id=?,last_verified_at=?,revision=1 WHERE intent_id=?
                        """,observation,Timestamp.from(now),id);
                finishV63(db,create,"FINISHED");
                db.update("INSERT INTO taxido.gopay_operation(id,intent_id,kind,amount_cents,key_hash) VALUES (?,?,'STATUS',0,?)",status,id,new byte[32]);
                claimV63(db,status,UUID.randomUUID());
                finishV63(db,status,"UNKNOWN");
            } else if(!state.equals("IN_FLIGHT"))finishV63(db,create,state);
        });
        return id;
    }

    private static void claimV63(JdbcTemplate db,UUID id,UUID lease) {
        db.update("""
                UPDATE taxido.gopay_operation SET state='IN_FLIGHT',lease_token=?,lease_until=clock_timestamp()+interval '90 seconds',
                  attempts=1,revision=1 WHERE id=?
                """,lease,id);
    }
    private static void finishV63(JdbcTemplate db,UUID id,String state) {
        db.update("UPDATE taxido.gopay_operation SET state=?,lease_token=NULL,lease_until=NULL,revision=2 WHERE id=?",state,id);
    }
}
