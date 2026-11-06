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
@Import(AdminDispatchReadIntegrationTest.Configuration.class)
class AdminDispatchReadIntegrationTest {
    private static final String PASSWORD="Booking-integration-password",APP_PASSWORD=UUID.randomUUID().toString(),MIGRATION_PASSWORD=UUID.randomUUID().toString();
    private static final String API="/api/v1/bookings",TARIFFS="/api/v1/admin/pricing/tariffs";
    private static final OsrmMock OSRM=new OsrmMock();
    private static Path coverage;
    private static Flyway flyway;
    @Container static final PostgreSQLContainer POSTGRES=new PostgreSQLContainer("postgres:17.11-alpine")
            .withDatabaseName("taxido_i13_read_test").withUsername("test_bootstrap").withPassword(UUID.randomUUID().toString())
            .withEnv("TAXIDO_DB_APP_PASSWORD",APP_PASSWORD).withEnv("TAXIDO_DB_MIGRATION_PASSWORD",MIGRATION_PASSWORD)
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/00-bootstrap.sh").toAbsolutePath()),"/docker-entrypoint-initdb.d/00-bootstrap.sh")
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/bootstrap.sql").toAbsolutePath()),"/opt/taxido/bootstrap.sql");
    @DynamicPropertySource static void configure(DynamicPropertyRegistry registry) throws Exception {
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD).defaultSchema("taxido").createSchemas(false).target("11").load().migrate();
        flyway=Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD).defaultSchema("taxido").createSchemas(false).load();
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(20);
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
    @Autowired private eu.taxido.backend.drivers.application.DriverService drivers;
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


    @Test void measuredPlansOnSyntheticPopulationAndRealReservations() throws Exception {
        // Isolated performance fixtures; lifecycle reservations still use real offer/accept commands.
        for(int i=1;i<=8;i++) {
            var actor=seed("reserved"+i+"@example.test","DRIVER",passwords.encode(PASSWORD));UUID id=readyDriver(actor,"RS0000"+i);
            var offer=dispatch.offer(UUID.fromString(anotherBooking()),id);
            assertThat(post(OFFERS+"/"+offer.offerId()+"/accept",Map.of(),actor,null).statusCode()).isEqualTo(200);
        }
        var tx=new org.springframework.transaction.support.TransactionTemplate(new org.springframework.jdbc.datasource.DataSourceTransactionManager(migration.getDataSource()));
        tx.executeWithoutResult(t->{for(int i=0;i<400;i++)seedBooking(customer.id(),clock.now.minusSeconds(500-i));});
        migration.update("INSERT INTO taxido.identity_account(id,email_normalized,state,created_at,email_verified_at) SELECT md5('i13-a-'||n)::uuid,'plan-'||n||'@example.test','ACTIVE',now(),now() FROM generate_series(1,3000) n");
        migration.update("INSERT INTO taxido.identity_account_role SELECT md5('i13-a-'||n)::uuid,'DRIVER' FROM generate_series(1,3000) n");
        migration.update("INSERT INTO taxido.driver_profile(id,account_id,approval_status,online,approved_by,approved_at,created_at,updated_at) SELECT md5('i13-d-'||n)::uuid,md5('i13-a-'||n)::uuid,'APPROVED',n%5<>0,?,now(),now(),now() FROM generate_series(1,3000) n",admin.id());
        migration.update("INSERT INTO taxido.vehicle(id,registration_number,brand,model,passenger_capacity,category,approval_status,active,approved_by,approved_at,created_at,updated_at) SELECT md5('i13-v-'||n)::uuid,'PL'||lpad(n::text,6,'0'),'Synthetic','Plan',4,CASE WHEN n%7=0 THEN 'BUSINESS' ELSE 'ECONOMY' END,'APPROVED',true,?,now(),now(),now() FROM generate_series(1,3000) n",admin.id());
        migration.update("INSERT INTO taxido.driver_vehicle_assignment(id,driver_id,vehicle_id,assigned_by,assigned_at) SELECT md5('i13-x-'||n)::uuid,md5('i13-d-'||n)::uuid,md5('i13-v-'||n)::uuid,?,now() FROM generate_series(1,3000) n",admin.id());
        for(String table:List.of("booking","identity_account","identity_account_role","driver_profile","driver_vehicle_assignment","vehicle","fleet_driver_affiliation","fleet_vehicle_affiliation","dispatch_capacity_reservation")) migration.execute("ANALYZE taxido."+table);
        var evidence=new StringBuilder("PostgreSQL 17.11; 409 bookings, 3009 drivers/vehicles/assignments, 8 genuine ACTIVE reservations. Runtime-role EXPLAIN (ANALYZE,BUFFERS); normal planner, no enable_seqscan override.\n");
        for(boolean continuation:List.of(false,true)) {
            String queueSql=eu.taxido.backend.bookings.repository.BookingRepository.dispatchReadSql()+" WHERE b.status='SEARCHING'"+(continuation?" AND (b.created_at,b.id)>(?,?)":"")+" ORDER BY b.created_at ASC,b.id ASC LIMIT ?";
            Object[] queueArgs=continuation?new Object[]{java.sql.Timestamp.from(clock.now.minusSeconds(300)),UUID.fromString(bookingId),21}:new Object[]{21};
            String queuePlan=plan(queueSql,queueArgs);assertThat(queuePlan).contains("booking_searching_idx");evidence.append(continuation?"QUEUE CURSOR\n":"QUEUE FIRST\n").append(queuePlan).append('\n');
            String sql=eu.taxido.backend.dispatch.repository.DispatchDiscoveryRepository.sql(continuation);
            evidence.append(continuation?"CANDIDATES CURSOR\n":"CANDIDATES FIRST\n").append(plan(sql,continuation?new Object[]{"ECONOMY",driverId,21}:new Object[]{"ECONOMY",21})).append('\n');
        }
        Files.writeString(Path.of("target/i13-query-plans.txt"),evidence);
        assertThat(ok(QUEUE,admin).get("items").size()).isEqualTo(20);assertThat(ok(candidatesPath()+"?limit=50",admin).get("items").size()).isEqualTo(50);
    }
    private String plan(String sql,Object[] args) {return String.join("\n",runtime.query("EXPLAIN (ANALYZE,BUFFERS) "+sql,(rs,row)->rs.getString(1),args));}

    private UUID seedBooking(UUID account,Instant at) {
        UUID id=UUID.randomUUID(),quote=UUID.randomUUID();
        String snapshot="""
                {"quoteId":"%s","ownerAccountId":"%s","tariff":{"id":"%s","vehicleCategory":"ECONOMY","serviceType":"TAXI"},"currency":"EUR","createdAt":"%s","expiresAt":"%s","breakdown":{"netTotal":1,"vatTotal":0.23,"grossTotal":1.23}}
                """.formatted(quote,account,UUID.fromString(tariffId),at,at.plusSeconds(300));
        migration.update("INSERT INTO taxido.pricing_quote(id,owner_account_id,tariff_version_id,created_at,expires_at,currency,net_total,vat_total,gross_total,snapshot) VALUES (?,?,?,?,?,'EUR',1,.23,1.23,?::jsonb)",quote,account,UUID.fromString(tariffId),java.sql.Timestamp.from(at),java.sql.Timestamp.from(at.plusSeconds(300)),snapshot);
        migration.update("INSERT INTO taxido.booking(id,customer_id,owner_account_id,quote_id,status,payment_method,created_at,contact_name,contact_phone,tariff_version_id,vehicle_category,currency,net_total,vat_total,gross_total,quote_snapshot) VALUES (?,(SELECT id FROM taxido.customer_profile WHERE account_id=?),?,?,'SEARCHING','CASH',?,'Synthetic I08','+421900000000',?,'ECONOMY','EUR',1,.23,1.23,?::jsonb)",id,account,account,quote,java.sql.Timestamp.from(at),UUID.fromString(tariffId),snapshot);
        new eu.taxido.backend.bookings.repository.BookingRepository(migration,mapper).audit(id,account,at);
        for(int i=0;i<2;i++)migration.update("INSERT INTO taxido.booking_stop(id,booking_id,position,kind,latitude,longitude) VALUES (?,?,?,?,?,?)",UUID.randomUUID(),id,i,i==0?"PICKUP":"DROPOFF",48.1+i*.1,17.1+i*.1);
        return id;
    }

    private static final String QUEUE="/api/v1/admin/dispatch/queue";
    private String candidatesPath() {return QUEUE+"/"+bookingId+"/candidates";}
    @Test void isolatedHttpDiscoveryPresenceAndNoMutations() throws Exception {
        var offline=seed("offline@example.test","DRIVER",passwords.encode(PASSWORD));UUID offlineId=readyDriver(offline,"BA222AB");
        presence(offline,false);
        String before=snapshot();
        var queue=ok(QUEUE,admin);assertThat(queue.get("items").size()).isEqualTo(1);
        var item=queue.get("items").get(0);assertThat(item.get("bookingId").asString()).isEqualTo(bookingId);assertThat(item.get("ready").asBoolean()).isTrue();
        assertThat(mapper.convertValue(item,Map.class).keySet()).containsExactlyInAnyOrder("bookingId","status","createdAt","searchDeadline","vehicleCategory","paymentMethod","ready","unavailableReason");
        var page=ok(candidatesPath(),admin);assertThat(candidateIds(page)).containsExactly(driverId.toString()).doesNotContain(offlineId.toString());
        assertThat(mapper.convertValue(page.get("items").get(0),Map.class).keySet()).containsExactlyInAnyOrder("driverId","vehicleId","vehicleCategory","fleetId","eligibleSnapshot");
        assertThat(snapshot()).isEqualTo(before);presence(driver,false);before=snapshot();
        assertThat(ok(candidatesPath(),admin).get("items").isEmpty()).isTrue();assertThat(snapshot()).isEqualTo(before);
        assertThatThrownBy(this::offer).isInstanceOf(eu.taxido.backend.drivers.application.DriverException.class);
        assertThat(count("dispatch_offer")).isZero();assertThat(count("dispatch_capacity_reservation")).isZero();
        Files.writeString(Path.of("target/i13-http-e2e.txt"),"PASS: disposable PostgreSQL 17; synthetic ADMIN/identities/sessions; actual customer profile, tariff, quote, CASH booking, ADMIN driver/vehicle approval/assignment HTTP; I12 online/offline HTTP; ADMIN queue/candidates HTTP; offline excluded; stale trusted offer rejected; zero offers/reservations; identical business snapshots across GETs. Local OSRM stub only.\n");
    }
    @ParameterizedTest @ValueSource(ints={1,20,50}) void queueKeysetsAndLimits(int limit) throws Exception {
        for(int i=0;i<51;i++) anotherBooking();
        var expected=runtime.queryForList("SELECT id::text FROM taxido.booking ORDER BY created_at,id",String.class);
        var found=new java.util.ArrayList<String>();String path=QUEUE+"?limit="+limit;
        do {
            var page=ok(path,admin);assertThat(page.get("items").size()).isLessThanOrEqualTo(limit);
            page.get("items").forEach(item->found.add(item.get("bookingId").asString()));
            path=page.get("nextCursor").isNull()?null:QUEUE+"?limit="+limit+"&cursor="+page.get("nextCursor").asString();
        } while(path!=null);
        assertThat(found).containsExactlyElementsOf(expected).doesNotHaveDuplicates();
    }
    @Test void queueEmptyStateChangesAndDeadlineSemantics() throws Exception {
        String cancelled=anotherBooking();assertThat(post(API+"/"+cancelled+"/cancel",Map.of(),customer,null).statusCode()).isEqualTo(200);
        var first=ok(QUEUE+"?limit=1",admin);String cursor=first.get("nextCursor").isNull()?null:first.get("nextCursor").asString();
        assertThat(first.get("items").size()).isEqualTo(1);assertThat(cursor).isNull();
        clock.now=clock.now.plusSeconds(600);String before=snapshot();
        assertThat(ok(QUEUE,admin).get("items").get(0).get("unavailableReason").asString()).isEqualTo("SEARCH_DEADLINE_ELAPSED");
        assertThat(ok(candidatesPath(),admin).get("items").isEmpty()).isTrue();assertThat(snapshot()).isEqualTo(before);
        assertThat(bookingState()).isEqualTo("SEARCHING");
        assertThat(bookings.expireDueBatch()).isEqualTo(1);assertThat(ok(QUEUE,admin).get("items").isEmpty()).isTrue();
        error(getPath(candidatesPath(),admin),404,"BOOKING_NOT_FOUND");
    }
    @Test void nullDeadlineAndDisabledDispatchAreReadOnly() throws Exception {
        migration.update("UPDATE taxido.booking SET search_deadline=NULL WHERE id=?",UUID.fromString(bookingId));
        assertThat(ok(QUEUE,admin).get("items").get(0).get("ready").asBoolean()).isTrue();
        assertThat(ok(candidatesPath(),admin).get("items").size()).isEqualTo(1);
        org.mockito.Mockito.doReturn(false).when(dispatchPolicy).enabled();
        assertThat(ok(QUEUE,admin).get("items").get(0).get("unavailableReason").asString()).isEqualTo("DISPATCH_DISABLED");
        var page=ok(candidatesPath(),admin);assertThat(page.get("ready").asBoolean()).isFalse();assertThat(page.get("items").isEmpty()).isTrue();
    }
    @ParameterizedTest @ValueSource(strings={"DISABLED","UNVERIFIED","ROLE_REVOKED"}) void unavailableCustomerIsNeverReady(String state) throws Exception {
        if(state.equals("DISABLED"))migration.update("UPDATE taxido.identity_account SET state='DISABLED' WHERE id=?",customer.id());
        if(state.equals("UNVERIFIED"))migration.update("UPDATE taxido.identity_account SET state='PENDING_VERIFICATION',email_verified_at=NULL WHERE id=?",customer.id());
        if(state.equals("ROLE_REVOKED"))migration.update("DELETE FROM taxido.identity_account_role WHERE account_id=?",customer.id());
        assertThat(ok(QUEUE,admin).get("items").get(0).get("unavailableReason").asString()).isEqualTo("CUSTOMER_NOT_ACTIVE");
        assertThat(ok(candidatesPath(),admin).get("items").isEmpty()).isTrue();
    }
    @ParameterizedTest @ValueSource(strings={"account","role","pending","suspended","offline","assignment","vehicleActive","vehicleApproval","category","unverified","vehicleRejected","vehicleSuspended"})
    void ineligibleCandidatesAreExcluded(String cause) throws Exception {
        invalidate(cause);
        if(cause.equals("unverified"))migration.update("UPDATE taxido.identity_account SET state='PENDING_VERIFICATION',email_verified_at=NULL WHERE id=?",driver.id());
        if(cause.equals("vehicleRejected") || cause.equals("vehicleSuspended"))migration.update("UPDATE taxido.vehicle SET approval_status=? WHERE id=?",cause.equals("vehicleRejected")?"REJECTED":"SUSPENDED",vehicleId);
        assertThat(ok(candidatesPath(),admin).get("items").isEmpty()).isTrue();
    }
    @ParameterizedTest @ValueSource(strings={"same","different","inactive","driverOnly","vehicleOnly"}) void fleetPolicyMatchesOwningPolicy(String mode) throws Exception {
        String fleet=fleet(),otherFleet=fleet();
        if(!mode.equals("vehicleOnly")) migration.update("INSERT INTO taxido.fleet_driver_affiliation(id,fleet_id,driver_id,started_by,started_at) VALUES (?,?,?,?,?)",UUID.randomUUID(),UUID.fromString(fleet),driverId,admin.id(),java.sql.Timestamp.from(clock.now));
        if(!mode.equals("driverOnly")) migration.update("INSERT INTO taxido.fleet_vehicle_affiliation(id,fleet_id,vehicle_id,started_by,started_at) VALUES (?,?,?,?,?)",UUID.randomUUID(),UUID.fromString(mode.equals("different")?otherFleet:fleet),vehicleId,admin.id(),java.sql.Timestamp.from(clock.now));
        if(mode.equals("inactive"))migration.update("UPDATE taxido.fleet SET active=false WHERE id=?",UUID.fromString(fleet));
        assertThat(ok(candidatesPath(),admin).get("items").size()).isEqualTo(mode.equals("same")?1:0);
        assertThat(drivers.dispatchCandidate(driverId).eligible()).isEqualTo(mode.equals("same"));
    }
    @Test void busyDriverAndBusyVehicleExcludedAndAssignedBookingHidden() throws Exception {
        var offered=offer();assertThat(post(OFFERS+"/"+offered.offerId()+"/accept",Map.of(),driver,null).statusCode()).isEqualTo(200);
        assertThat(ok(QUEUE,admin).get("items").isEmpty()).isTrue();error(getPath(candidatesPath(),admin),404,"BOOKING_NOT_FOUND");
        bookingId=anotherBooking();assertThat(ok(candidatesPath(),admin).get("items").isEmpty()).isTrue();
        // Historical capacity remains attached to the vehicle after administrative reassignment.
        assertThat(post("/api/v1/admin/drivers/"+driverId+"/vehicle-assignments/current/end",null,admin,null).statusCode()).isEqualTo(204);
        var second=seed("busy-car@example.test","DRIVER",passwords.encode(PASSWORD));UUID secondId=readyDriver(second,"BA333AB");
        assertThat(post("/api/v1/admin/drivers/"+secondId+"/vehicle-assignments/current/end",null,admin,null).statusCode()).isEqualTo(204);
        assertThat(post("/api/v1/admin/drivers/"+secondId+"/vehicle-assignments",Map.of("vehicleId",vehicleId),admin,null).statusCode()).isEqualTo(201);
        assertThat(ok(candidatesPath(),admin).get("items").isEmpty()).isTrue();
    }
    @Test void candidateKeysetsAndAvailabilityChangesHaveNoNPlusOne() throws Exception {
        for(int i=0;i<5;i++)readyDriver(seed("page"+i+"@example.test","DRIVER",passwords.encode(PASSWORD)),"PG0000"+i);
        var expected=runtime.queryForList("SELECT id::text FROM taxido.driver_profile ORDER BY id",String.class);var found=new java.util.ArrayList<String>();
        String path=candidatesPath()+"?limit=1";
        do {var page=ok(path,admin);found.addAll(candidateIds(page));path=page.get("nextCursor").isNull()?null:candidatesPath()+"?limit=1&cursor="+page.get("nextCursor").asString();}while(path!=null);
        assertThat(found).containsExactlyElementsOf(expected);
        org.mockito.Mockito.clearInvocations(runtime);assertThat(ok(candidatesPath(),admin).get("items").size()).isEqualTo(6);
        long queries=org.mockito.Mockito.mockingDetails(runtime).getInvocations().stream().filter(i->i.getMethod().getName().equals("query") && i.getMethod().getParameterTypes()[1].equals(org.springframework.jdbc.core.RowMapper.class) && i.getArguments()[0].toString().contains("FROM taxido.driver_profile d")).count();
        assertThat(queries).isEqualTo(1);presence(driver,false);
        assertThat(candidateIds(ok(candidatesPath(),admin))).doesNotContain(driverId.toString());
    }
    @Test void stateChangeBetweenQueuePagesDoesNotRepeatRows() throws Exception {
        String next=anotherBooking();String third=anotherBooking();var page=ok(QUEUE+"?limit=1",admin);
        assertThat(post(API+"/"+next+"/cancel",Map.of(),customer,null).statusCode()).isEqualTo(200);
        var rest=ok(QUEUE+"?limit=1&cursor="+page.get("nextCursor").asString(),admin);
        assertThat(rest.get("items").get(0).get("bookingId").asString()).isNotEqualTo(page.get("items").get(0).get("bookingId").asString()).isIn(bookingId,third);
    }
    @ParameterizedTest @ValueSource(strings={"?limit=0","?limit=51","?limit=-1","?limit=01","?limit=1.0","?cursor=","?cursor=abc","?cursor=%3D"})
    void invalidPagination(String query) throws Exception {for(String path:List.of(QUEUE,candidatesPath()))error(getPath(path+query,admin),400,"INVALID_REQUEST");}
    @Test void securityAndSanitizedErrorsForBothReads() throws Exception {
        var manager=seed("manager@example.test","CUSTOMER",passwords.encode(PASSWORD));String fleet=fleet();
        migration.update("INSERT INTO taxido.fleet_membership(id,fleet_id,account_id,role,started_by,started_at) VALUES (?,?,?,'MANAGER',?,?)",UUID.randomUUID(),UUID.fromString(fleet),manager.id(),admin.id(),java.sql.Timestamp.from(clock.now));
        for(String path:List.of(QUEUE,candidatesPath())) {
            error(getPath(path,null),401,"UNAUTHENTICATED");for(var actor:List.of(customer,driver,manager))error(getPath(path,actor),403,"FORBIDDEN");
        }
        error(getPath(QUEUE+"/"+UUID.randomUUID()+"/candidates",admin),404,"BOOKING_NOT_FOUND");error(getPath(QUEUE+"/invalid/candidates",admin),400,"INVALID_REQUEST");
        csrf();assertThat(request("POST","/api/v1/web/auth/login",Map.of("email",admin.email(),"password",PASSWORD),null,null,jar.get(cookies.csrfCookieName()),jar).statusCode()).isEqualTo(204);
        for(String path:List.of(QUEUE,candidatesPath()))assertThat(request("GET",path,null,null,null,null,jar).statusCode()).isEqualTo(200);
        migration.update("DELETE FROM taxido.identity_account_role WHERE account_id=?",admin.id());
        for(String path:List.of(QUEUE,candidatesPath()))error(getPath(path,admin),403,"FORBIDDEN");
    }
    @ParameterizedTest @ValueSource(strings={"expired","revoked","disabled"}) void deadSessionsCannotRead(String mode) throws Exception {
        if(mode.equals("expired"))clock.now=clock.now.plusSeconds(3600);
        if(mode.equals("revoked"))migration.update("UPDATE taxido.identity_session SET revoked_at=created_at WHERE account_id=?",admin.id());
        if(mode.equals("disabled"))migration.update("UPDATE taxido.identity_account SET state='DISABLED' WHERE id=?",admin.id());
        for(String path:List.of(QUEUE,candidatesPath()))error(getPath(path,admin),401,"UNAUTHENTICATED");
    }
    @Test void databaseFailureIs503NoStoreWithoutSqlLeak() throws Exception {
        org.mockito.Mockito.doThrow(failure()).when(runtime).query(org.mockito.ArgumentMatchers.startsWith("SELECT b.id,b.status"),org.mockito.ArgumentMatchers.<org.springframework.jdbc.core.RowMapper<Object>>any(),org.mockito.ArgumentMatchers.<Object[]>any());
        for(String path:List.of(QUEUE,candidatesPath()))error(getPath(path,admin),503,"DISPATCH_UNAVAILABLE");
    }
    private JsonNode ok(String path,Actor actor)throws Exception {var response=getPath(path,actor);assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(200);assertThat(response.headers().firstValue("cache-control")).contains("no-store");return tree(response);}
    private void error(HttpResponse<String> r,int status,String code) {assertThat(r.statusCode()).describedAs(r.body()).isEqualTo(status);assertThat(r.headers().firstValue("cache-control")).contains("no-store");assertThat(tree(r).get("code").asString()).isEqualTo(code);assertThat(mapper.convertValue(tree(r),Map.class).keySet()).containsExactlyInAnyOrder("status","code","message");assertThat(r.body()).doesNotContain("SQL","@example.test","+421");}
    private List<String> candidateIds(JsonNode page) {var ids=new java.util.ArrayList<String>();page.get("items").forEach(i->ids.add(i.get("driverId").asString()));return ids;}
    private void presence(Actor actor,boolean online)throws Exception {assertThat(request("PATCH","/api/v1/drivers/me/presence",Map.of("online",online),actor.token(),null,null,new LinkedHashMap<>()).statusCode()).isEqualTo(200);}
    private String snapshot() {
        var result=new StringBuilder();for(String table:List.of("booking","booking_stop","booking_transition_audit","driver_profile","driver_administration_audit","vehicle","vehicle_administration_audit","driver_vehicle_assignment","dispatch_offer","dispatch_offer_audit","dispatch_capacity_reservation","dispatch_capacity_release_audit","fleet_audit"))
            result.append(runtime.queryForObject("SELECT COALESCE(jsonb_agg(to_jsonb(t) ORDER BY id),'[]'::jsonb)::text FROM taxido."+table+" t",String.class));return result.toString();
    }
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
    @TestConfiguration(proxyBeanMethods=false) static class Configuration {@Bean @Primary MutableClock bookingClock() {return new MutableClock();}}
    static class MutableClock extends Clock {volatile Instant now=Instant.now();public ZoneId getZone() {return ZoneOffset.UTC;}public Clock withZone(ZoneId zone) {return Clock.fixed(now,zone);}public Instant instant() {return now;}}
}
