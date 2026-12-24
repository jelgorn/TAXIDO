package eu.taxido.backend;

import java.net.HttpCookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import eu.taxido.backend.identity.infrastructure.TokenSecrets;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.*;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.*;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.doThrow;
import static org.mockito.ArgumentMatchers.any;

@Testcontainers
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles({"local","test"})
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import({RideLocationIntegrationTest.Configuration.class,GoPayTestConfiguration.class})
class RideLocationIntegrationTest {
    private static final String APP=UUID.randomUUID().toString(),MIGRATION=UUID.randomUUID().toString(),PASSWORD=UUID.randomUUID()+"-I26";
    private static final GoogleRoutesMock ROUTING=new GoogleRoutesMock();
    private static Path coverage;
    @Container static final PostgreSQLContainer POSTGRES=new PostgisTestContainer()
            .withDatabaseName("taxido_i26_test").withUsername("test_bootstrap").withPassword(UUID.randomUUID().toString())
            .withEnv("TAXIDO_DB_APP_PASSWORD",APP).withEnv("TAXIDO_DB_MIGRATION_PASSWORD",MIGRATION)
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/00-bootstrap.sh").toAbsolutePath()),"/docker-entrypoint-initdb.d/00-bootstrap.sh")
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/bootstrap.sql").toAbsolutePath()),"/opt/taxido/bootstrap.sql");
    @DynamicPropertySource static void configure(DynamicPropertyRegistry registry) throws Exception {
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION).defaultSchema("taxido").createSchemas(false).load().migrate();
        coverage=Files.createTempFile("i26-coverage-",".json");Files.writeString(coverage,"""
                {"approvalReference":"ISOLATED_BROWSER_STUB_ONLY","cells":[{"regionCode":"TEST","municipalityCode":"TEST_CITY","minLatitude":48,"maxLatitude":49,"minLongitude":17,"maxLongitude":18}]}
                """);
        registry.add("spring.datasource.url",POSTGRES::getJdbcUrl);registry.add("spring.datasource.password",()->APP);
        registry.add("taxido.tracking.location.cleanup-enabled",()->false);
        registry.add("taxido.tracking.grant.enabled",()->false);
        registry.add("taxido.identity.delivery-enabled",()->false);
        registry.add("taxido.identity.web.development-http",()->true);registry.add("taxido.drivers.location.cleanup-enabled",()->false);
        registry.add("taxido.dispatch.offers.enabled",()->true);registry.add("taxido.dispatch.automatic.enabled",()->true);registry.add("taxido.dispatch.automatic.provider",()->"DISABLED");
        registry.add("taxido.bookings.search.enabled",()->true);registry.add("taxido.bookings.search.timeout",()->"PT10M");
        registry.add("taxido.pricing.routing.provider",()->"GOOGLE");registry.add("taxido.pricing.google-routes.endpoint",ROUTING::endpoint);
        registry.add("taxido.pricing.google-routes.isolated-test",()->true);registry.add("taxido.pricing.google-routes.api-key",()->"isolated-test-server-key-no-access");
        registry.add("taxido.pricing.google-routes.coverage-file",()->coverage.toString());
        // Quotes provision isolated rides; this is not a test of the provider's 60/min default.
        registry.add("taxido.pricing.google-routes.requests-per-minute",()->120);
    }
    @Autowired private org.springframework.context.ApplicationContext app;
    @Autowired ObjectMapper mapper;
    @Autowired PasswordEncoder passwords;
    @Autowired TokenSecrets tokens;
    @Autowired MutableClock clock;
    @Autowired eu.taxido.backend.dispatch.application.RideLocationService tracking;
    @Autowired SqlCounter queries;
    @Autowired JdbcTemplate runtime;
    @Autowired eu.taxido.backend.bookings.application.BookingService bookings;
    @MockitoSpyBean eu.taxido.backend.dispatch.repository.RideLocationRepository repository;
    @LocalServerPort int port;
    JdbcTemplate owner;
    Actor admin,driver,customer,other;
    UUID driverId,vehicleId;
    String booking;
    Actor foreign;
    record Actor(UUID id,String email,String token) { @Override public String toString() {return "Actor[redacted]";} }
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
    private eu.taxido.backend.dispatch.repository.AutomaticDispatchRepository offerClock;
    @BeforeEach void setup() throws Exception {
        org.mockito.Mockito.doAnswer(invocation->clock.instant().truncatedTo(java.time.temporal.ChronoUnit.MICROS)).when(offerClock).now();
        owner=new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION));
        owner.update("UPDATE taxido.google_billing_policy SET approved_scope='taxido-test' WHERE approved_scope IS NULL");
        owner.execute("TRUNCATE taxido.identity_account CASCADE");owner.execute("TRUNCATE taxido.vehicle CASCADE");owner.execute("TRUNCATE taxido.pricing_tariff_version CASCADE");owner.execute("TRUNCATE taxido.identity_rate_limit");
        clock.now=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);String hash=passwords.encode(PASSWORD);
        admin=actor("ADMIN",hash);driver=actor("DRIVER",hash);customer=actor("CUSTOMER",hash);other=actor("DRIVER",hash);
        foreign=actor("CUSTOMER",hash);
        String otherId=call(admin,"POST","/admin/drivers",Map.of("accountId",other.id()),201).get("driverId").asString();
        call(admin,"POST","/admin/drivers/"+otherId+"/approve",null,200);
        driverId=UUID.fromString(call(admin,"POST","/admin/drivers",Map.of("accountId",driver.id()),201).get("driverId").asString());
        call(admin,"POST","/admin/drivers/"+driverId+"/approve",null,200);
        vehicleId=UUID.fromString(call(admin,"POST","/admin/vehicles",Map.of("registrationNumber","I26TEST","brand","Synthetic","model","Location","passengerCapacity",4,"category","ECONOMY"),201).get("vehicleId").asString());
        call(admin,"POST","/admin/vehicles/"+vehicleId+"/approve",null,200);call(admin,"POST","/admin/vehicles/"+vehicleId+"/activity",Map.of("active",true),200);
        call(admin,"POST","/admin/drivers/"+driverId+"/vehicle-assignments",Map.of("vehicleId",vehicleId),201);call(driver,"PATCH","/drivers/me/presence",Map.of("online",true),200);
        booking=assignedRide();
    }
    @AfterAll static void stop() throws Exception {ROUTING.close();if(coverage!=null) Files.deleteIfExists(coverage);}
    Map<String,Object> sample(Instant at) {return Map.of("latitude",48.123456,"longitude",17.123456,"accuracyMeters",12.5,"observedAt",at.toString());}

    String writePath() {return "/drivers/me/bookings/"+booking+"/location";}
    String readPath() {return "/bookings/"+booking+"/driver-location";}
    Instant now() {return repository.now();}
    HttpResponse<String> get(Actor actor) throws Exception {return request("GET",readPath(),null,actor,new LinkedHashMap<>(),null);}
    HttpResponse<String> put(Actor actor,Instant at) throws Exception {return request("PUT",writePath(),mapper.writeValueAsString(sample(at)),actor,new LinkedHashMap<>(),null);}
    @ParameterizedTest @ValueSource(strings={"ASSIGNED","ARRIVED","IN_PROGRESS"})
    void acceptedStatesExposeOnlyAnOwnerScopedMinimalSnapshot(String status) throws Exception {
        if(!status.equals("ASSIGNED")) call(driver,"POST","/drivers/me/bookings/"+booking+"/arrive",ArrivalFixture.MANUAL,200);
        if(status.equals("IN_PROGRESS")) call(driver,"POST","/drivers/me/bookings/"+booking+"/start",null,200);
        assertThat(get(customer).statusCode()).isEqualTo(204);
        String dispatchLocation=runtime.queryForObject("SELECT to_jsonb(l)::text FROM taxido.driver_current_location l WHERE driver_id=?",String.class,driverId);
        var receipt=call(driver,"PUT",writePath(),sample(now()),200);
        assertThat(mapper.convertValue(receipt,Map.class).keySet()).containsExactlyInAnyOrder("observedAt","receivedAt","expiresAt");
        var response=get(customer);assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("cache-control")).contains("no-store");
        var point=mapper.readTree(response.body());assertThat(mapper.convertValue(point,Map.class).keySet()).containsExactlyInAnyOrder("latitude","longitude","accuracyMeters","observedAt","expiresAt");
        assertThat(Instant.parse(point.get("expiresAt").asString())).isEqualTo(Instant.parse(receipt.get("expiresAt").asString()));
        assertThat(count()).isEqualTo(1);
        assertThat(call(customer,"GET","/bookings/"+booking,null,200).toString()).doesNotContain("driverLocation","accuracyMeters");
        assertThat(runtime.queryForObject("SELECT to_jsonb(l)::text FROM taxido.driver_current_location l WHERE driver_id=?",String.class,driverId)).isEqualTo(dispatchLocation);
    }
    @Test void foreignMissingRolesAndSpoofedIdentitiesAreDeniedWithoutDisclosure() throws Exception {
        call(driver,"PUT",writePath(),sample(now()),200);
        var foreignRead=get(foreign);assertThat(foreignRead.statusCode()).isEqualTo(404);
        var missing=request("GET","/bookings/"+UUID.randomUUID()+"/driver-location",null,customer,new LinkedHashMap<>(),null);
        assertThat(missing.body()).isEqualTo(foreignRead.body());
        assertThat(put(other,now()).statusCode()).isEqualTo(404);
        for(Actor actor:List.of(admin,customer,foreign)) assertThat(put(actor,now()).statusCode()).isEqualTo(403);
        for(Actor actor:List.of(admin,driver,other)) assertThat(get(actor).statusCode()).isEqualTo(403);
        assertThat(get(null).statusCode()).isEqualTo(401);
        var spoof=new HashMap<>(sample(now()));spoof.put("driverId",driverId);call(other,"PUT",writePath(),spoof,400);
        assertThat(count()).isEqualTo(1);
    }
    @ParameterizedTest @ValueSource(strings={"COMPLETED","ABORTED"})
    void terminalRidesBlockNewWritesReadsAndDoNotLeakIntoTheNextRide(String terminal) throws Exception {
        call(driver,"PUT",writePath(),sample(now()),200);
        finish(terminal);assertThat(get(customer).statusCode()).isEqualTo(409);assertThat(put(driver,now()).statusCode()).isEqualTo(409);
        String old=booking;booking=newRide();assertThat(get(customer).statusCode()).isEqualTo(204);
        call(driver,"PUT",writePath(),sample(now()),200);assertThat(get(customer).statusCode()).isEqualTo(200);
        assertThat(request("GET","/bookings/"+old+"/driver-location",null,customer,new LinkedHashMap<>(),null).statusCode()).isEqualTo(409);
        assertThat(count()).isEqualTo(2);
    }
    void finish(String terminal) throws Exception {
        if(terminal.equals("COMPLETED")) {
            call(driver,"POST","/drivers/me/bookings/"+booking+"/arrive",ArrivalFixture.MANUAL,200);call(driver,"POST","/drivers/me/bookings/"+booking+"/start",null,200);
            call(driver,"POST","/drivers/me/bookings/"+booking+"/complete",null,200);
        } else {
            HistoricalRideFixture.abort(owner,UUID.fromString(booking),admin.id());
        }
    }
    @ParameterizedTest @ValueSource(strings={"SEARCHING","CANCELLED","EXPIRED"})
    void unassignedAndSearchTerminalStatesAreDistinctFromMissingOwnership(String status) throws Exception {
        var quote=call(customer,"POST","/quotes",Map.of("serviceType","TAXI","vehicleCategory","ECONOMY","pickup",Map.of("latitude",48.1,"longitude",17.1),"dropoff",Map.of("latitude",48.4,"longitude",17.4)),201);
        var created=GoPayCardFixture.create(quote.get("quoteId").asString(),UUID.randomUUID().toString(),customer.id(),(path,body,key)->request("POST",path.substring("/api/v1".length()),mapper.writeValueAsString(body),customer,new LinkedHashMap<>(),null,key),app.getBean(eu.taxido.backend.payments.application.GoPayLifecycle.class),mapper);
        assertThat(created.statusCode()).isEqualTo(200);booking=mapper.readTree(created.body()).get("bookingId").asString();
        if(status.equals("CANCELLED")) call(customer,"POST","/bookings/"+booking+"/cancel",null,200);
        if(status.equals("EXPIRED")) {clock.now=clock.now.plusSeconds(601);assertThat(bookings.expireDueBatch()).isEqualTo(1);}
        assertThat(get(customer).statusCode()).isEqualTo(409);assertThat(get(foreign).statusCode()).isEqualTo(404);
        assertThat(put(driver,now()).statusCode()).isEqualTo(404);
    }
    @ParameterizedTest @ValueSource(strings={"latitude:-91","latitude:91","longitude:-181","longitude:181","accuracyMeters:0","accuracyMeters:-1","latitude:NaN","longitude:Infinity","latitude:1e999","latitude:\"48\"","accuracyMeters:true","observedAt:123","observedAt:\"invalid\"","latitude:null","extra:1","accountId:\"spoof\""})
    void rejectsInvalidNumbersTypesAndExtraneousFields(String change) throws Exception {
        var pieces=change.split(":",2);var fields=new LinkedHashMap<String,String>();fields.put("latitude","48.123456");fields.put("longitude","17.123456");fields.put("accuracyMeters","12");fields.put("observedAt","\""+now()+"\"");fields.put(pieces[0],pieces[1]);
        String json="{"+fields.entrySet().stream().map(e->"\""+e.getKey()+"\":"+e.getValue()).collect(java.util.stream.Collectors.joining(","))+"}";
        var response=request("PUT",writePath(),json,driver,new LinkedHashMap<>(),null);
        assertThat(response.statusCode()).isEqualTo(400);assertThat(response.body()).doesNotContain("48.123456","SQL","latitude","longitude");assertThat(count()).isZero();
    }
    @Test void qualityTimeAndFutureClockSkewNeverExtendExpiry() throws Exception {
        call(driver,"PUT",writePath(),sample(now().minusSeconds(45)),422);
        call(driver,"PUT",writePath(),sample(now().plusSeconds(3)),422);
        var bad=new HashMap<>(sample(now()));bad.put("accuracyMeters",101);call(driver,"PUT",writePath(),bad,422);
        var receipt=call(driver,"PUT",writePath(),sample(now().plusSeconds(1)),200);
        assertThat(Instant.parse(receipt.get("expiresAt").asString())).isEqualTo(Instant.parse(receipt.get("receivedAt").asString()).plusSeconds(45));
    }
    @Test void duplicateIsReadOnlyConflictingSameTimeAndOlderSamplesCannotReplaceNewer() throws Exception {
        var at=now();var first=call(driver,"PUT",writePath(),sample(at),200);
        String version=runtime.queryForObject("SELECT xmin::text||':'||ctid::text FROM taxido.ride_current_location WHERE booking_id=?",String.class,UUID.fromString(booking));
        for(int i=0;i<4;i++) assertThat(call(driver,"PUT",writePath(),sample(at),200)).isEqualTo(first);
        assertThat(runtime.queryForObject("SELECT xmin::text||':'||ctid::text FROM taxido.ride_current_location WHERE booking_id=?",String.class,UUID.fromString(booking))).isEqualTo(version);
        var conflict=new HashMap<>(sample(at));conflict.put("latitude",48.2);call(driver,"PUT",writePath(),conflict,409);
        assertThat(put(driver,at.minusSeconds(1)).statusCode()).isEqualTo(409);
        assertThat(put(driver,at.plusMillis(1)).statusCode()).isEqualTo(429);
    }
    @ParameterizedTest @ValueSource(strings={"suspended","driverRole","driverAccount","driverSession","customerRole","customerSession"})
    void lossOfAuthorizationHidesAlreadyStoredGpsWithoutChangingLifecycle(String cause) throws Exception {
        call(driver,"PUT",writePath(),sample(now()),200);
        switch(cause) {
            case "suspended" -> call(admin,"POST","/admin/drivers/"+driverId+"/suspend",Map.of("reason","Synthetic I26 suspension"),200);
            case "driverRole" -> owner.update("DELETE FROM taxido.identity_account_role WHERE account_id=? AND role='DRIVER'",driver.id());
            case "driverAccount" -> owner.update("UPDATE taxido.identity_account SET state='DISABLED' WHERE id=?",driver.id());
            case "driverSession" -> call(driver,"POST","/auth/logout",null,204);
            case "customerRole" -> owner.update("DELETE FROM taxido.identity_account_role WHERE account_id=? AND role='CUSTOMER'",customer.id());
            case "customerSession" -> call(customer,"POST","/auth/logout",null,204);
        }
        int read=cause.equals("customerRole")?403:cause.equals("customerSession")?401:204;
        assertThat(get(customer).statusCode()).isEqualTo(read);
        if(cause.startsWith("driver") || cause.equals("suspended")) assertThat(put(driver,now()).statusCode()).isIn(401,403,404,409);
        assertThat(runtime.queryForObject("SELECT status FROM taxido.booking WHERE id=?",String.class,UUID.fromString(booking))).isEqualTo("ASSIGNED");
        assertThat(runtime.queryForObject("SELECT status FROM taxido.dispatch_capacity_reservation WHERE booking_id=?",String.class,UUID.fromString(booking))).isEqualTo("ACTIVE");
    }
    @Test void legacyRideLocationUsesAcceptedReservationForUnexpectedOfflineProfile() throws Exception {
        call(driver,"PATCH","/drivers/me/presence",Map.of("online",false),409);
        owner.update("UPDATE taxido.driver_profile SET online=false WHERE id=?",driverId);
        call(driver,"PUT","/drivers/me/location",sample(now()),409);
        call(driver,"PUT",writePath(),sample(now()),200);assertThat(get(customer).statusCode()).isEqualTo(200);
        call(admin,"POST","/admin/drivers/"+driverId+"/vehicle-assignments/current/end",null,204);
        assertThat(get(customer).statusCode()).isEqualTo(200);
    }
    @Test void concurrentFloodAllowsOnlyOneChangedSampleAndNoOlderOverwrite() throws Exception {
        var start=new CountDownLatch(1);Instant at=now();var results=new ArrayList<Future<HttpResponse<String>>>();
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()) {
            for(int i=0;i<12;i++) {Instant observed=at.plusMillis(i);results.add(pool.submit(()->{start.await();return put(driver,observed);}));}
            start.countDown();var codes=new ArrayList<Integer>();for(var result:results) codes.add(result.get(30,TimeUnit.SECONDS).statusCode());
            assertThat(codes).filteredOn(code->code==200).hasSize(1);assertThat(codes).allMatch(code->List.of(200,409,429).contains(code));
        }
        var latest=repository.current(UUID.fromString(booking)).orElseThrow();
        assertThat(put(driver,latest.observedAt().minusMillis(1)).statusCode()).isEqualTo(409);assertThat(count()).isEqualTo(1);
        // Once the DB interval elapses, a newer sample is accepted and remains the winner against delayed old HTTP.
        Thread.sleep(10050);
        Instant newer=now();assertThat(put(driver,newer).statusCode()).isEqualTo(200);
        assertThat(put(driver,latest.observedAt()).statusCode()).isEqualTo(409);
        assertThat(repository.current(UUID.fromString(booking)).orElseThrow().observedAt()).isEqualTo(newer);
    }
    @ParameterizedTest @ValueSource(strings={"COMPLETED","ABORTED"})
    void concurrentTerminalCommandAndUploadLeaveNoReadableOrNewTerminalPoint(String terminal) throws Exception {
        if(terminal.equals("COMPLETED")) {call(driver,"POST","/drivers/me/bookings/"+booking+"/arrive",ArrivalFixture.MANUAL,200);call(driver,"POST","/drivers/me/bookings/"+booking+"/start",null,200);}
        var start=new CountDownLatch(1);
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()) {
            var upload=pool.submit(()->{start.await();return put(driver,now());});
            var end=pool.submit(()->{start.await();if(terminal.equals("COMPLETED"))
                    return request("POST","/drivers/me/bookings/"+booking+"/complete",null,driver,new LinkedHashMap<>(),null);
                    HistoricalRideFixture.abort(owner,UUID.fromString(booking),admin.id());
                    return request("GET","/bookings/"+booking,null,customer,new LinkedHashMap<>(),null);});
            start.countDown();assertThat(upload.get(30,TimeUnit.SECONDS).statusCode()).isIn(200,409);assertThat(end.get(30,TimeUnit.SECONDS).statusCode()).isEqualTo(200);
        }
        assertThat(get(customer).statusCode()).isEqualTo(409);assertThat(put(driver,now()).statusCode()).isEqualTo(409);
    }
    @ParameterizedTest @ValueSource(ints={46,301})
    void staleSampleAndCleanupAreIndependentAndBounded(int age) throws Exception {
        var r=runtime.queryForMap("SELECT id,driver_id FROM taxido.dispatch_capacity_reservation WHERE booking_id=?",UUID.fromString(booking));
        UUID session=runtime.queryForObject("SELECT id FROM taxido.identity_session WHERE account_id=?",UUID.class,driver.id());
        owner.update("INSERT INTO taxido.ride_current_location VALUES (?,?,?,?,48,17,10,clock_timestamp()-(? * interval '1 second'),clock_timestamp()-(? * interval '1 second'))",UUID.fromString(booking),r.get("id"),driverId,session,age,age);
        assertThat(get(customer).statusCode()).isEqualTo(204);assertThat(count()).isEqualTo(1);
        assertThat(tracking.removeExpiredBatch()).isEqualTo(age>300?1:0);assertThat(tracking.removeExpiredBatch()).isZero();
        assertThat(get(customer).statusCode()).isEqualTo(204);
    }
    @Test void cookieCsrfAndNoStoreUseExistingIdentityRules() throws Exception {
        var jar=new LinkedHashMap<String,String>();request("GET","/web/auth/csrf",null,null,jar,null);
        assertThat(request("POST","/web/auth/login",mapper.writeValueAsString(Map.of("email",driver.email(),"password",PASSWORD)),null,jar,jar.get("TAXIDO_DEV_XSRF_TOKEN")).statusCode()).isEqualTo(204);
        request("GET","/web/auth/csrf",null,null,jar,null);
        assertThat(request("PUT",writePath(),mapper.writeValueAsString(sample(now())),null,jar,"invalid").statusCode()).isEqualTo(403);
        var response=request("PUT",writePath(),mapper.writeValueAsString(sample(now())),null,jar,jar.get("TAXIDO_DEV_XSRF_TOKEN"));
        assertThat(response.statusCode()).isEqualTo(200);assertThat(response.headers().firstValue("cache-control")).contains("no-store");
    }
    @Test void unavailableStoreReturnsSafe503AndNeverEchoesCoordinates() throws Exception {
        doThrow(new DataAccessResourceFailureException("sensitive SQL 48.123456")).when(repository).current(any());
        for(var response:List.of(get(customer),put(driver,now()))) {
            assertThat(response.statusCode()).isEqualTo(503);assertThat(response.body()).doesNotContain("48.123456","SQL","latitude","longitude");assertThat(response.headers().firstValue("cache-control")).contains("no-store");
        }
    }
    @Test void runtimePrivilegesAndCompositeForeignKeyPreventCrossRideRebinding() throws Exception {
        call(driver,"PUT",writePath(),sample(now()),200);
        assertThat(runtime.queryForObject("SELECT has_table_privilege(current_user,'taxido.ride_current_location','SELECT') AND has_table_privilege(current_user,'taxido.ride_current_location','DELETE')",Boolean.class)).isTrue();
        assertThat(runtime.queryForObject("SELECT has_table_privilege(current_user,'taxido.ride_current_location','UPDATE') OR has_table_privilege(current_user,'taxido.ride_current_location','INSERT') OR has_table_privilege(current_user,'taxido.ride_current_location','TRUNCATE') OR has_column_privilege(current_user,'taxido.ride_current_location','booking_id','UPDATE') OR has_column_privilege(current_user,'taxido.ride_current_location','reservation_id','UPDATE') OR has_column_privilege(current_user,'taxido.ride_current_location','driver_id','UPDATE') OR has_function_privilege('public','taxido.guard_ride_location_order()','EXECUTE')",Boolean.class)).isFalse();
        assertThatThrownBy(()->runtime.update("UPDATE taxido.ride_current_location SET observed_at=observed_at-interval '1 second'")).isInstanceOf(DataIntegrityViolationException.class);
        finish("COMPLETED");booking=newRide();
        assertThatThrownBy(()->owner.update("INSERT INTO taxido.ride_current_location SELECT ?,reservation_id,driver_id,source_session_id,latitude,longitude,accuracy_meters,observed_at,received_at FROM taxido.ride_current_location",UUID.fromString(booking))).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(get(customer).statusCode()).isEqualTo(204);assertThat(count()).isEqualTo(1);
        assertThat(runtime.queryForObject("SELECT current_user",String.class)).isEqualTo("taxido_app");
    }
    @Test void repeatedGetsMildLoadQueryBudgetPlansAndProviderIsolationAreMeasured() throws Exception {
        Instant at=now();int providerCalls=ROUTING.calls.get();
        queries.executions.set(0);call(driver,"PUT",writePath(),sample(at),200);int write=queries.executions.get();
        queries.executions.set(0);call(driver,"PUT",writePath(),sample(at),200);int duplicate=queries.executions.get();
        queries.executions.set(0);assertThat(put(driver,at.plusMillis(1)).statusCode()).isEqualTo(429);int limited=queries.executions.get();
        queries.executions.set(0);assertThat(get(customer).statusCode()).isEqualTo(200);int read=queries.executions.get();
        queries.executions.set(0);long started=System.nanoTime();
        for(int i=0;i<20;i++) assertThat(get(customer).statusCode()).isEqualTo(200);
        assertThat(queries.executions.get()).isEqualTo(read*20);long sequentialMillis=TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started);
        queries.executions.set(0);started=System.nanoTime();
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()) {
            var jobs=new ArrayList<Future<HttpResponse<String>>>();for(int i=0;i<24;i++) jobs.add(pool.submit(()->get(customer)));
            for(var job:jobs) assertThat(job.get(30,TimeUnit.SECONDS).statusCode()).isEqualTo(200);
        }
        long concurrentMillis=TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started);
        assertThat(queries.executions.get()).isEqualTo(read*24);assertThat(read).isLessThanOrEqualTo(13);assertThat(write).isLessThanOrEqualTo(25);
        assertThat(ROUTING.calls.get()).isEqualTo(providerCalls);assertThat(count()).isEqualTo(1);
        String plan=String.join("\n",owner.queryForList("EXPLAIN (ANALYZE,BUFFERS) SELECT * FROM taxido.ride_current_location WHERE booking_id='"+booking+"'",String.class));
        assertThat(plan).contains("Index Scan","ride_current_location_pkey");
        Files.writeString(Path.of("target/i26-plan.txt"),plan.replace(booking,"[synthetic-booking-id]")+"\n");
        Files.writeString(Path.of("target/i26-budget.txt"),"write="+write+" duplicate="+duplicate+" rateLimited="+limited+" read="+read+"\n20 sequential GET ms="+sequentialMillis+"\n24 concurrent GET ms="+concurrentMillis+"\ntracking provider calls=0\nPK plan: Index Scan using ride_current_location_pkey, rows=1\n");
    }
    @Test void dbClockControlsTrackingEvenWhenApplicationClockDiffers() throws Exception {
        clock.now=clock.now.minusSeconds(60);
        var response=put(driver,now());assertThat(response.statusCode()).isEqualTo(200);assertThat(get(customer).statusCode()).isEqualTo(200);
        var receipt=mapper.readTree(response.body());
        assertThat(Instant.parse(receipt.get("receivedAt").asString())).isAfter(clock.now.plusSeconds(59));
    }
    @Test void waitingUploadRechecksApprovalAfterTheDriverLock() throws Exception {
        try(var connection=owner.getDataSource().getConnection();var pool=Executors.newVirtualThreadPerTaskExecutor()) {
            connection.setAutoCommit(false);
            try(var lock=connection.prepareStatement("SELECT id FROM taxido.driver_profile WHERE id=? FOR UPDATE")) {lock.setObject(1,driverId);lock.executeQuery().close();}
            var upload=pool.submit(()->put(driver,now()));
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
            boolean waiting=false;
            while(!waiting && System.nanoTime()<deadline) {
                waiting=Boolean.TRUE.equals(runtime.queryForObject("SELECT EXISTS (SELECT 1 FROM pg_stat_activity WHERE usename='taxido_app' AND wait_event_type='Lock')",Boolean.class));
                if(!waiting) Thread.sleep(20);
            }
            assertThat(waiting).isTrue();
            try(var suspend=connection.prepareStatement("UPDATE taxido.driver_profile SET online=false,approval_status='SUSPENDED' WHERE id=?")) {suspend.setObject(1,driverId);suspend.executeUpdate();}
            connection.commit();assertThat(upload.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(409);
        }
        assertThat(count()).isZero();
    }
    @ParameterizedTest @ValueSource(strings={"terminal","session"})
    void inFlightReadKeepsItsSnapshotAndTheNextReadSeesRevocation(String change) throws Exception {
        call(driver,"PUT",writePath(),sample(now()),200);
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        var firstRead=new java.util.concurrent.atomic.AtomicBoolean(true);
        org.mockito.Mockito.doAnswer(invocation->{
            var result=invocation.callRealMethod();
            if(firstRead.compareAndSet(true,false)) {
                entered.countDown();
                assertThat(release.await(10,TimeUnit.SECONDS)).isTrue();
            }
            return result;
        })
                .when(repository).current(UUID.fromString(booking));
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()) {
            var read=pool.submit(()->get(customer));
            try {assertThat(entered.await(5,TimeUnit.SECONDS)).isTrue();if(change.equals("terminal")) finish("COMPLETED");else call(driver,"POST","/auth/logout",null,204);}
            finally {release.countDown();}
            assertThat(read.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(200);
        }
        assertThat(get(customer).statusCode()).isEqualTo(change.equals("terminal")?409:204);
    }
    @ParameterizedTest @ValueSource(strings={"latitudeNaN","latitudeRange","longitudeInfinity","longitudeRange","accuracyNaN","accuracyInfinity","accuracyZero"})
    void postgresRejectsNonfiniteGpsIndependentlyOfHttp(String kind) throws Exception {
        call(driver,"PUT",writePath(),sample(now()),200);
        double latitude=kind.equals("latitudeNaN")?Double.NaN:kind.equals("latitudeRange")?91:48;
        double longitude=kind.equals("longitudeInfinity")?Double.POSITIVE_INFINITY:kind.equals("longitudeRange")?181:17;
        double accuracy=kind.equals("accuracyNaN")?Double.NaN:kind.equals("accuracyInfinity")?Double.POSITIVE_INFINITY:kind.equals("accuracyZero")?0:10;
        assertThatThrownBy(()->runtime.update("UPDATE taxido.ride_current_location SET latitude=?,longitude=?,accuracy_meters=?,observed_at=observed_at+interval '1 second',received_at=received_at+interval '1 second'",latitude,longitude,accuracy)).isInstanceOf(DataIntegrityViolationException.class);
    }
    @Test void cleanupSkipsLockedExpiredPointsWithoutDelayingAnUpload() throws Exception {
        var reservation=runtime.queryForMap("SELECT id FROM taxido.dispatch_capacity_reservation WHERE booking_id=?",UUID.fromString(booking));
        UUID session=runtime.queryForObject("SELECT id FROM taxido.identity_session WHERE account_id=?",UUID.class,driver.id());
        owner.update("INSERT INTO taxido.ride_current_location VALUES (?,?,?,?,48,17,10,clock_timestamp()-interval '301 seconds',clock_timestamp()-interval '301 seconds')",UUID.fromString(booking),reservation.get("id"),driverId,session);
        try(var connection=owner.getDataSource().getConnection();var pool=Executors.newVirtualThreadPerTaskExecutor()) {
            connection.setAutoCommit(false);
            try(var lock=connection.prepareStatement("SELECT booking_id FROM taxido.ride_current_location WHERE booking_id=? FOR UPDATE")) {lock.setObject(1,UUID.fromString(booking));lock.executeQuery().close();}
            var cleanup=pool.submit(()->tracking.removeExpiredBatch());
            try {assertThat(cleanup.get(3,TimeUnit.SECONDS)).isZero();} finally {connection.rollback();}
        }
        assertThat(count()).isEqualTo(1);assertThat(tracking.removeExpiredBatch()).isEqualTo(1);
    }
    String assignedRide() throws Exception {
        call(customer,"POST","/customers/me",Map.of("firstName","Synthetic","lastName","I26","phoneNumber","+421900000001"),201);
        var tariff=TariffFixtures.drafts(Map.ofEntries(Map.entry("versionNumber",1),Map.entry("serviceType","TAXI"),Map.entry("vehicleCategory","ECONOMY"),Map.entry("currency","EUR"),Map.entry("perKmNet",1),Map.entry("outsidePerKmNet",1),Map.entry("minimumNet",0),Map.entry("vatPercent",23),Map.entry("validFrom",clock.now.minusSeconds(60)),Map.entry("validUntil",clock.now.plusSeconds(3600))),
                body->call(admin,"POST","/admin/pricing/tariffs",body,201).get("id").asString());
        call(admin,"POST","/admin/pricing/tariffs/"+tariff+"/activate",null,200);
        return newRide();
    }
    String newRide() throws Exception {
        var quote=call(customer,"POST","/quotes",Map.of("serviceType","TAXI","vehicleCategory","ECONOMY","pickup",Map.of("latitude",48.1,"longitude",17.1),"dropoff",Map.of("latitude",48.4,"longitude",17.4)),201);
        var created=GoPayCardFixture.create(quote.get("quoteId").asString(),UUID.randomUUID().toString(),customer.id(),(path,body,key)->request("POST",path.substring("/api/v1".length()),mapper.writeValueAsString(body),customer,new LinkedHashMap<>(),null,key),app.getBean(eu.taxido.backend.payments.application.GoPayLifecycle.class),mapper);assertThat(created.statusCode()).isEqualTo(200);
        String id=mapper.readTree(created.body()).get("bookingId").asString();var offer=mapper.valueToTree(eu.taxido.backend.dispatch.application.AutomaticOfferFixture.offer(app,UUID.fromString(id),driverId));
        call(driver,"POST","/drivers/me/offers/"+offer.get("offerId").asString()+"/accept",null,200);return id;
    }
    int count() {return runtime.queryForObject("SELECT count(*) FROM taxido.ride_current_location",Integer.class);}
    Actor actor(String role,String hash) {
        UUID id=UUID.randomUUID();String email=id+"@example.test",token=tokens.generate();
        owner.update("INSERT INTO taxido.identity_account VALUES (?,?,'ACTIVE',?,?)",id,email,java.sql.Timestamp.from(clock.now),java.sql.Timestamp.from(clock.now));
        owner.update("INSERT INTO taxido.identity_credentials VALUES (?,?)",id,hash);owner.update("INSERT INTO taxido.identity_account_role VALUES (?,?)",id,role);
        owner.update("INSERT INTO taxido.identity_session(id,account_id,token_hash,created_at,expires_at) VALUES (?,?,?,?,?)",UUID.randomUUID(),id,tokens.hash(token),java.sql.Timestamp.from(clock.now),java.sql.Timestamp.from(clock.now.plusSeconds(3600)));
        return new Actor(id,email,token);
    }
    JsonNode call(Actor actor,String method,String path,Object body,int status) throws Exception {
        var result=request(method,path,body==null?null:mapper.writeValueAsString(body),actor,new LinkedHashMap<>(),null);
        assertThat(result.statusCode()).as(method+" "+path+" (redacted)").isEqualTo(status);return result.body().isEmpty()?null:mapper.readTree(result.body());
    }
    HttpResponse<String> request(String method,String path,String body,Actor actor,Map<String,String> jar,String csrf) throws Exception {return request(method,path,body,actor,jar,csrf,null);}
    HttpResponse<String> request(String method,String path,String body,Actor actor,Map<String,String> jar,String csrf,String key) throws Exception {
        var b=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1"+path)).timeout(Duration.ofSeconds(15));
        if(actor!=null) b.header("Authorization","Bearer "+actor.token());if(csrf!=null) b.header("X-XSRF-TOKEN",csrf);if(key!=null) b.header("Idempotency-Key",key);
        if(!jar.isEmpty()) b.header("Cookie",jar.entrySet().stream().map(e->e.getKey()+"="+e.getValue()).collect(java.util.stream.Collectors.joining("; ")));
        if(body!=null) b.header("Content-Type","application/json");
        try(var client=HttpClient.newHttpClient()) {var result=client.send(b.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(body)).build(),HttpResponse.BodyHandlers.ofString());
            result.headers().allValues("set-cookie").forEach(header->HttpCookie.parse(header).forEach(cookie->{if(cookie.getMaxAge()==0) jar.remove(cookie.getName());else jar.put(cookie.getName(),cookie.getValue());}));return result;}
    }
    @TestConfiguration(proxyBeanMethods=false) static class Configuration {@Bean @Primary MutableClock locationClock() {return new MutableClock();}
        @Bean static SqlCounter sqlCounter() {return new SqlCounter();}}
    static class MutableClock extends Clock {volatile Instant now=Instant.now();public Instant instant() {return now;}public ZoneId getZone() {return ZoneOffset.UTC;}public Clock withZone(ZoneId zone) {return Clock.fixed(now,zone);}}
}
