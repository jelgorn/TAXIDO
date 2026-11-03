package eu.taxido.backend;

import java.math.BigDecimal;
import java.net.HttpCookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import eu.taxido.backend.bookings.application.BookingService;
import eu.taxido.backend.identity.infrastructure.TokenSecrets;
import eu.taxido.backend.identity.infrastructure.WebCookiePolicy;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;

@Testcontainers
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles("test")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(AdminDispatchOfferIntegrationTest.Configuration.class)
class AdminDispatchOfferIntegrationTest {
    private static final String PASSWORD="Booking-integration-password",APP_PASSWORD=UUID.randomUUID().toString(),MIGRATION_PASSWORD=UUID.randomUUID().toString();
    private static final String API="/api/v1/bookings",TARIFFS="/api/v1/admin/pricing/tariffs";
    private static final OsrmMock OSRM=new OsrmMock();
    private static Path coverage;
    private static Flyway flyway;
    @Container static final PostgreSQLContainer POSTGRES=new PostgreSQLContainer("postgres:17.11-alpine")
            .withDatabaseName("taxido_i14_command_test").withUsername("test_bootstrap").withPassword(UUID.randomUUID().toString())
            .withEnv("TAXIDO_DB_APP_PASSWORD",APP_PASSWORD).withEnv("TAXIDO_DB_MIGRATION_PASSWORD",MIGRATION_PASSWORD)
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/00-bootstrap.sh").toAbsolutePath()),"/docker-entrypoint-initdb.d/00-bootstrap.sh")
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/bootstrap.sql").toAbsolutePath()),"/opt/taxido/bootstrap.sql");
    @DynamicPropertySource static void configure(DynamicPropertyRegistry registry) throws Exception {
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD).defaultSchema("taxido").createSchemas(false).target("11").load().migrate();
        flyway=Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD).defaultSchema("taxido").createSchemas(false).load();
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(19);
        coverage=Files.createTempDirectory(Path.of("target").toAbsolutePath(),"booking-test-").resolve("coverage.json");
        Files.writeString(coverage,"""
                {"approvalReference":"ISOLATED_BOOKING_TEST","cells":[{"regionCode":"TEST","municipalityCode":"TEST_CITY",
                "minLatitude":48,"maxLatitude":49,"minLongitude":17,"maxLongitude":18}]}
                """);
        registry.add("taxido.dispatch.offers.enabled",()->true);registry.add("taxido.dispatch.offers.ttl",()->"PT2M");registry.add("taxido.dispatch.offers.batch-size",()->2);
        registry.add("taxido.bookings.search.enabled",()->true);registry.add("taxido.bookings.search.timeout",()->"PT10M");
        registry.add("spring.datasource.url",POSTGRES::getJdbcUrl);registry.add("spring.datasource.password",()->APP_PASSWORD);
        registry.add("taxido.pricing.routing.provider",()->"OSRM");
        registry.add("taxido.pricing.osrm.enabled",()->true);registry.add("taxido.pricing.osrm.base-url",OSRM::origin);
        registry.add("taxido.pricing.osrm.allowed-addresses",()->"127.0.0.1");registry.add("taxido.pricing.osrm.allow-loopback",()->true);
        registry.add("taxido.pricing.osrm.coverage-file",()->coverage.toString());registry.add("taxido.pricing.osrm.requests-per-minute",()->600);
    }
    @MockitoSpyBean private JdbcTemplate runtime;
    @MockitoSpyBean private eu.taxido.backend.dispatch.application.DispatchPolicy dispatchPolicy;
    @Autowired private PasswordEncoder passwords;
    @Autowired private TokenSecrets tokens;
    @Autowired private WebCookiePolicy cookies;
    @Autowired private ObjectMapper mapper;
    @Autowired private MutableClock clock;
    @Autowired private BookingService bookings;
    @Autowired private eu.taxido.backend.dispatch.application.DispatchService dispatch;
    @MockitoSpyBean private eu.taxido.backend.dispatch.repository.DispatchRepository offers;
    @Autowired private eu.taxido.backend.drivers.application.DriverService drivers;
    @Autowired private org.springframework.transaction.support.TransactionTemplate transactions;
    @Autowired private ResponseGate responseGate;
    @LocalServerPort private int port;
    private JdbcTemplate migration;
    private Actor admin,customer,other,driver;
    private String tariffId,quote,bookingId;
    private UUID driverId,vehicleId;
    private static final String OFFERS="/api/v1/drivers/me/offers";
    private final Map<String,String> jar=new LinkedHashMap<>();
    @BeforeEach void fixture() throws Exception {
        migration=new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD));
        migration.execute("TRUNCATE taxido.pricing_tariff_version CASCADE");migration.execute("TRUNCATE taxido.identity_account CASCADE");migration.execute("TRUNCATE taxido.identity_rate_limit");
        OSRM.reset();jar.clear();clock.now=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);String hash=passwords.encode(PASSWORD);
        admin=seed("admin@example.test","ADMIN",hash);customer=seed("customer@example.test","CUSTOMER",hash);other=seed("other@example.test","CUSTOMER",hash);driver=seed("driver@example.test","DRIVER",hash);
        for(Actor actor:List.of(customer,other)) assertThat(post("/api/v1/customers/me",Map.of("firstName","Test","lastName","Customer","phoneNumber","+421900123456"),actor,null).statusCode()).isEqualTo(201);
        var draft=new HashMap<String,Object>();draft.put("versionNumber",1);draft.put("serviceType","TAXI");draft.put("vehicleCategory","ECONOMY");draft.put("currency","EUR");
        draft.put("perKmNet",1);draft.put("outsidePerKmNet",new BigDecimal("1.5"));draft.put("minimumNet",0);draft.put("vatPercent",23);
        draft.put("validFrom",clock.now.minusSeconds(60));draft.put("validUntil",clock.now.plusSeconds(3600));
        var created=post(TARIFFS,draft,admin,null);assertThat(created.statusCode()).isEqualTo(201);tariffId=tree(created).get("id").asString();
        assertThat(post(TARIFFS+"/"+tariffId+"/activate",null,admin,null).statusCode()).isEqualTo(200);quote=createQuote(customer,false);
        bookingId=tree(create(quote,key(),customer)).get("bookingId").asString();driverId=readyDriver(driver,"BA123AB");vehicleId=drivers.dispatchCandidate(driverId).vehicleId();
    }
    @AfterAll static void stop() throws Exception {OSRM.close();if(coverage!=null) {Files.deleteIfExists(coverage);Files.deleteIfExists(coverage.getParent());}}


    private static final String COMMAND="/api/v1/admin/dispatch/offers",QUEUE="/api/v1/admin/dispatch/queue";
    private String candidatesPath(){return QUEUE+"/"+bookingId+"/candidates";}
    private HttpResponse<String> command(Actor actor)throws Exception {return post(COMMAND,Map.of("bookingId",bookingId,"driverId",driverId),actor,null);}
    @ParameterizedTest @ValueSource(strings={"OFFERED","DECLINED","EXPIRED","REVOKED"})
    void v22UpgradePreservesSystemAndDriverHistory(String state)throws Exception {
        var trusted=offer();
        if(state.equals("DECLINED"))post(OFFERS+"/"+trusted.offerId()+"/decline",Map.of(),driver,null);
        if(state.equals("EXPIRED")){clock.now=clock.now.plusSeconds(120);dispatch.reconcileBatch();}
        if(state.equals("REVOKED")){presence(driver,false);dispatch.reconcileBatch();}
        String name="i14_upgrade_"+UUID.randomUUID().toString().replace("-","");
        try(var bootstrap=java.sql.DriverManager.getConnection(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword())) {
            try(var statement=bootstrap.createStatement()){statement.execute("CREATE DATABASE "+name+" OWNER taxido_migration");statement.execute("REVOKE ALL ON DATABASE "+name+" FROM PUBLIC");statement.execute("GRANT CONNECT ON DATABASE "+name+" TO taxido_app");}
            String url="jdbc:postgresql://"+POSTGRES.getHost()+":"+POSTGRES.getMappedPort(5432)+"/"+name;
            try {
                var old=new JdbcTemplate(new DriverManagerDataSource(url,"taxido_migration",MIGRATION_PASSWORD));old.execute("CREATE SCHEMA taxido AUTHORIZATION taxido_migration");old.execute("GRANT USAGE ON SCHEMA taxido TO taxido_app");
                Flyway.configure().dataSource(url,"taxido_migration",MIGRATION_PASSWORD).defaultSchema("taxido").createSchemas(false).target("22").load().migrate();
                var tx=new org.springframework.transaction.support.TransactionTemplate(new org.springframework.jdbc.datasource.DataSourceTransactionManager(old.getDataSource()));
                tx.executeWithoutResult(t->{
                    for(String table:List.of("identity_account","identity_account_role","identity_credentials","customer_profile","driver_profile","vehicle","driver_vehicle_assignment","pricing_tariff_version","pricing_quote","booking","booking_stop","booking_transition_audit","dispatch_offer","dispatch_offer_audit")) {
                        String rows=migration.queryForObject("SELECT json_agg(t)::text FROM taxido."+table+" t",String.class);if(rows==null)continue;
                        String columns=String.join(",",old.queryForList("SELECT column_name FROM information_schema.columns WHERE table_schema='taxido' AND table_name=? AND is_generated='NEVER' ORDER BY ordinal_position",String.class,table));
                        old.update("INSERT INTO taxido."+table+"("+columns+") SELECT "+columns+" FROM json_populate_recordset(NULL::taxido."+table+",?::json)",rows);
                    }
                });
                String before=old.queryForObject("SELECT jsonb_agg(to_jsonb(a) ORDER BY id)::text FROM taxido.dispatch_offer_audit a",String.class);
                var upgrade=Flyway.configure().dataSource(url,"taxido_migration",MIGRATION_PASSWORD).defaultSchema("taxido").createSchemas(false).load();assertThat(upgrade.migrate().migrationsExecuted).isEqualTo(8);assertThat(upgrade.validateWithResult().validationSuccessful).isTrue();assertThat(upgrade.migrate().migrationsExecuted).isZero();
                assertThat(old.queryForObject("SELECT jsonb_agg(to_jsonb(a)-'actor_account_id' ORDER BY id)::text FROM taxido.dispatch_offer_audit a",String.class)).isEqualTo(before);
                assertThat(old.queryForObject("SELECT count(*) FROM taxido.dispatch_offer_audit WHERE actor_account_id IS NOT NULL",Integer.class)).isZero();
                assertThat(old.queryForObject("SELECT actor_type FROM taxido.dispatch_offer_audit WHERE previous_state IS NULL",String.class)).isEqualTo("SYSTEM");
                assertThat(old.queryForObject("SELECT status FROM taxido.dispatch_offer WHERE id=?",String.class,trusted.offerId())).isEqualTo(state);
            } finally {try(var statement=bootstrap.createStatement()){statement.execute("DROP DATABASE "+name);}}
        }
    }
    @Test void auditForeignKeyChecksAppendOnlyAndUniqueCreateAreEnforced()throws Exception {
        created(command(admin),201);
        for(String sql:List.of("UPDATE taxido.dispatch_offer_audit SET actor_account_id=actor_account_id","DELETE FROM taxido.dispatch_offer_audit"))assertThatThrownBy(()->runtime.execute(sql)).isInstanceOf(org.springframework.dao.DataAccessException.class);
        // Execute each adversarial INSERT independently so the actual CHECK/FK/unique constraint must reject it.
        String next=anotherBooking();
        for(String variant:List.of("nullAdmin","missingAccount","systemWithAccount")) {
            assertThatThrownBy(()->transactions.executeWithoutResult(t->{
                runtime.update("INSERT INTO taxido.dispatch_offer(id,booking_id,driver_id,vehicle_id,assignment_id,status,created_at,expires_at,route_preview,vehicle_category) SELECT gen_random_uuid(),?,driver_id,vehicle_id,assignment_id,'OFFERED',created_at,expires_at,route_preview,vehicle_category FROM taxido.dispatch_offer WHERE booking_id=?",UUID.fromString(next),UUID.fromString(bookingId));
                runtime.update("INSERT INTO taxido.dispatch_offer_audit(id,offer_id,driver_id,previous_state,new_state,actor_type,actor_driver_id,occurred_at,reason_code,actor_account_id) SELECT gen_random_uuid(),id,driver_id,NULL,'OFFERED',?,NULL,created_at,'OFFER_CREATED',? FROM taxido.dispatch_offer WHERE booking_id=?",variant.equals("systemWithAccount")?"SYSTEM":"ADMIN",variant.equals("nullAdmin")?null:variant.equals("missingAccount")?UUID.randomUUID():admin.id(),UUID.fromString(next));
            })).isInstanceOf(org.springframework.dao.DataAccessException.class).hasMessageContaining(variant.equals("missingAccount")?"dispatch_offer_audit_actor_account_id_fkey":"dispatch_offer_audit_lifecycle_check");
        }
        assertThatThrownBy(()->runtime.execute("INSERT INTO taxido.dispatch_offer_audit SELECT gen_random_uuid(),offer_id,driver_id,previous_state,new_state,actor_type,actor_driver_id,occurred_at,reason_code,actor_account_id FROM taxido.dispatch_offer_audit WHERE previous_state IS NULL")).isInstanceOf(org.springframework.dao.DataAccessException.class).hasMessageContaining("dispatch_offer_one_creation_idx");
        assertCreationAudit(admin.id());
    }
    private void created(HttpResponse<String> response,int status) {assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(status);assertThat(response.headers().firstValue("cache-control")).contains("no-store");assertThat(response.headers().firstValue("location")).isEmpty();}
    @Test void httpOnlyDiscoveryCreateReplayAndAccept()throws Exception {
        var queue=ok(QUEUE,admin);bookingId=queue.get("items").get(0).get("bookingId").asString();
        var candidates=ok(candidatesPath(),admin);driverId=UUID.fromString(candidates.get("items").get(0).get("driverId").asString());
        var first=command(admin);created(first,201);var receipt=tree(first);String id=receipt.get("offerId").asString();
        assertThat(mapper.convertValue(receipt,Map.class).keySet()).containsExactlyInAnyOrder("offerId","bookingId","driverId","vehicleId","status","effectiveStatus","actionable","createdAt","expiresAt","unavailabilityReason","created");
        assertThat(receipt.get("status").asString()).isEqualTo("OFFERED");assertThat(receipt.get("created").asBoolean()).isTrue();
        assertThat(bookingState()).isEqualTo("SEARCHING");assertThat(count("dispatch_capacity_reservation")).isZero();assertCreationAudit(admin.id());
        var replay=command(admin);created(replay,200);assertThat(tree(replay).get("offerId").asString()).isEqualTo(id);assertThat(tree(replay).get("created").asBoolean()).isFalse();
        assertThat(tree(replay).get("expiresAt")).isEqualTo(receipt.get("expiresAt"));assertThat(count("dispatch_offer_audit")).isEqualTo(1);
        var own=ok(OFFERS+"/"+id,driver);assertThat(own.get("offerId").asString()).isEqualTo(id);
        assertThat(post(OFFERS+"/"+id+"/accept",Map.of(),driver,null).statusCode()).isEqualTo(200);
        assertThat(bookingState()).isEqualTo("ASSIGNED");assertThat(count("dispatch_capacity_reservation")).isEqualTo(1);
        created(command(admin),200);assertThat(tree(command(admin)).get("status").asString()).isEqualTo("ACCEPTED");assertThat(count("dispatch_offer")).isEqualTo(1);assertCreationAudit(admin.id());
        Files.writeString(Path.of("target/i14-http-e2e.txt"),"PASS: disposable PostgreSQL 17; synthetic identities/sessions; HTTP profile/tariff/quote/CASH booking, ADMIN onboarding/approval/assignment, I12 ONLINE, I13 queue/candidates, ADMIN create 201, retry 200, DRIVER own read and accept, ASSIGNED with exactly one ACTIVE reservation, accepted replay 200; one real ADMIN creation actor, no trusted offer bridge; local OSRM stub only.\n");
    }
    @ParameterizedTest @ValueSource(strings={"DECLINED","EXPIRED","REVOKED","ACCEPTED","OFFLINE","CANCELLED","DISABLED"})
    void historicalRetryKeepsIdentityTtlAndCreationAudit(String mode)throws Exception {
        var receipt=tree(command(admin));String id=receipt.get("offerId").asString();
        if(mode.equals("DECLINED"))assertThat(post(OFFERS+"/"+id+"/decline",Map.of(),driver,null).statusCode()).isEqualTo(200);
        if(mode.equals("EXPIRED")) {clock.now=clock.now.plusSeconds(120);dispatch.reconcileBatch();}
        if(mode.equals("REVOKED")) {presence(driver,false);dispatch.reconcileBatch();}
        if(mode.equals("OFFLINE"))presence(driver,false);
        if(mode.equals("CANCELLED"))assertThat(post(API+"/"+bookingId+"/cancel",Map.of(),customer,null).statusCode()).isEqualTo(200);
        if(mode.equals("ACCEPTED"))assertThat(post(OFFERS+"/"+id+"/accept",Map.of(),driver,null).statusCode()).isEqualTo(200);
        if(mode.equals("DISABLED"))org.mockito.Mockito.doReturn(false).when(dispatchPolicy).enabled();
        int audits=count("dispatch_offer_audit");var replay=command(admin);created(replay,200);var result=tree(replay);
        assertThat(result.get("offerId")).isEqualTo(receipt.get("offerId"));assertThat(result.get("expiresAt")).isEqualTo(receipt.get("expiresAt"));
        assertThat(result.get("created").asBoolean()).isFalse();assertThat(count("dispatch_offer_audit")).isEqualTo(audits);assertThat(count("dispatch_offer")).isEqualTo(1);assertCreationAudit(admin.id());
        if(!mode.equals("DISABLED"))assertThat(result.get("actionable").asBoolean()).isFalse();
    }
    @Test void anotherLiveAdminCanReconcileButDoesNotReplaceOriginalActor()throws Exception {
        created(command(admin),201);var second=seed("second-admin@example.test","ADMIN",passwords.encode(PASSWORD));created(command(second),200);assertCreationAudit(admin.id());
    }
    @Test void sharedActiveFleetAndLegacyNullDeadlineAreEligible()throws Exception {
        attachFleet();migration.update("UPDATE taxido.booking SET search_deadline=NULL WHERE id=?",UUID.fromString(bookingId));created(command(admin),201);assertCreationAudit(admin.id());assertThat(count("dispatch_capacity_reservation")).isZero();
    }
    @ParameterizedTest @ValueSource(strings={"account","role","pending","suspended","offline","assignment","vehicleActive","vehicleApproval","category","fleet"})
    void freshEligibilityIgnoresOldCandidateSnapshot(String cause)throws Exception {
        assertThat(ok(candidatesPath(),admin).get("items").size()).isEqualTo(1);
        if(cause.equals("fleet")){String fleet=attachFleet();assertThat(post("/api/v1/admin/fleets/"+fleet+"/activity",Map.of("active",false,"reason","Isolated I14 test"),admin,null).statusCode()).isEqualTo(200);}else invalidate(cause);
        error(command(admin),409,"CANDIDATE_NOT_ELIGIBLE");assertThat(count("dispatch_offer")).isZero();assertThat(count("dispatch_offer_audit")).isZero();assertThat(count("dispatch_capacity_reservation")).isZero();
    }
    @ParameterizedTest @ValueSource(strings={"missing","cancelled","expired","deadline","disabled","customer"})
    void bookingAndPolicyRejections(String cause)throws Exception {
        if(cause.equals("missing"))bookingId=UUID.randomUUID().toString();
        if(cause.equals("cancelled"))post(API+"/"+bookingId+"/cancel",Map.of(),customer,null);
        if(cause.equals("expired") || cause.equals("deadline"))clock.now=clock.now.plusSeconds(600);
        if(cause.equals("expired"))bookings.expireDueBatch();
        if(cause.equals("disabled"))org.mockito.Mockito.doReturn(false).when(dispatchPolicy).enabled();
        if(cause.equals("customer"))migration.update("UPDATE taxido.identity_account SET state='DISABLED' WHERE id=?",customer.id());
        error(command(admin),cause.equals("missing")?404:409,cause.equals("missing")?"BOOKING_NOT_FOUND":cause.equals("disabled")?"DISPATCH_DISABLED":"BOOKING_NOT_READY");assertThat(count("dispatch_offer")).isZero();
    }
    @Test void unknownDriverIsSafeConflict()throws Exception {driverId=UUID.randomUUID();error(command(admin),409,"CANDIDATE_NOT_ELIGIBLE");}
    @Test void busyDriverAndReassignedBusyVehicleCannotReceiveNewOffer()throws Exception {
        var first=tree(command(admin));post(OFFERS+"/"+first.get("offerId").asString()+"/accept",Map.of(),driver,null);bookingId=anotherBooking();
        error(command(admin),409,"CAPACITY_UNAVAILABLE");
        post("/api/v1/admin/drivers/"+driverId+"/vehicle-assignments/current/end",null,admin,null);
        var second=seed("busy-vehicle@example.test","DRIVER",passwords.encode(PASSWORD));UUID secondId=readyDriver(second,"BA222AB");
        post("/api/v1/admin/drivers/"+secondId+"/vehicle-assignments/current/end",null,admin,null);
        post("/api/v1/admin/drivers/"+secondId+"/vehicle-assignments",Map.of("vehicleId",vehicleId),admin,null);driverId=secondId;
        error(command(admin),409,"CAPACITY_UNAVAILABLE");assertThat(count("dispatch_offer")).isEqualTo(1);assertThat(count("dispatch_capacity_reservation")).isEqualTo(1);
    }
    @ParameterizedTest @ValueSource(strings={"{}","null","[]","{","{\"bookingId\":null,\"driverId\":null}","{\"bookingId\":\"1-1-1-1-1\",\"driverId\":\"bad\"}","{\"bookingId\":123,\"driverId\":true}"})
    void malformedRequestsAre400(String body)throws Exception {error(raw(body,"application/json",admin),400,"INVALID_REQUEST");}
    @ParameterizedTest @ValueSource(strings={"actorAccountId","vehicleId","assignmentId","status","expiresAt","TTL","price","customerId","force","skipEligibility","autoAccept","GPS","routePreview","eligibleSnapshot"})
    void unknownFieldsAreRejected(String field)throws Exception {var input=new HashMap<String,Object>();input.put("bookingId",bookingId);input.put("driverId",driverId);input.put(field,true);error(post(COMMAND,input,admin,null),400,"INVALID_REQUEST");}
    @Test void missingUuidAndUnsupportedMediaAreRejected()throws Exception {
        error(post(COMMAND,Map.of("bookingId",bookingId),admin,null),400,"INVALID_REQUEST");error(post(COMMAND,Map.of("driverId",driverId),admin,null),400,"INVALID_REQUEST");
        error(post(COMMAND,Map.of("bookingId",bookingId,"driverId","bad"),admin,null),400,"INVALID_REQUEST");error(post(COMMAND,Map.of("bookingId","bad","driverId",driverId),admin,null),400,"INVALID_REQUEST");
        error(raw("{}","text/plain",admin),415,"UNSUPPORTED_MEDIA_TYPE");
    }
    @Test void liveAuthorizationAndCookieCsrfAreMandatory()throws Exception {
        var manager=seed("manager@example.test","CUSTOMER",passwords.encode(PASSWORD));String fleet=fleet();
        migration.update("INSERT INTO taxido.fleet_membership(id,fleet_id,account_id,role,started_by,started_at) VALUES (?,?,?,'MANAGER',?,?)",UUID.randomUUID(),UUID.fromString(fleet),manager.id(),admin.id(),java.sql.Timestamp.from(clock.now));
        error(request("POST",COMMAND,Map.of("bookingId",bookingId,"driverId",driverId),null,null,null,new LinkedHashMap<>()),403,"CSRF_INVALID");
        error(request("POST",COMMAND,Map.of("bookingId",bookingId,"driverId",driverId),tokens.generate(),null,null,new LinkedHashMap<>()),401,"UNAUTHENTICATED");
        for(var actor:List.of(customer,driver,manager))error(command(actor),403,"FORBIDDEN");
        csrf();assertThat(request("POST","/api/v1/web/auth/login",Map.of("email",admin.email(),"password",PASSWORD),null,null,jar.get(cookies.csrfCookieName()),jar).statusCode()).isEqualTo(204);csrf();
        var body=Map.of("bookingId",bookingId,"driverId",driverId);
        error(request("POST",COMMAND,body,null,null,null,jar),403,"CSRF_INVALID");
        error(request("POST",COMMAND,body,admin.token(),null,jar.get(cookies.csrfCookieName()),jar),400,"AMBIGUOUS_CREDENTIALS");
        created(request("POST",COMMAND,body,null,null,jar.get(cookies.csrfCookieName()),jar),201);
        migration.update("DELETE FROM taxido.identity_account_role WHERE account_id=?",admin.id());error(command(admin),403,"FORBIDDEN");
        assertThat(count("dispatch_offer")).isEqualTo(1);
    }
    @ParameterizedTest @ValueSource(strings={"role","session","account","expired"}) void revokedAdministratorCannotEvenReplay(String cause)throws Exception {
        created(command(admin),201);
        if(cause.equals("role"))migration.update("DELETE FROM taxido.identity_account_role WHERE account_id=?",admin.id());
        if(cause.equals("session"))migration.update("UPDATE taxido.identity_session SET revoked_at=created_at WHERE account_id=?",admin.id());
        if(cause.equals("account"))migration.update("UPDATE taxido.identity_account SET state='DISABLED' WHERE id=?",admin.id());
        if(cause.equals("expired"))clock.now=clock.now.plusSeconds(3600);
        error(command(admin),cause.equals("role")?403:401,cause.equals("role")?"FORBIDDEN":"UNAUTHENTICATED");assertCreationAudit(admin.id());
    }
    @Test void auditFailureRollsBackBothRowsAndRetryCreatesOnce()throws Exception {
        var fail=new java.util.concurrent.atomic.AtomicBoolean();org.mockito.Mockito.doAnswer(i->{i.callRealMethod();if(fail.compareAndSet(false,true))throw new DataAccessResourceFailureException("Sensitive SQL must stay private");return null;}).when(offers).adminCreationAudit(any(),any(),any());
        error(command(admin),503,"DISPATCH_UNAVAILABLE");assertThat(count("dispatch_offer")).isZero();assertThat(count("dispatch_offer_audit")).isZero();created(command(admin),201);assertCreationAudit(admin.id());
    }
    @Test void httpTimeoutAfterCommitRecoversOriginalReceiptWithoutNewDelivery()throws Exception {
        responseGate.arm();
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+COMMAND)).timeout(Duration.ofSeconds(2))
                .header("Authorization","Bearer "+admin.token()).header("Content-Type","application/json")
                .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(Map.of("bookingId",bookingId,"driverId",driverId)))).build();
        try(var client=HttpClient.newHttpClient()) {
            var pending=client.sendAsync(request,HttpResponse.BodyHandlers.ofString());
            try {
                assertThat(responseGate.committed.await(5,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                // The filter runs after the transactional service returned. A separate connection sees committed rows.
                assertThat(count("dispatch_offer")).isEqualTo(1);assertCreationAudit(admin.id());
                assertThatThrownBy(()->pending.get(5,java.util.concurrent.TimeUnit.SECONDS)).hasRootCauseInstanceOf(java.net.http.HttpTimeoutException.class);
            } finally {responseGate.release.countDown();}
        }
        UUID id=runtime.queryForObject("SELECT id FROM taxido.dispatch_offer",UUID.class);var replay=command(admin);created(replay,200);
        assertThat(tree(replay).get("offerId").asString()).isEqualTo(id.toString());assertThat(count("dispatch_offer_audit")).isEqualTo(1);assertThat(count("dispatch_capacity_reservation")).isZero();
        Files.writeString(Path.of("target/i14-response-loss.txt"),"PASS: test servlet filter buffered only the response after transaction commit; separate connection confirmed offer + ADMIN audit before a real HttpClient timeout; explicit retry returned 200 and original UUID/TTL with one creation audit and no reservation.\n");
    }
    @Test void concurrentDuplicatePostsCreateOneOfferAndOneAudit()throws Exception {
        var results=race(()->command(admin),()->command(admin));assertThat(results.stream().map(HttpResponse::statusCode)).containsExactlyInAnyOrder(201,200);
        assertThat(tree(results.get(0)).get("offerId")).isEqualTo(tree(results.get(1)).get("offerId"));assertThat(count("dispatch_offer")).isEqualTo(1);assertCreationAudit(admin.id());assertThat(count("dispatch_capacity_reservation")).isZero();
    }
    @Test void twoDriversCanReceiveOffersButOnlyOneCanAccept()throws Exception {
        var second=seed("second@example.test","DRIVER",passwords.encode(PASSWORD));UUID secondId=readyDriver(second,"BA333AB");
        var results=race(()->command(admin),()->post(COMMAND,Map.of("bookingId",bookingId,"driverId",secondId),admin,null));assertThat(results).allSatisfy(r->created(r,201));assertThat(count("dispatch_capacity_reservation")).isZero();
        var accepts=race(()->post(OFFERS+"/"+tree(results.get(0)).get("offerId").asString()+"/accept",Map.of(),driver,null),()->post(OFFERS+"/"+tree(results.get(1)).get("offerId").asString()+"/accept",Map.of(),second,null));
        assertThat(accepts.stream().map(HttpResponse::statusCode)).containsExactlyInAnyOrder(200,409);assertThat(count("dispatch_capacity_reservation")).isEqualTo(1);assertThat(bookingState()).isEqualTo("ASSIGNED");
    }
    @ParameterizedTest @ValueSource(strings={"offline","driverSuspension","vehicleSuspension","assignment","fleet","cancel","expire"})
    void createRacesWithRealEligibilityAndBookingWriters(String change)throws Exception {
        String fleet=change.equals("fleet")?attachFleet():null;
        var results=race(()->command(admin),()->{
            return switch(change) {
                case "offline"->request("PATCH","/api/v1/drivers/me/presence",Map.of("online",false),driver.token(),null,null,new LinkedHashMap<>());
                case "driverSuspension"->post("/api/v1/admin/drivers/"+driverId+"/suspend",Map.of("reason","Isolated race"),admin,null);
                case "vehicleSuspension"->post("/api/v1/admin/vehicles/"+vehicleId+"/suspend",Map.of("reason","Isolated race"),admin,null);
                case "assignment"->post("/api/v1/admin/drivers/"+driverId+"/vehicle-assignments/current/end",null,admin,null);
                case "fleet"->post("/api/v1/admin/fleets/"+fleet+"/activity",Map.of("active",false,"reason","Isolated I14 test"),admin,null);
                case "cancel"->post(API+"/"+bookingId+"/cancel",Map.of(),customer,null);
                default->{clock.now=clock.now.plusSeconds(600);bookings.expireDueBatch();yield getPath(QUEUE,admin);}
            };
        });
        assertThat(results.get(0).statusCode()).isIn(201,409);assertThat(results.get(1).statusCode()).isIn(200,204);
        if(results.get(0).statusCode()==201) {
            String id=tree(results.get(0)).get("offerId").asString();assertThat(ok(OFFERS+"/"+id,driver).get("actionable").asBoolean()).isFalse();
        }
        assertThat(count("dispatch_capacity_reservation")).isZero();
    }
    @Test void createRacesWithAcceptanceWithoutSecondCapacityReservation()throws Exception {
        var original=tree(command(admin));var second=seed("accept-race@example.test","DRIVER",passwords.encode(PASSWORD));UUID secondId=readyDriver(second,"BA444AB");
        var results=race(()->post(COMMAND,Map.of("bookingId",bookingId,"driverId",secondId),admin,null),()->post(OFFERS+"/"+original.get("offerId").asString()+"/accept",Map.of(),driver,null));
        assertThat(results.get(0).statusCode()).isIn(201,409);assertThat(results.get(1).statusCode()).isEqualTo(200);assertThat(count("dispatch_capacity_reservation")).isEqualTo(1);
        if(results.get(0).statusCode()==201)assertThat(ok(OFFERS+"/"+tree(results.get(0)).get("offerId").asString(),second).get("effectiveStatus").asString()).isEqualTo("REVOKED");
    }
    @ParameterizedTest @ValueSource(strings={"role","session","deadline","offline","roleAfterVehicle","deadlineAfterVehicle"})
    void decisionsAreRevalidatedAfterConfirmedDatabaseLockWait(String change)throws Exception {
        try(var connection=migration.getDataSource().getConnection();var pool=java.util.concurrent.Executors.newSingleThreadExecutor()) {
            connection.setAutoCommit(false);var writer=new JdbcTemplate(new org.springframework.jdbc.datasource.SingleConnectionDataSource(connection,true));
            writer.query(change.endsWith("AfterVehicle")?"SELECT id FROM taxido.vehicle WHERE id=? FOR UPDATE":"SELECT id FROM taxido.booking WHERE id=? FOR UPDATE",(rs,row)->rs.getObject(1),change.endsWith("AfterVehicle")?vehicleId:UUID.fromString(bookingId));int pid=writer.queryForObject("SELECT pg_backend_pid()",Integer.class);
            var pending=pool.submit(()->command(admin));awaitBlocked(pid);
            if(change.startsWith("role"))writer.update("DELETE FROM taxido.identity_account_role WHERE account_id=?",admin.id());
            if(change.equals("session"))writer.update("UPDATE taxido.identity_session SET revoked_at=created_at WHERE account_id=?",admin.id());
            if(change.startsWith("deadline"))clock.now=clock.now.plusSeconds(600);
            if(change.equals("offline"))writer.update("UPDATE taxido.driver_profile SET online=false WHERE id=?",driverId);
            connection.commit();var response=pending.get(10,java.util.concurrent.TimeUnit.SECONDS);
            error(response,change.startsWith("role")||change.equals("session")?403:409,change.startsWith("role")||change.equals("session")?"FORBIDDEN":change.startsWith("deadline")?"BOOKING_NOT_READY":"CANDIDATE_NOT_ELIGIBLE");
        }
        assertThat(count("dispatch_offer")).isZero();assertThat(count("dispatch_offer_audit")).isZero();
    }
    @Test void lockTimeoutIsBoundedAndReturnsSafe503()throws Exception {
        try(var connection=migration.getDataSource().getConnection();var pool=java.util.concurrent.Executors.newSingleThreadExecutor()) {
            connection.setAutoCommit(false);var writer=new JdbcTemplate(new org.springframework.jdbc.datasource.SingleConnectionDataSource(connection,true));
            writer.query("SELECT id FROM taxido.booking WHERE id=? FOR UPDATE",(rs,row)->rs.getObject(1),UUID.fromString(bookingId));
            var pending=pool.submit(()->command(admin));error(pending.get(10,java.util.concurrent.TimeUnit.SECONDS),503,"DISPATCH_UNAVAILABLE");connection.rollback();
        }
        assertThat(count("dispatch_offer")).isZero();
    }
    @Test void replayRefreshesEligibilityAfterWaitingWithoutCreatingOrAuditingAgain()throws Exception {
        created(command(admin),201);
        try(var connection=migration.getDataSource().getConnection();var pool=java.util.concurrent.Executors.newSingleThreadExecutor()) {
            connection.setAutoCommit(false);var writer=new JdbcTemplate(new org.springframework.jdbc.datasource.SingleConnectionDataSource(connection,true));
            writer.query("SELECT id FROM taxido.vehicle WHERE id=? FOR UPDATE",(rs,row)->rs.getObject(1),vehicleId);int pid=writer.queryForObject("SELECT pg_backend_pid()",Integer.class);
            var pending=pool.submit(()->command(admin));awaitBlocked(pid);writer.update("UPDATE taxido.vehicle SET active=false WHERE id=?",vehicleId);connection.commit();
            var response=pending.get(10,java.util.concurrent.TimeUnit.SECONDS);created(response,200);assertThat(tree(response).get("actionable").asBoolean()).isFalse();
        }
        assertThat(count("dispatch_offer")).isEqualTo(1);assertCreationAudit(admin.id());assertThat(count("dispatch_offer_audit")).isEqualTo(1);
    }
    private void awaitBlocked(int pid) {
        long until=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(3);boolean blocked=false;
        while(System.nanoTime()<until) {blocked=Boolean.TRUE.equals(migration.queryForObject("SELECT EXISTS (SELECT 1 FROM pg_stat_activity WHERE ?=ANY(pg_blocking_pids(pid)))",Boolean.class,pid));if(blocked)break;java.util.concurrent.locks.LockSupport.parkNanos(10_000_000);}
        assertThat(blocked).as("actual PostgreSQL lock wait").isTrue();
    }
    private String attachFleet()throws Exception {
        post("/api/v1/admin/drivers/"+driverId+"/vehicle-assignments/current/end",null,admin,null);String id=fleet();
        assertThat(post("/api/v1/admin/fleets/"+id+"/drivers",Map.of("driverId",driverId),admin,null).statusCode()).isEqualTo(201);
        assertThat(post("/api/v1/admin/fleets/"+id+"/vehicles",Map.of("vehicleId",vehicleId),admin,null).statusCode()).isEqualTo(201);
        assertThat(post("/api/v1/admin/drivers/"+driverId+"/vehicle-assignments",Map.of("vehicleId",vehicleId),admin,null).statusCode()).isEqualTo(201);return id;
    }
    private void assertCreationAudit(UUID actor) {
        var row=runtime.queryForMap("SELECT actor_type,actor_account_id,actor_driver_id,reason_code FROM taxido.dispatch_offer_audit WHERE previous_state IS NULL");
        assertThat(row).containsEntry("actor_type","ADMIN").containsEntry("actor_account_id",actor).containsEntry("actor_driver_id",null).containsEntry("reason_code","OFFER_CREATED");
    }
    private HttpResponse<String> raw(String body,String media,Actor actor)throws Exception {
        var builder=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+COMMAND)).header("Authorization","Bearer "+actor.token()).header("Content-Type",media).POST(HttpRequest.BodyPublishers.ofString(body));
        try(var client=HttpClient.newHttpClient()){return client.send(builder.build(),HttpResponse.BodyHandlers.ofString());}
    }
    private <T> List<T> race(java.util.concurrent.Callable<T> first,java.util.concurrent.Callable<T> second)throws Exception {
        var start=new java.util.concurrent.CountDownLatch(1);try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var a=pool.submit(()->{start.await();return first.call();});var b=pool.submit(()->{start.await();return second.call();});start.countDown();return List.of(a.get(15,java.util.concurrent.TimeUnit.SECONDS),b.get(15,java.util.concurrent.TimeUnit.SECONDS));
        }
    }
    private JsonNode ok(String path,Actor actor)throws Exception {var response=getPath(path,actor);assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(200);assertThat(response.headers().firstValue("cache-control")).contains("no-store");return tree(response);}
    private void error(HttpResponse<String> r,int status,String code) {assertThat(r.statusCode()).describedAs(r.body()).isEqualTo(status);assertThat(r.headers().firstValue("cache-control")).contains("no-store");assertThat(tree(r).get("code").asString()).isEqualTo(code);assertThat(mapper.convertValue(tree(r),Map.class).keySet()).containsExactlyInAnyOrder("status","code","message");assertThat(r.body()).doesNotContain("SQL","@example.test","+421");}
    private List<String> candidateIds(JsonNode page) {var ids=new java.util.ArrayList<String>();page.get("items").forEach(i->ids.add(i.get("driverId").asString()));return ids;}
    private void presence(Actor actor,boolean online)throws Exception {assertThat(request("PATCH","/api/v1/drivers/me/presence",Map.of("online",online),actor.token(),null,null,new LinkedHashMap<>()).statusCode()).isEqualTo(200);}
    private eu.taxido.backend.dispatch.application.OfferView offer(){return dispatch.offer(UUID.fromString(bookingId),driverId);}
    private String bookingState(){return runtime.queryForObject("SELECT status FROM taxido.booking WHERE id=?",String.class,UUID.fromString(bookingId));}
    private String anotherBooking()throws Exception{return tree(create(createQuote(customer,false),key(),customer)).get("bookingId").asString();}
    private UUID readyDriver(Actor actor,String plate)throws Exception {
        var profile=post("/api/v1/admin/drivers",Map.of("accountId",actor.id()),admin,null);assertThat(profile.statusCode()).isEqualTo(201);UUID id=UUID.fromString(tree(profile).get("driverId").asString());assertThat(post("/api/v1/admin/drivers/"+id+"/approve",null,admin,null).statusCode()).isEqualTo(200);
        var vehicle=post("/api/v1/admin/vehicles",Map.of("registrationNumber",plate,"brand","Test","model","Car","passengerCapacity",4,"category","ECONOMY"),admin,null);assertThat(vehicle.statusCode()).isEqualTo(201);String vid=tree(vehicle).get("vehicleId").asString();assertThat(post("/api/v1/admin/vehicles/"+vid+"/approve",null,admin,null).statusCode()).isEqualTo(200);assertThat(post("/api/v1/admin/vehicles/"+vid+"/activity",Map.of("active",true),admin,null).statusCode()).isEqualTo(200);
        assertThat(post("/api/v1/admin/drivers/"+id+"/vehicle-assignments",Map.of("vehicleId",vid),admin,null).statusCode()).isEqualTo(201);
        assertThat(request("PATCH","/api/v1/drivers/me/presence",Map.of("online",true),actor.token(),null,null,new LinkedHashMap<>()).statusCode()).isEqualTo(200);return id;
    }
    private String fleet()throws Exception{var result=post("/api/v1/admin/fleets",Map.of("name","Isolated test fleet"),admin,null);assertThat(result.statusCode()).isEqualTo(201);String id=tree(result).get("fleetId").asString();assertThat(post("/api/v1/admin/fleets/"+id+"/activity",Map.of("active",true),admin,null).statusCode()).isEqualTo(200);return id;}
    private void invalidate(String cause)throws Exception {
        if(cause.equals("account"))migration.update("UPDATE taxido.identity_account SET state='DISABLED' WHERE id=?",driver.id());
        if(cause.equals("role"))migration.update("DELETE FROM taxido.identity_account_role WHERE account_id=?",driver.id());
        if(cause.equals("pending") || cause.equals("suspended"))migration.update("UPDATE taxido.driver_profile SET approval_status=?,online=false WHERE id=?",cause.equals("pending")?"PENDING":"SUSPENDED",driverId);
        if(cause.equals("offline"))migration.update("UPDATE taxido.driver_profile SET online=false WHERE id=?",driverId);
        if(cause.equals("assignment"))assertThat(post("/api/v1/admin/drivers/"+driverId+"/vehicle-assignments/current/end",null,admin,null).statusCode()).isEqualTo(204);
        if(cause.equals("vehicleActive"))migration.update("UPDATE taxido.vehicle SET active=false WHERE id=?",vehicleId);
        if(cause.equals("vehicleApproval"))migration.update("UPDATE taxido.vehicle SET approval_status='PENDING' WHERE id=?",vehicleId);
        if(cause.equals("category"))migration.update("UPDATE taxido.vehicle SET category='BUSINESS' WHERE id=?",vehicleId);
    }
    private DataAccessResourceFailureException failure() {return new DataAccessResourceFailureException("sensitive dispatch SQL");}
    private int count(String table) {return runtime.queryForObject("SELECT count(*) FROM taxido."+table,Integer.class);}
    private String key() {return UUID.randomUUID().toString();}
    private Map<String,Object> body(String q) {return Map.of("quoteId",q,"paymentMethod","CASH");}
    private String createQuote(Actor actor,boolean stops) throws Exception {
        var input=new HashMap<String,Object>();input.put("pickup",Map.of("latitude",48.1,"longitude",17.1));input.put("dropoff",Map.of("latitude",48.4,"longitude",17.4));input.put("serviceType","TAXI");input.put("vehicleCategory","ECONOMY");
        if(stops) input.put("stops",List.of(Map.of("latitude",48.2,"longitude",17.2),Map.of("latitude",48.3,"longitude",17.3)));
        var response=post("/api/v1/quotes",input,actor,null);assertThat(response.statusCode()).isEqualTo(201);return tree(response).get("quoteId").asString();
    }
    private Actor seed(String email,String role,String hash) {
        UUID id=UUID.randomUUID();migration.update("INSERT INTO taxido.identity_account VALUES (?,?,'ACTIVE',now(),now())",id,email);migration.update("INSERT INTO taxido.identity_credentials VALUES (?,?)",id,hash);migration.update("INSERT INTO taxido.identity_account_role VALUES (?,?)",id,role);
        String token=tokens.generate();migration.update("INSERT INTO taxido.identity_session(id,account_id,token_hash,created_at,expires_at) VALUES (?,?,?,now(),now()+interval '15 minutes')",UUID.randomUUID(),id,tokens.hash(token));return new Actor(id,email,token);
    }
    private JsonNode tree(HttpResponse<String> response) {return mapper.readTree(response.body());}
    private HttpResponse<String> create(String q,String key,Actor actor) throws Exception {return post(API,body(q),actor,key);}
    private HttpResponse<String> post(String path,Object body,Actor actor,String key) throws Exception {return request("POST",path,body,actor.token(),key,null,new LinkedHashMap<>());}
    private HttpResponse<String> getPath(String path,Actor actor) throws Exception {return request("GET",path,null,actor==null?null:actor.token(),null,null,new LinkedHashMap<>());}
    private void csrf() throws Exception {assertThat(request("GET","/api/v1/web/auth/csrf",null,null,null,null,jar).statusCode()).isEqualTo(200);}
    private HttpResponse<String> request(String method,String path,Object body,String bearer,String key,String csrf,Map<String,String> cookieJar) throws Exception {
        var b=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(20));
        if(!cookieJar.isEmpty()) b.header("Cookie",cookieJar.entrySet().stream().map(e->e.getKey()+"="+e.getValue()).collect(java.util.stream.Collectors.joining("; ")));
        if(bearer!=null) b.header("Authorization","Bearer "+bearer);if(key!=null) b.header("Idempotency-Key",key);if(csrf!=null) b.header("X-XSRF-TOKEN",csrf);if(body!=null) b.header("Content-Type","application/json");
        b.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)));
        try(var client=HttpClient.newHttpClient()) {var r=client.send(b.build(),HttpResponse.BodyHandlers.ofString());for(String header:r.headers().allValues("set-cookie")) {var c=HttpCookie.parse(header).getFirst();if(c.getMaxAge()==0) cookieJar.remove(c.getName());else cookieJar.put(c.getName(),c.getValue());}return r;}
    }
    private record Actor(UUID id,String email,String token) {@Override public String toString() {return "Actor[id="+id+"]";}}
    static class ResponseGate {
        final java.util.concurrent.atomic.AtomicBoolean enabled=new java.util.concurrent.atomic.AtomicBoolean();
        volatile java.util.concurrent.CountDownLatch committed,release;
        void arm(){committed=new java.util.concurrent.CountDownLatch(1);release=new java.util.concurrent.CountDownLatch(1);enabled.set(true);}
    }
    @TestConfiguration(proxyBeanMethods=false) static class Configuration {
        @Bean @Primary MutableClock bookingClock() {return new MutableClock();}
        @Bean ResponseGate responseGate(){return new ResponseGate();}
        @Bean org.springframework.boot.web.servlet.FilterRegistrationBean<jakarta.servlet.Filter> delayedResponse(ResponseGate gate) {
            return new org.springframework.boot.web.servlet.FilterRegistrationBean<>((request,response,chain)->{
                boolean delay=((jakarta.servlet.http.HttpServletRequest)request).getRequestURI().equals(COMMAND) && gate.enabled.compareAndSet(true,false);
                if(!delay){chain.doFilter(request,response);return;}
                var cached=new org.springframework.web.util.ContentCachingResponseWrapper((jakarta.servlet.http.HttpServletResponse)response);
                chain.doFilter(request,cached);gate.committed.countDown();
                try {if(!gate.release.await(10,java.util.concurrent.TimeUnit.SECONDS))throw new jakarta.servlet.ServletException("Response fixture timed out");}
                catch(InterruptedException interrupted){Thread.currentThread().interrupt();throw new jakarta.servlet.ServletException(interrupted);}
                cached.copyBodyToResponse();
            });
        }
    }
    static class MutableClock extends Clock {volatile Instant now=Instant.now();public ZoneId getZone() {return ZoneOffset.UTC;}public Clock withZone(ZoneId zone) {return Clock.fixed(now,zone);}public Instant instant() {return now;}}
}
