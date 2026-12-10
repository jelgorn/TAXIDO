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
@Import({RideStartIntegrationTest.Configuration.class,GoPayTestConfiguration.class})
class RideStartIntegrationTest {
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
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD).defaultSchema("taxido").createSchemas(false).target("14").load().migrate();
        flyway=Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD).defaultSchema("taxido").createSchemas(false).load();
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(48);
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
    @Autowired private org.springframework.transaction.PlatformTransactionManager transactions;
    @MockitoSpyBean private eu.taxido.backend.bookings.repository.BookingRepository bookingRepository;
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
        clock.now=clock.now.plusSeconds(5);assertThat(arrive(driver).statusCode()).isEqualTo(200);clock.now=clock.now.plusSeconds(7);
    }
    @AfterAll static void stop() throws Exception {OSRM.close();if(coverage!=null) {Files.deleteIfExists(coverage);Files.deleteIfExists(coverage.getParent());}}

    @Test void completeIsolatedFlowStartsRideWithOneServerTimeAndPreservesAllEarlierFacts() throws Exception {
        String before=snapshot(),quoteBefore=quoteSnapshot(),capacityBefore=capacity(),assignmentBefore=assignment();var arrived=arrivalTime();var response=start(driver);assertThat(response.statusCode()).isEqualTo(200);
        var result=tree(response);assertThat(result.get("bookingId").asString()).isEqualTo(bookingId);assertThat(result.get("status").asString()).isEqualTo("IN_PROGRESS");assertThat(Instant.parse(result.get("startedAt").asString())).isEqualTo(clock.now);
        assertThat(Instant.parse(result.get("arrivedAt").asString())).isEqualTo(arrived);assertThat(result.get("driverId").asString()).isEqualTo(driverId.toString());assertThat(result.get("vehicleId").asString()).isEqualTo(vehicleId.toString());
        assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");assertStarted();assertThat(startedTime()).isAfterOrEqualTo(arrived);assertThat(arrivalTime()).isEqualTo(arrived);
        assertThat(snapshot()).isEqualTo(before);assertThat(quoteSnapshot()).isEqualTo(quoteBefore);assertThat(capacity()).isEqualTo(capacityBefore);assertThat(assignment()).isEqualTo(assignmentBefore);
        assertThat(runtime.queryForList("SELECT new_state FROM taxido.booking_transition_audit ORDER BY CASE operation WHEN 'CREATE' THEN 0 WHEN 'ASSIGN' THEN 1 WHEN 'ARRIVE' THEN 2 ELSE 3 END",String.class)).containsExactly("SEARCHING","ASSIGNED","ARRIVED","IN_PROGRESS");
        assertThat(runtime.queryForMap("SELECT previous_state,new_state,actor_type,actor_account_id,actor_driver_id,reason_code FROM taxido.booking_transition_audit WHERE operation='START'"))
                .containsEntry("previous_state","ARRIVED").containsEntry("new_state","IN_PROGRESS").containsEntry("actor_type","DRIVER").containsEntry("actor_account_id",driver.id()).containsEntry("actor_driver_id",driverId).containsEntry("reason_code","DRIVER_STARTED_RIDE");
        assertThat(runtime.queryForObject("SELECT payment_method FROM taxido.booking",String.class)).isEqualTo("CARD");assertThat(tree(getPath(API+"/"+bookingId,customer)).get("status").asString()).isEqualTo("IN_PROGRESS");
    }
    @Test void startRetryReturnsOriginalResultAndDoesNotRewriteStartOrArrivalTime() throws Exception {
        var first=start(driver);assertThat(first.statusCode()).isEqualTo(200);Instant original=startedTime(),arrived=arrivalTime();clock.now=clock.now.plusSeconds(60);
        var retry=start(driver);assertThat(retry.statusCode()).isEqualTo(200);assertThat(retry.body()).isEqualTo(first.body());assertThat(startedTime()).isEqualTo(original);assertThat(arrivalTime()).isEqualTo(arrived);assertStarted();
        assertThat(accept(acceptedOffer,driver).statusCode()).isEqualTo(200);assertThat(tree(accept(acceptedOffer,driver)).get("status").asString()).isEqualTo("ASSIGNED");assertThat(arrive(driver).statusCode()).isEqualTo(409);assertStarted();
    }
    @Test void responseLostOnTcpSocketCanRetryCommittedStartWithoutAnotherAudit() throws Exception {
        try(var socket=new java.net.Socket("127.0.0.1",port)) {
            String request="POST "+startPath()+" HTTP/1.1\r\nHost: 127.0.0.1:"+port+"\r\nAuthorization: Bearer "+driver.token()+"\r\nContent-Type: application/json\r\nContent-Length: 2\r\nConnection: close\r\n\r\n{}";
            socket.getOutputStream().write(request.getBytes(java.nio.charset.StandardCharsets.US_ASCII));socket.getOutputStream().flush();
            long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);while(startedTime()==null && System.nanoTime()<until)java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));assertStarted();
        }
        var original=startedTime();assertThat(start(driver).statusCode()).isEqualTo(200);assertThat(startedTime()).isEqualTo(original);assertStarted();
    }
    @Test void activeBookingShowsBothServerTimesOriginalVehicleAndOrderedRouteForInProgress() throws Exception {
        var before=active(driver);assertThat(tree(before).get("startedAt").isNull()).isTrue();assertThat(tree(before).get("status").asString()).isEqualTo("ARRIVED");assertThat(start(driver).statusCode()).isEqualTo(200);
        var response=active(driver);assertThat(response.statusCode()).isEqualTo(200);assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");var result=tree(response);
        assertThat(result.get("status").asString()).isEqualTo("IN_PROGRESS");assertThat(result.get("bookingId").asString()).isEqualTo(bookingId);assertThat(result.get("vehicleId").asString()).isEqualTo(vehicleId.toString());
        assertThat(Instant.parse(result.get("startedAt").asString())).isEqualTo(startedTime());assertThat(Instant.parse(result.get("arrivedAt").asString())).isEqualTo(arrivalTime());assertThat(result.get("stops").size()).isEqualTo(4);
        for(int i=0;i<4;i++)assertThat(result.get("stops").get(i).get("position").asInt()).isEqualTo(i);
        assertThat(response.body()).doesNotContain("accountId","customerId","quoteId","reservationId","acceptedOfferId","audit","actor","contact","token","paymentStatus","price","grossTotal");assertStarted();
    }
    @Test void foreignDriverCannotStartOrRetryAndOnlyReadsHisOwnSeparateReservation() throws Exception {
        Actor second=seed("second@example.test","DRIVER",passwords.encode(PASSWORD));UUID secondId=readyDriver(second,"BA456CD");String secondBooking=tree(create(createQuote(other,false),key(),other)).get("bookingId").asString();var offer=eu.taxido.backend.dispatch.application.AutomaticOfferFixture.offer(app,UUID.fromString(secondBooking),secondId);assertThat(accept(offer.offerId(),second).statusCode()).isEqualTo(200);
        assertThat(start(second).statusCode()).isEqualTo(404);assertThat(start(second).body()).isEqualTo(post("/api/v1/drivers/me/bookings/"+UUID.randomUUID()+"/start",Map.of(),second,null).body());assertThat(tree(active(second)).get("bookingId").asString()).isEqualTo(secondBooking);
        assertThat(start(driver).statusCode()).isEqualTo(200);assertThat(start(second).statusCode()).isEqualTo(404);assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.booking_transition_audit WHERE operation='START'",Integer.class)).isEqualTo(1);
    }
    @Test void anonymousCustomerAndAdminWithoutDriverHaveNoStartOverride() throws Exception {
        assertThat(request("POST",startPath(),Map.of(),null,null,null,new LinkedHashMap<>()).statusCode()).isEqualTo(403);
        for(Actor actor:List.of(customer,admin))assertThat(start(actor).statusCode()).isEqualTo(403);assertReady();
    }
    @ParameterizedTest @ValueSource(strings={"account","role","session"})
    void currentSecurityPermissionIsRequiredForStartAndForRetry(String change) throws Exception {
        if(change.equals("session"))migration.update("UPDATE taxido.identity_session SET revoked_at=now() WHERE account_id=?",driver.id());else invalidate(change);
        assertThat(start(driver).statusCode()).isIn(401,403);assertThat(active(driver).statusCode()).isIn(401,403);assertReady();
    }
    @Test void suspensionAfterArrivalRejectsStartWithoutReleasingCapacityOrInventingRecovery() throws Exception {
        assertThat(post("/api/v1/admin/drivers/"+driverId+"/suspend",Map.of("reason","Isolated test"),admin,null).statusCode()).isEqualTo(200);
        assertThat(start(driver).statusCode()).isEqualTo(409);assertThat(active(driver).statusCode()).isEqualTo(200);assertReady();
    }
    @Test void suspensionAfterStartBlocksRetryButRetainsInProgressAndItsOriginalTimes() throws Exception {
        assertThat(start(driver).statusCode()).isEqualTo(200);var original=startedTime();assertThat(post("/api/v1/admin/drivers/"+driverId+"/suspend",Map.of("reason","Isolated test"),admin,null).statusCode()).isEqualTo(200);
        assertThat(start(driver).statusCode()).isEqualTo(409);assertThat(tree(active(driver)).get("status").asString()).isEqualTo("IN_PROGRESS");assertThat(startedTime()).isEqualTo(original);assertStarted();
    }
    @ParameterizedTest @ValueSource(strings={"offline","assignment","vehicleActive","vehicleApproval"})
    void startUsesAcceptedReservationDespiteLaterOperationalContextChanges(String change) throws Exception {
        invalidate(change);String original=capacity();assertThat(start(driver).statusCode()).isEqualTo(200);assertThat(capacity()).isEqualTo(original);assertStarted();
    }
    @ParameterizedTest @ValueSource(strings={"SEARCHING","ASSIGNED","CANCELLED","EXPIRED","WAITING_PAYMENT","COMPLETED","ABORTED"})
    void startCannotSkipArrivalOrReactivateUnsupportedStates(String status) throws Exception {
        assertThatThrownBy(()->migration.update("UPDATE taxido.booking SET status=?,arrived_at=NULL WHERE id=?",status,UUID.fromString(bookingId))).isInstanceOf(DataAccessException.class);stubBookingStatus(status);assertThat(start(driver).statusCode()).isEqualTo(409);
        assertThat(bookingState()).isEqualTo("ARRIVED");assertThat(startedTime()).isNull();assertThat(startAuditCount()).isZero();assertCapacity();
    }
    @ParameterizedTest @ValueSource(strings={"COMPLETED","ABORTED","CANCELLED"})
    void retryAfterLaterLifecycleStateDoesNotPretendToStartAgain(String status) throws Exception {
        assertThat(start(driver).statusCode()).isEqualTo(200);Instant original=startedTime(),arrived=arrivalTime();assertThatThrownBy(()->migration.update("UPDATE taxido.booking SET status=? WHERE id=?",status,UUID.fromString(bookingId))).isInstanceOf(DataAccessException.class);stubBookingStatus(status);
        assertThat(start(driver).statusCode()).isEqualTo(409);assertThat(active(driver).statusCode()).isEqualTo(409);assertThat(startedTime()).isEqualTo(original);assertThat(arrivalTime()).isEqualTo(arrived);assertThat(startAuditCount()).isEqualTo(1);assertCapacity();
    }
    @Test void missingActiveReservationDoesNotPermitStartOrRecreateCapacity() throws Exception {
        assertThat(start(driver).statusCode()).isEqualTo(200);var original=startedTime();assertThat(post("/api/v1/drivers/me/bookings/"+bookingId+"/complete",Map.of(),driver,null).statusCode()).isEqualTo(200);assertThat(start(driver).statusCode()).isEqualTo(404);assertThat(active(driver).statusCode()).isEqualTo(404);assertThat(startedTime()).isEqualTo(original);assertThat(startAuditCount()).isEqualTo(1);assertThat(count("dispatch_capacity_reservation")).isEqualTo(1);
    }
    @Test void originalArrivalConfirmationAndAcceptanceAuditAreRequired() throws Exception {
        migration.execute("DELETE FROM taxido.booking_transition_audit WHERE operation='ARRIVE'");assertThat(start(driver).statusCode()).isEqualTo(409);assertThat(startedTime()).isNull();assertThat(startAuditCount()).isZero();assertCapacity();
        migration.execute("DELETE FROM taxido.booking_transition_audit WHERE operation='ASSIGN'");assertThat(start(driver).statusCode()).isEqualTo(404);assertThat(startedTime()).isNull();
    }
    @Test void missingOrMalformedBookingIdDoesNotExposeOrChangeOwnRide() throws Exception {
        assertThat(post("/api/v1/drivers/me/bookings/"+UUID.randomUUID()+"/start",Map.of(),driver,null).statusCode()).isEqualTo(404);assertThat(post("/api/v1/drivers/me/bookings/bad/start",Map.of(),driver,null).statusCode()).isEqualTo(400);assertReady();
    }
    @ParameterizedTest @ValueSource(strings={"driverId","vehicleId","status","startedAt","arrivedAt","reservationId","price","paymentStatus"})
    void startRejectsClientIdentitiesTimesStatusPriceAndPaymentAuthority(String field) throws Exception {assertThat(post(startPath(),Map.of(field,"untrusted"),driver,null).statusCode()).isEqualTo(400);assertReady();}
    @Test void webCookieStartRequiresCsrfAndRejectsMixedTransportWhileAllowingEmptyBody() throws Exception {
        csrf();assertThat(request("POST","/api/v1/web/auth/login",Map.of("email",driver.email(),"password",PASSWORD),null,null,jar.get(cookies.csrfCookieName()),jar).statusCode()).isEqualTo(204);csrf();
        assertThat(request("POST",startPath(),Map.of(),null,null,null,jar).statusCode()).isEqualTo(403);assertReady();assertThat(request("POST",startPath(),Map.of(),driver.token(),null,jar.get(cookies.csrfCookieName()),jar).statusCode()).isEqualTo(400);
        assertThat(request("POST",startPath(),null,null,null,jar.get(cookies.csrfCookieName()),jar).statusCode()).isEqualTo(200);assertThat(tree(request("GET","/api/v1/drivers/me/active-booking",null,null,null,null,jar)).get("status").asString()).isEqualTo("IN_PROGRESS");assertStarted();
    }
    @Test @ExtendWith(OutputCaptureExtension.class)
    void auditFailureRollsBackStartAndStatusWithoutTouchingArrivalCapacityOrPrice(CapturedOutput output) throws Exception {
        var once=new AtomicBoolean();doAnswer(i->{i.callRealMethod();if(once.compareAndSet(false,true))throw failure();return null;}).when(bookingRepository).startAudit(any(),any(),any(),any(),any());
        String original=snapshot(),capacityBefore=capacity();var failed=start(driver);assertThat(failed.statusCode()).isEqualTo(503);assertThat(failed.body()).doesNotContain("sensitive","SQL",driver.token());assertThat(output.getAll()).doesNotContain("sensitive dispatch SQL",driver.token());assertReady();assertThat(snapshot()).isEqualTo(original);assertThat(capacity()).isEqualTo(capacityBefore);
        assertThat(start(driver).statusCode()).isEqualTo(200);assertStarted();
    }
    @Test void clockCannotPutStartBeforeArrivalButCanUseTheSameInstant() throws Exception {
        clock.now=arrivalTime().minusNanos(1000);assertThat(start(driver).statusCode()).isEqualTo(409);assertReady();clock.now=arrivalTime();assertThat(start(driver).statusCode()).isEqualTo(200);assertThat(startedTime()).isEqualTo(arrivalTime());assertStarted();
    }
    @Test void workersCancellationOfflineAndSessionRevocationDoNotReleaseStartedRide() throws Exception {
        assertThat(start(driver).statusCode()).isEqualTo(200);clock.now=clock.now.plusSeconds(601);assertThat(bookings.expireDueBatch()).isZero();assertThat(dispatch.reconcileBatch()).isZero();assertThat(post(API+"/"+bookingId+"/cancel",Map.of(),customer,null).statusCode()).isEqualTo(409);
        invalidate("offline");migration.update("UPDATE taxido.identity_session SET revoked_at=now() WHERE account_id=?",driver.id());assertThat(start(driver).statusCode()).isEqualTo(401);assertStarted();
    }
    @Test void v15PrivilegesAndTimeConstraintsProtectTheLifecycleWithoutBroadeningCapacityWrites() throws Exception {
        assertThat(flyway.info().current().getVersion().toString()).isEqualTo("62");assertThat(flyway.validateWithResult().validationSuccessful).isTrue();assertThat(flyway.migrate().migrationsExecuted).isZero();
        for(String sql:List.of("UPDATE taxido.booking SET status='IN_PROGRESS'","UPDATE taxido.booking SET status='IN_PROGRESS',started_at='infinity'","UPDATE taxido.booking SET status='IN_PROGRESS',started_at=arrived_at-interval '1 second'","UPDATE taxido.booking SET started_at=arrived_at","UPDATE taxido.booking SET quote_id=quote_id","UPDATE taxido.booking SET gross_total=gross_total","UPDATE taxido.booking SET contact_name=contact_name","UPDATE taxido.booking_transition_audit SET reason_code=reason_code","DELETE FROM taxido.booking_transition_audit","UPDATE taxido.dispatch_capacity_reservation SET status='RELEASED',released_at=created_at","DELETE FROM taxido.dispatch_capacity_reservation","ALTER TABLE taxido.booking ADD bad integer"))assertThatThrownBy(()->runtime.execute(sql)).isInstanceOf(DataAccessException.class);
        assertThat(start(driver).statusCode()).isEqualTo(200);assertThatThrownBy(()->runtime.execute("UPDATE taxido.booking SET started_at=NULL")).isInstanceOf(DataAccessException.class);assertThatThrownBy(()->runtime.execute("UPDATE taxido.booking SET status='ARRIVED'")).isInstanceOf(DataAccessException.class);assertStarted();
    }
    @Test void concurrentStartsWaitOnTheSameTransactionAndProduceOneStartAuditAndTime() throws Exception {
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var pid=new java.util.concurrent.atomic.AtomicInteger();holdStart(entered,release,pid);
        try(var pool=Executors.newFixedThreadPool(2)) {
            var first=pool.submit(()->start(driver));assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();var second=pool.submit(()->start(driver));
            try {awaitBlockedBy(pid.get());assertThat(second.isDone()).isFalse();}finally {release.countDown();}
            var a=first.get(10,TimeUnit.SECONDS);var b=second.get(10,TimeUnit.SECONDS);assertThat(a.statusCode()).isEqualTo(200);assertThat(b.statusCode()).isEqualTo(200);assertThat(a.body()).isEqualTo(b.body());
        }finally {release.countDown();}
        assertStarted();
    }
    @ParameterizedTest @ValueSource(strings={"start","arrive"})
    void concurrentStartAndArrivalRetryNeverRegressStateOrRewriteArrival(String winner) throws Exception {
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var pid=new java.util.concurrent.atomic.AtomicInteger();var original=arrivalTime();
        if(winner.equals("start"))holdStart(entered,release,pid);
        else {var once=new AtomicBoolean();doAnswer(i->{var result=i.callRealMethod();if(once.compareAndSet(false,true))pauseTransaction(entered,release,pid);return result;}).when(bookingRepository).assignmentTime(any(),any(),any());}
        try(var pool=Executors.newFixedThreadPool(2)) {
            var first=pool.submit(()->winner.equals("start")?start(driver):arrive(driver));assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();var second=pool.submit(()->winner.equals("start")?arrive(driver):start(driver));
            try {awaitBlockedBy(pid.get());}finally {release.countDown();}
            assertThat(first.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(200);assertThat(second.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(winner.equals("start")?409:200);
        }finally {release.countDown();}
        assertThat(arrivalTime()).isEqualTo(original);assertStarted();
    }
    @Test void startWinningLocksCommitsBeforeSuspensionWithoutAllowingLaterUnauthorizedRetry() throws Exception {
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var pid=new java.util.concurrent.atomic.AtomicInteger();holdStart(entered,release,pid);
        try(var pool=Executors.newFixedThreadPool(2)) {
            var starting=pool.submit(()->start(driver));assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();var suspension=pool.submit(()->post("/api/v1/admin/drivers/"+driverId+"/suspend",Map.of("reason","Isolated test"),admin,null));
            try {awaitBlockedBy(pid.get());}finally {release.countDown();}
            assertThat(starting.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(200);assertThat(suspension.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(200);
        }finally {release.countDown();}
        assertStarted();assertThat(start(driver).statusCode()).isEqualTo(409);assertThat(active(driver).statusCode()).isEqualTo(200);
    }
    @Test void suspensionWinningFirstStopsStartAfterActualAccountLockWaitAndProfileRefresh() throws Exception {
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var pid=new java.util.concurrent.atomic.AtomicInteger();
        try(var pool=Executors.newFixedThreadPool(2)) {
            var suspension=pool.submit(()->withAdmin(()->new org.springframework.transaction.support.TransactionTemplate(transactions).execute(s->{drivers.suspend(driverId,"Isolated test");pauseTransaction(entered,release,pid);return 0;})));
            assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();var starting=pool.submit(()->start(driver));
            try {awaitBlockedBy(pid.get());}finally {release.countDown();}
            suspension.get(10,TimeUnit.SECONDS);assertThat(starting.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(409);
        }finally {release.countDown();}
        assertReady();
    }
    @ParameterizedTest @ValueSource(strings={"start","assignment"})
    void changingAdministrativeVehicleCannotRedirectTheOriginalBookingInEitherLockOrder(String winner) throws Exception {
        UUID replacement=createActiveVehicle("BA789EF");var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var pid=new java.util.concurrent.atomic.AtomicInteger();
        if(winner.equals("start"))holdStart(entered,release,pid);
        Callable<Integer> swap=()->withAdmin(()->new org.springframework.transaction.support.TransactionTemplate(transactions).execute(s->{
            drivers.endAssignment(driverId);drivers.assignVehicle(driverId,replacement);if(winner.equals("assignment"))pauseTransaction(entered,release,pid);return 0;
        }));
        try(var pool=Executors.newFixedThreadPool(2)) {
            if(winner.equals("start")) {
                var starting=pool.submit(()->start(driver));assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();var changing=pool.submit(swap);
                try {awaitBlockedBy(pid.get());}finally {release.countDown();}
                assertThat(starting.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(200);changing.get(10,TimeUnit.SECONDS);
            }else {
                var changing=pool.submit(swap);assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();var starting=pool.submit(()->start(driver));
                try {awaitBlockedBy(pid.get());}finally {release.countDown();}
                changing.get(10,TimeUnit.SECONDS);assertThat(starting.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(200);
            }
        }finally {release.countDown();}
        assertThat(drivers.dispatchCandidate(driverId).vehicleId()).isEqualTo(replacement);assertThat(tree(active(driver)).get("vehicleId").asString()).isEqualTo(vehicleId.toString());assertStarted();
    }
    @Test void competingOfferCannotAcquireTheStartingDriverAgain() throws Exception {
        UUID another=UUID.fromString(anotherBooking());var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var pid=new java.util.concurrent.atomic.AtomicInteger();holdStart(entered,release,pid);
        try(var pool=Executors.newFixedThreadPool(2)) {
            var starting=pool.submit(()->start(driver));assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();
            var offering=pool.submit(()->{
                try {eu.taxido.backend.dispatch.application.AutomaticOfferFixture.offer(app,another,driverId);return "UNEXPECTED_CREATE";}
                catch(eu.taxido.backend.dispatch.application.DispatchException conflict) {return conflict.code();}
            });
            try {awaitBlockedBy(pid.get());}finally {release.countDown();}
            assertThat(starting.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(200);assertThat(offering.get(10,TimeUnit.SECONDS)).isEqualTo("CAPACITY_UNAVAILABLE");
        }finally {release.countDown();}
        assertThat(runtime.queryForObject("SELECT status FROM taxido.booking WHERE id=?",String.class,another)).isEqualTo("SEARCHING");
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.dispatch_offer WHERE booking_id=?",Integer.class,another)).isZero();
        assertStarted();
    }
    @Test void vehiclePartialUniqueStillRejectsASecondReservationWhileStartIsUncommitted() throws Exception {
        Actor second=seed("second@example.test","DRIVER",passwords.encode(PASSWORD));UUID secondId=readyDriver(second,"BA456CD");UUID secondBooking=UUID.fromString(anotherBooking());var offer=eu.taxido.backend.dispatch.application.AutomaticOfferFixture.offer(app,secondBooking,secondId);
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var pid=new java.util.concurrent.atomic.AtomicInteger();holdStart(entered,release,pid);
        try(var pool=Executors.newSingleThreadExecutor()) {
            var starting=pool.submit(()->start(driver));assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();
            try {assertThatThrownBy(()->runtime.update("INSERT INTO taxido.dispatch_capacity_reservation(id,booking_id,driver_id,vehicle_id,accepted_offer_id,status,created_at) VALUES (?,?,?,?,?,'ACTIVE',?)",
                    UUID.randomUUID(),secondBooking,secondId,vehicleId,offer.offerId(),java.sql.Timestamp.from(clock.now))).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class).hasMessageContaining("dispatch_capacity_active_vehicle_idx");}finally {release.countDown();}
            assertThat(starting.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(200);
        }finally {release.countDown();}
        assertStarted();
    }
    @Test void startDoesNotAcquireFleetGateOrMakeASecondVehicleAssignment() throws Exception {
        try(var connection=java.sql.DriverManager.getConnection(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD)) {
            connection.setAutoCommit(false);try(var statement=connection.prepareStatement("SELECT pg_advisory_xact_lock(?)")){statement.setLong(1,812442901376L);statement.execute();}
            try {assertThat(start(driver).statusCode()).isEqualTo(200);}finally {connection.rollback();}
        }
        assertStarted();
    }
    @Test void v14ArrivedBookingWithHistoricalAcceptanceAndReservationSurvivesV15WithoutInventedStart() throws Exception {
        String database="start_upgrade_"+UUID.randomUUID().toString().replace("-","");var bootstrap=new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword()));bootstrap.execute("CREATE DATABASE "+database+" OWNER taxido_migration");
        String url="jdbc:postgresql://"+POSTGRES.getHost()+":"+POSTGRES.getMappedPort(5432)+"/"+database;
        try {
            var old=new JdbcTemplate(new DriverManagerDataSource(url,"taxido_migration",MIGRATION_PASSWORD));old.execute("CREATE SCHEMA taxido AUTHORIZATION taxido_migration");old.execute("GRANT USAGE ON SCHEMA taxido TO taxido_app");
            Flyway.configure().dataSource(url,"taxido_migration",MIGRATION_PASSWORD).defaultSchema("taxido").createSchemas(false).target("14").load().migrate();
            for(String table:List.of("identity_account","identity_account_role","identity_credentials","identity_session","customer_profile","driver_profile","vehicle","driver_vehicle_assignment","pricing_tariff_version","pricing_quote","booking","booking_stop","dispatch_offer","dispatch_offer_audit","dispatch_capacity_reservation","booking_transition_audit","booking_creation_idempotency")) {
                String rows=migration.queryForObject("SELECT json_agg(t)::text FROM taxido."+table+" t",String.class);
                // Build a pre-card historical fixture; preserve the source CARD records verbatim.
                if(rows!=null)rows=rows.replaceAll("(\"(?:payment_method|paymentMethod)\"\\s*:\\s*)\"CARD\"","$1\"CASH\"");
                if(rows!=null){String columns=String.join(",",old.queryForList("SELECT column_name FROM information_schema.columns WHERE table_schema='taxido' AND table_name=? AND is_generated='NEVER' ORDER BY ordinal_position",String.class,table));old.update("INSERT INTO taxido."+table+"("+columns+") SELECT "+columns+" FROM json_populate_recordset(NULL::taxido."+table+",CAST(? AS json))",rows);}
            }
            var historical=new LinkedHashMap<String,List<String>>();for(String table:List.of("booking","booking_stop","booking_transition_audit","dispatch_offer","dispatch_offer_audit","dispatch_capacity_reservation","driver_vehicle_assignment","pricing_quote"))historical.put(table,old.queryForList("SELECT to_jsonb(t)::text FROM taxido."+table+" t ORDER BY id",String.class));
            var upgraded=Flyway.configure().dataSource(url,"taxido_migration",MIGRATION_PASSWORD).defaultSchema("taxido").createSchemas(false).target("15").load();assertThat(upgraded.migrate().migrationsExecuted).isEqualTo(1);assertThat(upgraded.validateWithResult().validationSuccessful).isTrue();assertThat(upgraded.migrate().migrationsExecuted).isZero();
            for(var entry:historical.entrySet()){String row=entry.getKey().equals("booking")?"(to_jsonb(t)-'started_at')":"to_jsonb(t)";assertThat(old.queryForList("SELECT "+row+"::text FROM taxido."+entry.getKey()+" t ORDER BY id",String.class)).isEqualTo(entry.getValue());}
            assertThat(old.queryForObject("SELECT status FROM taxido.booking",String.class)).isEqualTo("ARRIVED");assertThat(old.queryForObject("SELECT started_at FROM taxido.booking",java.sql.Timestamp.class)).isNull();
        }finally {bootstrap.execute("DROP DATABASE "+database);}
    }
    private void stubBookingStatus(String status) {
        doAnswer(i->BookingReceiptTestFixtures.status(i.callRealMethod(),status)).when(bookingRepository).lockForDispatch(any());
        doAnswer(i->BookingReceiptTestFixtures.status(i.callRealMethod(),status)).when(bookingRepository).forDispatch(any());
    }
    private void holdStart(CountDownLatch entered,CountDownLatch release,java.util.concurrent.atomic.AtomicInteger pid) {
        doAnswer(i->{i.callRealMethod();pauseTransaction(entered,release,pid);return null;}).when(bookingRepository).startAudit(any(),any(),any(),any(),any());
    }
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
    private int startAuditCount(){return runtime.queryForObject("SELECT count(*) FROM taxido.booking_transition_audit WHERE operation='START'",Integer.class);}
    private void assertReady(){assertThat(bookingState()).isEqualTo("ARRIVED");assertThat(arrivalTime()).isNotNull();assertThat(startedTime()).isNull();assertThat(startAuditCount()).isZero();assertThat(count("booking_transition_audit")).isEqualTo(3);assertCapacity();}
    private void assertStarted(){assertThat(bookingState()).isEqualTo("IN_PROGRESS");assertThat(startedTime()).isNotNull();assertThat(arrivalTime()).isNotNull();assertThat(startedTime()).isAfterOrEqualTo(arrivalTime());assertThat(startAuditCount()).isEqualTo(1);assertThat(arrivalAuditCount()).isEqualTo(1);assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.booking_transition_audit WHERE booking_id=?",Integer.class,UUID.fromString(bookingId))).isEqualTo(4);assertThat(runtime.queryForObject("SELECT occurred_at FROM taxido.booking_transition_audit WHERE operation='START'",java.sql.Timestamp.class).toInstant()).isEqualTo(startedTime());assertCapacity();}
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
    private int arrivalAuditCount(){return runtime.queryForObject("SELECT count(*) FROM taxido.booking_transition_audit WHERE operation='ARRIVE'",Integer.class);}
    private void assertCapacity(){assertThat(count("dispatch_capacity_reservation")).isEqualTo(1);assertThat(runtime.queryForMap("SELECT status,driver_id,vehicle_id,accepted_offer_id,released_at FROM taxido.dispatch_capacity_reservation")).containsEntry("status","ACTIVE").containsEntry("driver_id",driverId).containsEntry("vehicle_id",vehicleId).containsEntry("accepted_offer_id",acceptedOffer).containsEntry("released_at",null);assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.dispatch_offer_audit WHERE offer_id=?",Integer.class,acceptedOffer)).isEqualTo(2);}
    private void assertAssigned(){assertThat(bookingState()).isEqualTo("ASSIGNED");assertThat(arrivalTime()).isNull();assertThat(arrivalAuditCount()).isZero();assertThat(count("booking_transition_audit")).isEqualTo(2);assertCapacity();}
    private void assertArrived(){assertThat(bookingState()).isEqualTo("ARRIVED");assertThat(arrivalTime()).isNotNull();assertThat(arrivalAuditCount()).isEqualTo(1);assertThat(count("booking_transition_audit")).isEqualTo(3);assertThat(runtime.queryForObject("SELECT occurred_at FROM taxido.booking_transition_audit WHERE operation='ARRIVE'",java.sql.Timestamp.class).toInstant()).isEqualTo(arrivalTime());assertCapacity();}
    private String snapshot(){return runtime.queryForObject("SELECT (to_jsonb(b)-'status'-'started_at')::text FROM taxido.booking b WHERE id=?",String.class,UUID.fromString(bookingId));}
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
