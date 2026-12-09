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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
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
@Import({RideCompletionIntegrationTest.Configuration.class,GoPayTestConfiguration.class})
class RideCompletionIntegrationTest {
    private static final String PASSWORD="Booking-integration-password",APP_PASSWORD=UUID.randomUUID().toString(),MIGRATION_PASSWORD=UUID.randomUUID().toString();
    private static final String API="/api/v1/bookings",TARIFFS="/api/v1/admin/pricing/tariffs";
    private static final OsrmMock OSRM=new OsrmMock();
    private static Path coverage;
    private static Flyway flyway;
    @Container static final PostgreSQLContainer POSTGRES=new PostgisTestContainer()
            .withDatabaseName("taxido_dispatch_test").withUsername("test_bootstrap").withPassword(UUID.randomUUID().toString())
            .withEnv("TAXIDO_DB_APP_PASSWORD",APP_PASSWORD).withEnv("TAXIDO_DB_MIGRATION_PASSWORD",MIGRATION_PASSWORD)
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/00-bootstrap.sh").toAbsolutePath()),"/docker-entrypoint-initdb.d/00-bootstrap.sh")
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/bootstrap.sql").toAbsolutePath()),"/opt/taxido/bootstrap.sql");
    @DynamicPropertySource static void configure(DynamicPropertyRegistry registry) throws Exception {
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD).defaultSchema("taxido").createSchemas(false).target("15").load().migrate();
        flyway=Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD).defaultSchema("taxido").createSchemas(false).load();
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(46);
        coverage=Files.createTempDirectory(Path.of("target").toAbsolutePath(),"booking-test-").resolve("coverage.json");
        Files.writeString(coverage,"""
                {"approvalReference":"ISOLATED_BOOKING_TEST","cells":[{"regionCode":"TEST","municipalityCode":"TEST_CITY",
                "minLatitude":48,"maxLatitude":49,"minLongitude":17,"maxLongitude":18}]}
                """);
        registry.add("taxido.dispatch.offers.enabled",()->true);registry.add("taxido.dispatch.automatic.enabled",()->true);registry.add("taxido.dispatch.automatic.provider",()->"DISABLED");registry.add("taxido.dispatch.offers.batch-size",()->2);
        registry.add("taxido.bookings.search.enabled",()->true);registry.add("taxido.bookings.search.timeout",()->"PT10M");
        registry.add("spring.datasource.url",POSTGRES::getJdbcUrl);registry.add("spring.datasource.password",()->APP_PASSWORD);
        registry.add("taxido.pricing.routing.provider",()->"OSRM");
        registry.add("taxido.pricing.osrm.enabled",()->true);registry.add("taxido.pricing.osrm.base-url",OSRM::origin);
        registry.add("taxido.pricing.osrm.allowed-addresses",()->"127.0.0.1");registry.add("taxido.pricing.osrm.allow-loopback",()->true);
        registry.add("taxido.pricing.osrm.coverage-file",()->coverage.toString());registry.add("taxido.pricing.osrm.requests-per-minute",()->600);
    }
    @Autowired private eu.taxido.backend.payments.application.GoPayLifecycle goPayWorker;
    @Autowired private JdbcTemplate runtime;
    @Autowired private PasswordEncoder passwords;
    @Autowired private TokenSecrets tokens;
    @Autowired private WebCookiePolicy cookies;
    @Autowired private ObjectMapper mapper;
    @Autowired private MutableClock clock;
    @Autowired private BookingService bookings;
    @org.springframework.test.context.bean.override.mockito.MockitoBean private eu.taxido.backend.payments.application.DemoPaymentPolicy demoPolicy;
    @org.springframework.test.context.bean.override.mockito.MockitoBean private eu.taxido.backend.payments.application.ServerDemoPaymentAdapter demoAdapter;
    @Autowired private org.springframework.transaction.PlatformTransactionManager transactions;
    @MockitoSpyBean private eu.taxido.backend.bookings.repository.BookingRepository bookingRepository;
    @MockitoSpyBean private eu.taxido.backend.dispatch.repository.DispatchRepository offers;
    @Autowired private org.springframework.context.ApplicationContext app;
    @Autowired private eu.taxido.backend.dispatch.application.DispatchService dispatch;
    @Autowired private eu.taxido.backend.drivers.application.DriverService drivers;
    @Autowired private eu.taxido.backend.vehicles.application.VehicleService vehicles;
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
        OSRM.reset();jar.clear();clock.now=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);String hash=passwords.encode(PASSWORD);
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
        clock.now=clock.now.plusSeconds(5);assertThat(arrive(driver).statusCode()).isEqualTo(200);clock.now=clock.now.plusSeconds(7);assertThat(start(driver).statusCode()).isEqualTo(200);clock.now=clock.now.plusSeconds(11);
    }
    @AfterAll static void stop() throws Exception {OSRM.close();if(coverage!=null) {Files.deleteIfExists(coverage);Files.deleteIfExists(coverage.getParent());}}

    @Test void isolatedQuoteToCompletionReleasesCapacityPreservesSnapshotsAndDoesNotRecordPayment() throws Exception {
        String original=snapshot(),price=quoteSnapshot(),assignmentBefore=assignment();var reservation=offers.ownReservation(UUID.fromString(bookingId),driverId).orElseThrow();var arrived=arrivalTime();var started=startedTime();
        var response=complete(driver);assertThat(response.statusCode()).isEqualTo(200);assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");var result=tree(response);
        assertThat(result.get("bookingId").asString()).isEqualTo(bookingId);assertThat(result.get("status").asString()).isEqualTo("COMPLETED");assertThat(result.get("completed").asBoolean()).isTrue();assertThat(result.get("driverId").asString()).isEqualTo(driverId.toString());assertThat(result.get("vehicleId").asString()).isEqualTo(vehicleId.toString());assertThat(Instant.parse(result.get("completedAt").asString())).isEqualTo(clock.now);
        assertCompleted();assertThat(completedTime()).isAfterOrEqualTo(started);assertThat(startedTime()).isEqualTo(started);assertThat(arrivalTime()).isEqualTo(arrived);assertThat(snapshot()).isEqualTo(original);assertThat(quoteSnapshot()).isEqualTo(price);assertThat(assignment()).isEqualTo(assignmentBefore);
        var released=offers.ownReservation(UUID.fromString(bookingId),driverId).orElseThrow();assertThat(released.id()).isEqualTo(reservation.id());assertThat(released.acceptedOfferId()).isEqualTo(acceptedOffer);assertThat(released.createdAt()).isEqualTo(reservation.createdAt());assertThat(released.vehicleId()).isEqualTo(vehicleId);assertThat(released.driverId()).isEqualTo(driverId);
        assertThat(runtime.queryForList("SELECT new_state FROM taxido.booking_transition_audit ORDER BY CASE operation WHEN 'CREATE' THEN 0 WHEN 'ASSIGN' THEN 1 WHEN 'ARRIVE' THEN 2 WHEN 'START' THEN 3 ELSE 4 END",String.class)).containsExactly("SEARCHING","ASSIGNED","ARRIVED","IN_PROGRESS","COMPLETED");
        assertThat(runtime.queryForMap("SELECT previous_state,new_state,actor_type,actor_account_id,actor_driver_id,reason_code FROM taxido.booking_transition_audit WHERE operation='COMPLETE'"))
                .containsEntry("previous_state","IN_PROGRESS").containsEntry("new_state","COMPLETED").containsEntry("actor_type","DRIVER").containsEntry("actor_account_id",driver.id()).containsEntry("actor_driver_id",driverId).containsEntry("reason_code","DRIVER_COMPLETED_RIDE");
        assertThat(runtime.queryForMap("SELECT actor_account_id,driver_id,reason_code FROM taxido.dispatch_capacity_release_audit")).containsEntry("actor_account_id",driver.id()).containsEntry("driver_id",driverId).containsEntry("reason_code","RIDE_COMPLETED");
        assertThat(runtime.queryForObject("SELECT payment_method FROM taxido.booking",String.class)).isEqualTo("CARD");assertThat(response.body()).doesNotContain("accountId","reservationId","acceptedOfferId","token","price","payment","PAID");
        var customerView=tree(getPath(API+"/"+bookingId,customer));assertThat(customerView.get("status").asString()).isEqualTo("COMPLETED");for(String field:List.of("arrivedAt","startedAt","completedAt"))assertThat(customerView.get(field).asString()).isEqualTo(result.get(field).asString());assertThat(getPath(API+"/"+bookingId,other).statusCode()).isEqualTo(404);assertThat(active(driver).statusCode()).isEqualTo(404);
    }
    @Test void retryUsesReleasedHistoryAndCannotReleaseASeparateNewActiveBooking() throws Exception {
        var first=complete(driver);assertThat(first.statusCode()).isEqualTo(200);var time=completedTime();String history=capacity();clock.now=clock.now.plusSeconds(20);assertThat(complete(driver).body()).isEqualTo(first.body());assertCompleted();
        String another=anotherBooking();var next=eu.taxido.backend.dispatch.application.AutomaticOfferFixture.offer(app,UUID.fromString(another),driverId);assertThat(accept(next.offerId(),driver).statusCode()).isEqualTo(200);assertThat(complete(driver).body()).isEqualTo(first.body());assertThat(completedTime()).isEqualTo(time);
        assertThat(runtime.queryForObject("SELECT to_jsonb(r)::text FROM taxido.dispatch_capacity_reservation r WHERE booking_id=?",String.class,UUID.fromString(bookingId))).isEqualTo(history);assertThat(tree(active(driver)).get("bookingId").asString()).isEqualTo(another);assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.dispatch_capacity_reservation WHERE status='ACTIVE'",Integer.class)).isEqualTo(1);assertCompleted();
    }
    @Test void responseLostOnSocketCanRetryCommittedCompletion() throws Exception {
        try(var socket=new java.net.Socket("127.0.0.1",port)) {
            String request="POST "+completePath()+" HTTP/1.1\r\nHost: 127.0.0.1:"+port+"\r\nAuthorization: Bearer "+driver.token()+"\r\nContent-Type: application/json\r\nContent-Length: 2\r\nConnection: close\r\n\r\n{}";socket.getOutputStream().write(request.getBytes(java.nio.charset.StandardCharsets.US_ASCII));socket.getOutputStream().flush();
            long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);while(completedTime()==null && System.nanoTime()<until)java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));assertCompleted();
        }
        var original=completedTime();assertThat(complete(driver).statusCode()).isEqualTo(200);assertThat(completedTime()).isEqualTo(original);assertCompleted();
    }
    @Test void parallelCompletionsWaitForTheSameCommitAndReturnOneReceipt() throws Exception {
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var pid=new java.util.concurrent.atomic.AtomicInteger();holdComplete(entered,release,pid);
        try(var pool=Executors.newFixedThreadPool(2)) {
            var first=pool.submit(()->complete(driver));assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();var second=pool.submit(()->complete(driver));
            try{awaitBlockedBy(pid.get());assertThat(migration.queryForObject("SELECT status FROM taxido.booking WHERE id=?",String.class,UUID.fromString(bookingId))).isEqualTo("IN_PROGRESS");}finally{release.countDown();}
            var a=first.get(10,TimeUnit.SECONDS);var b=second.get(10,TimeUnit.SECONDS);assertThat(a.statusCode()).isEqualTo(200);assertThat(b.statusCode()).isEqualTo(200);assertThat(b.body()).isEqualTo(a.body());
        }finally{release.countDown();}assertCompleted();
    }
    @ParameterizedTest @ValueSource(strings={"complete","start"})
    void completionAndStartRetryCannotRegressTheRideInEitherOrder(String winner) throws Exception {
        var original=startedTime();var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var pid=new java.util.concurrent.atomic.AtomicInteger();
        if(winner.equals("complete"))holdComplete(entered,release,pid);else doAnswer(i->{var result=i.callRealMethod();pauseTransaction(entered,release,pid);return result;}).when(bookingRepository).startedAt(any());
        try(var pool=Executors.newFixedThreadPool(2)) {
            var first=pool.submit(()->winner.equals("complete")?complete(driver):start(driver));assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();var second=pool.submit(()->winner.equals("complete")?start(driver):complete(driver));
            try{awaitBlockedBy(pid.get());}finally{release.countDown();}
            assertThat(first.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(200);assertThat(second.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(winner.equals("complete")?404:200);
        }finally{release.countDown();}assertThat(startedTime()).isEqualTo(original);assertCompleted();
    }
    @ParameterizedTest @ValueSource(strings={"complete","offer"})
    void sameDriverCannotReceiveNewOfferBeforeOldCompletionCommits(String winner) throws Exception {
        completeAndOfferRace(winner,driver,driverId);
    }
    @ParameterizedTest @ValueSource(strings={"complete","offer"})
    void reassignedVehicleCannotReceiveNewOfferBeforeOldCompletionCommits(String winner) throws Exception {
        Actor second=seed("second@example.test","DRIVER",passwords.encode(PASSWORD));
        UUID secondId=readyDriver(second,"BA456CD");
        withAdmin(()->{drivers.endAssignment(driverId);drivers.endAssignment(secondId);drivers.assignVehicle(secondId,vehicleId);return null;});
        completeAndOfferRace(winner,second,secondId);
    }
    private void completeAndOfferRace(String winner,Actor nextDriver,UUID nextDriverId) throws Exception {
        UUID nextBooking=UUID.fromString(anotherBooking());
        var entered=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        var pid=new java.util.concurrent.atomic.AtomicInteger();
        boolean completionFirst=winner.equals("complete");
        if(completionFirst) holdComplete(entered,release,pid);
        else doAnswer(invocation->{
            var result=invocation.callRealMethod();
            if(Boolean.TRUE.equals(result)) pauseTransaction(entered,release,pid);
            return result;
        }).when(offers).occupied(any(),any());
        Callable<java.util.Optional<UUID>> create=()->{
            try {
                return java.util.Optional.of(eu.taxido.backend.dispatch.application.AutomaticOfferFixture.offer(app,nextBooking,nextDriverId).offerId());
            } catch(eu.taxido.backend.dispatch.application.DispatchException conflict) {
                assertThat(conflict.code()).isEqualTo("CAPACITY_UNAVAILABLE");
                return java.util.Optional.empty();
            }
        };
        java.util.Optional<UUID> created;
        try(var pool=Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Future<HttpResponse<String>> completion;
            java.util.concurrent.Future<java.util.Optional<UUID>> offering;
            if(completionFirst) {
                completion=pool.submit(()->complete(driver));
                assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();
                offering=pool.submit(create);
            } else {
                offering=pool.submit(create);
                assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();
                completion=pool.submit(()->complete(driver));
            }
            try {
                awaitBlockedBy(pid.get());
                assertThat(migration.queryForObject("SELECT count(*) FROM taxido.dispatch_capacity_reservation WHERE status='ACTIVE' AND vehicle_id=?",Integer.class,vehicleId)).isEqualTo(1);
            } finally {release.countDown();}
            assertThat(completion.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(200);
            created=offering.get(10,TimeUnit.SECONDS);
        } finally {release.countDown();}
        assertThat(created.isPresent()).isEqualTo(completionFirst);
        UUID nextOffer=created.isPresent()?created.orElseThrow():create.call().orElseThrow();
        assertThat(accept(nextOffer,nextDriver).statusCode()).isEqualTo(200);
        assertCompleted();
        var activeRide=tree(active(nextDriver));
        assertThat(activeRide.get("bookingId").asString()).isEqualTo(nextBooking.toString());
        assertThat(activeRide.get("vehicleId").asString()).isEqualTo(vehicleId.toString());
    }
    @ParameterizedTest @ValueSource(strings={"complete","suspend"})
    void driverSuspensionSerializesWithoutARecoveryBypass(String winner) throws Exception {
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var pid=new java.util.concurrent.atomic.AtomicInteger();if(winner.equals("complete"))holdComplete(entered,release,pid);
        Callable<Integer> suspend=()->withAdmin(()->new org.springframework.transaction.support.TransactionTemplate(transactions).execute(s->{drivers.suspend(driverId,"Isolated test");if(winner.equals("suspend"))pauseTransaction(entered,release,pid);return 0;}));
        try(var pool=Executors.newFixedThreadPool(2)) {
            if(winner.equals("complete")){var first=pool.submit(()->complete(driver));assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();var next=pool.submit(suspend);try{awaitBlockedBy(pid.get());}finally{release.countDown();}assertThat(first.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(200);next.get(10,TimeUnit.SECONDS);}
            else{var first=pool.submit(suspend);assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();var next=pool.submit(()->complete(driver));try{awaitBlockedBy(pid.get());}finally{release.countDown();}first.get(10,TimeUnit.SECONDS);assertThat(next.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(409);}
        }finally{release.countDown();}assertThat(complete(driver).statusCode()).isEqualTo(409);if(winner.equals("complete"))assertCompleted();else assertInProgress();
    }
    @ParameterizedTest @ValueSource(strings={"complete","vehicle"})
    void vehicleDeactivationKeepsOriginalReceiptAndNeverReactivatesVehicle(String winner) throws Exception {
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var pid=new java.util.concurrent.atomic.AtomicInteger();if(winner.equals("complete"))holdComplete(entered,release,pid);
        Callable<Integer> deactivate=()->withAdmin(()->new org.springframework.transaction.support.TransactionTemplate(transactions).execute(s->{vehicles.setActive(vehicleId,false);if(winner.equals("vehicle"))pauseTransaction(entered,release,pid);return 0;}));
        try(var pool=Executors.newFixedThreadPool(2)) {
            if(winner.equals("complete")){var first=pool.submit(()->complete(driver));assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();var next=pool.submit(deactivate);try{awaitBlockedBy(pid.get());}finally{release.countDown();}assertThat(first.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(200);next.get(10,TimeUnit.SECONDS);}
            else{var first=pool.submit(deactivate);assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();var next=pool.submit(()->complete(driver));try{awaitBlockedBy(pid.get());}finally{release.countDown();}first.get(10,TimeUnit.SECONDS);assertThat(next.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(200);}
        }finally{release.countDown();}assertCompleted();assertThat(vehicles.eligibility(vehicleId).active()).isFalse();
    }
    @ParameterizedTest @ValueSource(strings={"complete","assignment"})
    void assignmentChangesCannotRedirectCompletedReservation(String winner) throws Exception {
        UUID replacement=createActiveVehicle("BA789EF");var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var pid=new java.util.concurrent.atomic.AtomicInteger();if(winner.equals("complete"))holdComplete(entered,release,pid);
        Callable<Integer> swap=()->withAdmin(()->new org.springframework.transaction.support.TransactionTemplate(transactions).execute(s->{drivers.endAssignment(driverId);drivers.assignVehicle(driverId,replacement);if(winner.equals("assignment"))pauseTransaction(entered,release,pid);return 0;}));
        try(var pool=Executors.newFixedThreadPool(2)) {
            if(winner.equals("complete")){var first=pool.submit(()->complete(driver));assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();var next=pool.submit(swap);try{awaitBlockedBy(pid.get());}finally{release.countDown();}assertThat(first.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(200);next.get(10,TimeUnit.SECONDS);}
            else{var first=pool.submit(swap);assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();var next=pool.submit(()->complete(driver));try{awaitBlockedBy(pid.get());}finally{release.countDown();}first.get(10,TimeUnit.SECONDS);assertThat(next.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(200);}
        }finally{release.countDown();}assertCompleted();assertThat(drivers.dispatchCandidate(driverId).vehicleId()).isEqualTo(replacement);assertThat(tree(complete(driver)).get("vehicleId").asString()).isEqualTo(vehicleId.toString());
    }
    @Test void fleetChangeMayCommitWhileCompletionHoldsRideLocksWithoutInvertingFleetGate() throws Exception {
        String fleetId=attachFleet();var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var pid=new java.util.concurrent.atomic.AtomicInteger();holdComplete(entered,release,pid);
        try(var pool=Executors.newSingleThreadExecutor()) {
            var first=pool.submit(()->complete(driver));assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();try{assertThat(post("/api/v1/admin/fleets/"+fleetId+"/activity",Map.of("active",false,"reason","Isolated test"),admin,null).statusCode()).isEqualTo(200);}finally{release.countDown();}assertThat(first.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(200);
        }finally{release.countDown();}assertCompleted();assertThat(complete(driver).statusCode()).isEqualTo(200);
    }
    @Test void completionDoesNotWaitForFleetExclusiveGateOrRestoreFleetEligibility() throws Exception {
        String fleetId=attachFleet();assertThat(post("/api/v1/admin/fleets/"+fleetId+"/activity",Map.of("active",false,"reason","Isolated test"),admin,null).statusCode()).isEqualTo(200);
        try(var connection=java.sql.DriverManager.getConnection(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD)) {
            connection.setAutoCommit(false);try(var statement=connection.prepareStatement("SELECT pg_advisory_xact_lock(?)")){statement.setLong(1,812442901376L);statement.execute();}try{assertThat(complete(driver).statusCode()).isEqualTo(200);}finally{connection.rollback();}
        }assertCompleted();assertThat(drivers.dispatchCandidate(driverId).eligible()).isFalse();
    }
    @ParameterizedTest @ValueSource(strings={"release","bookingAudit","dispatchAudit"})
    void anyWriteFailureRollsBackBookingReleaseAndBothAudits(String operation) throws Exception {
        var once=new AtomicBoolean();org.mockito.stubbing.Answer<Object> fault=i->{var result=i.callRealMethod();if(once.compareAndSet(false,true))throw failure();return result;};
        if(operation.equals("release"))doAnswer(fault).when(offers).release(any(),any());if(operation.equals("bookingAudit"))doAnswer(fault).when(bookingRepository).completionAudit(any(),any(),any(),any(),any());if(operation.equals("dispatchAudit"))doAnswer(fault).when(offers).releaseAudit(any(),any(),any());
        String original=snapshot(),reserved=capacity();var response=complete(driver);assertThat(response.statusCode()).isEqualTo(503);assertThat(response.body()).doesNotContain("sensitive","SQL",driver.token());assertInProgress();assertThat(snapshot()).isEqualTo(original);assertThat(capacity()).isEqualTo(reserved);assertThat(complete(driver).statusCode()).isEqualTo(200);assertCompleted();
    }
    @Test void releaseReturningNoAffectedRowAlsoRollsBackCompletion() throws Exception {
        org.mockito.Mockito.doReturn(false).when(offers).release(any(),any());assertThat(complete(driver).statusCode()).isEqualTo(409);assertInProgress();
    }
    @ParameterizedTest @ValueSource(strings={"SEARCHING","ASSIGNED","ARRIVED","CANCELLED","EXPIRED","WAITING_PAYMENT","COMPLETED","ABORTED"})
    void onlyInProgressWithFullHistoryCanComplete(String status) throws Exception {
        assertThatThrownBy(()->migration.update("UPDATE taxido.booking SET status=?,started_at=NULL,arrived_at=CASE WHEN ?='ARRIVED' THEN arrived_at END WHERE id=?",status,status,UUID.fromString(bookingId))).isInstanceOf(DataAccessException.class);stubBookingStatus(status);assertThat(complete(driver).statusCode()).isEqualTo(409);assertThat(bookingState()).isEqualTo("IN_PROGRESS");assertThat(completedTime()).isNull();assertThat(count("dispatch_capacity_release_audit")).isZero();assertThat(offers.ownReservation(UUID.fromString(bookingId),driverId).orElseThrow().status()).isEqualTo("ACTIVE");
    }
    @ParameterizedTest @ValueSource(strings={"ARRIVE","START","ASSIGN","OFFER_ACCEPT"})
    void missingHistoricalProofCannotAuthorizeCompletion(String operation) throws Exception {
        if(operation.equals("OFFER_ACCEPT"))migration.execute("DELETE FROM taxido.dispatch_offer_audit WHERE new_state='ACCEPTED'");else migration.update("DELETE FROM taxido.booking_transition_audit WHERE operation=?",operation);
        assertThat(complete(driver).statusCode()).isEqualTo(operation.equals("ASSIGN")?404:409);assertThat(bookingState()).isEqualTo("IN_PROGRESS");assertThat(completedTime()).isNull();assertThat(count("dispatch_capacity_release_audit")).isZero();
    }
    @Test void missingOrForeignReservationAndMalformedIdDoNotExposeAnotherRide() throws Exception {
        Actor second=seed("second@example.test","DRIVER",passwords.encode(PASSWORD));UUID secondId=readyDriver(second,"BA456CD");assertThat(complete(second).statusCode()).isEqualTo(404);String absent="/api/v1/drivers/me/bookings/"+UUID.randomUUID()+"/complete";assertThat(complete(second).body()).isEqualTo(post(absent,Map.of(),second,null).body());
        String another=anotherBooking();var next=eu.taxido.backend.dispatch.application.AutomaticOfferFixture.offer(app,UUID.fromString(another),secondId);assertThat(accept(next.offerId(),second).statusCode()).isEqualTo(200);assertThat(complete(second).statusCode()).isEqualTo(404);assertThat(post("/api/v1/drivers/me/bookings/"+another+"/complete",Map.of(),driver,null).statusCode()).isEqualTo(404);assertThat(post("/api/v1/drivers/me/bookings/bad/complete",Map.of(),driver,null).statusCode()).isEqualTo(400);assertInProgress();
    }
    @Test void foreignDriverCannotRetryReleasedRide() throws Exception {
        assertThat(complete(driver).statusCode()).isEqualTo(200);Actor second=seed("second@example.test","DRIVER",passwords.encode(PASSWORD));readyDriver(second,"BA456CD");assertThat(complete(second).statusCode()).isEqualTo(404);assertCompleted();
    }
    @Test void anonymousCustomerAndAdminHaveNoCompletionOverride() throws Exception {
        assertThat(request("POST",completePath(),Map.of(),null,null,null,new LinkedHashMap<>()).statusCode()).isEqualTo(403);for(Actor actor:List.of(customer,admin))assertThat(complete(actor).statusCode()).isEqualTo(403);assertInProgress();
    }
    @ParameterizedTest @ValueSource(strings={"account","role","session","suspended","pending"})
    void currentPermissionsAreRequiredBeforeReleaseAndForHistoricalRetry(String change) throws Exception {
        if(change.equals("session"))migration.update("UPDATE taxido.identity_session SET revoked_at=now() WHERE account_id=?",driver.id());else invalidate(change);assertThat(complete(driver).statusCode()).isIn(401,403,409);assertInProgress();
    }
    @ParameterizedTest @ValueSource(strings={"account","role","session","suspended"})
    void completionRetryCannotBypassNewSecurityRestrictions(String change) throws Exception {
        assertThat(complete(driver).statusCode()).isEqualTo(200);var original=completedTime();if(change.equals("session"))migration.update("UPDATE taxido.identity_session SET revoked_at=now() WHERE account_id=?",driver.id());else invalidate(change);assertThat(complete(driver).statusCode()).isIn(401,403,409);assertThat(completedTime()).isEqualTo(original);assertCompleted();
    }
    @ParameterizedTest @ValueSource(strings={"offline","assignment","vehicleActive","vehicleApproval"})
    void completionUsesHistoricalVehicleWithoutRestoringOperationalEligibility(String change) throws Exception {
        invalidate(change);assertThat(complete(driver).statusCode()).isEqualTo(200);assertCompleted();assertThat(complete(driver).statusCode()).isEqualTo(200);assertThat(drivers.dispatchCandidate(driverId).eligible()).isFalse();assertThatThrownBy(()->eu.taxido.backend.dispatch.application.AutomaticOfferFixture.offer(app,UUID.fromString(anotherBooking()),driverId)).isInstanceOf(eu.taxido.backend.drivers.application.DriverException.class);
    }
    @ParameterizedTest @ValueSource(strings={"driverId","vehicleId","status","completedAt","releasedAt","startedAt","arrivedAt","reservationId","price","finalPrice","paymentStatus","paid"})
    void clientCannotProvideCompletionIdentityTimesPriceOrPayment(String field) throws Exception {
        assertThat(post(completePath(),Map.of(field,"untrusted"),driver,null).statusCode()).isEqualTo(400);assertInProgress();
    }
    @Test void cookieCompletionRequiresCsrfAndRejectsMixedTransport() throws Exception {
        csrf();assertThat(request("POST","/api/v1/web/auth/login",Map.of("email",driver.email(),"password",PASSWORD),null,null,jar.get(cookies.csrfCookieName()),jar).statusCode()).isEqualTo(204);csrf();assertThat(request("POST",completePath(),Map.of(),null,null,null,jar).statusCode()).isEqualTo(403);assertInProgress();
        assertThat(request("POST",completePath(),Map.of(),driver.token(),null,jar.get(cookies.csrfCookieName()),jar).statusCode()).isEqualTo(400);assertThat(request("POST",completePath(),null,null,null,jar.get(cookies.csrfCookieName()),jar).statusCode()).isEqualTo(200);assertThat(request("GET","/api/v1/drivers/me/active-booking",null,null,null,null,jar).statusCode()).isEqualTo(404);assertCompleted();
    }
    @Test void completionClockRejectsPastAndAcceptsExactStartInstant() throws Exception {
        clock.now=startedTime().minusNanos(1000);assertThat(complete(driver).statusCode()).isEqualTo(409);assertInProgress();clock.now=startedTime();assertThat(complete(driver).statusCode()).isEqualTo(200);assertThat(completedTime()).isEqualTo(startedTime());assertCompleted();
    }
    @Test void workersCancellationAndStartRetryDoNotChangeCompletedHistory() throws Exception {
        assertThat(complete(driver).statusCode()).isEqualTo(200);var original=completedTime();clock.now=clock.now.plusSeconds(601);assertThat(bookings.expireDueBatch()).isZero();assertThat(dispatch.reconcileBatch()).isZero();assertThat(post(API+"/"+bookingId+"/cancel",Map.of(),customer,null).statusCode()).isEqualTo(409);assertThat(start(driver).statusCode()).isEqualTo(404);assertThat(arrive(driver).statusCode()).isEqualTo(404);assertThat(completedTime()).isEqualTo(original);assertCompleted();
    }
    @Test void v16RejectsPartialReleasePartialCompletionAndMutableHistoryAtCommit() throws Exception {
        assertThat(flyway.info().current().getVersion().toString()).isEqualTo("61");assertThat(flyway.validateWithResult().validationSuccessful).isTrue();assertThat(flyway.migrate().migrationsExecuted).isZero();
        for(String sql:List.of("UPDATE taxido.booking SET status='COMPLETED'","UPDATE taxido.booking SET status='COMPLETED',completed_at='infinity'","UPDATE taxido.booking SET status='COMPLETED',completed_at=started_at-interval '1 second'","UPDATE taxido.booking SET status='COMPLETED',completed_at=started_at","UPDATE taxido.dispatch_capacity_reservation SET status='RELEASED',released_at=created_at","UPDATE taxido.dispatch_capacity_reservation SET status='RELEASED',released_at=created_at,release_reason='RIDE_COMPLETED'","UPDATE taxido.booking SET started_at=started_at+interval '1 second'","UPDATE taxido.booking SET arrived_at=arrived_at+interval '1 second'"))assertThatThrownBy(()->runtime.execute(sql)).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(()->runtime.execute("INSERT INTO taxido.booking(id,customer_id,owner_account_id,quote_id,status,payment_method,created_at,contact_name,contact_phone,tariff_version_id,vehicle_category,currency,net_total,vat_total,gross_total,quote_snapshot) SELECT gen_random_uuid(),customer_id,owner_account_id,quote_id,'COMPLETED',payment_method,created_at,contact_name,contact_phone,tariff_version_id,vehicle_category,currency,net_total,vat_total,gross_total,quote_snapshot FROM taxido.booking"))
                .isInstanceOf(DataAccessException.class).hasMessageContaining("Completion requires a server timestamp");
        assertInProgress();assertThat(complete(driver).statusCode()).isEqualTo(200);
        for(String sql:List.of("UPDATE taxido.dispatch_capacity_reservation SET status='ACTIVE',released_at=NULL,release_reason=NULL","UPDATE taxido.dispatch_capacity_reservation SET released_at=released_at+interval '1 second'","UPDATE taxido.dispatch_capacity_reservation SET release_reason=NULL","UPDATE taxido.booking SET completed_at=completed_at+interval '1 second'","UPDATE taxido.booking SET started_at=started_at+interval '1 second'","UPDATE taxido.booking SET status='IN_PROGRESS'"))assertThatThrownBy(()->runtime.execute(sql)).isInstanceOf(DataAccessException.class);assertCompleted();
    }
    @ParameterizedTest @ValueSource(strings={"UPDATE taxido.dispatch_capacity_reservation SET id=id","UPDATE taxido.dispatch_capacity_reservation SET booking_id=booking_id","UPDATE taxido.dispatch_capacity_reservation SET driver_id=driver_id","UPDATE taxido.dispatch_capacity_reservation SET vehicle_id=vehicle_id","UPDATE taxido.dispatch_capacity_reservation SET accepted_offer_id=accepted_offer_id","UPDATE taxido.dispatch_capacity_reservation SET created_at=created_at","DELETE FROM taxido.dispatch_capacity_reservation","UPDATE taxido.booking SET quote_id=quote_id","UPDATE taxido.booking SET gross_total=gross_total","UPDATE taxido.booking SET contact_name=contact_name","UPDATE taxido.booking_transition_audit SET reason_code=reason_code","UPDATE taxido.dispatch_capacity_release_audit SET reason_code=reason_code","DELETE FROM taxido.dispatch_capacity_release_audit","ALTER TABLE taxido.booking ADD bad integer","TRUNCATE taxido.dispatch_capacity_release_audit"})
    void runtimeCannotRewriteIdentitySnapshotsAuditsOrSchema(String sql) throws Exception {
        assertThat(complete(driver).statusCode()).isEqualTo(200);assertThatThrownBy(()->runtime.execute(sql)).isInstanceOf(DataAccessException.class);assertCompleted();
    }
    @Test void evenOwnerCannotRewriteOrReactivateAReleasedReservation() throws Exception {
        assertThat(complete(driver).statusCode()).isEqualTo(200);for(String sql:List.of("UPDATE taxido.dispatch_capacity_reservation SET status='ACTIVE',released_at=NULL,release_reason=NULL","UPDATE taxido.dispatch_capacity_reservation SET created_at=created_at+interval '1 second'","UPDATE taxido.dispatch_capacity_reservation SET vehicle_id=gen_random_uuid()","UPDATE taxido.dispatch_capacity_reservation SET released_at=released_at+interval '1 second'"))assertThatThrownBy(()->migration.execute(sql)).isInstanceOf(DataAccessException.class);assertCompleted();
    }
    @ParameterizedTest @ValueSource(strings={"ASSIGN","ARRIVE","START"})
    void mismatchedHistoricalTimesCannotComplete(String operation) throws Exception {
        migration.update("UPDATE taxido.booking_transition_audit SET occurred_at=occurred_at-interval '1 second' WHERE operation=?",operation);assertThat(complete(driver).statusCode()).isEqualTo(409);assertInProgress();
    }
    @ParameterizedTest @ValueSource(strings={"START","releaseReceipt"})
    void historicalRetryValidatesTheWholeReceiptInsteadOfOnlyCompletedStatus(String corruption) throws Exception {
        assertThat(complete(driver).statusCode()).isEqualTo(200);var original=completedTime();
        if(corruption.equals("START"))migration.execute("DELETE FROM taxido.booking_transition_audit WHERE operation='START'");else org.mockito.Mockito.doReturn(false).when(offers).releaseConfirmed(any(),any(),any());
        assertThat(complete(driver).statusCode()).isEqualTo(409);assertThat(completedTime()).isEqualTo(original);assertThat(offers.ownReservation(UUID.fromString(bookingId),driverId).orElseThrow().status()).isEqualTo("RELEASED");assertThat(count("dispatch_capacity_release_audit")).isEqualTo(1);
    }
    @ParameterizedTest @ValueSource(strings={"active","historicalReleased"})
    void v15UpgradePreservesFactsWithoutInventingCompletionOrReleaseReason(String history) throws Exception {
        String database="completion_upgrade_"+UUID.randomUUID().toString().replace("-","");var bootstrap=new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword()));bootstrap.execute("CREATE DATABASE "+database+" OWNER taxido_migration");
        String url="jdbc:postgresql://"+POSTGRES.getHost()+":"+POSTGRES.getMappedPort(5432)+"/"+database;
        try {
            var old=new JdbcTemplate(new DriverManagerDataSource(url,"taxido_migration",MIGRATION_PASSWORD));old.execute("CREATE SCHEMA taxido AUTHORIZATION taxido_migration");old.execute("GRANT USAGE ON SCHEMA taxido TO taxido_app");
            Flyway.configure().dataSource(url,"taxido_migration",MIGRATION_PASSWORD).defaultSchema("taxido").createSchemas(false).target("15").load().migrate();
            for(String table:List.of("identity_account","identity_account_role","identity_credentials","identity_session","customer_profile","driver_profile","vehicle","driver_vehicle_assignment","pricing_tariff_version","pricing_quote","booking","booking_stop","dispatch_offer","dispatch_offer_audit","dispatch_capacity_reservation","booking_transition_audit","booking_creation_idempotency")) {
                String rows=migration.queryForObject("SELECT json_agg(t)::text FROM taxido."+table+" t",String.class);
                // Build a pre-card historical fixture; preserve the source CARD records verbatim.
                if(rows!=null)rows=rows.replaceAll("(\"(?:payment_method|paymentMethod)\"\\s*:\\s*)\"CARD\"","$1\"CASH\"");
                if(rows!=null){String columns=String.join(",",old.queryForList("SELECT column_name FROM information_schema.columns WHERE table_schema='taxido' AND table_name=? AND is_generated='NEVER' ORDER BY ordinal_position",String.class,table));old.update("INSERT INTO taxido."+table+"("+columns+") SELECT "+columns+" FROM json_populate_recordset(NULL::taxido."+table+",CAST(? AS json))",rows);}
            }
            if(history.equals("historicalReleased")){old.execute("UPDATE taxido.dispatch_capacity_reservation SET status='RELEASED',released_at=created_at+interval '30 seconds'");old.execute("UPDATE taxido.booking SET status='COMPLETED'");}
            var historical=new LinkedHashMap<String,List<String>>();for(String table:List.of("booking","booking_stop","booking_transition_audit","dispatch_offer","dispatch_offer_audit","dispatch_capacity_reservation","driver_vehicle_assignment","pricing_quote"))historical.put(table,old.queryForList("SELECT to_jsonb(t)::text FROM taxido."+table+" t ORDER BY id",String.class));
            var upgraded=Flyway.configure().dataSource(url,"taxido_migration",MIGRATION_PASSWORD).defaultSchema("taxido").createSchemas(false).target("16").load();assertThat(upgraded.migrate().migrationsExecuted).isEqualTo(1);assertThat(upgraded.validateWithResult().validationSuccessful).isTrue();assertThat(upgraded.migrate().migrationsExecuted).isZero();
            for(var entry:historical.entrySet()){
                String row=switch(entry.getKey()){case "booking"->"(to_jsonb(t)-'completed_at'-'completion_audit_booking_id'-'completion_audit_operation')";case "booking_transition_audit"->"(to_jsonb(t)-'completion_reservation_status'-'completion_release_reason')";case "dispatch_capacity_reservation"->"(to_jsonb(t)-'release_reason'-'release_audit_reservation_id')";default->"to_jsonb(t)";};
                assertThat(old.queryForList("SELECT "+row+"::text FROM taxido."+entry.getKey()+" t ORDER BY id",String.class)).isEqualTo(entry.getValue());
            }
            assertThat(old.queryForObject("SELECT completed_at FROM taxido.booking",java.sql.Timestamp.class)).isNull();assertThat(old.queryForObject("SELECT release_reason FROM taxido.dispatch_capacity_reservation",String.class)).isNull();assertThat(old.queryForObject("SELECT count(*) FROM taxido.dispatch_capacity_release_audit",Integer.class)).isZero();
        }finally{bootstrap.execute("DROP DATABASE "+database);}
    }
    @Test void customerReadKeepsOneSnapshotAcrossConcurrentCompletion() throws Exception {
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var pid=new java.util.concurrent.atomic.AtomicInteger();
        doAnswer(i->{var result=i.callRealMethod();pauseTransaction(entered,release,pid);return result;}).when(bookingRepository).own(any(),any());
        try(var pool=Executors.newSingleThreadExecutor()) {
            var reading=pool.submit(()->getPath(API+"/"+bookingId,customer));assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();
            try{assertThat(complete(driver).statusCode()).isEqualTo(200);}finally{release.countDown();}
            var before=tree(reading.get(10,TimeUnit.SECONDS));assertThat(before.get("status").asString()).isEqualTo("IN_PROGRESS");assertThat(before.has("completedAt")).isFalse();assertThat(before.get("startedAt").asString()).isEqualTo(startedTime().toString());
        }finally{release.countDown();}assertThat(tree(getPath(API+"/"+bookingId,customer)).get("status").asString()).isEqualTo("COMPLETED");assertCompleted();
    }
    @Test void legacyReleasedWithoutCompletionProofCannotBecomeSuccessfulRetry() throws Exception {
        assertThatThrownBy(()->runtime.execute("UPDATE taxido.dispatch_capacity_reservation SET status='RELEASED',released_at=created_at+interval '30 seconds'")).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(()->migration.execute("UPDATE taxido.booking SET status='COMPLETED'")).isInstanceOf(DataAccessException.class);
        stubBookingStatus("COMPLETED");
        doAnswer(i->BookingReceiptTestFixtures.legacyReleased(i.callRealMethod())).when(offers).ownReservation(any(),any());
        doAnswer(i->BookingReceiptTestFixtures.legacyReleased(i.callRealMethod())).when(offers).lockOwnReservation(any(),any());
        assertThat(complete(driver).statusCode()).isEqualTo(409);assertThat(completedTime()).isNull();assertThat(count("dispatch_capacity_release_audit")).isZero();assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.booking_transition_audit WHERE operation='COMPLETE'",Integer.class)).isZero();
    }

    @Test void completionQueuesCaptureAndOnlyVerifiedPaidCreatesFinalReceipt() throws Exception {
        assertThat(complete(driver).statusCode()).isEqualTo(200);
        String read=API+"/"+bookingId+"/payment",retired="/api/v1/admin/demo-payments/"+bookingId+"/settle";
        assertThat(tree(getPath(read,customer)).get("status").asString()).isEqualTo("AUTHORIZED");
        assertThat(post(retired,Map.of(),customer,key()).statusCode()).isEqualTo(403);assertThat(post(retired,Map.of(),driver,key()).statusCode()).isEqualTo(403);
        assertThat(post(retired,Map.of(),admin,key()).statusCode()).isEqualTo(404);
        goPayWorker.runBatch();var paid=getPath(read,customer);assertThat(tree(paid).get("status").asString()).isEqualTo("CAPTURED");
        assertThat(tree(paid).get("settledAt").isNull()).isFalse();goPayWorker.runBatch();assertThat(getPath(read,customer).body()).isEqualTo(paid.body());
        assertThat(getPath(read,other).statusCode()).isEqualTo(404);
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.payment_event WHERE status='CAPTURED'",Integer.class)).isEqualTo(1);
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.driver_earning",Integer.class)).isZero();
        assertThatThrownBy(()->migration.execute("UPDATE taxido.payment_record SET amount=amount+1")).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(()->runtime.execute("DELETE FROM taxido.payment_event")).isInstanceOf(DataAccessException.class);
    }
    @Test void concurrentWorkersNeverDuplicateCaptureOrFinancialConfirmation() throws Exception {
        assertThat(complete(driver).statusCode()).isEqualTo(200);
        var provider=app.getBean(eu.taxido.backend.payments.infrastructure.GoPayPaymentGateway.class);org.mockito.Mockito.clearInvocations(provider);
        try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var one=pool.submit(()->goPayWorker.runBatch());var two=pool.submit(()->goPayWorker.runBatch());one.get();two.get();
        }
        assertThat(tree(getPath(API+"/"+bookingId+"/payment",customer)).get("status").asString()).isEqualTo("CAPTURED");
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.payment_event WHERE status='CAPTURED'",Integer.class)).isEqualTo(1);
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.gopay_operation WHERE kind='CAPTURE'",Integer.class)).isEqualTo(1);
        org.mockito.Mockito.verify(provider,org.mockito.Mockito.times(1)).capture(org.mockito.ArgumentMatchers.anyString());
    }
    private void stubBookingStatus(String status) {
        doAnswer(i->BookingReceiptTestFixtures.status(i.callRealMethod(),status)).when(bookingRepository).lockForDispatch(any());
        doAnswer(i->BookingReceiptTestFixtures.status(i.callRealMethod(),status)).when(bookingRepository).forDispatch(any());
    }
    private void holdComplete(CountDownLatch entered,CountDownLatch release,java.util.concurrent.atomic.AtomicInteger pid) {
        doAnswer(i->{i.callRealMethod();pauseTransaction(entered,release,pid);return null;}).when(offers).releaseAudit(any(),any(),any());
    }
    private String completePath(){return "/api/v1/drivers/me/bookings/"+bookingId+"/complete";}
    private HttpResponse<String> complete(Actor actor)throws Exception{return post(completePath(),Map.of(),actor,null);}
    private Instant completedTime(){return runtime.queryForObject("SELECT completed_at FROM taxido.booking WHERE id=?",(rs,row)->rs.getTimestamp(1)==null?null:rs.getTimestamp(1).toInstant(),UUID.fromString(bookingId));}
    private void assertInProgress(){assertThat(bookingState()).isEqualTo("IN_PROGRESS");assertThat(startedTime()).isNotNull();assertThat(completedTime()).isNull();assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.booking_transition_audit WHERE booking_id=?",Integer.class,UUID.fromString(bookingId))).isEqualTo(4);assertThat(count("dispatch_capacity_release_audit")).isZero();assertThat(offers.ownReservation(UUID.fromString(bookingId),driverId).orElseThrow().status()).isEqualTo("ACTIVE");}
    private void assertCompleted(){assertThat(bookingState()).isEqualTo("COMPLETED");assertThat(completedTime()).isNotNull();assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.booking_transition_audit WHERE booking_id=?",Integer.class,UUID.fromString(bookingId))).isEqualTo(5);assertThat(count("dispatch_capacity_release_audit")).isEqualTo(1);var r=offers.ownReservation(UUID.fromString(bookingId),driverId).orElseThrow();assertThat(r.status()).isEqualTo("RELEASED");assertThat(r.releaseReason()).isEqualTo("RIDE_COMPLETED");assertThat(r.releasedAt()).isEqualTo(completedTime());assertThat(runtime.queryForObject("SELECT occurred_at FROM taxido.dispatch_capacity_release_audit",java.sql.Timestamp.class).toInstant()).isEqualTo(completedTime());assertThat(runtime.queryForObject("SELECT occurred_at FROM taxido.booking_transition_audit WHERE operation='COMPLETE'",java.sql.Timestamp.class).toInstant()).isEqualTo(completedTime());}
    private void pauseTransaction(CountDownLatch entered,CountDownLatch release,java.util.concurrent.atomic.AtomicInteger pid) {
        pid.set(runtime.queryForObject("SELECT pg_backend_pid()",Integer.class));entered.countDown();try {assertThat(release.await(10,TimeUnit.SECONDS)).isTrue();}catch(InterruptedException interrupted){Thread.currentThread().interrupt();throw new IllegalStateException(interrupted);}
    }
    private UUID createActiveVehicle(String plate) throws Exception {
        var response=post("/api/v1/admin/vehicles",Map.of("registrationNumber",plate,"brand","Test","model","Car","passengerCapacity",4,"category","ECONOMY"),admin,null);assertThat(response.statusCode()).isEqualTo(201);UUID id=UUID.fromString(tree(response).get("vehicleId").asString());
        assertThat(post("/api/v1/admin/vehicles/"+id+"/approve",null,admin,null).statusCode()).isEqualTo(200);assertThat(post("/api/v1/admin/vehicles/"+id+"/activity",Map.of("active",true),admin,null).statusCode()).isEqualTo(200);return id;
    }
    private String startPath(){return "/api/v1/drivers/me/bookings/"+bookingId+"/start";}
    private HttpResponse<String> start(Actor actor)throws Exception{return post(startPath(),Map.of(),actor,null);}
    private Instant startedTime(){return runtime.queryForObject("SELECT started_at FROM taxido.booking WHERE id=?",(rs,row)->rs.getTimestamp(1)==null?null:rs.getTimestamp(1).toInstant(),UUID.fromString(bookingId));}
    private String quoteSnapshot(){return runtime.queryForObject("SELECT to_jsonb(q)::text FROM taxido.pricing_quote q WHERE id=?",String.class,UUID.fromString(quote));}
    private <T> T withAdmin(Callable<T> action) throws Exception {
        var principal=identities.authenticate(tokens.hash(admin.token()),clock.now).orElseThrow();org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated(principal,null,List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_ADMIN"))));
        try {return action.call();}finally {org.springframework.security.core.context.SecurityContextHolder.clearContext();}
    }
    private void awaitBlockedBy(int pid) {
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);boolean blocked=false;
        while(System.nanoTime()<until){blocked=Boolean.TRUE.equals(migration.queryForObject("SELECT EXISTS (SELECT 1 FROM pg_stat_activity WHERE ?=ANY(pg_blocking_pids(pid)))",Boolean.class,pid));if(blocked)break;java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));}
        assertThat(blocked).as("real PostgreSQL lock wait on the concurrent transaction").isTrue();
    }
    private String arrivalPath(){return "/api/v1/drivers/me/bookings/"+bookingId+"/arrive";}
    private HttpResponse<String> arrive(Actor actor)throws Exception{return post(arrivalPath(),Map.of(),actor,null);}
    private HttpResponse<String> active(Actor actor)throws Exception{return getPath("/api/v1/drivers/me/active-booking",actor);}
    private Instant arrivalTime(){return runtime.queryForObject("SELECT arrived_at FROM taxido.booking WHERE id=?",(rs,row)->rs.getTimestamp(1)==null?null:rs.getTimestamp(1).toInstant(),UUID.fromString(bookingId));}
    private String snapshot(){return runtime.queryForObject("SELECT (to_jsonb(b)-'status'-'completed_at'-'completion_audit_booking_id'-'completion_audit_operation'-'capacity_released_at')::text FROM taxido.booking b WHERE id=?",String.class,UUID.fromString(bookingId));}
    private String capacity(){return runtime.queryForObject("SELECT to_jsonb(r)::text FROM taxido.dispatch_capacity_reservation r",String.class);}
    private String assignment(){return runtime.queryForObject("SELECT jsonb_agg(to_jsonb(a) ORDER BY id)::text FROM taxido.driver_vehicle_assignment a",String.class);}
    private HttpResponse<String> accept(UUID id,Actor actor)throws Exception{return post(OFFERS+"/"+id+"/accept",Map.of(),actor,null);}
    private eu.taxido.backend.dispatch.application.OfferView offer(){return eu.taxido.backend.dispatch.application.AutomaticOfferFixture.offer(app,UUID.fromString(bookingId),driverId);}
    private String bookingState(){return runtime.queryForObject("SELECT status FROM taxido.booking WHERE id=?",String.class,UUID.fromString(bookingId));}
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
    private JsonNode tree(HttpResponse<String> response) {return mapper.readTree(response.body());}
    private HttpResponse<String> create(String q,String key,Actor actor) throws Exception {return GoPayCardFixture.create(q,key,actor.id(),(path,body,requestKey)->post(path,body,actor,requestKey),goPayWorker,mapper);}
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
