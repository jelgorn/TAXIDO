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
import eu.taxido.backend.dispatch.application.GeographicDriverDiscovery;
import eu.taxido.backend.drivers.application.DriverLocationService;
import eu.taxido.backend.drivers.repository.DriverLocationRepository;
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
@Import({DriverLocationIntegrationTest.Configuration.class,GoPayTestConfiguration.class})
class DriverLocationIntegrationTest {
    private static final String APP=UUID.randomUUID().toString(),MIGRATION=UUID.randomUUID().toString(),PASSWORD=UUID.randomUUID()+"-AD01";
    private static final GoogleRoutesMock ROUTING=new GoogleRoutesMock();
    private static Path coverage;
    @Container static final PostgreSQLContainer POSTGRES=new PostgisTestContainer()
            .withDatabaseName("taxido_ad01_test").withUsername("test_bootstrap").withPassword(UUID.randomUUID().toString())
            .withEnv("TAXIDO_DB_APP_PASSWORD",APP).withEnv("TAXIDO_DB_MIGRATION_PASSWORD",MIGRATION)
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/00-bootstrap.sh").toAbsolutePath()),"/docker-entrypoint-initdb.d/00-bootstrap.sh")
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/bootstrap.sql").toAbsolutePath()),"/opt/taxido/bootstrap.sql");
    @DynamicPropertySource static void configure(DynamicPropertyRegistry registry) throws Exception {
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION).defaultSchema("taxido").createSchemas(false).load().migrate();
        coverage=Files.createTempFile("ad01-coverage-",".json");Files.writeString(coverage,"""
                {"approvalReference":"ISOLATED_BROWSER_STUB_ONLY","cells":[{"regionCode":"TEST","municipalityCode":"TEST_CITY","minLatitude":48,"maxLatitude":49,"minLongitude":17,"maxLongitude":18}]}
                """);
        registry.add("spring.datasource.url",POSTGRES::getJdbcUrl);registry.add("spring.datasource.password",()->APP);
        registry.add("taxido.identity.web.development-http",()->true);registry.add("taxido.drivers.location.cleanup-enabled",()->false);
        registry.add("taxido.identity.delivery-enabled",()->false);
        registry.add("taxido.dispatch.offers.enabled",()->true);registry.add("taxido.dispatch.automatic.enabled",()->true);registry.add("taxido.dispatch.automatic.provider",()->"DISABLED");
        registry.add("taxido.bookings.search.enabled",()->true);registry.add("taxido.bookings.search.timeout",()->"PT10M");
        registry.add("taxido.pricing.routing.provider",()->"GOOGLE");registry.add("taxido.pricing.google-routes.endpoint",ROUTING::endpoint);
        registry.add("taxido.pricing.google-routes.isolated-test",()->true);registry.add("taxido.pricing.google-routes.api-key",()->"isolated-test-server-key-no-access");
        registry.add("taxido.pricing.google-routes.coverage-file",()->coverage.toString());
    }
    @Autowired private org.springframework.context.ApplicationContext app;
    @Autowired ObjectMapper mapper;
    @Autowired PasswordEncoder passwords;
    @Autowired TokenSecrets tokens;
    @Autowired MutableClock clock;
    @Autowired GeographicDriverDiscovery geographic;
    @Autowired DriverLocationService locations;
    @Autowired JdbcTemplate runtime;
    @MockitoSpyBean DriverLocationRepository repository;
    @LocalServerPort int port;
    JdbcTemplate owner;
    Actor admin,driver,customer,other;
    UUID driverId,vehicleId;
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
        driverId=UUID.fromString(call(admin,"POST","/admin/drivers",Map.of("accountId",driver.id()),201).get("driverId").asString());
        call(admin,"POST","/admin/drivers/"+driverId+"/approve",null,200);
        vehicleId=UUID.fromString(call(admin,"POST","/admin/vehicles",Map.of("registrationNumber","AD01TEST","brand","Synthetic","model","Location","passengerCapacity",4,"category","ECONOMY"),201).get("vehicleId").asString());
        call(admin,"POST","/admin/vehicles/"+vehicleId+"/approve",null,200);call(admin,"POST","/admin/vehicles/"+vehicleId+"/activity",Map.of("active",true),200);
        call(admin,"POST","/admin/drivers/"+driverId+"/vehicle-assignments",Map.of("vehicleId",vehicleId),201);call(driver,"PATCH","/drivers/me/presence",Map.of("online",true),200);
    }
    @AfterAll static void stop() throws Exception {ROUTING.close();if(coverage!=null) Files.deleteIfExists(coverage);}
    java.util.List<eu.taxido.backend.dispatch.application.DriverPickupEtaProvider.LocationSnapshot> nearby(String category,UUID excluded) {
        var pickup=new eu.taxido.backend.bookings.application.DispatchPickup(UUID.randomUUID(),category,0,java.math.BigDecimal.valueOf(48.123456),java.math.BigDecimal.valueOf(17.123456),clock.instant().plusSeconds(600));
        return geographic.nearest(pickup,20000,excluded==null?java.util.List.of():java.util.List.of(excluded));
    }
    Map<String,Object> sample(Instant at) {return Map.of("latitude",48.123456,"longitude",17.123456,"accuracyMeters",12.5,"observedAt",at.toString());}

    @Test void dispatchCadencesKeepOneFreshPostgisPointAcrossThirtyVirtualMinutes() throws Exception {
        var uri=URI.create("http://127.0.0.1:"+port+"/api/v1/drivers/me/location");
        Instant start=clock.now.plusSeconds(5);
        try(var client=HttpClient.newHttpClient()) {
            for(boolean stationary:List.of(true,false)) {
                for(boolean adaptive:List.of(false,true)) {
                    owner.update("DELETE FROM taxido.driver_current_location WHERE driver_id=?",driverId);
                    org.mockito.Mockito.clearInvocations(repository);
                    // This is the PostgreSQL instance's WAL delta, including locks and any background activity.
                    String walStart=owner.queryForObject("SELECT pg_current_wal_insert_lsn()::text",String.class);
                    Instant expiry=null;
                    int uploads=0;
                    for(int second=0;second<1800;) {
                        clock.now=start.plusSeconds(second);
                        if(expiry!=null) assertThat(clock.now).isBefore(expiry);
                        int fixSecond=second;
                        if(adaptive && second>0) {
                            fixSecond=stationary && second>8?15+((second-16)/8)*8:((second-1)/5)*5;
                        }
                        var observed=start.plusSeconds(fixSecond);
                        var body=new HashMap<>(sample(observed));
                        if(!stationary) body.put("latitude",48.123456+fixSecond/100_000.0);
                        var request=HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(15))
                                .header("Authorization","Bearer "+driver.token()).header("Content-Type","application/json")
                                .PUT(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body))).build();
                        var response=client.send(request,HttpResponse.BodyHandlers.ofString());
                        assertThat(response.statusCode()).isEqualTo(200);
                        var receipt=mapper.readTree(response.body());
                        assertThat(Instant.parse(receipt.get("observedAt").asString())).isEqualTo(observed);
                        expiry=Instant.parse(receipt.get("expiresAt").asString());
                        assertThat(expiry).isEqualTo(observed.plusSeconds(30));
                        uploads++;
                        second+=!adaptive?5:stationary && second>=8?10:8;
                    }
                    var walBytes=owner.queryForObject("SELECT pg_wal_lsn_diff(pg_current_wal_insert_lsn(),CAST(? AS pg_lsn))",Long.class,walStart);
                    assertThat(start.plusSeconds(1800)).isBefore(expiry);
                    assertThat(uploads).isEqualTo(!adaptive?360:stationary?181:225);
                    assertThat(count()).isEqualTo(1);
                    org.mockito.Mockito.verify(repository,org.mockito.Mockito.times(uploads)).upsert(any());
                    System.out.printf("RT-05 PostGIS stationary=%s adaptive=%s writes=%d clusterWalBytes=%d%n",
                            stationary,adaptive,uploads,walBytes);
                }
            }
        }
    }

    @Test void ownsOneLocationFreshnessExpiryRetentionAndMandatoryPostgis() throws Exception {
        assertThat(nearby("ECONOMY",null)).isEmpty();
        var receipt=call(driver,"PUT","/drivers/me/location",sample(clock.now),200);
        assertThat(receipt.propertyNames()).containsExactlyInAnyOrder("driverId","observedAt","receivedAt","expiresAt");
        assertThat(receipt.get("driverId").asString()).isEqualTo(driverId.toString());assertThat(receipt.toString()).doesNotContain("latitude","longitude","accuracyMeters");
        assertThat(nearby("ECONOMY",null)).extracting(eu.taxido.backend.dispatch.application.DriverPickupEtaProvider.LocationSnapshot::driverId).containsExactly(driverId);
        assertThat(nearby("BUSINESS",null)).isEmpty();assertThat(nearby("ECONOMY",driverId)).isEmpty();
        assertThat(call(driver,"PUT","/drivers/me/location",sample(clock.now),200)).isEqualTo(receipt);
        clock.now=clock.now.plusSeconds(30);assertThat(nearby("ECONOMY",null)).isEmpty();assertThat(count()).isEqualTo(1);
        clock.now=clock.now.plusSeconds(271);assertThat(locations.removeExpiredBatch()).isEqualTo(1);assertThat(count()).isZero();assertThat(locations.removeExpiredBatch()).isZero();
        assertThat(runtime.queryForObject("SELECT count(*) FROM pg_extension WHERE extname='postgis'",Integer.class)).isEqualTo(1);
        assertThat(runtime.queryForObject("SELECT current_user",String.class)).isEqualTo("taxido_app");
    }
    @Test void roleOwnershipAndCookieCsrfAreRealHttpBoundaries() throws Exception {
        for(Actor actor:List.of(customer,admin)) call(actor,"PUT","/drivers/me/location",sample(clock.now),403);
        call(null,"PUT","/drivers/me/location",sample(clock.now),403);call(null,"GET","/drivers/me",null,401);
        call(other,"PUT","/drivers/me/location",sample(clock.now),404);assertThat(count()).isZero();
        var body=new HashMap<>(sample(clock.now));body.put("driverId",driverId);call(other,"PUT","/drivers/me/location",body,400);
        call(other,"PUT","/drivers/"+driverId+"/location",sample(clock.now),403);assertThat(count()).isZero();
        Map<String,String> jar=new LinkedHashMap<>();request("GET","/web/auth/csrf",null,null,jar,null);
        var login=request("POST","/web/auth/login",mapper.writeValueAsString(Map.of("email",driver.email(),"password",PASSWORD)),null,jar,jar.get("TAXIDO_DEV_XSRF_TOKEN"));assertThat(login.statusCode()).isEqualTo(204);
        request("GET","/web/auth/csrf",null,null,jar,null);
        assertThat(request("PUT","/drivers/me/location",mapper.writeValueAsString(sample(clock.now)),null,jar,"invalid").statusCode()).isEqualTo(403);assertThat(count()).isZero();
        var success=request("PUT","/drivers/me/location",mapper.writeValueAsString(sample(clock.now)),null,jar,jar.get("TAXIDO_DEV_XSRF_TOKEN"));assertThat(success.statusCode()).isEqualTo(200);assertThat(success.headers().firstValue("cache-control")).contains("no-store");
    }
    @ParameterizedTest @ValueSource(strings={"latitude:-91","latitude:91","longitude:-181","longitude:181","accuracyMeters:0","accuracyMeters:-1","latitude:NaN","longitude:Infinity","latitude:1e999","latitude:\"48\"","accuracyMeters:true","observedAt:123","observedAt:\"invalid\"","latitude:null","extra:1"})
    void rejectsInvalidNumbersTypesAndExtraneousFields(String change) throws Exception {
        var pieces=change.split(":",2);var fields=new LinkedHashMap<String,String>();fields.put("latitude","48.123456");fields.put("longitude","17.123456");fields.put("accuracyMeters","12");fields.put("observedAt","\""+clock.now+"\"");fields.put(pieces[0],pieces[1]);
        String json="{"+fields.entrySet().stream().map(e->"\""+e.getKey()+"\":"+e.getValue()).collect(java.util.stream.Collectors.joining(","))+"}";
        assertThat(request("PUT","/drivers/me/location",json,driver,new LinkedHashMap<>(),null).statusCode()).isEqualTo(400);assertThat(count()).isZero();
    }
    @Test void staleFutureAccuracyOrderingAndRateLimitsCannotRewriteAcceptedSample() throws Exception {
        assertThat(call(driver,"PUT","/drivers/me/location",sample(clock.now.minusSeconds(30)),422)
                .get("code").asString()).isEqualTo("LOCATION_STALE");
        call(driver,"PUT","/drivers/me/location",sample(clock.now.plusMillis(2001)),422);
        var inaccurate=new HashMap<>(sample(clock.now));inaccurate.put("accuracyMeters",101);call(driver,"PUT","/drivers/me/location",inaccurate,422);
        call(driver,"PUT","/drivers/me/location",sample(clock.now),200);
        call(driver,"PUT","/drivers/me/location",sample(clock.now.minusMillis(1)),409);
        call(driver,"PUT","/drivers/me/location",sample(clock.now.plusMillis(1)),429);
        clock.now=clock.now.plusSeconds(2);call(driver,"PUT","/drivers/me/location",sample(clock.now),200);assertThat(count()).isEqualTo(1);
        assertThat(repository.current(driverId).orElseThrow().observedAt()).isEqualTo(clock.now);
        assertThatThrownBy(()->runtime.update("UPDATE taxido.driver_current_location SET observed_at=observed_at-interval '1 second' WHERE driver_id=?",driverId)).isInstanceOf(DataIntegrityViolationException.class);
    }
    @Test void concurrentUpdatesNeverOverwriteANewerAcceptedSample() throws Exception {
        var start=new CountDownLatch(1);Instant older=clock.now.minusSeconds(1),newer=clock.now;
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()) {
            var a=pool.submit(()->{start.await();return request("PUT","/drivers/me/location",mapper.writeValueAsString(sample(older)),driver,new LinkedHashMap<>(),null);});
            var b=pool.submit(()->{start.await();return request("PUT","/drivers/me/location",mapper.writeValueAsString(sample(newer)),driver,new LinkedHashMap<>(),null);});start.countDown();
            var first=a.get(20,TimeUnit.SECONDS);var second=b.get(20,TimeUnit.SECONDS);
            assertThat(List.of(first.statusCode(),second.statusCode())).contains(200);assertThat(first.statusCode()==200 && second.statusCode()==200).isFalse();
            assertThat(first.statusCode()==200?second.statusCode():first.statusCode()).isIn(409,429);
            assertThat(repository.current(driverId).orElseThrow().observedAt()).isEqualTo(first.statusCode()==200?older:newer);assertThat(count()).isEqualTo(1);
        }
    }
    @ParameterizedTest @ValueSource(strings={"offline","suspended","role","account","vehicleActive","vehicleApproval","category","assignment","fleetMismatch","fleetInactive"})
    void currentLocationNeverOverridesOperationalEligibility(String condition) throws Exception {
        call(driver,"PUT","/drivers/me/location",sample(clock.now),200);
        switch(condition) {
            case "offline" -> call(driver,"PATCH","/drivers/me/presence",Map.of("online",false),200);
            case "suspended" -> call(admin,"POST","/admin/drivers/"+driverId+"/suspend",Map.of("reason","Synthetic AD01 suspension"),200);
            case "role" -> owner.update("DELETE FROM taxido.identity_account_role WHERE account_id=? AND role='DRIVER'",driver.id());
            case "account" -> owner.update("UPDATE taxido.identity_account SET state='DISABLED' WHERE id=?",driver.id());
            case "vehicleActive" -> call(admin,"POST","/admin/vehicles/"+vehicleId+"/activity",Map.of("active",false),200);
            case "vehicleApproval" -> owner.update("UPDATE taxido.vehicle SET approval_status='PENDING' WHERE id=?",vehicleId);
            case "category" -> owner.update("UPDATE taxido.vehicle SET category='BUSINESS' WHERE id=?",vehicleId);
            case "assignment" -> call(admin,"POST","/admin/drivers/"+driverId+"/vehicle-assignments/current/end",null,204);
            default -> {
                call(admin,"POST","/admin/drivers/"+driverId+"/vehicle-assignments/current/end",null,204);
                var fleet=call(admin,"POST","/admin/fleets",Map.of("name","Synthetic AD01 fleet"),201).get("fleetId").asString();
                call(admin,"POST","/admin/fleets/"+fleet+"/activity",Map.of("active",true),200);call(admin,"POST","/admin/fleets/"+fleet+"/drivers",Map.of("driverId",driverId),201);
                if(condition.equals("fleetInactive")) {call(admin,"POST","/admin/fleets/"+fleet+"/vehicles",Map.of("vehicleId",vehicleId),201);call(admin,"POST","/admin/drivers/"+driverId+"/vehicle-assignments",Map.of("vehicleId",vehicleId),201);call(admin,"POST","/admin/fleets/"+fleet+"/activity",Map.of("active",false,"reason","Synthetic AD01 deactivation"),200);}
            }
        }
        assertThat(nearby("ECONOMY",null)).isEmpty();
        if(List.of("offline","suspended","role","account").contains(condition)) {
            int status=condition.equals("role")?403:condition.equals("account")?401:409;
            call(driver,"PUT","/drivers/me/location",sample(clock.now.plusMillis(1)),status);
        }
    }
    @Test void realReservationExcludesCapacityAndGpsDoesNotCancelAnAcceptedRide() throws Exception {
        call(driver,"PUT","/drivers/me/location",sample(clock.now),200);
        String id=assignedRide();assertThat(nearby("ECONOMY",null)).isEmpty();
        call(admin,"GET","/admin/dispatch/queue",null,404);
        assertThat(call(driver,"PATCH","/drivers/me/presence",Map.of("online",false),409).get("code").asString())
                .isEqualTo("DRIVER_ACTIVE_RESERVATION");
        clock.now=clock.now.plusSeconds(31);
        assertThat(call(driver,"GET","/drivers/me/active-booking",null,200).get("bookingId").asString()).isEqualTo(id);
        call(driver,"POST","/drivers/me/bookings/"+id+"/arrive",ArrivalFixture.MANUAL,200);
    }
    @Test void runtimeGrantsAreColumnScopedAndErrorsNeverEchoGps() throws Exception {
        assertThat(runtime.queryForObject("SELECT has_table_privilege(current_user,'taxido.driver_current_location','SELECT') AND has_table_privilege(current_user,'taxido.driver_current_location','DELETE')",Boolean.class)).isTrue();
        assertThat(runtime.queryForObject("SELECT has_table_privilege(current_user,'taxido.driver_current_location','UPDATE') OR has_column_privilege(current_user,'taxido.driver_current_location','driver_id','UPDATE') OR has_table_privilege(current_user,'taxido.driver_current_location','TRUNCATE') OR has_schema_privilege(current_user,'taxido','CREATE')",Boolean.class)).isFalse();
        doThrow(new DataAccessResourceFailureException("sensitive SQL 48.123456")).when(repository).current(any());
        var failed=request("PUT","/drivers/me/location",mapper.writeValueAsString(sample(clock.now)),driver,new LinkedHashMap<>(),null);assertThat(failed.statusCode()).isEqualTo(503);
        assertThat(failed.body()).doesNotContain("48.123456","SQL","latitude","longitude");assertThat(failed.headers().firstValue("cache-control")).contains("no-store");assertThat(count()).isZero();
    }
    @ParameterizedTest @ValueSource(strings={"latitudeNaN","latitudeRange","longitudeInfinity","longitudeRange","accuracyNaN","accuracyInfinity","accuracyZero"})
    void databaseConstraintsAlsoRejectNonfiniteOrInvalidGps(String kind) {
        double latitude=kind.equals("latitudeNaN")?Double.NaN:kind.equals("latitudeRange")?91:48;
        double longitude=kind.equals("longitudeInfinity")?Double.POSITIVE_INFINITY:kind.equals("longitudeRange")?181:17;
        double accuracy=kind.equals("accuracyNaN")?Double.NaN:kind.equals("accuracyInfinity")?Double.POSITIVE_INFINITY:kind.equals("accuracyZero")?0:10;
        assertThatThrownBy(()->runtime.update("INSERT INTO taxido.driver_current_location(driver_id,latitude,longitude,accuracy_meters,observed_at,received_at) VALUES (?,?,?,?,?,?)",driverId,latitude,longitude,accuracy,java.sql.Timestamp.from(clock.now),java.sql.Timestamp.from(clock.now))).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(count()).isZero();
    }
    String assignedRide() throws Exception {
        call(customer,"POST","/customers/me",Map.of("firstName","Synthetic","lastName","AD01","phoneNumber","+421900000001"),201);
        var tariff=TariffFixtures.drafts(Map.ofEntries(Map.entry("versionNumber",1),Map.entry("serviceType","TAXI"),Map.entry("vehicleCategory","ECONOMY"),Map.entry("currency","EUR"),Map.entry("perKmNet",1),Map.entry("outsidePerKmNet",1),Map.entry("minimumNet",0),Map.entry("vatPercent",23),Map.entry("validFrom",clock.now.minusSeconds(60)),Map.entry("validUntil",clock.now.plusSeconds(3600))),
                body->call(admin,"POST","/admin/pricing/tariffs",body,201).get("id").asString());
        call(admin,"POST","/admin/pricing/tariffs/"+tariff+"/activate",null,200);
        var quote=call(customer,"POST","/quotes",Map.of("serviceType","TAXI","vehicleCategory","ECONOMY","pickup",Map.of("latitude",48.1,"longitude",17.1),"dropoff",Map.of("latitude",48.4,"longitude",17.4)),201);
        var created=GoPayCardFixture.create(quote.get("quoteId").asString(),UUID.randomUUID().toString(),customer.id(),(path,body,key)->request("POST",path.substring("/api/v1".length()),mapper.writeValueAsString(body),customer,new LinkedHashMap<>(),null,key),app.getBean(eu.taxido.backend.payments.application.GoPayLifecycle.class),mapper);assertThat(created.statusCode()).isEqualTo(201);
        String id=mapper.readTree(created.body()).get("bookingId").asString();var offer=mapper.valueToTree(eu.taxido.backend.dispatch.application.AutomaticOfferFixture.offer(app,UUID.fromString(id),driverId));
        call(driver,"POST","/drivers/me/offers/"+offer.get("offerId").asString()+"/accept",null,200);return id;
    }
    int count() {return runtime.queryForObject("SELECT count(*) FROM taxido.driver_current_location",Integer.class);}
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
    @TestConfiguration(proxyBeanMethods=false) static class Configuration {@Bean @Primary MutableClock locationClock() {return new MutableClock();}}
    static class MutableClock extends Clock {volatile Instant now=Instant.now();public Instant instant() {return now;}public ZoneId getZone() {return ZoneOffset.UTC;}public Clock withZone(ZoneId zone) {return Clock.fixed(now,zone);}}
}
