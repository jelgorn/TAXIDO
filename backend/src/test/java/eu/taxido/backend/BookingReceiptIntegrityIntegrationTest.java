package eu.taxido.backend;

import java.nio.file.Path;
import java.nio.file.Files;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import eu.taxido.backend.bookings.repository.BookingRepository;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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
class BookingReceiptIntegrityIntegrationTest {
    private static final String APP_PASSWORD=UUID.randomUUID().toString(),MIGRATION_PASSWORD=UUID.randomUUID().toString();
    private static final Instant CREATED=Instant.parse("2026-10-24T10:00:00Z");
    @Container static final PostgreSQLContainer POSTGRES=new PostgisTestContainer()
            .withDatabaseName("taxido_receipt_test").withUsername("test_bootstrap").withPassword(UUID.randomUUID().toString())
            .withEnv("TAXIDO_DB_APP_PASSWORD",APP_PASSWORD).withEnv("TAXIDO_DB_MIGRATION_PASSWORD",MIGRATION_PASSWORD)
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/00-bootstrap.sh").toAbsolutePath()),"/docker-entrypoint-initdb.d/00-bootstrap.sh")
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/bootstrap.sql").toAbsolutePath()),"/opt/taxido/bootstrap.sql");
    private static SingleConnectionDataSource ownerSource;
    private static JdbcTemplate owner;
    private static Flyway flyway;
    private UUID customer,profile,driverAccount,driver,vehicle,assignment,admin,tariff,otherDriver,otherVehicle;
    private Ride ride;
    @BeforeAll static void migrate() {
        flyway=migration(POSTGRES.getJdbcUrl(),null);assertThat(flyway.migrate().migrationsExecuted).isEqualTo(61);
        ownerSource=new SingleConnectionDataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD,true);owner=new JdbcTemplate(ownerSource);
    }
    @AfterAll static void close() {if(ownerSource!=null)ownerSource.destroy();}
    private static Flyway migration(String url,String target) {
        var configuration=Flyway.configure().dataSource(url,"taxido_migration",MIGRATION_PASSWORD).defaultSchema("taxido").createSchemas(false).cleanDisabled(true);
        if(target!=null)configuration.target(target);return configuration.load();
    }
    @BeforeEach void fixture() throws Exception {
        owner.execute("TRUNCATE taxido.pricing_tariff_version CASCADE");owner.execute("TRUNCATE taxido.identity_account CASCADE");
        customer=account("CUSTOMER");admin=account("ADMIN");driverAccount=account("DRIVER");UUID secondAccount=account("DRIVER");profile=UUID.randomUUID();
        owner.update("INSERT INTO taxido.customer_profile(id,account_id,first_name,last_name,phone_number,created_at,updated_at) VALUES (?,?,'Receipt','Fixture','+421900000000',?,?)",profile,customer,ts(CREATED),ts(CREATED));
        driver=driver(driverAccount);otherDriver=driver(secondAccount);vehicle=vehicle("AUDIT01");otherVehicle=vehicle("AUDIT02");assignment=UUID.randomUUID();
        owner.update("INSERT INTO taxido.driver_vehicle_assignment(id,driver_id,vehicle_id,assigned_by,assigned_at) VALUES (?,?,?,?,?)",assignment,driver,vehicle,admin,ts(CREATED));
        tariff=UUID.randomUUID();owner.update("INSERT INTO taxido.pricing_tariff_version(id,version_number,service_type,vehicle_category,currency,algorithm,entry_fee_net,fixed_fee_net,per_minute_net,per_km_net,outside_per_km_net,minimum_net,vat_percent,valid_from,valid_until,status,created_by,created_at,activated_by,activated_at,set_member) VALUES (?,1,'TAXI','ECONOMY','EUR','LEGACY_KM_MIN_V1',0,0,0,1,2,0,23,?,?,'ACTIVE',?,?,?,?,false)",tariff,ts(CREATED),ts(CREATED.plusSeconds(86400)),admin,ts(CREATED),admin,ts(CREATED));
        try(var c=DriverManager.getConnection(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD)){c.setAutoCommit(false);ride=create(c);c.commit();}
    }
    private UUID account(String role) {
        UUID id=UUID.randomUUID();owner.update("INSERT INTO taxido.identity_account VALUES (?,?,'ACTIVE',?,?)",id,id+"@example.test",ts(CREATED),ts(CREATED));
        // SQL-only fixture: deliberately not an application password/session credential.
        owner.update("INSERT INTO taxido.identity_credentials VALUES (?,'{pbkdf2@SpringSecurity_v5_8}SQL_FIXTURE_NOT_AUTHENTICATABLE')",id);
        owner.update("INSERT INTO taxido.identity_account_role VALUES (?,?)",id,role);return id;
    }
    private UUID driver(UUID account) {UUID id=UUID.randomUUID();owner.update("INSERT INTO taxido.driver_profile(id,account_id,approval_status,online,approved_by,approved_at,created_at,updated_at) VALUES (?,?,'APPROVED',true,?,?,?,?)",id,account,admin,ts(CREATED),ts(CREATED),ts(CREATED));return id;}
    private UUID vehicle(String plate) {UUID id=UUID.randomUUID();owner.update("INSERT INTO taxido.vehicle(id,registration_number,brand,model,passenger_capacity,category,approval_status,active,approved_by,approved_at,created_at,updated_at) VALUES (?,?,'Test','Fixture',4,'ECONOMY','APPROVED',true,?,?,?,?)",id,plate,admin,ts(CREATED),ts(CREATED),ts(CREATED));return id;}
    private Connection runtime() throws SQLException {return DriverManager.getConnection(POSTGRES.getJdbcUrl(),"taxido_app",APP_PASSWORD);}
    private static Timestamp ts(Instant at){return Timestamp.from(at);}
    private static void sql(Connection c,String statement,Object... args) throws SQLException {
        try(var query=c.prepareStatement(statement)){for(int i=0;i<args.length;i++)query.setObject(i+1,args[i]);query.execute();}
    }
    private Ride create(Connection c) throws SQLException {
        var b=new Ride(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID());
        String snapshot="""
                {"quoteId":"%s","ownerAccountId":"%s","tariff":{"id":"%s","vehicleCategory":"ECONOMY","serviceType":"TAXI"},"currency":"EUR","createdAt":"2026-10-24T10:00:00Z","expiresAt":"2026-10-24T10:05:00Z","breakdown":{"netTotal":1,"vatTotal":0.23,"grossTotal":1.23}}
                """.formatted(b.quote(),customer,tariff);
        sql(c,"INSERT INTO taxido.pricing_quote(id,owner_account_id,tariff_version_id,created_at,expires_at,currency,net_total,vat_total,gross_total,snapshot) VALUES (?,?,?,?,?,'EUR',1,.23,1.23,?::jsonb)",b.quote(),customer,tariff,ts(CREATED),ts(CREATED.plusSeconds(300)),snapshot);
        var paymentDb=new JdbcTemplate(new org.springframework.jdbc.datasource.SingleConnectionDataSource(c,true));
        UUID intent=GoPaySqlFixture.current(paymentDb)?GoPaySqlFixture.authorize(paymentDb,b.quote(),CREATED):null;
        if(intent!=null) sql(c,"INSERT INTO taxido.booking(id,customer_id,owner_account_id,quote_id,status,payment_method,created_at,contact_name,contact_phone,tariff_version_id,vehicle_category,currency,net_total,vat_total,gross_total,quote_snapshot,search_deadline,payment_intent_id) VALUES (?,?,?,?,'SEARCHING','CARD',?,'Receipt Fixture','+421900000000',?,'ECONOMY','EUR',1,.23,1.23,?::jsonb,?,?)",b.id(),profile,customer,b.quote(),ts(CREATED),tariff,snapshot,ts(CREATED.plusSeconds(600)),intent); else sql(c,"INSERT INTO taxido.booking(id,customer_id,owner_account_id,quote_id,status,payment_method,created_at,contact_name,contact_phone,tariff_version_id,vehicle_category,currency,net_total,vat_total,gross_total,quote_snapshot,search_deadline) VALUES (?,?,?,?,'SEARCHING','CASH',?,'Receipt Fixture','+421900000000',?,'ECONOMY','EUR',1,.23,1.23,?::jsonb,?)",b.id(),profile,customer,b.quote(),ts(CREATED),tariff,snapshot,ts(CREATED.plusSeconds(600)));
        sql(c,"INSERT INTO taxido.booking_transition_audit(id,booking_id,operation,previous_state,new_state,actor_account_id,occurred_at) VALUES (?,?,'CREATE',NULL,'SEARCHING',?,?)",UUID.randomUUID(),b.id(),customer,ts(CREATED));
        sql(c,"INSERT INTO taxido.dispatch_offer(id,booking_id,driver_id,vehicle_id,assignment_id,status,created_at,expires_at,route_preview,vehicle_category) VALUES (?,?,?,?,?,'OFFERED',?,?,'[{},{}]','ECONOMY')",b.offer(),b.id(),driver,vehicle,assignment,ts(CREATED),ts(CREATED.plusSeconds(120)));
        sql(c,"INSERT INTO taxido.dispatch_offer_audit(id,offer_id,driver_id,previous_state,new_state,actor_type,occurred_at,reason_code) VALUES (?,?,?,NULL,'OFFERED','SYSTEM',?,'OFFER_CREATED')",UUID.randomUUID(),b.offer(),driver,ts(CREATED));if(intent!=null)GoPaySqlFixture.bind(paymentDb,intent,b.id(),CREATED);return b;
    }
    private void reserve(Connection c,Ride b,UUID reservedDriver,UUID reservedVehicle,boolean offerAudit) throws SQLException {
        sql(c,"INSERT INTO taxido.dispatch_capacity_reservation(id,booking_id,driver_id,vehicle_id,accepted_offer_id,status,created_at) VALUES (?,?,?,?,?,'ACTIVE',?)",b.reservation(),b.id(),reservedDriver,reservedVehicle,b.offer(),ts(CREATED.plusSeconds(1)));
        sql(c,"UPDATE taxido.dispatch_offer SET status='ACCEPTED',responded_at=?,closed_at=?,reason_code='DRIVER_ACCEPTED' WHERE id=?",ts(CREATED.plusSeconds(1)),ts(CREATED.plusSeconds(1)),b.offer());
        if(offerAudit)sql(c,"INSERT INTO taxido.dispatch_offer_audit(id,offer_id,driver_id,previous_state,new_state,actor_type,actor_driver_id,occurred_at,reason_code) VALUES (?,?,?,'OFFERED','ACCEPTED','DRIVER',?,?,'DRIVER_ACCEPTED')",UUID.randomUUID(),b.offer(),driver,driver,ts(CREATED.plusSeconds(1)));
    }
    private void audit(Connection c,Ride b,String operation,String previous,String next,int seconds) throws SQLException {
        String reason=switch(operation){case "ASSIGN"->"DRIVER_ACCEPTED";case "ARRIVE"->"DRIVER_ARRIVED";case "START"->"DRIVER_STARTED_RIDE";case "COMPLETE"->"DRIVER_COMPLETED_RIDE";default->throw new AssertionError(operation);};
        sql(c,"INSERT INTO taxido.booking_transition_audit(id,booking_id,operation,previous_state,new_state,actor_account_id,actor_driver_id,reservation_id,occurred_at,actor_type,reason_code) VALUES (?,?,?,?,?,?,?,?,?,'DRIVER',?)",UUID.randomUUID(),b.id(),operation,previous,next,driverAccount,driver,b.reservation(),ts(CREATED.plusSeconds(seconds)),reason);
    }
    private void advance(Connection c,Ride b,String status) throws SQLException {
        if(status.equals("SEARCHING"))return;
        if(status.equals("CANCELLED") || status.equals("EXPIRED")) {
            boolean cancel=status.equals("CANCELLED");sql(c,"UPDATE taxido.booking SET status=? WHERE id=?",status,b.id());
            sql(c,"INSERT INTO taxido.booking_transition_audit(id,booking_id,operation,previous_state,new_state,actor_account_id,occurred_at,actor_type,reason_code) VALUES (?,?,?,'SEARCHING',?,?,?,?,?)",UUID.randomUUID(),b.id(),cancel?"CANCEL":"EXPIRE",status,cancel?customer:null,ts(CREATED.plusSeconds(600)),cancel?"CUSTOMER":"SYSTEM",cancel?"CUSTOMER_CANCELLED":"SEARCH_DEADLINE_ELAPSED");return;
        }
        reserve(c,b,driver,vehicle,true);sql(c,"UPDATE taxido.booking SET status='ASSIGNED' WHERE id=?",b.id());audit(c,b,"ASSIGN","SEARCHING","ASSIGNED",1);
        if(status.equals("ASSIGNED"))return;
        if(status.equals("ABORTED")){abort(c,b,"ASSIGNED",2);return;}
        sql(c,"UPDATE taxido.booking SET status='ARRIVED',arrived_at=? WHERE id=?",ts(CREATED.plusSeconds(2)),b.id());audit(c,b,"ARRIVE","ASSIGNED","ARRIVED",2);if(status.equals("ARRIVED"))return;
        sql(c,"UPDATE taxido.booking SET status='IN_PROGRESS',started_at=? WHERE id=?",ts(CREATED.plusSeconds(3)),b.id());audit(c,b,"START","ARRIVED","IN_PROGRESS",3);if(status.equals("IN_PROGRESS"))return;
        sql(c,"UPDATE taxido.booking SET status='COMPLETED',completed_at=? WHERE id=?",ts(CREATED.plusSeconds(4)),b.id());audit(c,b,"COMPLETE","IN_PROGRESS","COMPLETED",4);
        sql(c,"UPDATE taxido.dispatch_capacity_reservation SET status='RELEASED',released_at=?,release_reason='RIDE_COMPLETED' WHERE id=?",ts(CREATED.plusSeconds(4)),b.reservation());
        sql(c,"INSERT INTO taxido.dispatch_capacity_release_audit(id,reservation_id,booking_id,driver_id,actor_account_id,occurred_at,reason_code) VALUES (?,?,?,?,?,?,'RIDE_COMPLETED')",UUID.randomUUID(),b.reservation(),b.id(),driver,driverAccount,ts(CREATED.plusSeconds(4)));
    }
    private void abort(Connection c,Ride b,String previous,int seconds) throws SQLException {
        UUID decision=UUID.randomUUID();sql(c,"UPDATE taxido.booking SET status='ABORTED',aborted_at=? WHERE id=?",ts(CREATED.plusSeconds(seconds)),b.id());
        sql(c,"INSERT INTO taxido.booking_transition_audit(id,booking_id,operation,previous_state,new_state,actor_account_id,actor_driver_id,reservation_id,occurred_at,actor_type,reason_code,idempotency_key_hash,request_hash) VALUES (?,?,'ABORT',?,'ABORTED',?,?,?,?,'ADMIN','OTHER',decode(repeat('01',32),'hex'),decode(repeat('02',32),'hex'))",decision,b.id(),previous,admin,driver,b.reservation(),ts(CREATED.plusSeconds(seconds)));
        sql(c,"UPDATE taxido.dispatch_capacity_reservation SET status='RELEASED',released_at=?,release_reason='RIDE_ABORTED' WHERE id=?",ts(CREATED.plusSeconds(seconds)),b.reservation());
        sql(c,"INSERT INTO taxido.dispatch_capacity_release_audit(id,reservation_id,booking_id,driver_id,actor_account_id,occurred_at,reason_code,decision_id) VALUES (?,?,?,?,?,?,'RIDE_ABORTED',?)",UUID.randomUUID(),b.reservation(),b.id(),driver,admin,ts(CREATED.plusSeconds(seconds)),decision);
    }
    private Connection historicalWriter() throws SQLException {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD);
    }
    private void advance(String status) throws SQLException {try(var c=status.equals("ABORTED")?historicalWriter():runtime()){c.setAutoCommit(false);advance(c,ride,status);c.commit();}}
    private String snapshot() {return owner.queryForObject("SELECT jsonb_build_array((SELECT jsonb_agg(to_jsonb(b) ORDER BY id) FROM taxido.booking b),(SELECT jsonb_agg(to_jsonb(r) ORDER BY id) FROM taxido.dispatch_capacity_reservation r),(SELECT jsonb_agg(to_jsonb(a) ORDER BY id) FROM taxido.booking_transition_audit a),(SELECT jsonb_agg(to_jsonb(o) ORDER BY id) FROM taxido.dispatch_offer o))::text",String.class);}
    @FunctionalInterface interface Write {void run(Connection c)throws SQLException;}
    private void rejected(boolean immediate,Write action) throws Exception {
        rejected(immediate,false,action);
    }
    private void rejected(boolean immediate,boolean historical,Write action) throws Exception {
        String before=snapshot();try(var c=historical?historicalWriter():runtime()){c.setAutoCommit(false);assertThat(new JdbcTemplate(new SingleConnectionDataSource(c,true)).queryForObject("SELECT current_user",String.class)).isEqualTo(historical?"taxido_migration":"taxido_app");
            try{action.run(c);if(immediate)sql(c,"SET CONSTRAINTS ALL IMMEDIATE");c.commit();fail("Invalid lifecycle transaction committed");}
            catch(SQLException e){assertThat(e.getSQLState()).isIn("23514","23503","23505");c.rollback();}
        }assertThat(snapshot()).isEqualTo(before);
    }
    @ParameterizedTest @CsvSource({"CANCELLED,SEARCHING","CANCELLED,ASSIGNED","CANCELLED,ARRIVED","EXPIRED,SEARCHING","EXPIRED,ASSIGNED","EXPIRED,ARRIVED","COMPLETED,SEARCHING","ABORTED,SEARCHING"})
    void runtimeCannotReactivateTerminalBooking(String from,String to)throws Exception {advance(from);rejected(false,c->sql(c,"UPDATE taxido.booking SET status=? WHERE id=?",to,ride.id()));}
    @ParameterizedTest @CsvSource({"assigned,false","assigned,true","wrongDriver,false","wrongVehicle,true","arrival,false","arrival,true","start,false","start,true","cancel,false","cancel,true","offerAudit,false","futureAudit,true","capacityOnly,false","skipStart,true","cancelFacts,false","cancelFacts,true","abortArrivalFacts,false","abortStartFacts,true"})
    void directRuntimeWritesNeedMatchingReceiptsAtCommit(String corruption,boolean immediate)throws Exception {
        if(corruption.equals("arrival") || corruption.equals("skipStart"))advance("ASSIGNED");if(corruption.equals("start"))advance("ARRIVED");
        if(corruption.startsWith("abort"))advance("ASSIGNED");
        rejected(immediate,corruption.startsWith("abort"),c->{switch(corruption){
            case "assigned"->sql(c,"UPDATE taxido.booking SET status='ASSIGNED' WHERE id=?",ride.id());
            case "wrongDriver","wrongVehicle","offerAudit"->{reserve(c,ride,corruption.equals("wrongDriver")?otherDriver:driver,corruption.equals("wrongVehicle")?otherVehicle:vehicle,!corruption.equals("offerAudit"));sql(c,"UPDATE taxido.booking SET status='ASSIGNED' WHERE id=?",ride.id());audit(c,ride,"ASSIGN","SEARCHING","ASSIGNED",1);}
            case "arrival"->sql(c,"UPDATE taxido.booking SET status='ARRIVED',arrived_at=? WHERE id=?",ts(CREATED.plusSeconds(2)),ride.id());
            case "start"->sql(c,"UPDATE taxido.booking SET status='IN_PROGRESS',started_at=? WHERE id=?",ts(CREATED.plusSeconds(3)),ride.id());
            case "cancel"->sql(c,"UPDATE taxido.booking SET status='CANCELLED' WHERE id=?",ride.id());
            case "futureAudit"->sql(c,"INSERT INTO taxido.booking_transition_audit(id,booking_id,operation,previous_state,new_state,actor_account_id,occurred_at,actor_type,reason_code) VALUES (?,?,'CANCEL','SEARCHING','CANCELLED',?,?,'CUSTOMER','CUSTOMER_CANCELLED')",UUID.randomUUID(),ride.id(),customer,ts(CREATED.plusSeconds(1)));
            case "capacityOnly"->reserve(c,ride,driver,vehicle,true);
            case "skipStart"->sql(c,"UPDATE taxido.booking SET status='IN_PROGRESS',arrived_at=?,started_at=? WHERE id=?",ts(CREATED.plusSeconds(2)),ts(CREATED.plusSeconds(3)),ride.id());
            case "cancelFacts"->{
                sql(c,"UPDATE taxido.booking SET status='CANCELLED',arrived_at=? WHERE id=?",ts(CREATED.plusSeconds(1)),ride.id());
                sql(c,"INSERT INTO taxido.booking_transition_audit(id,booking_id,operation,previous_state,new_state,actor_account_id,occurred_at,actor_type,reason_code) VALUES (?,?,'CANCEL','SEARCHING','CANCELLED',?,?,'CUSTOMER','CUSTOMER_CANCELLED')",UUID.randomUUID(),ride.id(),customer,ts(CREATED.plusSeconds(1)));
            }
            case "abortArrivalFacts","abortStartFacts"->{
                audit(c,ride,"ARRIVE","ASSIGNED","ARRIVED",2);
                boolean started=corruption.equals("abortStartFacts");if(started)audit(c,ride,"START","ARRIVED","IN_PROGRESS",3);
                sql(c,"UPDATE taxido.booking SET status='ABORTED',arrived_at=?,started_at=?,aborted_at=? WHERE id=?",ts(CREATED.plusSeconds(2)),started?ts(CREATED.plusSeconds(3)):null,ts(CREATED.plusSeconds(4)),ride.id());
                abort(c,ride,started?"IN_PROGRESS":"ARRIVED",4);
            }
            default->throw new AssertionError(corruption);
        }});
    }
    @ParameterizedTest @ValueSource(strings={"SEARCHING","CANCELLED","EXPIRED","ASSIGNED","ARRIVED","IN_PROGRESS","COMPLETED","ABORTED"})
    void validLifecycleSurvivesImmediateConstraintCheckAndKeepsSnapshots(String status)throws Exception {
        String quote=owner.queryForObject("SELECT quote_snapshot::text FROM taxido.booking WHERE id=?",String.class,ride.id());
        try(var c=status.equals("ABORTED")?historicalWriter():runtime()){c.setAutoCommit(false);advance(c,ride,status);sql(c,"SET CONSTRAINTS ALL IMMEDIATE");c.commit();}
        assertThat(owner.queryForObject("SELECT status FROM taxido.booking WHERE id=?",String.class,ride.id())).isEqualTo(status);
        assertThat(owner.queryForObject("SELECT taxido.booking_lifecycle_violation(?)",String.class,ride.id())).isNull();
        assertThat(owner.queryForObject("SELECT quote_snapshot::text FROM taxido.booking WHERE id=?",String.class,ride.id())).isEqualTo(quote);
    }
    @Test void duplicateAuditAndNewUnimplementedPaymentStateAreRejected()throws Exception {
        rejected(true,c->sql(c,"INSERT INTO taxido.booking_transition_audit(id,booking_id,operation,previous_state,new_state,actor_account_id,occurred_at) VALUES (?,?,'CREATE',NULL,'SEARCHING',?,?)",UUID.randomUUID(),ride.id(),customer,ts(CREATED)));
        rejected(false,c->sql(c,"UPDATE taxido.booking SET status='WAITING_PAYMENT' WHERE id=?",ride.id()));
    }
    @Test void partialLifecycleFailureRollsBackEarlierWritesAndLeavesRetryPossible()throws Exception {
        rejected(false,c->{reserve(c,ride,driver,vehicle,true);sql(c,"UPDATE taxido.booking SET status='ASSIGNED' WHERE id=?",ride.id());});
        advance("ASSIGNED");assertThat(owner.queryForObject("SELECT count(*) FROM taxido.dispatch_capacity_reservation",Integer.class)).isEqualTo(1);
    }
    @Test void cancelledBookingCannotAcquireCapacityFromAConcurrentDirectRuntimeWriter()throws Exception {
        var changed=new CountDownLatch(1);var release=new CountDownLatch(1);var pid=new java.util.concurrent.atomic.AtomicInteger();
        try(var pool=Executors.newFixedThreadPool(2)){
            var cancellation=pool.submit(()->{try(var c=runtime()){c.setAutoCommit(false);advance(c,ride,"CANCELLED");
                var jdbc=new JdbcTemplate(new SingleConnectionDataSource(c,true));pid.set(jdbc.queryForObject("SELECT pg_backend_pid()",Integer.class));changed.countDown();
                assertThat(release.await(8,TimeUnit.SECONDS)).isTrue();c.commit();}return "cancelled";});
            assertThat(changed.await(8,TimeUnit.SECONDS)).isTrue();
            var capacity=pool.submit(()->{try(var c=runtime()){c.setAutoCommit(false);try{reserve(c,ride,driver,vehicle,true);c.commit();return "unexpected commit";}
                catch(SQLException e){c.rollback();return e.getSQLState();}}});
            try{
                long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);boolean blocked=false;
                while(System.nanoTime()<deadline){blocked=Boolean.TRUE.equals(owner.queryForObject("SELECT EXISTS (SELECT 1 FROM pg_stat_activity WHERE datname=current_database() AND ?=ANY(pg_blocking_pids(pid)))",Boolean.class,pid.get()));if(blocked)break;LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));}
                assertThat(blocked).as("reservation FK waits on the cancelling Booking").isTrue();
            }finally{release.countDown();}
            assertThat(cancellation.get(10,TimeUnit.SECONDS)).isEqualTo("cancelled");assertThat(capacity.get(10,TimeUnit.SECONDS)).isEqualTo("23514");
        }finally{release.countDown();}
        assertThat(owner.queryForObject("SELECT status FROM taxido.booking WHERE id=?",String.class,ride.id())).isEqualTo("CANCELLED");
        assertThat(owner.queryForObject("SELECT count(*) FROM taxido.dispatch_capacity_reservation",Integer.class)).isZero();
        assertThat(owner.queryForObject("SELECT status FROM taxido.dispatch_offer WHERE id=?",String.class,ride.offer())).isEqualTo("OFFERED");
    }
    @ParameterizedTest @ValueSource(strings={"SEARCHING","CANCELLED","EXPIRED","ASSIGNED","ARRIVED","IN_PROGRESS","COMPLETED","ABORTED","legacyCompleted","legacyAborted","WAITING_PAYMENT"})
    void v17ToV18PreservesHistoricalRowsIncludingExplicitNullExceptions(String history)throws Exception {
        advance(history.equals("legacyAborted")?"ASSIGNED":List.of("legacyCompleted","WAITING_PAYMENT").contains(history)?"SEARCHING":history);
        withV17Copy((url,old)->{
            if(history.startsWith("legacy") || history.equals("WAITING_PAYMENT"))old.update("UPDATE taxido.booking SET status=? WHERE id=?",history.equals("legacyCompleted")?"COMPLETED":history.equals("legacyAborted")?"ABORTED":"WAITING_PAYMENT",ride.id());
            var preflight=old.queryForList(Files.readString(Path.of("../docs/migration/stabilization-f02-preflight.sql")));
            if(history.startsWith("legacy") || history.equals("WAITING_PAYMENT"))assertThat(preflight).hasSize(1).allSatisfy(row->assertThat(row.get("action")).isEqualTo("REVIEW_LEGACY_NO_BACKFILL"));
            else assertThat(preflight).isEmpty();
            String before=historicalRows(old);var upgrade=migration(url,"18");assertThat(upgrade.migrate().migrationsExecuted).isEqualTo(1);
            assertThat(upgrade.info().current().getVersion().toString()).isEqualTo("18");assertThat(upgrade.validateWithResult().validationSuccessful).isTrue();assertThat(upgrade.migrate().migrationsExecuted).isZero();assertThat(historicalRows(old)).isEqualTo(before);
            if(history.startsWith("legacy") || history.equals("WAITING_PAYMENT"))try(var c=DriverManager.getConnection(url,"taxido_app",APP_PASSWORD)){
                assertThatThrownBy(()->sql(c,"UPDATE taxido.booking SET status='SEARCHING' WHERE id=?",ride.id())).isInstanceOf(SQLException.class);
            }
        });
    }
    @Test void migrationStopsOnMissingActiveReceiptWithoutRepairingData()throws Exception {
        advance("ASSIGNED");withV17Copy((url,old)->{
            old.execute("DELETE FROM taxido.booking_transition_audit WHERE operation='ASSIGN'");String before=historicalRows(old);
            assertThat(old.queryForList(Files.readString(Path.of("../docs/migration/stabilization-f02-preflight.sql")))).hasSize(1).allSatisfy(row->assertThat(row.get("action")).isEqualTo("STOP_MIGRATION"));
            assertThatThrownBy(()->migration(url,"18").migrate()).hasMessageContaining("V18");assertThat(historicalRows(old)).isEqualTo(before);
            assertThat(migration(url,"17").info().current().getVersion().toString()).isEqualTo("17");
            assertThat(old.queryForObject("SELECT to_regprocedure('taxido.booking_lifecycle_violation(uuid)')::text",String.class)).isNull();
        });
    }
    @Test void cleanInstallAndRepeatValidationKeepRestrictedRuntimePrivileges()throws Exception {
        assertThat(flyway.info().current().getVersion().toString()).isEqualTo("61");assertThat(flyway.migrate().migrationsExecuted).isZero();assertThat(flyway.validateWithResult().validationSuccessful).isTrue();
        try(var c=runtime()){
            assertThatThrownBy(()->sql(c,"ALTER TABLE taxido.booking DISABLE TRIGGER booking_lifecycle_receipts")).isInstanceOf(SQLException.class);
            assertThatThrownBy(()->sql(c,"UPDATE taxido.booking SET aborted_at=aborted_at WHERE id=?",ride.id()))
                    .isInstanceOf(SQLException.class).extracting(e->((SQLException)e).getSQLState()).isEqualTo("42501");
        }
    }
    @ParameterizedTest @ValueSource(strings={"DEMO_REJECTED","UNKNOWN","DEMO_AUTHORIZED"})
    void v28CardHistorySurvivesIntentMigrationAndSupportedCancellation(String status)throws Exception {
        withCopy("28",status,(url,old)->{
            String before=old.queryForObject("SELECT jsonb_build_array((SELECT to_jsonb(b) FROM taxido.booking b),(SELECT to_jsonb(p) FROM taxido.payment_record p),(SELECT jsonb_agg(to_jsonb(e) ORDER BY revision) FROM taxido.payment_event e))::text",String.class);
            assertThat(migration(url,null).migrate().migrationsExecuted).isEqualTo(33);
            assertThat(old.queryForObject("SELECT jsonb_build_array((SELECT to_jsonb(b)-'payment_intent_id'-'quote_snapshot_schema_version' FROM taxido.booking b),(SELECT to_jsonb(p)-'intent_id' FROM taxido.payment_record p),(SELECT jsonb_agg(to_jsonb(e) ORDER BY revision) FROM taxido.payment_event e))::text",String.class)).isEqualTo(before);
            assertThat(old.queryForObject("SELECT booking_id FROM taxido.legacy_card_booking",UUID.class)).isEqualTo(ride.id());
            try(var c=DriverManager.getConnection(url,"taxido_app",APP_PASSWORD)) {c.setAutoCommit(false);advance(c,ride,"CANCELLED");c.commit();}
            assertThat(old.queryForObject("SELECT status FROM taxido.booking",String.class)).isEqualTo("CANCELLED");
            assertThat(old.queryForObject("SELECT count(*) FROM taxido.payment_intent",Integer.class)).isZero();
        });
    }

    @Test void v51PreservesStoredReceiptsAndFinancialFactsAndAcceptsTheOldWriterContract() throws Exception {
        withCopy("28","DEMO_AUTHORIZED",(url,old)->{
            var v50=migration(url,"50");
            assertThat(v50.migrate().migrationsExecuted).isEqualTo(22);
            assertThat(v50.info().current().getVersion().toString()).isEqualTo("50");
            String legacyReceipt="""
                    INSERT INTO taxido.booking_creation_idempotency(owner_account_id,operation,key_hash,request_hash,booking_id,created_at,response_snapshot)
                    SELECT owner_account_id,'CREATE_BOOKING_V1',?,?,id,created_at,
                        jsonb_build_object('bookingId',id,'customerId',customer_id,'quoteId',quote_id,'status','SEARCHING',
                            'paymentMethod',payment_method,'createdAt',?,
                            'contact',jsonb_build_object('name',contact_name,'phoneNumber',contact_phone),
                            'price',jsonb_build_object('tariffVersionId',tariff_version_id,'vehicleCategory',vehicle_category,
                                'currency',currency,'netTotal',net_total,'vatTotal',vat_total,'grossTotal',gross_total),'stops','[]'::jsonb)
                    FROM taxido.booking WHERE id=?
                    """;
            byte[] firstKey=new byte[32];
            try(var c=DriverManager.getConnection(url,"taxido_app",APP_PASSWORD)) {
                var runtimeDb=new JdbcTemplate(new SingleConnectionDataSource(c,true));
                runtimeDb.update(legacyReceipt,firstKey,firstKey,CREATED.toString(),ride.id());
                String evidence="""
                        SELECT jsonb_build_array((SELECT snapshot FROM taxido.pricing_quote),
                            (SELECT quote_snapshot FROM taxido.booking),(SELECT response_snapshot FROM taxido.booking_creation_idempotency),
                            (SELECT to_jsonb(p) FROM taxido.payment_record p),(SELECT jsonb_agg(to_jsonb(e) ORDER BY revision) FROM taxido.payment_event e))::text
                        """;
                String before=old.queryForObject(evidence,String.class);
                String constraints="""
                        SELECT conname || ':' || pg_get_constraintdef(oid) FROM pg_constraint
                        WHERE connamespace='taxido'::regnamespace ORDER BY conname,conrelid
                        """;
                var oldConstraints=old.queryForList(constraints,String.class);
                var upgrade=migration(url,"51");
                assertThat(upgrade.migrate().migrationsExecuted).isEqualTo(1);
                upgrade.validate();
                assertThat(upgrade.migrate().migrationsExecuted).isZero();
                assertThat(old.queryForObject(evidence,String.class)).isEqualTo(before);
                assertThat(old.queryForList(constraints,String.class)).containsAll(oldConstraints).hasSize(oldConstraints.size()+3);
                assertThat(old.queryForObject("""
                        SELECT q.snapshot_schema_version=0 AND b.quote_snapshot_schema_version=0 AND r.response_snapshot_schema_version=0
                        FROM taxido.booking b JOIN taxido.pricing_quote q ON q.id=b.quote_id
                        JOIN taxido.booking_creation_idempotency r ON r.booking_id=b.id
                        """,Boolean.class)).isTrue();
                for(String invalid:List.of("UPDATE taxido.pricing_quote SET snapshot_schema_version=2",
                        "UPDATE taxido.booking SET quote_snapshot_schema_version=-1",
                        "UPDATE taxido.booking_creation_idempotency SET response_snapshot_schema_version=2")) {
                    assertThatThrownBy(()->old.execute(invalid)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
                }
                var replay=new BookingRepository(runtimeDb,new tools.jackson.databind.ObjectMapper()).completed(customer,firstKey).orElseThrow();
                assertThat(replay.response().bookingId()).isEqualTo(ride.id());
                assertThat(replay.response().paymentMethod()).isEqualTo("CARD");

                // The V50 runtime writer omits the column when V51 is already applied.
                UUID rollbackQuote=UUID.randomUUID();
                assertThat(runtimeDb.update("""
                        INSERT INTO taxido.pricing_quote(id,owner_account_id,tariff_version_id,created_at,expires_at,currency,net_total,vat_total,gross_total,snapshot)
                        SELECT ?,owner_account_id,tariff_version_id,created_at,expires_at,currency,net_total,vat_total,gross_total,
                            jsonb_set(snapshot,'{quoteId}',to_jsonb(?::text)) FROM taxido.pricing_quote WHERE id=?
                        """,rollbackQuote,rollbackQuote.toString(),ride.quote())).isEqualTo(1);
                assertThat(runtimeDb.queryForObject("SELECT snapshot_schema_version FROM taxido.pricing_quote WHERE id=?",Integer.class,rollbackQuote)).isZero();
            }
        });
    }
    @FunctionalInterface interface Historical {void run(String url,JdbcTemplate old)throws Exception;}
    private void withV17Copy(Historical check)throws Exception {withCopy("17",null,check);}
    private void withCopy(String target,String legacyPayment,Historical check)throws Exception {
        String name="receipt_upgrade_"+UUID.randomUUID().toString().replace("-","");
        try(var bootstrap=DriverManager.getConnection(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword())){
            sql(bootstrap,"CREATE DATABASE "+name+" OWNER taxido_migration");String url="jdbc:postgresql://"+POSTGRES.getHost()+":"+POSTGRES.getMappedPort(5432)+"/"+name;
            PostgisTestContainer.provision(POSTGRES,name);
            try(var c=DriverManager.getConnection(url,"taxido_migration",MIGRATION_PASSWORD)){
                var old=new JdbcTemplate(new SingleConnectionDataSource(c,true));old.execute("CREATE SCHEMA taxido AUTHORIZATION taxido_migration");old.execute("GRANT USAGE ON SCHEMA taxido TO taxido_app");migration(url,target).migrate();c.setAutoCommit(false);
                for(String table:List.of("identity_account","identity_account_role","identity_credentials","customer_profile","driver_profile","vehicle","driver_vehicle_assignment","pricing_tariff_version","pricing_quote","booking","dispatch_offer","dispatch_offer_audit","dispatch_capacity_reservation","booking_transition_audit","dispatch_capacity_release_audit")){
                    String rows=owner.queryForObject("SELECT json_agg(t)::text FROM taxido."+table+" t",String.class);if(rows==null)continue;
                    // New disposable pre-card fixtures; the current source records remain untouched.
                    rows=rows.replaceAll("(\"(?:payment_method|paymentMethod)\"\\s*:\\s*)\"CARD\"","$1\"CASH\"");
                    String columns=String.join(",",old.queryForList("SELECT column_name FROM information_schema.columns WHERE table_schema='taxido' AND table_name=? AND is_generated='NEVER' ORDER BY ordinal_position",String.class,table));
                    String projection=table.equals("booking") && legacyPayment!=null?columns.replace("payment_method","'CARD'"):table.equals("dispatch_capacity_reservation")?columns.replace("status","'ACTIVE'").replace("released_at","NULL::timestamptz").replace("release_reason","NULL::varchar"):columns;
                    old.update("INSERT INTO taxido."+table+"("+columns+") SELECT "+projection+" FROM json_populate_recordset(NULL::taxido."+table+",?::json)",rows);
                }
                for(var row:owner.queryForList("SELECT id,released_at,release_reason FROM taxido.dispatch_capacity_reservation WHERE status='RELEASED'"))old.update("UPDATE taxido.dispatch_capacity_reservation SET status='RELEASED',released_at=?,release_reason=? WHERE id=?",row.get("released_at"),row.get("release_reason"),row.get("id"));
                if(legacyPayment!=null) {
                    UUID payment=UUID.randomUUID(),reference=UUID.randomUUID();
                    old.update("INSERT INTO taxido.payment_record(id,booking_id,method,mode,quote_id,tariff_version_id,amount,currency,status,created_at) SELECT ?,id,'CARD','DEMO',quote_id,tariff_version_id,gross_total,currency,'UNSETTLED',created_at FROM taxido.booking",payment);
                    old.update("INSERT INTO taxido.payment_event VALUES (?,?,0,'CREATE','UNSETTLED',?,'DEMO_ADAPTER',?,?,?)",UUID.randomUUID(),payment,customer,new byte[32],ts(CREATED),reference);
                    old.update("UPDATE taxido.payment_record SET status=?,authorized_at=CASE WHEN ?='DEMO_AUTHORIZED' THEN created_at ELSE NULL END,revision=1 WHERE id=?",legacyPayment,legacyPayment,payment);
                    byte[] key=new byte[32];key[0]=1;
                    old.update("INSERT INTO taxido.payment_event VALUES (?,?,1,'AUTHORIZE',?,?,'DEMO_ADAPTER',?,?,?)",UUID.randomUUID(),payment,legacyPayment,customer,key,ts(CREATED),reference);
                }
                c.commit();c.setAutoCommit(true);check.run(url,old);
            }finally{sql(bootstrap,"DROP DATABASE "+name);}
        }
    }
    private String historicalRows(JdbcTemplate db){return db.queryForObject("SELECT jsonb_build_array((SELECT jsonb_agg(to_jsonb(b) ORDER BY id) FROM taxido.booking b),(SELECT jsonb_agg(to_jsonb(r) ORDER BY id) FROM taxido.dispatch_capacity_reservation r),(SELECT jsonb_agg(to_jsonb(a) ORDER BY id) FROM taxido.booking_transition_audit a),(SELECT jsonb_agg(to_jsonb(q) ORDER BY id) FROM taxido.pricing_quote q),(SELECT jsonb_agg(to_jsonb(a) ORDER BY id) FROM taxido.dispatch_capacity_release_audit a))::text",String.class);}
    private record Ride(UUID id,UUID quote,UUID offer,UUID reservation) { }
}
