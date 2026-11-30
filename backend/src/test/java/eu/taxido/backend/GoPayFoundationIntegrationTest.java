package eu.taxido.backend;

import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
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
    static final Instant CREATED=Instant.parse("2026-11-11T10:00:00Z");static String historical;
    static Flyway migration(String target) {
        var config=Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION).defaultSchema("taxido").createSchemas(false).cleanDisabled(true);
        if(target!=null)config.target(target);return config.load();
    }
    @BeforeAll static void prepare() {
        migration("35").migrate();
        owner=new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION));
        runtime=new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(),"taxido_app",APP));
        transactions=new TransactionTemplate(new DataSourceTransactionManager(runtime.getDataSource()));
        for(UUID account:new UUID[]{CUSTOMER,ADMIN}) {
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
        flyway=migration(null);assertThat(flyway.migrate().migrationsExecuted).isEqualTo(16);
    }
    static Timestamp time(Instant instant) {return Timestamp.from(instant);}
    static UUID quote() {
        UUID id=UUID.randomUUID();
        String snapshot="{\"quoteId\":\""+id+"\",\"ownerAccountId\":\""+CUSTOMER+"\",\"tariff\":{\"id\":\""+TARIFF+"\",\"vehicleCategory\":\"ECONOMY\",\"serviceType\":\"TAXI\"},\"currency\":\"EUR\",\"createdAt\":\"2026-11-11T10:00:00Z\",\"expiresAt\":\"2026-11-11T10:01:30Z\",\"breakdown\":{\"netTotal\":6,\"vatTotal\":1.38,\"grossTotal\":7.38}}";
        owner.update("INSERT INTO taxido.pricing_quote(id,owner_account_id,tariff_version_id,created_at,expires_at,currency,net_total,vat_total,gross_total,snapshot) VALUES (?,?,?,?,?,'EUR',6,1.38,7.38,?::jsonb)",id,CUSTOMER,TARIFF,time(CREATED),time(CREATED.plusSeconds(90)),snapshot);return id;
    }
    static void insertCash(JdbcTemplate db,UUID booking,UUID quote) {
        db.update("INSERT INTO taxido.booking(id,customer_id,owner_account_id,quote_id,status,payment_method,created_at,contact_name,contact_phone,tariff_version_id,vehicle_category,currency,net_total,vat_total,gross_total,quote_snapshot,search_deadline) SELECT ?,?,?,id,'SEARCHING','CASH',created_at,'GoPay Fixture','+421900000000',tariff_version_id,'ECONOMY',currency,net_total,vat_total,gross_total,snapshot,created_at+interval '10 minutes' FROM taxido.pricing_quote WHERE id=?",booking,PROFILE,CUSTOMER,quote);
    }
    static byte[] randomKey() {byte[] key=new byte[32];new java.security.SecureRandom().nextBytes(key);return key;}
    UUID intent() {
        UUID id=UUID.randomUUID(),quote=quote();
        transactions.executeWithoutResult(s->{
            runtime.update("INSERT INTO taxido.payment_intent(id,owner_account_id,quote_id,tariff_version_id,mode,amount,currency,status,created_at,expires_at,key_hash,adapter_reference) VALUES (?,?,?,?,'GOPAY',7.38,'EUR','PENDING_AUTHORIZATION',?,?,?,?)",id,CUSTOMER,quote,TARIFF,time(CREATED),time(CREATED.plusSeconds(90)),randomKey(),UUID.randomUUID());
            runtime.update("INSERT INTO taxido.payment_intent_event(id,intent_id,revision,operation,status,actor_account_id,occurred_at,key_hash,adapter_reference) SELECT ?,id,0,'CREATE',status,owner_account_id,created_at,key_hash,adapter_reference FROM taxido.payment_intent WHERE id=?",UUID.randomUUID(),id);
            runtime.update("INSERT INTO taxido.gopay_payment(intent_id,environment,merchant_goid,order_reference,owner_account_id,quote_id,tariff_version_id,amount_cents,currency,quote_expires_at) SELECT id,'SANDBOX',1234567890,id,owner_account_id,quote_id,tariff_version_id,amount_cents,currency,expires_at FROM taxido.payment_intent WHERE id=?",id);
        });return id;
    }
    UUID operation(UUID intent,String kind) {
        UUID op=UUID.randomUUID();runtime.update("INSERT INTO taxido.gopay_operation(id,intent_id,kind,amount_cents,key_hash) VALUES (?,?,?,? ,?)",op,intent,kind,kind.equals("STATUS")?0:738,new byte[32]);return op;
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
