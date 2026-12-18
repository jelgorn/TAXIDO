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
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import eu.taxido.backend.bookings.application.BookingService;
import eu.taxido.backend.identity.infrastructure.TokenSecrets;
import eu.taxido.backend.identity.infrastructure.WebCookiePolicy;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataAccessException;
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
import static org.mockito.Mockito.doAnswer;

@Testcontainers
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles("test")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import({DriverArrivalIntegrationTest.Configuration.class,GoPayTestConfiguration.class})
class DriverArrivalIntegrationTest {
    private static final String PASSWORD="Booking-integration-password",APP_PASSWORD=UUID.randomUUID().toString(),MIGRATION_PASSWORD=UUID.randomUUID().toString();
    private static final String API="/api/v1/bookings",TARIFFS="/api/v1/admin/pricing/tariffs";
    private static final GoogleRoutesMock ROUTING=new GoogleRoutesMock();
    private static Path coverage;
    private static Flyway flyway;
    @Container static final PostgreSQLContainer POSTGRES=new PostgisTestContainer()
            .withDatabaseName("taxido_dispatch_test").withUsername("test_bootstrap").withPassword(UUID.randomUUID().toString())
            .withEnv("TAXIDO_DB_APP_PASSWORD",APP_PASSWORD).withEnv("TAXIDO_DB_MIGRATION_PASSWORD",MIGRATION_PASSWORD)
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/00-bootstrap.sh").toAbsolutePath()),"/docker-entrypoint-initdb.d/00-bootstrap.sh")
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/bootstrap.sql").toAbsolutePath()),"/opt/taxido/bootstrap.sql");
    @DynamicPropertySource static void configure(DynamicPropertyRegistry registry) throws Exception {
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD).defaultSchema("taxido").createSchemas(false).target("13").load().migrate();
        flyway=Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD).defaultSchema("taxido").createSchemas(false).load();
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(56);
        coverage=Files.createTempDirectory(Path.of("target").toAbsolutePath(),"booking-test-").resolve("coverage.json");
        Files.writeString(coverage,"""
                {"approvalReference":"ISOLATED_BOOKING_TEST","cells":[{"regionCode":"TEST","municipalityCode":"TEST_CITY",
                "minLatitude":48,"maxLatitude":49,"minLongitude":17,"maxLongitude":18}]}
                """);
        registry.add("taxido.dispatch.offers.enabled",()->true);registry.add("taxido.dispatch.automatic.enabled",()->true);registry.add("taxido.dispatch.automatic.provider",()->"DISABLED");registry.add("taxido.dispatch.offers.batch-size",()->2);
        registry.add("taxido.bookings.search.enabled",()->true);registry.add("taxido.bookings.search.timeout",()->"PT10M");
        registry.add("spring.datasource.url",POSTGRES::getJdbcUrl);registry.add("spring.datasource.password",()->APP_PASSWORD);
        ROUTING.configure(registry,coverage);
    }
    @Autowired private eu.taxido.backend.payments.application.GoPayLifecycle goPayWorker;
    @Autowired private JdbcTemplate runtime;
    @Autowired private PasswordEncoder passwords;
    @Autowired private TokenSecrets tokens;
    @Autowired private WebCookiePolicy cookies;
    @Autowired private ObjectMapper mapper;
    @Autowired private MutableClock clock;
    @Autowired private BookingService bookings;
    @Autowired private org.springframework.transaction.PlatformTransactionManager transactions;
    @Autowired private eu.taxido.backend.fleet.application.FleetService fleets;
    @MockitoSpyBean private eu.taxido.backend.bookings.repository.BookingRepository bookingRepository;
    @MockitoSpyBean private eu.taxido.backend.vehicles.repository.VehicleAuditRepository vehicleAudits;
    @MockitoSpyBean private eu.taxido.backend.dispatch.repository.DispatchRepository offers;
    @Autowired private org.springframework.context.ApplicationContext app;
    @Autowired private eu.taxido.backend.dispatch.application.DispatchService dispatch;
    @Autowired private eu.taxido.backend.drivers.application.DriverService drivers;
    @Autowired private eu.taxido.backend.identity.repository.IdentityRepository identities;
    @LocalServerPort private int port;
    private JdbcTemplate migration;
    private Actor admin,customer,other,driver;
    private String tariffId,quote,bookingId;
    private UUID driverId,vehicleId,acceptedOffer;
    private static final String OFFERS="/api/v1/drivers/me/offers";
    private final Map<String,String> jar=new LinkedHashMap<>();
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
    private eu.taxido.backend.dispatch.repository.AutomaticDispatchRepository offerClock;
    @BeforeEach void fixture() throws Exception {
        org.mockito.Mockito.doAnswer(invocation->clock.instant().truncatedTo(java.time.temporal.ChronoUnit.MICROS)).when(offerClock).now();
        migration=new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD));
        migration.execute("TRUNCATE taxido.pricing_tariff_version CASCADE");migration.execute("TRUNCATE taxido.identity_account CASCADE");migration.execute("TRUNCATE taxido.identity_rate_limit");
        migration.update("UPDATE taxido.google_billing_policy SET approved_scope='taxido-test' WHERE approved_scope IS NULL");
        ROUTING.reset();jar.clear();clock.now=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);String hash=passwords.encode(PASSWORD);
        admin=seed("admin@example.test","ADMIN",hash);customer=seed("customer@example.test","CUSTOMER",hash);other=seed("other@example.test","CUSTOMER",hash);driver=seed("driver@example.test","DRIVER",hash);
        for(Actor actor:List.of(customer,other)) assertThat(post("/api/v1/customers/me",Map.of("firstName","Test","lastName","Customer","phoneNumber","+421900123456"),actor,null).statusCode()).isEqualTo(201);
        var draft=new HashMap<String,Object>();draft.put("versionNumber",1);draft.put("serviceType","TAXI");draft.put("vehicleCategory","ECONOMY");draft.put("currency","EUR");
        draft.put("perKmNet",1);draft.put("outsidePerKmNet",1);draft.put("minimumNet",0);draft.put("vatPercent",23);
        draft.put("validFrom",clock.now.minusSeconds(60));draft.put("validUntil",clock.now.plusSeconds(3600));
        tariffId=TariffFixtures.drafts(draft,body->{
            var response=post(TARIFFS,body,admin,null);assertThat(response.statusCode()).isEqualTo(201);
            return tree(response).get("id").asString();
        });
        assertThat(post(TARIFFS+"/"+tariffId+"/activate",null,admin,null).statusCode()).isEqualTo(200);quote=createQuote(customer,true);
        bookingId=tree(create(quote,key(),customer)).get("bookingId").asString();driverId=readyDriver(driver,"BA123AB");vehicleId=drivers.dispatchCandidate(driverId).vehicleId();
        acceptedOffer=offer().offerId();assertThat(accept(acceptedOffer,driver).statusCode()).isEqualTo(200);
    }
    @AfterAll static void stop() throws Exception {ROUTING.close();if(coverage!=null) {Files.deleteIfExists(coverage);Files.deleteIfExists(coverage.getParent());}}

    @Test void availabilityIsBlockedThroughArrivalStartAndAllowedAfterCapacityRelease() throws Exception {
        String reserved=capacity();
        for(String action:List.of("arrive","start","complete")) {
            var offline=presence(false);
            assertThat(offline.statusCode()).isEqualTo(409);
            assertThat(tree(offline).get("code").asString()).isEqualTo("DRIVER_ACTIVE_RESERVATION");
            assertThat(capacity()).isEqualTo(reserved);
            assertThat(post("/api/v1/drivers/me/bookings/"+bookingId+"/"+action,ArrivalFixture.body(action,Map.of()),driver,null).statusCode()).isEqualTo(200);
            if(!action.equals("complete")) assertThat(capacity()).isEqualTo(reserved);
        }
        assertThat(presence(false).statusCode()).isEqualTo(200);
        assertThat(tree(getPath("/api/v1/drivers/me",driver)).get("online").asBoolean()).isFalse();
        assertThat(presence(true).statusCode()).isEqualTo(200);
        assertThat(bookingState()).isEqualTo("COMPLETED");
        assertThat(runtime.queryForObject("SELECT status FROM taxido.dispatch_capacity_reservation",String.class)).isEqualTo("RELEASED");
        assertThat(runtime.queryForObject("SELECT release_reason FROM taxido.dispatch_capacity_reservation",String.class)).isEqualTo("RIDE_COMPLETED");
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.dispatch_capacity_release_audit",Integer.class)).isEqualTo(1);
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.dispatch_offer_audit WHERE new_state='ACCEPTED'",Integer.class)).isEqualTo(1);
        assertThat(tree(getPath("/api/v1/drivers/me",driver)).get("online").asBoolean()).isTrue();
    }

    @Test void unexpectedOfflineDriverCannotGoOnlineDuringAnActiveReservation() throws Exception {
        migration.update("UPDATE taxido.driver_profile SET online=false WHERE id=?",driverId);
        var online=presence(true);
        assertThat(online.statusCode()).isEqualTo(409);
        assertThat(tree(online).get("code").asString()).isEqualTo("DRIVER_ACTIVE_RESERVATION");
        assertThat(tree(getPath("/api/v1/drivers/me",driver)).get("online").asBoolean()).isFalse();
        assertThat(arrive(driver).statusCode()).isEqualTo(200);
    }

    private HttpResponse<String> presence(boolean online) throws Exception {
        return request("PATCH","/api/v1/drivers/me/presence",Map.of("online",online),driver.token(),null,null,new LinkedHashMap<>());
    }

    @ParameterizedTest @ValueSource(strings={"offline","complete"})
    void offlineAndCompletionSerializeAndOnlyCompletionReleasesCapacity(String first) throws Exception {
        assertThat(arrive(driver).statusCode()).isEqualTo(200);
        assertThat(post("/api/v1/drivers/me/bookings/"+bookingId+"/start",Map.of(),driver,null).statusCode()).isEqualTo(200);
        var entered=new CountDownLatch(1); var release=new CountDownLatch(1); var pid=new java.util.concurrent.atomic.AtomicInteger();
        Runnable hold=()->{
            pid.set(runtime.queryForObject("SELECT pg_backend_pid()",Integer.class)); entered.countDown();
            try {assertThat(release.await(10,TimeUnit.SECONDS)).isTrue();}catch(InterruptedException failure){Thread.currentThread().interrupt();throw new IllegalStateException(failure);}
        };
        if(first.equals("offline")) {
            doAnswer(i->{var result=i.callRealMethod();hold.run();return result;}).when(offers).hasActiveReservation(driverId);
        } else {
            doAnswer(i->{var result=i.callRealMethod();hold.run();return result;}).when(offers).release(any(),any());
        }
        Callable<HttpResponse<String>> offline=()->request("PATCH","/api/v1/drivers/me/presence",Map.of("online",false),driver.token(),null,null,new LinkedHashMap<>()),
                complete=()->post("/api/v1/drivers/me/bookings/"+bookingId+"/complete",Map.of(),driver,null);
        try(var pool=Executors.newFixedThreadPool(2)) {
            var one=pool.submit(first.equals("offline")?offline:complete); assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();
            var two=pool.submit(first.equals("offline")?complete:offline);
            try {awaitBlockedBy(pid.get());}finally {release.countDown();}
            assertThat(one.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(first.equals("offline")?409:200);
            assertThat(two.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(200);
        }finally {release.countDown();}
        assertThat(bookingState()).isEqualTo("COMPLETED");
        assertThat(runtime.queryForObject("SELECT release_reason FROM taxido.dispatch_capacity_reservation",String.class)).isEqualTo("RIDE_COMPLETED");
        assertThat(count("dispatch_capacity_release_audit")).isEqualTo(1);
        assertThat(tree(getPath("/api/v1/drivers/me",driver)).get("online").asBoolean()).isEqualTo(first.equals("offline"));
    }

    @Test void arrivalStoresOneServerTimeAndAuditWithoutChangingCapacityAssignmentOrSnapshots() throws Exception {
        String snapshot=snapshot(),capacity=capacity(),assignment=assignment();var response=arrive(driver);assertThat(response.statusCode()).isEqualTo(200);
        var result=tree(response);assertThat(result.get("bookingId").asString()).isEqualTo(bookingId);assertThat(result.get("status").asString()).isEqualTo("ARRIVED");
        assertThat(result.get("driverId").asString()).isEqualTo(driverId.toString());assertThat(result.get("vehicleId").asString()).isEqualTo(vehicleId.toString());assertThat(Instant.parse(result.get("arrivedAt").asString())).isEqualTo(clock.now);
        assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");assertArrived();assertThat(snapshot()).isEqualTo(snapshot);assertThat(capacity()).isEqualTo(capacity);assertThat(assignment()).isEqualTo(assignment);
        assertThat(runtime.queryForMap("SELECT previous_state,new_state,actor_type,actor_account_id,actor_driver_id,reason_code FROM taxido.booking_transition_audit WHERE operation='ARRIVE'"))
                .containsEntry("previous_state","ASSIGNED").containsEntry("new_state","ARRIVED").containsEntry("actor_type","DRIVER").containsEntry("actor_account_id",driver.id()).containsEntry("actor_driver_id",driverId).containsEntry("reason_code","DRIVER_ARRIVED");
        assertThat(getPath(API+"/"+bookingId,customer).statusCode()).isEqualTo(200);assertThat(tree(getPath(API+"/"+bookingId,customer)).get("status").asString()).isEqualTo("ARRIVED");
    }
    @Test void standardArrivalReadsFreshAcceptedDriverSampleAtFortyMeters() throws Exception {
        sample(40,12);
        assertThat(tree(active(driver)).at("/arrival/outcome").asString()).isEqualTo("INSIDE_ZONE");
        assertThat(tree(active(driver)).at("/arrival/radiusMeters").asInt()).isEqualTo(100);
        assertAssigned();
        int routes=ROUTING.calls.get();
        assertThat(standard().statusCode()).isEqualTo(200);
        assertThat(ROUTING.calls.get()).isEqualTo(routes);
        assertGeography("STANDARD","INSIDE_ZONE");
    }
    @Test void geographyIsInclusiveAtRadiusAndRejectsJustOutside() throws Exception {
        for(double distance:new double[]{99.99,100,100.01}) {
            sample(distance,50);
            assertThat(tree(active(driver)).at("/arrival/outcome").asString()).as("projected distance %.2f m",distance)
                    .isEqualTo(distance<=100?"INSIDE_ZONE":"OUTSIDE_ZONE");
        }
        assertAssigned();
    }
    @Test void outOfZoneStandardDenialAllowsSeparatelyConfirmedManualArrivalWithoutChangingPickup() throws Exception {
        sample(120,10);
        var pickup=tree(active(driver)).at("/stops/0");
        assertThat(tree(standard()).path("code").asString()).isEqualTo("ARRIVAL_OUTSIDE_ZONE");
        assertThat(tree(post(arrivalPath(),Map.of(),driver,null)).path("code").asString()).isEqualTo("ARRIVAL_OUTSIDE_ZONE");
        assertAssigned();
        assertThat(tree(arrive(driver)).at("/stops/0")).isEqualTo(pickup);
        assertGeography("MANUAL","OUTSIDE_ZONE");
        assertThat(standard().statusCode()).isEqualTo(200);
        assertGeography("MANUAL","OUTSIDE_ZONE");
    }
    @Test void manualIntentInsideZoneKeepsActualGeographicResult() throws Exception {
        sample(10,10);
        assertThat(arrive(driver).statusCode()).isEqualTo(200);
        assertGeography("MANUAL","INSIDE_ZONE");
    }
    @ParameterizedTest @ValueSource(strings={"GPS_STALE","GPS_INACCURATE","GPS_UNAVAILABLE","PICKUP_UNAVAILABLE"})
    void rechecksGeographyAtCommandAndPreservesManualPath(String outcome) throws Exception {
        sample(20,10);
        assertThat(tree(active(driver)).at("/arrival/outcome").asString()).isEqualTo("INSIDE_ZONE");
        UUID id=UUID.fromString(bookingId);
        if(outcome.equals("GPS_STALE")) clock.now=clock.now.plusSeconds(31);
        if(outcome.equals("GPS_INACCURATE")) sample(20,51);
        if(outcome.equals("GPS_UNAVAILABLE")) migration.update("DELETE FROM taxido.driver_current_location WHERE driver_id=?",driverId);
        var denied=outcome.equals("PICKUP_UNAVAILABLE")?standardAfterPickupRemoval(id):standard();
        assertThat(tree(denied).path("code").asString()).isEqualTo("ARRIVAL_"+outcome);
        assertAssigned();
        assertThat(arrive(driver).statusCode()).isEqualTo(200);
        assertGeography("MANUAL",outcome);
        if(outcome.equals("PICKUP_UNAVAILABLE")) assertThat(tree(active(driver)).at("/stops/0/latitude").isNull()).isTrue();
    }

    private HttpResponse<String> standardAfterPickupRemoval(UUID id) throws Exception {
        migration.update("UPDATE taxido.booking_stop SET source='PLACES' WHERE booking_id=? AND kind='PICKUP'",id);
        try(var pool=Executors.newSingleThreadExecutor();var lock=migration.getDataSource().getConnection()) {
            lock.setAutoCommit(false);
            int pid;
            try(var row=lock.prepareStatement("SELECT pg_backend_pid() FROM taxido.booking WHERE id=? FOR UPDATE")) {
                row.setObject(1,id);
                try(var found=row.executeQuery()) {assertThat(found.next()).isTrue();pid=found.getInt(1);}
            }
            try(var remove=lock.prepareStatement("""
                    UPDATE taxido.booking_stop SET latitude=NULL,longitude=NULL WHERE booking_id=? AND kind='PICKUP'
                    """)) {
                remove.setObject(1,id);
                assertThat(remove.executeUpdate()).isEqualTo(1);
            }
            var arrival=pool.submit(this::standard);
            awaitBlockedBy(pid);
            lock.commit();
            return arrival.get(10,TimeUnit.SECONDS);
        }
    }
    @Test void assignedCustomerCancelRacingManualArrivalCannotOverwriteTheAssignment() throws Exception {
        var results=race(()->post(API+"/"+bookingId+"/cancel",null,customer,null),()->arrive(driver));
        assertThat(results.getFirst().statusCode()).isEqualTo(409);
        assertThat(results.getLast().statusCode()).isEqualTo(200);
        assertArrived();
    }
    private HttpResponse<String> standard() throws Exception {
        return post(arrivalPath(),Map.of("mode","STANDARD"),driver,null);
    }
    private void assertGeography(String mode,String result) {
        assertArrived();
        assertThat(runtime.queryForMap("""
                SELECT arrival_mode,arrival_geography,arrival_radius_meters FROM taxido.booking_transition_audit
                WHERE operation='ARRIVE' AND booking_id=?
                """,UUID.fromString(bookingId))).containsEntry("arrival_mode",mode)
                .containsEntry("arrival_geography",result).containsEntry("arrival_radius_meters",100);
    }
    private void sample(double meters,double accuracy) throws Exception {
        var point=runtime.queryForMap("""
                SELECT taxido_geo.ST_Y(point) AS latitude,taxido_geo.ST_X(point) AS longitude
                FROM (SELECT taxido_geo.ST_Project(
                    taxido_geo.ST_SetSRID(taxido_geo.ST_MakePoint(17.1,48.1),4326)::taxido_geo.geography,?,0
                    )::taxido_geo.geometry point) p
                """,meters);
        var last=runtime.queryForObject("SELECT MAX(observed_at) FROM taxido.driver_current_location WHERE driver_id=?",
                java.sql.Timestamp.class,driverId);
        if(last!=null && last.toInstant().isAfter(clock.now)) clock.now=last.toInstant();
        clock.now=clock.now.plusSeconds(3);
        point.put("accuracyMeters",accuracy);
        point.put("observedAt",clock.now);
        assertThat(request("PUT","/api/v1/drivers/me/location",point,driver.token(),null,null,new LinkedHashMap<>()).statusCode())
                .isEqualTo(200);
    }
    @Test void arrivalRetryKeepsOriginalResponseTimestampReservationAndAudit() throws Exception {
        var first=arrive(driver);assertThat(first.statusCode()).isEqualTo(200);var time=arrivalTime();clock.now=clock.now.plusSeconds(60);var retry=arrive(driver);
        assertThat(retry.statusCode()).isEqualTo(200);assertThat(retry.body()).isEqualTo(first.body());assertThat(arrivalTime()).isEqualTo(time);assertArrived();
        assertThat(accept(acceptedOffer,driver).statusCode()).isEqualTo(200);assertThat(tree(accept(acceptedOffer,driver)).get("status").asString()).isEqualTo("ASSIGNED");assertArrived();
    }
    @Test void twoParallelArrivalRequestsHaveOneTransitionAndIdenticalResults() throws Exception {
        var results=race(()->arrive(driver),()->arrive(driver));assertThat(results).allSatisfy(r->assertThat(r.statusCode()).isEqualTo(200));assertThat(results.get(0).body()).isEqualTo(results.get(1).body());assertArrived();
    }
    @Test void socketResponseLossAfterCommitCanRetryWithoutAnotherArrival() throws Exception {
        try(var socket=new java.net.Socket("127.0.0.1",port)) {
            String body=mapper.writeValueAsString(ArrivalFixture.MANUAL);
            String headers="POST "+arrivalPath()+" HTTP/1.1\r\nHost: 127.0.0.1:"+port+"\r\nAuthorization: Bearer "+driver.token()+"\r\nContent-Type: application/json\r\nContent-Length: "+body.length()+"\r\nConnection: close\r\n\r\n"+body;
            socket.getOutputStream().write(headers.getBytes(java.nio.charset.StandardCharsets.US_ASCII));socket.getOutputStream().flush();
            long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);while(arrivalTime()==null && System.nanoTime()<until)java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));assertArrived();
        }
        var time=arrivalTime();assertThat(arrive(driver).statusCode()).isEqualTo(200);assertThat(arrivalTime()).isEqualTo(time);assertArrived();
    }
    @Test void activeBookingContainsOnlyOwnAcceptedRouteInStopOrder() throws Exception {
        var response=active(driver);assertThat(response.statusCode()).isEqualTo(200);assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");var result=tree(response);
        assertThat(result.get("bookingId").asString()).isEqualTo(bookingId);assertThat(result.get("status").asString()).isEqualTo("ASSIGNED");assertThat(result.get("arrivedAt").isNull()).isTrue();
        assertThat(result.get("stops").size()).isEqualTo(4);assertThat(result.get("stops").get(0).get("kind").asString()).isEqualTo("PICKUP");assertThat(result.get("stops").get(3).get("kind").asString()).isEqualTo("DROPOFF");
        for(int i=0;i<4;i++)assertThat(result.get("stops").get(i).get("position").asInt()).isEqualTo(i);
        assertThat(result.get("stops").get(0).get("latitude").asString()).startsWith("48.1");
        assertThat(response.body()).doesNotContain("customerId","ownerAccountId","quoteId","reservationId","acceptedOfferId","actor","audit","token",customer.email(),"contact","price","grossTotal");
        assertThat(arrive(driver).statusCode()).isEqualTo(200);assertThat(tree(active(driver)).get("arrivedAt").asString()).isEqualTo(tree(arrive(driver)).get("arrivedAt").asString());assertArrived();
    }
    @Test void anotherDriverCannotArriveOrReadThisBookingEvenAfterSuccessfulArrival() throws Exception {
        Actor second=seed("second@example.test","DRIVER",passwords.encode(PASSWORD));readyDriver(second,"BA456CD");
        assertThat(arrive(second).statusCode()).isEqualTo(404);assertThat(active(second).statusCode()).isEqualTo(404);
        assertThat(post(arrivalPath(),Map.of("mode","STANDARD"),second,null).statusCode()).isEqualTo(404);
        assertThat(post("/api/v1/drivers/me/bookings/"+UUID.randomUUID()+"/arrive",Map.of(),second,null).body()).isEqualTo(arrive(second).body());
        assertThat(arrive(driver).statusCode()).isEqualTo(200);assertThat(arrive(second).statusCode()).isEqualTo(404);assertArrived();
    }
    @Test void driversWithSeparateReservationsOnlySeeTheirOwnActiveBookingRegardlessOfQueryUuid() throws Exception {
        Actor second=seed("second@example.test","DRIVER",passwords.encode(PASSWORD));UUID secondId=readyDriver(second,"BA456CD");String secondBooking=tree(create(createQuote(other,false),key(),other)).get("bookingId").asString();var secondOffer=eu.taxido.backend.dispatch.application.AutomaticOfferFixture.offer(app,UUID.fromString(secondBooking),secondId);assertThat(accept(secondOffer.offerId(),second).statusCode()).isEqualTo(200);
        assertThat(tree(active(second)).get("bookingId").asString()).isEqualTo(secondBooking);assertThat(arrive(second).statusCode()).isEqualTo(404);
        assertThat(tree(getPath("/api/v1/drivers/me/active-booking?bookingId="+secondBooking,driver)).get("bookingId").asString()).isEqualTo(bookingId);assertThat(bookingState()).isEqualTo("ASSIGNED");
    }
    @Test void anonymousCustomerAndAdminHaveNoArrivalOrActiveBookingOverride() throws Exception {
        assertThat(request("POST",arrivalPath(),Map.of(),null,null,null,new LinkedHashMap<>()).statusCode()).isEqualTo(403);assertThat(getPath("/api/v1/drivers/me/active-booking",null).statusCode()).isEqualTo(401);
        for(Actor actor:List.of(customer,admin)){assertThat(arrive(actor).statusCode()).isEqualTo(403);assertThat(active(actor).statusCode()).isEqualTo(403);}assertAssigned();
    }
    @ParameterizedTest @ValueSource(strings={"account","role","session"})
    void liveAccountRoleAndSessionAreRequiredForArrivalAndActiveRead(String cause) throws Exception {
        if(cause.equals("session"))migration.update("UPDATE taxido.identity_session SET revoked_at=now() WHERE account_id=?",driver.id());else invalidate(cause);
        assertThat(arrive(driver).statusCode()).isIn(401,403);assertThat(active(driver).statusCode()).isIn(401,403);assertAssigned();
    }
    @Test void suspensionBlocksArrivalAndRetryButRetainsReadableActiveReservation() throws Exception {
        assertThat(post("/api/v1/admin/drivers/"+driverId+"/suspend",Map.of("reason","Isolated test"),admin,null).statusCode()).isEqualTo(200);
        assertThat(arrive(driver).statusCode()).isEqualTo(409);assertThat(active(driver).statusCode()).isEqualTo(200);assertAssigned();
        migration.update("UPDATE taxido.driver_profile SET approval_status='APPROVED' WHERE id=?",driverId);assertThat(arrive(driver).statusCode()).isEqualTo(200);
        assertThat(post("/api/v1/admin/drivers/"+driverId+"/suspend",Map.of("reason","Isolated test"),admin,null).statusCode()).isEqualTo(200);assertThat(arrive(driver).statusCode()).isEqualTo(409);assertArrived();
    }
    @ParameterizedTest @ValueSource(strings={"offline","assignment","vehicleActive","vehicleApproval"})
    void acceptedReservationRemainsAuthorityAfterOperationalChanges(String cause) throws Exception {
        invalidate(cause);String original=capacity();assertThat(arrive(driver).statusCode()).isEqualTo(200);assertThat(capacity()).isEqualTo(original);assertArrived();
    }
    @ParameterizedTest @ValueSource(strings={"SEARCHING","CANCELLED","EXPIRED","WAITING_PAYMENT","IN_PROGRESS","COMPLETED","ABORTED"})
    void unsupportedBookingStatesDoNotAllowArrival(String status) throws Exception {
        if(status.equals("IN_PROGRESS")){assertThat(arrive(driver).statusCode()).isEqualTo(200);assertThat(post("/api/v1/drivers/me/bookings/"+bookingId+"/start",Map.of(),driver,null).statusCode()).isEqualTo(200);}else {
            assertThatThrownBy(()->migration.update("UPDATE taxido.booking SET status=? WHERE id=?",status,UUID.fromString(bookingId))).isInstanceOf(DataAccessException.class);stubBookingStatus(status);
        }assertThat(arrive(driver).statusCode()).isEqualTo(409);
        assertThat(bookingState()).isEqualTo(status.equals("IN_PROGRESS")?status:"ASSIGNED");if(status.equals("IN_PROGRESS")){assertThat(arrivalTime()).isNotNull();assertThat(arrivalAuditCount()).isEqualTo(1);}else{assertThat(arrivalTime()).isNull();assertThat(arrivalAuditCount()).isZero();}assertCapacity();
    }
    @ParameterizedTest @ValueSource(strings={"IN_PROGRESS","COMPLETED","CANCELLED","ABORTED"})
    void laterStateIsNotMisrepresentedAsSuccessfulArrivalRetry(String status) throws Exception {
        assertThat(arrive(driver).statusCode()).isEqualTo(200);var original=arrivalTime();if(status.equals("IN_PROGRESS"))assertThat(post("/api/v1/drivers/me/bookings/"+bookingId+"/start",Map.of(),driver,null).statusCode()).isEqualTo(200);else {
            assertThatThrownBy(()->migration.update("UPDATE taxido.booking SET status=? WHERE id=?",status,UUID.fromString(bookingId))).isInstanceOf(DataAccessException.class);stubBookingStatus(status);
        }
        assertThat(arrive(driver).statusCode()).isEqualTo(409);assertThat(active(driver).statusCode()).isEqualTo(status.equals("IN_PROGRESS")?200:409);assertThat(arrivalTime()).isEqualTo(original);assertThat(arrivalAuditCount()).isEqualTo(1);assertCapacity();
    }
    @Test void releasedReservationCannotAuthorizeArrivalOrReadAndRetryNeverRecreatesCapacity() throws Exception {
        assertThat(arrive(driver).statusCode()).isEqualTo(200);var original=arrivalTime();for(String action:List.of("start","complete"))assertThat(post("/api/v1/drivers/me/bookings/"+bookingId+"/"+action,Map.of(),driver,null).statusCode()).isEqualTo(200);
        assertThat(arrive(driver).statusCode()).isEqualTo(404);assertThat(active(driver).statusCode()).isEqualTo(404);assertThat(arrivalTime()).isEqualTo(original);assertThat(arrivalAuditCount()).isEqualTo(1);assertThat(count("dispatch_capacity_reservation")).isEqualTo(1);
    }
    @Test void bookingWithoutActiveReservationCannotArrive() throws Exception {
        for(String action:List.of("arrive","start","complete"))assertThat(post("/api/v1/drivers/me/bookings/"+bookingId+"/"+action,ArrivalFixture.body(action,Map.of()),driver,null).statusCode()).isEqualTo(200);var original=arrivalTime();assertThat(arrive(driver).statusCode()).isEqualTo(404);assertThat(arrivalTime()).isEqualTo(original);assertThat(arrivalAuditCount()).isEqualTo(1);
    }
    @Test void reservationWithoutMatchingAcceptanceAuditDoesNotAuthorizeBookingAccess() throws Exception {
        migration.execute("DELETE FROM taxido.booking_transition_audit WHERE operation='ASSIGN'");assertThat(arrive(driver).statusCode()).isEqualTo(404);assertThat(active(driver).statusCode()).isEqualTo(404);assertThat(arrivalTime()).isNull();assertCapacity();
    }
    @Test void missingAndMalformedBookingIdsAreSafeAndDoNotChangeOwnBooking() throws Exception {
        assertThat(post("/api/v1/drivers/me/bookings/"+UUID.randomUUID()+"/arrive",Map.of(),driver,null).statusCode()).isEqualTo(404);
        assertThat(post("/api/v1/drivers/me/bookings/bad/arrive",Map.of(),driver,null).statusCode()).isEqualTo(400);assertAssigned();
    }
    @ParameterizedTest @ValueSource(strings={"driverId","vehicleId","status","arrivedAt","arrivalTimestamp","reservationId"})
    void arrivalRejectsAllClientAuthorityFields(String field) throws Exception {assertThat(post(arrivalPath(),Map.of(field,"untrusted"),driver,null).statusCode()).isEqualTo(400);assertAssigned();}
    @Test void arrivalAllowsEmptyBodyAndCookieTransportRequiresCsrf() throws Exception {
        csrf();assertThat(request("POST","/api/v1/web/auth/login",Map.of("email",driver.email(),"password",PASSWORD),null,null,jar.get(cookies.csrfCookieName()),jar).statusCode()).isEqualTo(204);csrf();
        assertThat(request("GET","/api/v1/drivers/me/active-booking",null,null,null,null,jar).statusCode()).isEqualTo(200);
        assertThat(request("POST",arrivalPath(),Map.of(),null,null,null,jar).statusCode()).isEqualTo(403);assertAssigned();
        assertThat(request("POST",arrivalPath(),Map.of(),driver.token(),null,jar.get(cookies.csrfCookieName()),jar).statusCode()).isEqualTo(400);
        assertThat(request("POST",arrivalPath(),ArrivalFixture.MANUAL,null,null,jar.get(cookies.csrfCookieName()),jar).statusCode()).isEqualTo(200);assertArrived();
    }
    @Test @ExtendWith(OutputCaptureExtension.class)
    void arrivalAuditFailureRollsBackTimeAndStateAndRetrySucceeds(CapturedOutput output) throws Exception {
        var once=new AtomicBoolean();doAnswer(i->{i.callRealMethod();if(once.compareAndSet(false,true))throw failure();return null;}).when(bookingRepository).arrivalAudit(any(),any(),any(),any(),any(),any(),any());
        String original=capacity();var failed=arrive(driver);assertThat(failed.statusCode()).isEqualTo(503);assertThat(failed.body()).doesNotContain("sensitive","SQL",driver.token());assertThat(output.getAll()).doesNotContain("sensitive dispatch SQL",driver.token());assertAssigned();assertThat(capacity()).isEqualTo(original);
        assertThat(arrive(driver).statusCode()).isEqualTo(200);assertArrived();
    }
    @Test void clockCannotBackdateArrivalBeforeAcceptance() throws Exception {clock.now=clock.now.minusNanos(1000);assertThat(arrive(driver).statusCode()).isEqualTo(409);assertAssigned();}
    @Test void workersAndCustomerCancellationCannotUndoArrivedOrFreeCapacity() throws Exception {
        assertThat(arrive(driver).statusCode()).isEqualTo(200);clock.now=clock.now.plusSeconds(601);
        assertThat(bookings.expireDueBatch()).isZero();assertThat(dispatch.reconcileBatch()).isZero();assertThat(post(API+"/"+bookingId+"/cancel",Map.of(),customer,null).statusCode()).isEqualTo(409);assertArrived();
    }
    @Test void v14RuntimePrivilegesAndConstraintsProtectSnapshotsAuditsAndCapacity() throws Exception {
        assertThat(flyway.info().current().getVersion().toString()).isEqualTo("69");assertThat(flyway.validateWithResult().validationSuccessful).isTrue();assertThat(flyway.migrate().migrationsExecuted).isZero();
        for(String sql:List.of("UPDATE taxido.booking SET status='ARRIVED'","UPDATE taxido.booking SET arrived_at='infinity'","UPDATE taxido.booking SET arrived_at=created_at-interval '1 second'","UPDATE taxido.booking SET arrived_at=created_at","UPDATE taxido.booking SET contact_name=contact_name","UPDATE taxido.booking SET quote_id=quote_id","UPDATE taxido.booking_transition_audit SET reason_code=reason_code","DELETE FROM taxido.booking_transition_audit","UPDATE taxido.dispatch_capacity_reservation SET status='RELEASED',released_at=created_at","DELETE FROM taxido.dispatch_capacity_reservation","ALTER TABLE taxido.booking ADD bad integer"))assertThatThrownBy(()->runtime.execute(sql)).isInstanceOf(DataAccessException.class);
        assertThat(arrive(driver).statusCode()).isEqualTo(200);assertThatThrownBy(()->runtime.execute("UPDATE taxido.booking SET arrived_at=NULL")).isInstanceOf(DataAccessException.class);assertArrived();
    }
    @Test void arrivalWinningAccountAndBookingLocksCommitsBeforeSuspension() throws Exception {
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var pid=new java.util.concurrent.atomic.AtomicInteger();
        doAnswer(i->{i.callRealMethod();pid.set(runtime.queryForObject("SELECT pg_backend_pid()",Integer.class));entered.countDown();assertThat(release.await(10,TimeUnit.SECONDS)).isTrue();return null;}).when(bookingRepository).arrivalAudit(any(),any(),any(),any(),any(),any(),any());
        try(var pool=Executors.newFixedThreadPool(2)) {
            var arrival=pool.submit(()->arrive(driver));assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();
            var suspension=pool.submit(()->post("/api/v1/admin/drivers/"+driverId+"/suspend",Map.of("reason","Isolated test"),admin,null));
            try {awaitBlockedBy(pid.get());assertThat(suspension.isDone()).isFalse();}finally {release.countDown();}
            assertThat(arrival.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(200);assertThat(suspension.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(200);
        }finally {release.countDown();}
        assertArrived();assertThat(active(driver).statusCode()).isEqualTo(200);assertThat(arrive(driver).statusCode()).isEqualTo(409);
    }
    @Test void suspensionWinningFirstIsRevalidatedAfterActualAccountLockWait() throws Exception {
        var changed=new CountDownLatch(1);var release=new CountDownLatch(1);var pid=new java.util.concurrent.atomic.AtomicInteger();
        try(var pool=Executors.newFixedThreadPool(2)) {
            var mutation=pool.submit(()->withAdmin(()->new org.springframework.transaction.support.TransactionTemplate(transactions).execute(s->{
                drivers.suspend(driverId,"Isolated test");pid.set(runtime.queryForObject("SELECT pg_backend_pid()",Integer.class));changed.countDown();
                try {assertThat(release.await(10,TimeUnit.SECONDS)).isTrue();}catch(InterruptedException interrupted){Thread.currentThread().interrupt();throw new IllegalStateException(interrupted);}return 0;
            })));
            assertThat(changed.await(10,TimeUnit.SECONDS)).isTrue();var arrival=pool.submit(()->arrive(driver));
            try {awaitBlockedBy(pid.get());}finally {release.countDown();}
            mutation.get(10,TimeUnit.SECONDS);assertThat(arrival.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(409);
        }finally {release.countDown();}
        assertAssigned();
    }
    @Test void unrelatedFleetAndVehicleAdministrationDoesNotBlockArrivalOrChangeItsVehicle() throws Exception {
        try(var connection=java.sql.DriverManager.getConnection(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD)) {
            connection.setAutoCommit(false);try(var statement=connection.prepareStatement("SELECT pg_advisory_xact_lock(?)")){statement.setLong(1,812442901376L);statement.execute();}
            assertThat(post("/api/v1/admin/vehicles/"+vehicleId+"/activity",Map.of("active",false),admin,null).statusCode()).isEqualTo(200);
            try {assertThat(arrive(driver).statusCode()).isEqualTo(200);}finally {connection.rollback();}
        }
        assertArrived();
    }
    @Test void v13AssignedBookingAcceptanceAuditAndCapacitySurviveV14Upgrade() throws Exception {
        String database="arrival_upgrade_"+UUID.randomUUID().toString().replace("-","");
        var bootstrap=new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword()));bootstrap.execute("CREATE DATABASE "+database+" OWNER taxido_migration");
        String url="jdbc:postgresql://"+POSTGRES.getHost()+":"+POSTGRES.getMappedPort(5432)+"/"+database;
        try {
            var old=new JdbcTemplate(new DriverManagerDataSource(url,"taxido_migration",MIGRATION_PASSWORD));old.execute("CREATE SCHEMA taxido AUTHORIZATION taxido_migration");old.execute("GRANT USAGE ON SCHEMA taxido TO taxido_app");
            Flyway.configure().dataSource(url,"taxido_migration",MIGRATION_PASSWORD).defaultSchema("taxido").createSchemas(false).target("13").load().migrate();
            for(String table:List.of("identity_account","identity_account_role","identity_credentials","identity_session","customer_profile","driver_profile","vehicle","driver_vehicle_assignment","pricing_tariff_version","pricing_quote","booking","booking_stop","dispatch_offer","dispatch_offer_audit","dispatch_capacity_reservation","booking_transition_audit","booking_creation_idempotency")) {
                String rows=HistoricalRideFixture.copyRowsToHistoricalSchema(migration,table);
                // Build a pre-card historical fixture; preserve the source CARD records verbatim.
                if(rows!=null)rows=rows.replaceAll("(\"(?:payment_method|paymentMethod)\"\\s*:\\s*)\"CARD\"","$1\"CASH\"");
                if(rows!=null){String columns=String.join(",",old.queryForList("SELECT column_name FROM information_schema.columns WHERE table_schema='taxido' AND table_name=? AND is_generated='NEVER' ORDER BY ordinal_position",String.class,table));
                    old.update("INSERT INTO taxido."+table+"("+columns+") SELECT "+columns+" FROM json_populate_recordset(NULL::taxido."+table+",CAST(? AS json))",rows);}
            }
            var historical=new LinkedHashMap<String,List<String>>();for(String table:List.of("booking","booking_stop","booking_transition_audit","dispatch_offer","dispatch_offer_audit","dispatch_capacity_reservation","driver_vehicle_assignment","pricing_quote"))historical.put(table,old.queryForList("SELECT to_jsonb(t)::text FROM taxido."+table+" t ORDER BY id",String.class));
            var upgraded=Flyway.configure().dataSource(url,"taxido_migration",MIGRATION_PASSWORD).defaultSchema("taxido").createSchemas(false).target("14").load();assertThat(upgraded.migrate().migrationsExecuted).isEqualTo(1);assertThat(upgraded.validateWithResult().validationSuccessful).isTrue();assertThat(upgraded.migrate().migrationsExecuted).isZero();
            for(var entry:historical.entrySet()){String row=entry.getKey().equals("booking")?"(to_jsonb(t)-'arrived_at')":"to_jsonb(t)";assertThat(old.queryForList("SELECT "+row+"::text FROM taxido."+entry.getKey()+" t ORDER BY id",String.class)).isEqualTo(entry.getValue());}
            assertThat(old.queryForObject("SELECT arrived_at FROM taxido.booking",java.sql.Timestamp.class)).isNull();
        }finally {bootstrap.execute("DROP DATABASE "+database);}
    }
    private <T> T withAdmin(Callable<T> action) throws Exception {
        var principal=identities.authenticate(tokens.hash(admin.token()),clock.now).orElseThrow();org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated(principal,null,List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_ADMIN"))));
        try {return action.call();}finally {org.springframework.security.core.context.SecurityContextHolder.clearContext();}
    }
    private void stubBookingStatus(String status) {
        doAnswer(i->BookingReceiptTestFixtures.status(i.callRealMethod(),status)).when(bookingRepository).lockForDispatch(any());
        doAnswer(i->BookingReceiptTestFixtures.status(i.callRealMethod(),status)).when(bookingRepository).forDispatch(any());
    }
    private void awaitBlockedBy(int pid) {
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);boolean blocked=false;
        while(System.nanoTime()<until){blocked=Boolean.TRUE.equals(migration.queryForObject("SELECT EXISTS (SELECT 1 FROM pg_stat_activity WHERE ?=ANY(pg_blocking_pids(pid)))",Boolean.class,pid));if(blocked)break;java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));}
        assertThat(blocked).as("real PostgreSQL lock wait on the concurrent transaction").isTrue();
    }
    private String arrivalPath(){return "/api/v1/drivers/me/bookings/"+bookingId+"/arrive";}
    private HttpResponse<String> arrive(Actor actor)throws Exception{return post(arrivalPath(),ArrivalFixture.MANUAL,actor,null);}
    private HttpResponse<String> active(Actor actor)throws Exception{return getPath("/api/v1/drivers/me/active-booking",actor);}
    private Instant arrivalTime(){return runtime.queryForObject("SELECT arrived_at FROM taxido.booking WHERE id=?",(rs,row)->rs.getTimestamp(1)==null?null:rs.getTimestamp(1).toInstant(),UUID.fromString(bookingId));}
    private int arrivalAuditCount(){return runtime.queryForObject("SELECT count(*) FROM taxido.booking_transition_audit WHERE operation='ARRIVE'",Integer.class);}
    private void assertCapacity(){assertThat(count("dispatch_capacity_reservation")).isEqualTo(1);assertThat(runtime.queryForMap("SELECT status,driver_id,vehicle_id,accepted_offer_id,released_at FROM taxido.dispatch_capacity_reservation")).containsEntry("status","ACTIVE").containsEntry("driver_id",driverId).containsEntry("vehicle_id",vehicleId).containsEntry("accepted_offer_id",acceptedOffer).containsEntry("released_at",null);assertThat(count("dispatch_offer_audit")).isEqualTo(2);}
    private void assertAssigned(){assertThat(bookingState()).isEqualTo("ASSIGNED");assertThat(arrivalTime()).isNull();assertThat(arrivalAuditCount()).isZero();assertThat(count("booking_transition_audit")).isEqualTo(2);assertCapacity();}
    private void assertArrived(){assertThat(bookingState()).isEqualTo("ARRIVED");assertThat(arrivalTime()).isNotNull();assertThat(arrivalAuditCount()).isEqualTo(1);assertThat(count("booking_transition_audit")).isEqualTo(3);assertThat(runtime.queryForObject("SELECT occurred_at FROM taxido.booking_transition_audit WHERE operation='ARRIVE'",java.sql.Timestamp.class).toInstant()).isEqualTo(arrivalTime());assertCapacity();}
    private String snapshot(){return runtime.queryForObject("SELECT (to_jsonb(b)-'status'-'arrived_at')::text FROM taxido.booking b WHERE id=?",String.class,UUID.fromString(bookingId));}
    private String capacity(){return runtime.queryForObject("SELECT to_jsonb(r)::text FROM taxido.dispatch_capacity_reservation r",String.class);}
    private String assignment(){return runtime.queryForObject("SELECT jsonb_agg(to_jsonb(a) ORDER BY id)::text FROM taxido.driver_vehicle_assignment a",String.class);}
    private HttpResponse<String> accept(UUID id,Actor actor)throws Exception{return post(OFFERS+"/"+id+"/accept",Map.of(),actor,null);}
    private eu.taxido.backend.dispatch.application.OfferView offer(){return eu.taxido.backend.dispatch.application.AutomaticOfferFixture.offer(app,UUID.fromString(bookingId),driverId);}
    private HttpResponse<String> getOffer(UUID id,Actor actor)throws Exception{return getPath(OFFERS+"/"+id,actor);}
    private HttpResponse<String> decline(UUID id,Actor actor)throws Exception{return post(OFFERS+"/"+id+"/decline",Map.of(),actor,null);}
    private void assertOffers(int rows,int events){assertThat(count("dispatch_offer")).isEqualTo(rows);assertThat(count("dispatch_offer_audit")).isEqualTo(events);}
    private String bookingState(){return runtime.queryForObject("SELECT status FROM taxido.booking WHERE id=?",String.class,UUID.fromString(bookingId));}
    private String offerState(){return runtime.queryForObject("SELECT status FROM taxido.dispatch_offer",String.class);}
    private String anotherBooking()throws Exception{return tree(create(createQuote(customer,false),key(),customer)).get("bookingId").asString();}
    private UUID readyDriver(Actor actor,String plate)throws Exception {
        var profile=post("/api/v1/admin/drivers",Map.of("accountId",actor.id()),admin,null);assertThat(profile.statusCode()).isEqualTo(201);UUID id=UUID.fromString(tree(profile).get("driverId").asString());assertThat(post("/api/v1/admin/drivers/"+id+"/approve",null,admin,null).statusCode()).isEqualTo(200);
        var vehicle=post("/api/v1/admin/vehicles",Map.of("registrationNumber",plate,"brand","Test","model","Car","passengerCapacity",4,"category","ECONOMY"),admin,null);assertThat(vehicle.statusCode()).isEqualTo(201);String vid=tree(vehicle).get("vehicleId").asString();assertThat(post("/api/v1/admin/vehicles/"+vid+"/approve",null,admin,null).statusCode()).isEqualTo(200);assertThat(post("/api/v1/admin/vehicles/"+vid+"/activity",Map.of("active",true),admin,null).statusCode()).isEqualTo(200);
        assertThat(post("/api/v1/admin/drivers/"+id+"/vehicle-assignments",Map.of("vehicleId",vid),admin,null).statusCode()).isEqualTo(201);
        var principal=identities.authenticate(tokens.hash(admin.token()),clock.now).orElseThrow();org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated(principal,null,List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_ADMIN"))));
        try{drivers.setOnline(id,true);}finally{org.springframework.security.core.context.SecurityContextHolder.clearContext();}return id;
    }
    private String fleet()throws Exception{var result=post("/api/v1/admin/fleets",Map.of("name","Isolated test fleet"),admin,null);assertThat(result.statusCode()).isEqualTo(201);String id=tree(result).get("fleetId").asString();assertThat(post("/api/v1/admin/fleets/"+id+"/activity",Map.of("active",true),admin,null).statusCode()).isEqualTo(200);return id;}
    private String attachFleet()throws Exception {
        assertThat(post("/api/v1/admin/drivers/"+driverId+"/vehicle-assignments/current/end",null,admin,null).statusCode()).isEqualTo(204);String id=fleet();assertThat(post("/api/v1/admin/fleets/"+id+"/drivers",Map.of("driverId",driverId),admin,null).statusCode()).isEqualTo(201);assertThat(post("/api/v1/admin/fleets/"+id+"/vehicles",Map.of("vehicleId",vehicleId),admin,null).statusCode()).isEqualTo(201);assertThat(post("/api/v1/admin/drivers/"+driverId+"/vehicle-assignments",Map.of("vehicleId",vehicleId),admin,null).statusCode()).isEqualTo(201);return id;
    }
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
    private <T> List<T> race(Callable<T> a,Callable<T> b) throws Exception {var start=new CountDownLatch(1);try(var pool=Executors.newFixedThreadPool(2)) {var one=pool.submit(()->{start.await();return a.call();});var two=pool.submit(()->{start.await();return b.call();});start.countDown();return List.of(one.get(20,TimeUnit.SECONDS),two.get(20,TimeUnit.SECONDS));}}
    private JsonNode tree(HttpResponse<String> response) {return mapper.readTree(response.body());}
    private HttpResponse<String> create(String q,String key,Actor actor) throws Exception {return GoPayCardFixture.create(q,key,actor.id(),(path,body,requestKey)->post(path,body,actor,requestKey),goPayWorker,mapper);}
    private HttpResponse<String> post(String path,Object body,Actor actor,String key) throws Exception {return request("POST",path,body,actor.token(),key,null,new LinkedHashMap<>());}
    private HttpResponse<String> get(String id,Actor actor) throws Exception {return getPath(API+"/"+id,actor);}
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
