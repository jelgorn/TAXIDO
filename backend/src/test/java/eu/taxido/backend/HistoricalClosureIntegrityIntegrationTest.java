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
class HistoricalClosureIntegrityIntegrationTest {
    private static final String APP_PASSWORD=UUID.randomUUID().toString(),MIGRATION_PASSWORD=UUID.randomUUID().toString();
    private static final Instant CREATED=Instant.parse("2026-10-24T10:00:00Z");
    @Container static final PostgreSQLContainer POSTGRES=new PostgisTestContainer()
            .withDatabaseName("taxido_history_test").withUsername("test_bootstrap").withPassword(UUID.randomUUID().toString())
            .withEnv("TAXIDO_DB_APP_PASSWORD",APP_PASSWORD).withEnv("TAXIDO_DB_MIGRATION_PASSWORD",MIGRATION_PASSWORD)
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/00-bootstrap.sh").toAbsolutePath()),"/docker-entrypoint-initdb.d/00-bootstrap.sh")
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/bootstrap.sql").toAbsolutePath()),"/opt/taxido/bootstrap.sql");
    private static SingleConnectionDataSource ownerSource;
    private static JdbcTemplate owner;
    private static Flyway flyway;
    private UUID customer,profile,driverAccount,driver,vehicle,assignment,admin,tariff,otherDriver,otherVehicle;
    private Ride ride;
    @BeforeAll static void migrate() {
        flyway=migration(POSTGRES.getJdbcUrl(),null);assertThat(flyway.migrate().migrationsExecuted).isEqualTo(60);
        ownerSource=new SingleConnectionDataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD,true);owner=new JdbcTemplate(ownerSource);
    }
    @AfterAll static void close() {if(ownerSource!=null)ownerSource.destroy();}
    private static Flyway migration(String url,String target) {
        var configuration=Flyway.configure().dataSource(url,"taxido_migration",MIGRATION_PASSWORD).defaultSchema("taxido").createSchemas(false).cleanDisabled(true);
        if(target!=null)configuration.target(target);return configuration.load();
    }
    @BeforeEach void fixture() throws Exception {
        owner.execute("TRUNCATE taxido.fleet CASCADE");owner.execute("TRUNCATE taxido.pricing_tariff_version CASCADE");owner.execute("TRUNCATE taxido.identity_account CASCADE");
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
    private void advance(String status) throws SQLException {
        try(var c=status.equals("ABORTED")?DriverManager.getConnection(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD):runtime()){
            c.setAutoCommit(false);advance(c,ride,status);c.commit();
        }
    }
    private String snapshot() {return owner.queryForObject("SELECT jsonb_build_array((SELECT jsonb_agg(to_jsonb(b) ORDER BY id) FROM taxido.booking b),(SELECT jsonb_agg(to_jsonb(r) ORDER BY id) FROM taxido.dispatch_capacity_reservation r),(SELECT jsonb_agg(to_jsonb(a) ORDER BY id) FROM taxido.booking_transition_audit a),(SELECT jsonb_agg(to_jsonb(o) ORDER BY id) FROM taxido.dispatch_offer o))::text",String.class);}
    @FunctionalInterface interface Write {void run(Connection c)throws SQLException;}
    private void rejected(boolean immediate,Write action) throws Exception {rejected(immediate,"23514",action);}
    private void rejected(boolean immediate,String state,Write action) throws Exception {
        String before=snapshot();try(var c=runtime()){c.setAutoCommit(false);assertThat(new JdbcTemplate(new SingleConnectionDataSource(c,true)).queryForObject("SELECT current_user",String.class)).isEqualTo("taxido_app");
            try{action.run(c);if(immediate)sql(c,"SET CONSTRAINTS ALL IMMEDIATE");c.commit();fail("Invalid lifecycle transaction committed");}
            catch(SQLException e){assertThat(e.getSQLState()).isEqualTo(state);c.rollback();}
        }assertThat(snapshot()).isEqualTo(before);
    }

    private static final List<String> INTERVALS=List.of("driver_vehicle_assignment","fleet_membership","fleet_driver_affiliation","fleet_vehicle_affiliation");
    private static final List<String> HISTORY=List.of("identity_account","identity_account_role","identity_credentials","customer_profile","driver_profile","vehicle","fleet","driver_vehicle_assignment","fleet_membership","fleet_driver_affiliation","fleet_vehicle_affiliation","driver_administration_audit","fleet_audit","pricing_tariff_version","pricing_quote","booking","dispatch_offer","dispatch_offer_audit","dispatch_capacity_reservation","booking_transition_audit","dispatch_capacity_release_audit");
    private UUID interval(String table) {
        if(table.equals("driver_vehicle_assignment"))return assignment;
        UUID fleet=UUID.randomUUID(),id=UUID.randomUUID();
        owner.update("INSERT INTO taxido.fleet VALUES (?,'History Fixture',true,?,?)",fleet,ts(CREATED),ts(CREATED));
        String resource=table.equals("fleet_membership")?"account_id":table.equals("fleet_driver_affiliation")?"driver_id":"vehicle_id";
        owner.update("INSERT INTO taxido."+table+"(id,fleet_id,"+resource+",started_by,started_at"+(table.equals("fleet_membership")?",role":"")+") VALUES (?,?,?,?,?"+(table.equals("fleet_membership")?",'MANAGER'":"")+")",id,fleet,table.equals("fleet_membership")?customer:table.equals("fleet_driver_affiliation")?driver:vehicle,admin,ts(CREATED));return id;
    }
    private void end(Connection c,String table,UUID id)throws SQLException {sql(c,"UPDATE taxido."+table+" SET ended_at=?,ended_by=? WHERE id=?",ts(CREATED.plusSeconds(4)),admin,id);}
    private void end(String table,UUID id)throws SQLException {try(var c=runtime()){c.setAutoCommit(false);end(c,table,id);c.commit();}}
    private UUID newInterval(Connection c,String table,UUID old)throws SQLException {
        UUID id=UUID.randomUUID();String columns=table.equals("driver_vehicle_assignment")?"driver_id,vehicle_id,assigned_by,assigned_at":
            "fleet_id,"+(table.equals("fleet_membership")?"account_id,role":table.equals("fleet_driver_affiliation")?"driver_id":"vehicle_id")+",started_by,started_at";
        String projected=columns.replace(table.equals("driver_vehicle_assignment")?"assigned_at":"started_at","?::timestamptz");
        sql(c,"INSERT INTO taxido."+table+"(id,"+columns+") SELECT ?,"+projected+" FROM taxido."+table+" WHERE id=?",id,ts(CREATED.plusSeconds(5)),old);return id;
    }
    static java.util.stream.Stream<org.junit.jupiter.params.provider.Arguments> intervalMutations() {
        return INTERVALS.stream().flatMap(t->List.of("reopen","time","actor","identity","start").stream().map(m->org.junit.jupiter.params.provider.Arguments.of(t,m)));
    }
    @ParameterizedTest @org.junit.jupiter.params.provider.MethodSource("intervalMutations")
    void runtimeCannotRewriteClosedInterval(String table,String mutation)throws Exception {
        UUID id=interval(table);end(table,id);String update=switch(mutation){
            case "reopen"->"ended_at=NULL,ended_by=NULL";case "time"->"ended_at=ended_at+interval '1 second'";
            case "actor"->"ended_by='"+customer+"'";case "identity"->table.equals("fleet_membership")?"account_id='"+driverAccount+"'":table.equals("fleet_driver_affiliation")?"driver_id='"+otherDriver+"'":"vehicle_id='"+otherVehicle+"'";
            default->(table.equals("driver_vehicle_assignment")?"assigned_at":"started_at")+"="+(table.equals("driver_vehicle_assignment")?"assigned_at":"started_at")+"+interval '1 second'";};
        String before=history(owner);rejected(true,List.of("identity","start").contains(mutation)?"42501":"23514",c->sql(c,"UPDATE taxido."+table+" SET "+update+" WHERE id=?",id));assertThat(history(owner)).isEqualTo(before);
    }
    @ParameterizedTest @ValueSource(strings={"driver_vehicle_assignment","fleet_membership","fleet_driver_affiliation","fleet_vehicle_affiliation"})
    void firstCloseNewIntervalAndIdenticalNoopRemainLegal(String table)throws Exception {
        UUID id=interval(table);rejected(false,"23505",c->newInterval(c,table,id));
        try(var c=runtime()){c.setAutoCommit(false);end(c,table,id);sql(c,"UPDATE taxido."+table+" SET ended_at=ended_at,ended_by=ended_by WHERE id=?",id);UUID next=newInterval(c,table,id);sql(c,"SET CONSTRAINTS ALL IMMEDIATE");c.commit();
            assertThat(owner.queryForObject("SELECT ended_at IS NULL FROM taxido."+table+" WHERE id=?",Boolean.class,next)).isTrue();}
        assertThat(owner.queryForObject("SELECT ended_at FROM taxido."+table+" WHERE id=?",Timestamp.class,id)).isEqualTo(ts(CREATED.plusSeconds(4)));
    }
    @ParameterizedTest @ValueSource(strings={"driver_vehicle_assignment","fleet_membership","fleet_driver_affiliation","fleet_vehicle_affiliation"})
    void intervalIdentityGuardAlsoProtectsSchemaOwner(String table)throws Exception {
        UUID id=interval(table);String before=history(owner);
        assertThatThrownBy(()->owner.update("UPDATE taxido."+table+" SET id=? WHERE id=?",UUID.randomUUID(),id)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class).hasMessageContaining("Historical interval identity");
        assertThat(history(owner)).isEqualTo(before);
    }
    private void terminalOffer(String status)throws Exception {
        if(status.equals("ACCEPTED")){advance("ASSIGNED");return;}
        try(var c=runtime()){c.setAutoCommit(false);closeOffer(c,status);c.commit();}
    }
    private void closeOffer(Connection c,String status)throws SQLException {
        boolean declined=status.equals("DECLINED");int seconds=status.equals("EXPIRED")?120:1;
        String reason=declined?"DRIVER_DECLINED":status.equals("EXPIRED")?"OFFER_TTL_ELAPSED":"BOOKING_NOT_READY";
        sql(c,"UPDATE taxido.dispatch_offer SET status=?,closed_at=?,responded_at=?,reason_code=? WHERE id=?",status,ts(CREATED.plusSeconds(seconds)),declined?ts(CREATED.plusSeconds(seconds)):null,reason,ride.offer());
        sql(c,"INSERT INTO taxido.dispatch_offer_audit(id,offer_id,driver_id,previous_state,new_state,actor_type,actor_driver_id,occurred_at,reason_code) VALUES (?,?,?,'OFFERED',?,?,?,?,?)",UUID.randomUUID(),ride.offer(),driver,status,declined?"DRIVER":"SYSTEM",declined?driver:null,ts(CREATED.plusSeconds(seconds)),reason);
    }
    static java.util.stream.Stream<org.junit.jupiter.params.provider.Arguments> offerMutations() {
        return List.of("ACCEPTED","DECLINED","EXPIRED","REVOKED").stream().flatMap(s->List.of("time","reopen","otherTerminal","checked","reason").stream().map(m->org.junit.jupiter.params.provider.Arguments.of(s,m)));
    }
    @ParameterizedTest @org.junit.jupiter.params.provider.MethodSource("offerMutations")
    void runtimeCannotRewriteTerminalOffer(String status,String mutation)throws Exception {
        terminalOffer(status);String before=history(owner);String update=switch(mutation){
            case "time"->"responded_at=responded_at+interval '1 second',closed_at=closed_at+interval '1 second'";
            case "reopen"->"status='OFFERED',responded_at=NULL,closed_at=NULL,reason_code=NULL";
            case "otherTerminal"->status.equals("DECLINED")?"status='REVOKED',responded_at=NULL,closed_at=created_at+interval '1 second',reason_code='BOOKING_NOT_READY'":"status='DECLINED',responded_at=created_at+interval '1 second',closed_at=created_at+interval '1 second',reason_code='DRIVER_DECLINED'";
            case "checked"->"last_checked_at=created_at+interval '1 second'";default->"reason_code='CAPACITY_UNAVAILABLE'";};
        rejected(false,c->sql(c,"UPDATE taxido.dispatch_offer SET "+update+" WHERE id=?",ride.offer()));assertThat(history(owner)).isEqualTo(before);
    }
    @ParameterizedTest @ValueSource(strings={"responded_at","closed_at"})
    void acceptedIndividualTimestampCannotBeRewritten(String field)throws Exception {terminalOffer("ACCEPTED");rejected(true,c->sql(c,"UPDATE taxido.dispatch_offer SET "+field+"="+field+"+interval '1 second' WHERE id=?",ride.offer()));}
    @ParameterizedTest @ValueSource(strings={"id","booking_id","driver_id","vehicle_id","assignment_id","created_at","expires_at","route_preview","vehicle_category"})
    void runtimeCannotRewriteOfferContext(String field)throws Exception {terminalOffer("ACCEPTED");rejected(false,"42501",c->sql(c,"UPDATE taxido.dispatch_offer SET "+field+"="+field+" WHERE id=?",ride.offer()));}
    @ParameterizedTest @ValueSource(strings={"id","booking_id","driver_id","vehicle_id","assignment_id","created_at","expires_at","route_preview","vehicle_category"})
    void offerContextGuardAlsoProtectsSchemaOwner(String field)throws Exception {
        String value=field.endsWith("_at")?field+"+interval '1 second'":field.equals("route_preview")?"'[{}, {}, {}]'::jsonb":field.equals("vehicle_category")?"'BUSINESS'":"'"+UUID.randomUUID()+"'::uuid";
        String before=history(owner);assertThatThrownBy(()->owner.execute("UPDATE taxido.dispatch_offer SET "+field+"="+value+" WHERE id='"+ride.offer()+"'")).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class).hasMessageContaining("original offer context");assertThat(history(owner)).isEqualTo(before);
    }
    @ParameterizedTest @ValueSource(strings={"ACCEPTED","DECLINED","EXPIRED","REVOKED"})
    void firstOfferCloseAndIdenticalNoopRemainLegal(String state)throws Exception {
        terminalOffer(state);String before=history(owner);try(var c=runtime()){c.setAutoCommit(false);sql(c,"UPDATE taxido.dispatch_offer SET status=status,responded_at=responded_at,closed_at=closed_at,last_checked_at=last_checked_at WHERE id=?",ride.offer());sql(c,"SET CONSTRAINTS ALL IMMEDIATE");c.commit();}assertThat(history(owner)).isEqualTo(before);
    }
    @Test void offeredTechnicalCheckKeepsOriginalTimeRulesAndPrivileges()throws Exception {
        try(var c=runtime()){c.setAutoCommit(false);sql(c,"UPDATE taxido.dispatch_offer SET last_checked_at=? WHERE id=?",ts(CREATED.plusSeconds(1)),ride.offer());c.commit();}
        rejected(false,c->sql(c,"UPDATE taxido.dispatch_offer SET last_checked_at=created_at-interval '1 second' WHERE id=?",ride.offer()));
        try(var c=runtime()){assertThatThrownBy(()->sql(c,"ALTER TABLE taxido.dispatch_offer DISABLE TRIGGER dispatch_offer_history_guard")).isInstanceOf(SQLException.class);}
        assertThat(owner.queryForObject("SELECT count(*) FROM pg_proc WHERE pronamespace='taxido'::regnamespace AND proname IN ('guard_historical_interval_closure','guard_dispatch_offer_history') AND prosecdef",Integer.class)).isZero();
        assertThat(flyway.info().current().getVersion().toString()).isEqualTo("60");assertThat(flyway.migrate().migrationsExecuted).isZero();assertThat(flyway.validateWithResult().validationSuccessful).isTrue();
    }
    @ParameterizedTest @ValueSource(strings={"ASSIGNED","ARRIVED","IN_PROGRESS","COMPLETED","ABORTED"})
    void rejectedAcceptedRewriteKeepsV18ReceiptsAndSnapshotsValid(String phase)throws Exception {
        advance(phase);String before=history(owner);rejected(false,c->sql(c,"UPDATE taxido.dispatch_offer SET responded_at=responded_at+interval '1 second',closed_at=closed_at+interval '1 second' WHERE id=?",ride.offer()));
        assertThat(owner.queryForObject("SELECT taxido.booking_lifecycle_violation(?)",String.class,ride.id())).isNull();assertThat(history(owner)).isEqualTo(before);
    }
    @Test void rejectedRewriteRollsBackEarlierTechnicalUpdateInSameTransaction()throws Exception {
        end("driver_vehicle_assignment",assignment);String before=history(owner);
        rejected(false,c->{sql(c,"UPDATE taxido.dispatch_offer SET last_checked_at=? WHERE id=?",ts(CREATED.plusSeconds(1)),ride.offer());
            sql(c,"UPDATE taxido.driver_vehicle_assignment SET ended_at=NULL,ended_by=NULL WHERE id=?",assignment);});
        assertThat(history(owner)).isEqualTo(before);
    }
    @ParameterizedTest @ValueSource(strings={"OFFERED","DECLINED","EXPIRED","REVOKED","ASSIGNED","ARRIVED","IN_PROGRESS","COMPLETED","ABORTED","legacyCompleted","legacyAborted","legacyReleased"})
    void v18ToV19PreservesClosuresAndNullHistory(String state)throws Exception {
        if(List.of("DECLINED","EXPIRED","REVOKED").contains(state))terminalOffer(state);
        else if(!List.of("OFFERED","legacyCompleted").contains(state))advance(List.of("legacyAborted","legacyReleased").contains(state)?"ASSIGNED":state);
        for(String table:INTERVALS){UUID previous=interval(table);end(table,previous);try(var c=runtime()){c.setAutoCommit(false);newInterval(c,table,previous);c.commit();}}
        withV18Copy(state,(url,old)->{
            String before=history(old),contract=schemaContract(old);var preflight=old.queryForList(Files.readString(Path.of("../docs/migration/stabilization-f03-preflight.sql")));
            assertThat(preflight).noneSatisfy(row->assertThat(row.get("action")).isEqualTo("STOP_MIGRATION"));
            var upgrade=migration(url,"19");assertThat(upgrade.migrate().migrationsExecuted).isEqualTo(1);assertThat(upgrade.info().current().getVersion().toString()).isEqualTo("19");
            assertThat(upgrade.validateWithResult().validationSuccessful).isTrue();assertThat(upgrade.migrate().migrationsExecuted).isZero();assertThat(history(old)).isEqualTo(before);assertThat(schemaContract(old)).isEqualTo(contract);
            try(var c=DriverManager.getConnection(url,"taxido_app",APP_PASSWORD)){assertThatThrownBy(()->sql(c,"UPDATE taxido.driver_vehicle_assignment SET ended_at=NULL,ended_by=NULL WHERE id=?",assignment)).isInstanceOf(SQLException.class);}
        });
    }
    @ParameterizedTest @ValueSource(strings={"offerTime","assignmentReopen"})
    void corruptedV18HistoryStopsMigrationWithoutRepair(String corruption)throws Exception {
        advance("ASSIGNED");end("driver_vehicle_assignment",assignment);
        withV18Copy("valid",(url,old)->{
            if(corruption.equals("offerTime"))old.update("UPDATE taxido.dispatch_offer SET responded_at=responded_at+interval '1 second',closed_at=closed_at+interval '1 second' WHERE id=?",ride.offer());
            else {old.update("INSERT INTO taxido.driver_administration_audit(id,driver_id,operation,new_state,new_online,actor_account_id,occurred_at,vehicle_id,assignment_id) VALUES (?,?,'END_ASSIGNMENT','APPROVED',true,?,?,?,?)",UUID.randomUUID(),driver,admin,ts(CREATED.plusSeconds(4)),vehicle,assignment);old.update("UPDATE taxido.driver_vehicle_assignment SET ended_at=NULL,ended_by=NULL WHERE id=?",assignment);}
            String before=history(old);assertThat(old.queryForList(Files.readString(Path.of("../docs/migration/stabilization-f03-preflight.sql")))).anySatisfy(row->assertThat(row.get("action")).isEqualTo("STOP_MIGRATION"));
            assertThatThrownBy(()->migration(url,"19").migrate()).hasMessageContaining("V19");assertThat(migration(url,"18").info().current().getVersion().toString()).isEqualTo("18");assertThat(history(old)).isEqualTo(before);
            assertThat(old.queryForObject("SELECT to_regprocedure('taxido.guard_dispatch_offer_history()')::text",String.class)).isNull();
        });
    }
    @ParameterizedTest @ValueSource(strings={"ASSIGNED","COMPLETED","ABORTED","legacyReleased"})
    void v19ToV20KeepsBusinessHistoryAndGuardsWithReducedRuntimeRights(String state)throws Exception {
        advance(state.equals("legacyReleased")?"ASSIGNED":state);
        for(String table:INTERVALS)end(table,interval(table));
        withV18Copy(state,(url,old)->{
            migration(url,"19").migrate();String before=history(old);
            var upgrade=migration(url,null);assertThat(upgrade.migrate().migrationsExecuted).isEqualTo(41);
            assertThat(upgrade.info().current().getVersion().toString()).isEqualTo("60");assertThat(upgrade.validateWithResult().validationSuccessful).isTrue();
            for(String table:List.of("dispatch_ride_snapshot","driver_profile_image","booking_driver_rating"))assertThat(old.queryForObject("SELECT count(*) FROM taxido."+table,Integer.class)).isZero();
            assertThat(history(old)).isEqualTo(before);assertThat(old.queryForObject("SELECT count(*) FROM taxido.booking WHERE payment_intent_id IS NOT NULL",Integer.class)).isZero();assertThat(upgrade.migrate().migrationsExecuted).isZero();
            try(var c=DriverManager.getConnection(url,"taxido_app",APP_PASSWORD)){
                assertThatThrownBy(()->sql(c,"INSERT INTO taxido.identity_account_role VALUES (?,'ADMIN')",customer)).isInstanceOf(SQLException.class);
                assertThatThrownBy(()->sql(c,"UPDATE taxido.driver_vehicle_assignment SET ended_at=NULL,ended_by=NULL WHERE id=?",assignment)).isInstanceOf(SQLException.class);
                if(!state.equals("legacyReleased"))assertThat(new JdbcTemplate(new SingleConnectionDataSource(c,true)).queryForObject("SELECT taxido.booking_lifecycle_violation(?)",String.class,ride.id())).isNull();
            }
        });
    }
    @ParameterizedTest @ValueSource(strings={"driver_vehicle_assignment","fleet_membership"})
    void concurrentCloseAllowsNewIntervalAfterUniqueIndexWait(String table)throws Exception {
        UUID id=interval(table);var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var pid=new java.util.concurrent.atomic.AtomicInteger();
        try(var pool=Executors.newFixedThreadPool(2)){
            var first=pool.submit(()->{try(var c=runtime()){c.setAutoCommit(false);end(c,table,id);pid.set(new JdbcTemplate(new SingleConnectionDataSource(c,true)).queryForObject("SELECT pg_backend_pid()",Integer.class));entered.countDown();assertThat(release.await(10,TimeUnit.SECONDS)).isTrue();c.commit();}return true;});
            assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();var next=pool.submit(()->{try(var c=runtime()){c.setAutoCommit(false);UUID created=newInterval(c,table,id);c.commit();return created;}});
            try{awaitBlocked(pid.get());}finally{release.countDown();}assertThat(first.get(10,TimeUnit.SECONDS)).isTrue();assertThat(next.get(10,TimeUnit.SECONDS)).isNotEqualTo(id);
        }finally{release.countDown();}
        assertThat(owner.queryForObject("SELECT count(*) FROM taxido."+table+" WHERE ended_at IS NULL",Integer.class)).isEqualTo(1);
    }
    @ParameterizedTest @ValueSource(strings={"DECLINED","EXPIRED"})
    void concurrentTerminalWriterCannotOverwriteCommittedAcceptance(String state)throws Exception {
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var pid=new java.util.concurrent.atomic.AtomicInteger();
        try(var pool=Executors.newFixedThreadPool(2)){
            var first=pool.submit(()->{try(var c=runtime()){c.setAutoCommit(false);advance(c,ride,"ASSIGNED");pid.set(new JdbcTemplate(new SingleConnectionDataSource(c,true)).queryForObject("SELECT pg_backend_pid()",Integer.class));entered.countDown();assertThat(release.await(10,TimeUnit.SECONDS)).isTrue();c.commit();}return true;});
            assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();var next=pool.submit(()->{try(var c=runtime()){c.setAutoCommit(false);try{closeOffer(c,state);c.commit();return "unexpected commit";}catch(SQLException e){c.rollback();return e.getSQLState();}}});
            try{awaitBlocked(pid.get());}finally{release.countDown();}assertThat(first.get(10,TimeUnit.SECONDS)).isTrue();assertThat(next.get(10,TimeUnit.SECONDS)).isEqualTo("23514");
        }finally{release.countDown();}
        assertThat(owner.queryForObject("SELECT status FROM taxido.dispatch_offer WHERE id=?",String.class,ride.offer())).isEqualTo("ACCEPTED");assertThat(owner.queryForObject("SELECT taxido.booking_lifecycle_violation(?)",String.class,ride.id())).isNull();assertThat(owner.queryForObject("SELECT count(*) FROM taxido.dispatch_offer_audit",Integer.class)).isEqualTo(2);
    }
    private void awaitBlocked(int pid)throws Exception {
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);boolean blocked=false;
        while(System.nanoTime()<deadline){blocked=Boolean.TRUE.equals(owner.queryForObject("SELECT EXISTS (SELECT 1 FROM pg_stat_activity WHERE datname=current_database() AND ?=ANY(pg_blocking_pids(pid)))",Boolean.class,pid));if(blocked)break;LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));}assertThat(blocked).isTrue();
    }
    private String history(JdbcTemplate db){return HISTORY.stream().map(t->{
        // V23 adds only NULL to historical offer audits; every pre-existing value and any non-null backfill remain compared.
        String row=t.equals("dispatch_offer_audit")?"CASE WHEN to_jsonb(t)->'actor_account_id'='null'::jsonb THEN to_jsonb(t)-'actor_account_id' ELSE to_jsonb(t) END":"to_jsonb(t)";
        if(t.equals("booking"))row="to_jsonb(t)-array_remove(ARRAY[CASE WHEN to_jsonb(t)->'payment_intent_id'='null'::jsonb THEN 'payment_intent_id' END,CASE WHEN to_jsonb(t)->'quote_snapshot_schema_version'='0'::jsonb THEN 'quote_snapshot_schema_version' END],NULL)";
        if(t.equals("pricing_tariff_version"))row="CASE WHEN to_jsonb(t)->'set_member'='false'::jsonb THEN to_jsonb(t)-'set_member' ELSE to_jsonb(t) END";
        if(t.equals("pricing_quote"))row="CASE WHEN to_jsonb(t)->'snapshot_schema_version'='0'::jsonb THEN to_jsonb(t)-'snapshot_schema_version' ELSE to_jsonb(t) END";
        if(t.equals("driver_profile"))row="CASE WHEN to_jsonb(t)->'display_name'='null'::jsonb AND to_jsonb(t)->'image_id'='null'::jsonb THEN to_jsonb(t)-'display_name'-'image_id' ELSE to_jsonb(t) END";
        if(t.equals("vehicle"))row="CASE WHEN to_jsonb(t)->'color'='null'::jsonb THEN to_jsonb(t)-'color' ELSE to_jsonb(t) END";
        if(t.equals("dispatch_offer"))row="CASE WHEN to_jsonb(t)->'automatic'='false'::jsonb THEN to_jsonb(t)-'automatic' ELSE to_jsonb(t) END";
        if(t.equals("dispatch_capacity_release_audit"))row="CASE WHEN to_jsonb(t)->'driver_abort'='false'::jsonb THEN to_jsonb(t)-'driver_abort' ELSE to_jsonb(t) END";
        return db.queryForObject("SELECT jsonb_agg("+row+" ORDER BY ("+row+")::text)::text FROM taxido."+t+" t",String.class);
    }).toList().toString();}
    private String schemaContract(JdbcTemplate db){return db.queryForObject("SELECT jsonb_build_array((SELECT jsonb_agg(to_jsonb(p) ORDER BY to_jsonb(p)::text) FROM information_schema.column_privileges p WHERE table_schema='taxido' AND grantee='taxido_app'),(SELECT jsonb_agg(to_jsonb(p) ORDER BY to_jsonb(p)::text) FROM information_schema.table_privileges p WHERE table_schema='taxido' AND grantee='taxido_app'),(SELECT jsonb_agg(to_jsonb(i) ORDER BY indexname) FROM pg_indexes i WHERE schemaname='taxido'))::text",String.class);}
    @FunctionalInterface interface Historical {void run(String url,JdbcTemplate old)throws Exception;}
    private void withV18Copy(String legacy,Historical check)throws Exception {
        String name="receipt_upgrade_"+UUID.randomUUID().toString().replace("-","");
        try(var bootstrap=DriverManager.getConnection(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword())){
            sql(bootstrap,"CREATE DATABASE "+name+" OWNER taxido_migration");String url="jdbc:postgresql://"+POSTGRES.getHost()+":"+POSTGRES.getMappedPort(5432)+"/"+name;
            PostgisTestContainer.provision(POSTGRES,name);
            try(var c=DriverManager.getConnection(url,"taxido_migration",MIGRATION_PASSWORD)){
                var old=new JdbcTemplate(new SingleConnectionDataSource(c,true));old.execute("CREATE SCHEMA taxido AUTHORIZATION taxido_migration");old.execute("GRANT USAGE ON SCHEMA taxido TO taxido_app");migration(url,legacy.equals("legacyReleased")?"15":"17").migrate();c.setAutoCommit(false);
                for(String table:HISTORY){
                    String rows=owner.queryForObject("SELECT json_agg(t)::text FROM taxido."+table+" t",String.class);if(rows==null)continue;
                    // New disposable pre-card fixtures; the current source records remain untouched.
                    rows=rows.replaceAll("(\"(?:payment_method|paymentMethod)\"\\s*:\\s*)\"CARD\"","$1\"CASH\"");
                    String columns=String.join(",",old.queryForList("SELECT column_name FROM information_schema.columns WHERE table_schema='taxido' AND table_name=? AND is_generated='NEVER' ORDER BY ordinal_position",String.class,table));
                    String projection=table.equals("dispatch_capacity_reservation")?columns.replace("status","'ACTIVE'").replace("released_at","NULL::timestamptz").replace("release_reason","NULL::varchar"):columns;
                    old.update("INSERT INTO taxido."+table+"("+columns+") SELECT "+projection+" FROM json_populate_recordset(NULL::taxido."+table+",?::json)",rows);
                }
                for(var row:owner.queryForList("SELECT id,released_at,release_reason FROM taxido.dispatch_capacity_reservation WHERE status='RELEASED'"))old.update("UPDATE taxido.dispatch_capacity_reservation SET status='RELEASED',released_at=?,release_reason=? WHERE id=?",row.get("released_at"),row.get("release_reason"),row.get("id"));
                c.commit();c.setAutoCommit(true);
                if(legacy.equals("legacyCompleted") || legacy.equals("legacyAborted"))old.update("UPDATE taxido.booking SET status=? WHERE id=?",legacy.equals("legacyCompleted")?"COMPLETED":"ABORTED",ride.id());
                if(legacy.equals("legacyReleased")){old.update("UPDATE taxido.dispatch_capacity_reservation SET status='RELEASED',released_at=? WHERE id=?",ts(CREATED.plusSeconds(4)),ride.reservation());old.update("UPDATE taxido.booking SET status='COMPLETED' WHERE id=?",ride.id());}
                migration(url,"18").migrate();check.run(url,old);
            }finally{sql(bootstrap,"DROP DATABASE "+name);}
        }
    }
    private record Ride(UUID id,UUID quote,UUID offer,UUID reservation) { }
}
