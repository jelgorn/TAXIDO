package eu.taxido.backend;

import java.math.BigDecimal;
import java.net.HttpCookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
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
import eu.taxido.backend.realtime.application.RealtimeEvent;
import eu.taxido.backend.realtime.application.RealtimeReplay;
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
@Import({DispatchAcceptanceIntegrationTest.Configuration.class,GoPayTestConfiguration.class})
class DispatchAcceptanceIntegrationTest {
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
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD).defaultSchema("taxido").createSchemas(false).target("12").load().migrate();
        flyway=Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD).defaultSchema("taxido").createSchemas(false).load();
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(57);
        coverage=Files.createTempDirectory(Path.of("target").toAbsolutePath(),"booking-test-").resolve("coverage.json");
        Files.writeString(coverage,"""
                {"approvalReference":"ISOLATED_BOOKING_TEST","cells":[{"regionCode":"TEST","municipalityCode":"TEST_CITY",
                "minLatitude":48,"maxLatitude":49,"minLongitude":17,"maxLongitude":18}]}
                """);
        registry.add("taxido.dispatch.offers.enabled",()->true);registry.add("taxido.dispatch.automatic.enabled",()->true);registry.add("taxido.dispatch.automatic.provider",()->"DISABLED");registry.add("taxido.dispatch.offers.batch-size",()->2);
        registry.add("taxido.bookings.search.enabled",()->true);registry.add("taxido.bookings.search.timeout",()->"PT10M");
        registry.add("spring.datasource.url",POSTGRES::getJdbcUrl);registry.add("spring.datasource.password",()->APP_PASSWORD);
        registry.add("taxido.realtime.cursor-key",()->java.util.Base64.getUrlEncoder().encodeToString(new byte[32]));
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
    @MockitoSpyBean private eu.taxido.backend.drivers.repository.DriverAuditRepository driverAudits;
    @Autowired private org.springframework.context.ApplicationContext app;
    @Autowired private eu.taxido.backend.dispatch.application.DispatchService dispatch;
    @Autowired private eu.taxido.backend.drivers.application.DriverService drivers;
    @Autowired private eu.taxido.backend.identity.repository.IdentityRepository identities;
    @Autowired private RealtimeReplay replay;
    @LocalServerPort private int port;
    private JdbcTemplate migration;
    private Actor admin,customer,other,driver;
    private String tariffId,quote,bookingId;
    private UUID driverId,vehicleId;
    private static final String OFFERS="/api/v1/drivers/me/offers";
    private final Map<String,String> jar=new LinkedHashMap<>();
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
    private eu.taxido.backend.dispatch.repository.AutomaticDispatchRepository offerClock;
    @BeforeEach void fixture() throws Exception {
        org.mockito.Mockito.doAnswer(invocation->clock.instant().truncatedTo(java.time.temporal.ChronoUnit.MICROS)).when(offerClock).now();
        migration=new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD));
        migration.update("UPDATE taxido.realtime_policy SET enabled=false");
        migration.execute("TRUNCATE taxido.realtime_event,taxido.realtime_revision,taxido.realtime_head");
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
        assertThat(post(TARIFFS+"/"+tariffId+"/activate",null,admin,null).statusCode()).isEqualTo(200);quote=createQuote(customer,false);
        bookingId=tree(create(quote,key(),customer)).get("bookingId").asString();driverId=readyDriver(driver,"BA123AB");vehicleId=drivers.dispatchCandidate(driverId).vehicleId();
    }
    @AfterAll static void stop() throws Exception {ROUTING.close();if(coverage!=null) {Files.deleteIfExists(coverage);Files.deleteIfExists(coverage.getParent());}}

    @Test void readinessUsesOneSnapshotAcrossAcceptanceAndRejectsLateOffline() throws Exception {
        String path="/api/v1/drivers/me/readiness";
        assertThat(getPath(path,null).statusCode()).isEqualTo(401);
        assertThat(getPath(path,customer).statusCode()).isEqualTo(403);
        assertThat(getPath(path,admin).statusCode()).isEqualTo(403);
        var second=seed("second-driver@example.test","DRIVER",passwords.encode(PASSWORD));
        assertThat(getPath(path,second).statusCode()).isEqualTo(404);
        assertThat(post("/api/v1/admin/drivers",Map.of("accountId",second.id()),admin,null).statusCode()).isEqualTo(201);
        var offer=offer();
        var entered=new CountDownLatch(1);
        var committed=new CountDownLatch(1);
        var pauseOnce=new AtomicBoolean(true);
        doAnswer(invocation->{
            if(pauseOnce.compareAndSet(true,false)) {
                assertThat(runtime.queryForObject("show transaction_isolation",String.class)).isEqualTo("repeatable read");
                entered.countDown();
                assertThat(committed.await(10,TimeUnit.SECONDS)).isTrue();
            }
            return invocation.callRealMethod();
        }).when(offers).activeReservation(null,driverId);

        try(var pool=Executors.newVirtualThreadPerTaskExecutor()) {
            var pending=pool.submit(()->getPath(path,driver));
            try {
                assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();
                assertThat(accept(offer.offerId(),driver).statusCode()).isEqualTo(200);
                assertThat(request("PATCH","/api/v1/drivers/me/presence",Map.of("online",false),driver.token(),null,null,
                        new LinkedHashMap<>()).statusCode()).isEqualTo(409);
            } finally {committed.countDown();}
            var response=pending.get(10,TimeUnit.SECONDS);
            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
            var earlier=tree(response);
            assertThat(earlier.get("profile").get("online").asBoolean()).isTrue();
            assertThat(earlier.get("activeVehicle").get("vehicleId").asString()).isEqualTo(vehicleId.toString());
            assertThat(earlier.get("activeBooking").isNull()).isTrue();
        }

        var after=tree(getPath(path,driver));
        assertThat(after.get("profile").get("online").asBoolean()).isTrue();
        assertThat(after.get("activeBooking").get("bookingId").asString()).isEqualTo(bookingId);
        assertThat(after.get("activeBooking").get("driverId").asString()).isEqualTo(driverId.toString());
        assertThat(after.get("activeBooking").get("vehicleId").asString()).isEqualTo(vehicleId.toString());
        var own=tree(getPath(path,second));
        assertThat(own.get("profile").get("accountId").asString()).isEqualTo(second.id().toString());
        assertThat(own.get("activeVehicle").isNull()).isTrue();
        assertThat(own.get("activeBooking").isNull()).isTrue();

        migration.update("DELETE FROM taxido.identity_account_role WHERE account_id=? AND role='DRIVER'",driver.id());
        assertThat(getPath(path,driver).statusCode()).isEqualTo(403);
    }

    @ParameterizedTest @ValueSource(longs={-1,0,1})
    void gpsFreshnessIsRevalidatedAfterRealOfferLockWait(long millisFromGpsDeadline) throws Exception {
        org.mockito.Mockito.doCallRealMethod().when(offerClock).now();
        var o=offer();
        var sample=app.getBean(eu.taxido.backend.drivers.repository.DriverLocationRepository.class).current(driverId).orElseThrow();
        var gpsDeadline=app.getBean(eu.taxido.backend.drivers.application.DriverLocationPolicy.class).expiresAt(sample.observedAt(),sample.receivedAt());
        // Advance only the GPS policy clock; offer time and its commit guard use real PostgreSQL time.
        clock.now=gpsDeadline.minusSeconds(1);
        try(var blocker=java.sql.DriverManager.getConnection(POSTGRES.getJdbcUrl(),"taxido_app",APP_PASSWORD);
                var pool=Executors.newVirtualThreadPerTaskExecutor()) {
            blocker.setAutoCommit(false);
            int blockerPid;
            try(var lock=blocker.prepareStatement("SELECT id FROM taxido.dispatch_offer WHERE id=? FOR UPDATE")) {
                lock.setObject(1,o.offerId());try(var row=lock.executeQuery()) {assertThat(row.next()).isTrue();}
            }
            try(var statement=blocker.createStatement();var row=statement.executeQuery("SELECT pg_backend_pid()")) {assertThat(row.next()).isTrue();blockerPid=row.getInt(1);}
            var acceptance=pool.submit(()->accept(o.offerId(),driver));
            try {
                awaitBlockedBy(blockerPid);
                assertThat(clock.now).isBefore(gpsDeadline);
                assertThat(migration.queryForObject("SELECT clock_timestamp()<expires_at FROM taxido.dispatch_offer WHERE id=?",Boolean.class,o.offerId())).isTrue();
                clock.now=gpsDeadline.plusMillis(millisFromGpsDeadline);
            } finally {blocker.rollback();}
            var response=acceptance.get(10,TimeUnit.SECONDS);
            assertThat(migration.queryForObject("SELECT clock_timestamp()<expires_at FROM taxido.dispatch_offer WHERE id=?",Boolean.class,o.offerId())).isTrue();
            if(millisFromGpsDeadline<0) {
                assertThat(response.statusCode()).isEqualTo(200);assertAssigned(o.offerId());assertOffers(1,2);
                clock.now=gpsDeadline.plusSeconds(1);
                assertThat(accept(o.offerId(),driver).body()).isEqualTo(response.body());assertAssigned(o.offerId());assertOffers(1,2);
            } else {
                assertThat(response.statusCode()).isEqualTo(409);assertThat(tree(response).get("code").asString()).isEqualTo("CANDIDATE_NOT_ELIGIBLE");
                assertUnassigned();assertOffers(1,1);assertThat(offerState()).isEqualTo("OFFERED");
                assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.dispatch_offer_audit WHERE new_state='ACCEPTED'",Integer.class)).isZero();
                assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.booking_transition_audit WHERE operation='ASSIGN'",Integer.class)).isZero();
            }
        }
    }

    @Test void staleGpsRejectsAcceptButAllowsExactlyOneDeclineBeforeDeadline() throws Exception {
        org.mockito.Mockito.doCallRealMethod().when(offerClock).now();
        var offer=offer();
        var sample=app.getBean(eu.taxido.backend.drivers.repository.DriverLocationRepository.class).current(driverId).orElseThrow();
        var gpsDeadline=app.getBean(eu.taxido.backend.drivers.application.DriverLocationPolicy.class)
                .expiresAt(sample.observedAt(),sample.receivedAt());
        clock.now=gpsDeadline.plusMillis(1);
        assertThat(databaseNow()).isBefore(offer.expiresAt());
        var unavailable=tree(getOffer(offer.offerId(),driver));
        assertThat(unavailable.get("actionable").asBoolean()).isFalse();
        assertThat(unavailable.get("effectiveStatus").asString()).isEqualTo("OFFERED");
        assertThat(unavailable.get("unavailabilityReason").asString()).isEqualTo("GPS_UNAVAILABLE");
        assertThat(dispatch.reconcileBatch()).isZero();
        var rejected=accept(offer.offerId(),driver);
        assertThat(rejected.statusCode()).isEqualTo(409);
        assertThat(tree(rejected).get("code").asString()).isEqualTo("CANDIDATE_NOT_ELIGIBLE");
        assertOffers(1,1);
        var declined=decline(offer.offerId(),driver);
        assertThat(declined.statusCode()).isEqualTo(200);
        var receipt=tree(declined);
        assertThat(receipt.get("offerId").asString()).isEqualTo(offer.offerId().toString());
        assertThat(receipt.get("status").asString()).isEqualTo("DECLINED");
        assertThat(receipt.get("reasonCode").asString()).isEqualTo("DRIVER_DECLINED");
        assertThat(tree(decline(offer.offerId(),driver)).get("respondedAt")).isEqualTo(receipt.get("respondedAt"));
        assertUnassigned();
        assertOffers(1,2);
    }

    @Test void newGpsFixRestoresAcceptanceWithoutExtendingTheOffer() throws Exception {
        clock.now=databaseNow();
        org.mockito.Mockito.doCallRealMethod().when(offerClock).now();
        var offer=offer();
        var freshness=app.getBean(eu.taxido.backend.drivers.application.DriverLocationPolicy.class).freshness();
        var stale=Timestamp.from(clock.now.minus(freshness).minusSeconds(1));
        migration.update("DELETE FROM taxido.driver_current_location WHERE driver_id=?",driverId);
        migration.update("""
                INSERT INTO taxido.driver_current_location(driver_id,latitude,longitude,accuracy_meters,observed_at,received_at)
                VALUES (?,48.1,17.1,10,?,?)
                """,driverId,stale,stale);
        assertThat(accept(offer.offerId(),driver).statusCode()).isEqualTo(409);
        assertThat(dispatch.reconcileBatch()).isZero();
        assertOffers(1,1);
        assertUnassigned();

        clock.now=databaseNow();
        var location=request("PUT","/api/v1/drivers/me/location",
                Map.of("latitude",48.1,"longitude",17.1,"accuracyMeters",10,"observedAt",clock.now.toString()),
                driver.token(),null,null,new LinkedHashMap<>());
        assertThat(location.statusCode()).isEqualTo(200);
        assertThat(Instant.parse(tree(getOffer(offer.offerId(),driver)).get("expiresAt").asString())).isEqualTo(offer.expiresAt());
        assertThat(accept(offer.offerId(),driver).statusCode()).isEqualTo(200);
        assertAssigned(offer.offerId());
        assertOffers(1,2);
    }

    @Test void publicCandidateDisappearsAfterCapacityReservation() throws Exception {
        migration.update("INSERT INTO taxido.driver_current_location(driver_id,latitude,longitude,accuracy_meters,observed_at,received_at) VALUES (?,48.1,17.1,10,?,?)",driverId,
                java.sql.Timestamp.from(clock.now),java.sql.Timestamp.from(clock.now));
        var discovery=new eu.taxido.backend.dispatch.repository.DispatchDiscoveryRepository(runtime);
        var policy=new eu.taxido.backend.drivers.application.DriverLocationPolicy(Duration.ofSeconds(30),Duration.ofSeconds(2),100,Duration.ofSeconds(2),Duration.ofMinutes(5));
        assertThat(discovery.publicCandidate(48.1,17.1,"ECONOMY",clock.now,policy,20000,false)).isTrue();
        assertThat(accept(offer().offerId(),driver).statusCode()).isEqualTo(200);
        assertThat(discovery.publicCandidate(48.1,17.1,"ECONOMY",clock.now,policy,20000,false)).isFalse();
    }

    @Test void isolatedPresenceHttpLifecycleUsesOwnLoginAndTrustedDispatchBoundary() throws Exception {
        var candidate=seed("presence@example.test","CUSTOMER",passwords.encode(PASSWORD));
        var created=post("/api/v1/admin/drivers",Map.of("accountId",candidate.id()),admin,null);
        assertThat(created.statusCode()).isEqualTo(201); String id=tree(created).get("driverId").asString();
        assertThat(post("/api/v1/admin/drivers/"+id+"/approve",null,admin,null).statusCode()).isEqualTo(200);
        assertThat(post("/api/v1/admin/drivers/"+driverId+"/vehicle-assignments/current/end",null,admin,null).statusCode()).isEqualTo(204);
        assertThat(post("/api/v1/admin/drivers/"+id+"/vehicle-assignments",Map.of("vehicleId",vehicleId),admin,null).statusCode()).isEqualTo(201);
        csrf(); assertThat(request("POST","/api/v1/web/auth/login",Map.of("email",candidate.email(),"password",PASSWORD),null,null,jar.get(cookies.csrfCookieName()),jar).statusCode()).isEqualTo(204); csrf();
        assertThat(tree(request("GET","/api/v1/drivers/me",null,null,null,null,jar)).get("online").asBoolean()).isFalse();
        var online=request("PATCH","/api/v1/drivers/me/presence",Map.of("online",true),null,null,jar.get(cookies.csrfCookieName()),jar);
        assertThat(online.statusCode()).isEqualTo(200); assertThat(online.headers().firstValue("cache-control")).contains("no-store");
        assertThat(tree(request("GET","/api/v1/drivers/me",null,null,null,null,jar)).get("online").asBoolean()).isTrue();
        assertThat(runtime.queryForObject("SELECT actor_account_id FROM taxido.driver_administration_audit WHERE driver_id=? AND operation='ONLINE_CHANGED'",UUID.class,UUID.fromString(id))).isEqualTo(candidate.id());
        // Offer creation has no public HTTP API; use only the established trusted application boundary.
        var offered=eu.taxido.backend.dispatch.application.AutomaticOfferFixture.offer(app,UUID.fromString(bookingId),UUID.fromString(id));
        assertThat(request("PATCH","/api/v1/drivers/me/presence",Map.of("online",false),null,null,jar.get(cookies.csrfCookieName()),jar).statusCode()).isEqualTo(200);
        assertThat(tree(request("GET","/api/v1/drivers/me",null,null,null,null,jar)).get("online").asBoolean()).isFalse();
        assertThat(runtime.queryForList("SELECT actor_account_id FROM taxido.driver_administration_audit WHERE driver_id=? AND operation='ONLINE_CHANGED'",UUID.class,UUID.fromString(id)))
                .containsExactly(candidate.id(),candidate.id());
        assertThat(accept(offered.offerId(),candidate).statusCode()).isEqualTo(409);
        assertThat(eu.taxido.backend.dispatch.application.AutomaticOfferFixture.offer(app,UUID.fromString(bookingId),UUID.fromString(id)).offerId()).isEqualTo(offered.offerId());
        assertOffers(1,1);
        assertUnassigned();
    }
    @ParameterizedTest @ValueSource(strings={"offline","accept"})
    void presenceVersusAcceptancePreservesEligibilityAndCapacityInBothCommitOrders(String first) throws Exception {
        var o=offer(); var entered=new CountDownLatch(1); var release=new CountDownLatch(1); var pid=new java.util.concurrent.atomic.AtomicInteger();
        Runnable hold=()->{
            pid.set(runtime.queryForObject("SELECT pg_backend_pid()",Integer.class)); entered.countDown();
            try {assertThat(release.await(10,TimeUnit.SECONDS)).isTrue();}catch(InterruptedException failure){Thread.currentThread().interrupt();throw new IllegalStateException(failure);}
        };
        if(first.equals("offline")) {
            doAnswer(i->{i.callRealMethod();hold.run();return null;}).when(driverAudits).append(any(),any(),any(),any(),any(),org.mockito.ArgumentMatchers.anyBoolean(),any(),any(),any(),any(),any());
        } else {
            doAnswer(i->{i.callRealMethod();hold.run();return null;}).when(offers).reserve(any(),any(),any());
        }
        Callable<HttpResponse<String>> offline=()->presence(false),acceptance=()->accept(o.offerId(),driver);
        try(var pool=Executors.newFixedThreadPool(2)) {
            var one=pool.submit(first.equals("offline")?offline:acceptance); assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();
            var two=pool.submit(first.equals("offline")?acceptance:offline);
            try {awaitBlockedBy(pid.get());}finally {release.countDown();}
            assertThat(one.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(200);
            assertThat(two.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(409);
        }finally {release.countDown();}
        assertThat(tree(getPath("/api/v1/drivers/me",driver)).get("online").asBoolean()).isEqualTo(first.equals("accept"));
        if(first.equals("offline")) assertUnassigned(); else {assertAssigned(o.offerId());assertThat(accept(o.offerId(),driver).statusCode()).isEqualTo(200);}
        assertThat(count("dispatch_capacity_release_audit")).isZero();
    }
    @Test void offlineAfterConfirmedAcceptanceIsRejectedAndCannotFreeBusyDriver() throws Exception {
        var o=offer(); assertThat(accept(o.offerId(),driver).statusCode()).isEqualTo(200);
        var reservation=runtime.queryForObject("SELECT to_jsonb(r)::text FROM taxido.dispatch_capacity_reservation r",String.class);
        var offline=presence(false);
        assertThat(offline.statusCode()).isEqualTo(409);
        assertThat(tree(offline).get("code").asString()).isEqualTo("DRIVER_ACTIVE_RESERVATION");
        assertAssigned(o.offerId());
        assertThat(runtime.queryForObject("SELECT to_jsonb(r)::text FROM taxido.dispatch_capacity_reservation r",String.class)).isEqualTo(reservation);
        assertThat(presence(true).statusCode()).isEqualTo(200);
        assertThatThrownBy(()->eu.taxido.backend.dispatch.application.AutomaticOfferFixture.offer(app,UUID.fromString(anotherBooking()),driverId)).isInstanceOf(eu.taxido.backend.dispatch.application.DispatchException.class).hasMessageContaining("reserved");
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.dispatch_capacity_reservation WHERE status='ACTIVE'",Integer.class)).isEqualTo(1);
        assertThat(count("dispatch_capacity_release_audit")).isZero();
    }
    private HttpResponse<String> presence(boolean online) throws Exception {
        return request("PATCH","/api/v1/drivers/me/presence",Map.of("online",online),driver.token(),null,null,new LinkedHashMap<>());
    }
    @ParameterizedTest @ValueSource(strings={"offline","offer"})
    void presenceAndOfferCreationSerializeWithoutDeadlock(String first) throws Exception {
        var entered=new CountDownLatch(1); var release=new CountDownLatch(1); var pid=new java.util.concurrent.atomic.AtomicInteger();
        Runnable hold=()->{
            pid.set(runtime.queryForObject("SELECT pg_backend_pid()",Integer.class)); entered.countDown();
            try {assertThat(release.await(10,TimeUnit.SECONDS)).isTrue();}catch(InterruptedException failure){Thread.currentThread().interrupt();throw new IllegalStateException(failure);}
        };
        if(first.equals("offline")) {
            doAnswer(i->{i.callRealMethod();hold.run();return null;}).when(driverAudits).append(any(),any(),any(),any(),any(),org.mockito.ArgumentMatchers.anyBoolean(),any(),any(),any(),any(),any());
        } else {
            doAnswer(i->{i.callRealMethod();hold.run();return null;}).when(offers).insert(any());
        }
        Callable<Integer> offline=()->presence(false).statusCode(),createOffer=()->{
            try {offer();return 200;}catch(eu.taxido.backend.drivers.application.DriverException failure){return failure.status().value();}
        };
        try(var pool=Executors.newFixedThreadPool(2)) {
            var one=pool.submit(first.equals("offline")?offline:createOffer); assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();
            var two=pool.submit(first.equals("offline")?createOffer:offline);
            try {awaitBlockedBy(pid.get());}finally {release.countDown();}
            assertThat(one.get(10,TimeUnit.SECONDS)).isEqualTo(200);
            assertThat(two.get(10,TimeUnit.SECONDS)).isEqualTo(first.equals("offline")?409:200);
        }finally {release.countDown();}
        assertThat(count("dispatch_offer")).isEqualTo(first.equals("offline")?0:1); assertUnassigned();
    }

    @ParameterizedTest
    @ValueSource(strings={"accept","decline"})
    void commitPhaseDeadlineRollsBackHttpResponseWithCollectionOff(String action) throws Exception {
        clock.now=databaseNow();
        org.mockito.Mockito.doCallRealMethod().when(offerClock).now();
        var offer=offer();
        var before=outboxState();
        int receipts=count("booking_creation_idempotency");
        var entered=new AtomicBoolean();
        doAnswer(invocation->{
            invocation.callRealMethod();
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override public void beforeCommit(boolean readOnly) {
                            assertThat(databaseNow()).isBefore(offer.expiresAt());
                            waitUntilDatabaseTime(offer.expiresAt());
                            entered.set(true);
                        }
                    });
            return null;
        }).when(offers).audit(any(),org.mockito.ArgumentMatchers.eq(action.equals("accept")?"ACCEPTED":"DECLINED"),any(),any());

        assertResponseRolledBack(offerResponse(action,offer.offerId()),"OFFER_NOT_ACTIONABLE",receipts,before);
        assertThat(entered).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings={"accept","decline"})
    void allocatorWaitPastOfferDeadlineRollsBackHttpResponse(String action) throws Exception {
        migration.update("UPDATE taxido.realtime_policy SET enabled=true");
        clock.now=databaseNow();
        org.mockito.Mockito.doCallRealMethod().when(offerClock).now();
        var offer=offer();
        var before=outboxState();
        int receipts=count("booking_creation_idempotency");
        waitUntilDatabaseTime(offer.expiresAt().minusSeconds(3));
        var response=offerResponseWhileAllocatorLocked(action,offer.offerId(),()->{
            assertThat(databaseNow()).isBefore(offer.expiresAt());
            waitUntilDatabaseTime(offer.expiresAt());
        });
        assertResponseRolledBack(response,"OFFER_NOT_ACTIONABLE",receipts,before);
    }

    @ParameterizedTest
    @ValueSource(booleans={false,true})
    void acceptanceRechecksDatabaseGpsFreshnessAfterAllocatorWait(boolean expires) throws Exception {
        migration.update("UPDATE taxido.realtime_policy SET enabled=true");
        clock.now=databaseNow();
        org.mockito.Mockito.doCallRealMethod().when(offerClock).now();
        var offer=offer();
        var freshness=app.getBean(eu.taxido.backend.drivers.application.DriverLocationPolicy.class).freshness();
        Instant gpsDeadline=databaseNow().plusSeconds(expires?3:12);
        var sampleTime=Timestamp.from(gpsDeadline.minus(freshness));
        migration.update("DELETE FROM taxido.driver_current_location WHERE driver_id=?",driverId);
        migration.update("""
                INSERT INTO taxido.driver_current_location(driver_id,latitude,longitude,accuracy_meters,observed_at,received_at)
                VALUES (?,48.1,17.1,10,?,?)
                """,driverId,sampleTime,sampleTime);
        assertThat(tree(getOffer(offer.offerId(),driver)).get("actionable").asBoolean()).isTrue();
        var before=outboxState();
        int receipts=count("booking_creation_idempotency");
        var response=offerResponseWhileAllocatorLocked("accept",offer.offerId(),()->{
            assertThat(databaseNow()).isBefore(gpsDeadline);
            if(expires) waitUntilDatabaseTime(gpsDeadline);
            assertThat(databaseNow()).isBefore(offer.expiresAt());
        });
        if(expires) {
            assertResponseRolledBack(response,"CANDIDATE_NOT_ELIGIBLE",receipts,before);
            assertThat(runtime.queryForObject("SELECT observed_at FROM taxido.driver_current_location WHERE driver_id=?",
                    Timestamp.class,driverId)).isEqualTo(sampleTime);
        } else {
            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(databaseNow()).isBefore(gpsDeadline);
            assertAssigned(offer.offerId());assertOffers(1,2);
            assertThat(count("realtime_event")).isEqualTo(4);
        }
    }

    private HttpResponse<String> offerResponseWhileAllocatorLocked(String action,UUID offer,Runnable beforeRelease) throws Exception {
        try(var lock=migration.getDataSource().getConnection();var pool=Executors.newVirtualThreadPerTaskExecutor()) {
            lock.setAutoCommit(false);
            int pid;
            try(var statement=lock.createStatement();
                var row=statement.executeQuery("SELECT pg_backend_pid() FROM taxido.realtime_policy WHERE singleton FOR NO KEY UPDATE")) {
                assertThat(row.next()).isTrue();
                pid=row.getInt(1);
            }
            var pending=pool.submit(()->offerResponse(action,offer));
            try {
                awaitBlockedBy(pid);
                assertThat(pending.isDone()).isFalse();
                beforeRelease.run();
                lock.commit();
            } finally {
                lock.rollback();
            }
            return pending.get(10,TimeUnit.SECONDS);
        }
    }

    private void assertResponseRolledBack(HttpResponse<String> response,String code,int receipts,List<List<Map<String,Object>>> before) {
        assertThat(response.statusCode()).isEqualTo(409);
        assertThat(tree(response).get("code").asString()).isEqualTo(code);
        assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
        assertUnassigned();
        assertThat(offerState()).isEqualTo("OFFERED");
        assertThat(count("booking_creation_idempotency")).isEqualTo(receipts);
        assertOffers(1,1);
        assertThat(outboxState()).isEqualTo(before);
    }

    @ParameterizedTest
    @ValueSource(strings={"accept:on","decline:on","accept:off","decline:off"})
    void timelyHttpOfferResponseAndItsReplayRespectCollectionPolicy(String scenario) throws Exception {
        boolean enabled=scenario.endsWith(":on");
        String action=scenario.split(":")[0];
        migration.update("UPDATE taxido.realtime_policy SET enabled=?",enabled);
        var offer=offer();
        var first=offerResponse(action,offer.offerId());
        assertThat(first.statusCode()).isEqualTo(200);
        assertThat(offerState()).isEqualTo(action.equals("accept")?"ACCEPTED":"DECLINED");
        if(action.equals("accept")) assertAssigned(offer.offerId());
        else assertUnassigned();
        assertOffers(1,2);
        var committed=outboxState();
        assertThat(count("realtime_event")).isEqualTo(enabled?(action.equals("accept")?4:2):0);
        clock.now=offer.expiresAt().plusSeconds(1);
        var retry=offerResponse(action,offer.offerId());
        assertThat(retry.statusCode()).isEqualTo(200);
        if(action.equals("accept")) assertThat(tree(retry)).isEqualTo(tree(first));
        else assertThat(tree(retry).get("effectiveStatus").asString()).isEqualTo("DECLINED");
        assertOffers(1,2);
        assertThat(outboxState()).isEqualTo(committed);
    }

    private HttpResponse<String> offerResponse(String action,UUID id) throws Exception {
        return post(OFFERS+"/"+id+"/"+action,Map.of(),driver,null);
    }

    private Instant databaseNow() {
        return migration.queryForObject("SELECT clock_timestamp()",Timestamp.class).toInstant();
    }

    private void waitUntilDatabaseTime(Instant instant) {
        migration.query("SELECT pg_sleep(greatest(0,extract(epoch FROM (?::timestamptz-clock_timestamp()))))",
                (rs,n)->true,Timestamp.from(instant));
    }

    private List<List<Map<String,Object>>> outboxState() {
        return List.of(
                migration.queryForList("SELECT * FROM taxido.realtime_event ORDER BY account_id,recipient_role,position"),
                migration.queryForList("SELECT * FROM taxido.realtime_head ORDER BY account_id,recipient_role"),
                migration.queryForList("SELECT * FROM taxido.realtime_revision ORDER BY account_id,recipient_role,event_type,aggregate_id"));
    }

    @Test void cancellationInvalidatesOwnOfferBeforeReconciliationAndIsAtomicAndIdempotent() throws Exception {
        var foreign=seed("foreign-driver@example.test","DRIVER",passwords.encode(PASSWORD));
        readyDriver(foreign,"BA456CD");
        migration.update("UPDATE taxido.realtime_policy SET enabled=true");
        var offer=offer();
        var snapshot=withActor(driver,()->replay.snapshot(RealtimeReplay.Role.DRIVER,()->dispatch.own(offer.offerId())));
        assertThat(snapshot.value().actionable()).isTrue();
        String foreignWatermark=withActor(foreign,()->replay.snapshot(RealtimeReplay.Role.DRIVER,List::of)).watermark();
        UUID booking=UUID.fromString(bookingId);
        withActor(customer,()->{
            new org.springframework.transaction.support.TransactionTemplate(transactions).executeWithoutResult(status->{
                assertThat(bookings.cancel(booking).status()).isEqualTo("CANCELLED");
                status.setRollbackOnly();
            });
            return null;
        });
        assertThat(bookingState()).isEqualTo("SEARCHING");
        assertThat(driverEvents(driver,snapshot.watermark())).isEmpty();
        assertThat(tree(getOffer(offer.offerId(),driver)).get("actionable").asBoolean()).isTrue();

        assertThat(post(API+"/"+bookingId+"/cancel",Map.of(),customer,null).statusCode()).isEqualTo(200);
        var view=tree(getOffer(offer.offerId(),driver));
        assertThat(view.get("effectiveStatus").asString()).isEqualTo("REVOKED");
        assertThat(view.get("actionable").asBoolean()).isFalse();
        assertThat(offerState()).isEqualTo("OFFERED");
        var events=driverEvents(driver,snapshot.watermark());
        assertThat(events).singleElement().satisfies(event->{
            assertThat(event.eventType()).isEqualTo(RealtimeEvent.EventType.OFFER_CHANGED);
            assertThat(event.aggregateId()).isEqualTo(offer.offerId());
            assertThat(event.aggregateRevision()).isEqualTo(2);
        });
        var invalidated=events.getFirst();
        assertThat(driverEvents(foreign,foreignWatermark)).isEmpty();
        assertThat(getOffer(offer.offerId(),foreign).statusCode()).isEqualTo(404);
        assertThat(post(API+"/"+bookingId+"/cancel",Map.of(),customer,null).statusCode()).isEqualTo(200);
        assertThat(driverEvents(driver,invalidated.cursor())).isEmpty();
        assertThat(dispatch.reconcileBatch()).isEqualTo(1);
        assertThat(offerState()).isEqualTo("REVOKED");
        assertThat(driverEvents(driver,invalidated.cursor())).singleElement().satisfies(event->{
            assertThat(event.aggregateId()).isEqualTo(offer.offerId());
            assertThat(event.aggregateRevision()).isEqualTo(3);
        });
        assertThat(count("dispatch_offer_audit")).isEqualTo(2);
    }

    @ParameterizedTest
    @ValueSource(strings={"offline","assignment","vehicleActive","providerReview","fleetAffiliation","fleetActivity"})
    void eligibilityUpdatesInvalidateOrRefreshCurrentOfferWithoutAWorker(String change) throws Exception {
        String fleet=change.startsWith("fleet")?attachFleet():null;
        migration.update("UPDATE taxido.realtime_policy SET enabled=true");
        var offer=offer();
        String watermark=withActor(driver,()->replay.snapshot(RealtimeReplay.Role.DRIVER,()->dispatch.own(offer.offerId()))).watermark();
        switch(change) {
            case "offline" -> assertThat(request("PATCH","/api/v1/drivers/me/presence",Map.of("online",false),driver.token(),null,null,
                    new LinkedHashMap<>()).statusCode()).isEqualTo(200);
            case "assignment" -> invalidate(change);
            case "vehicleActive" -> assertThat(post("/api/v1/admin/vehicles/"+vehicleId+"/activity",Map.of("active",false),admin,null).statusCode()).isEqualTo(200);
            case "providerReview" -> {
                UUID intent=runtime.queryForObject("SELECT intent_id FROM taxido.payment_record WHERE booking_id=?",UUID.class,UUID.fromString(bookingId));
                app.getBean(eu.taxido.backend.payments.repository.GoPayOperationRepository.class).disposition(intent,"REVIEW");
            }
            case "fleetActivity" -> assertThat(post("/api/v1/admin/fleets/"+fleet+"/activity",Map.of("active",false,"reason","Isolated test"),admin,null).statusCode()).isEqualTo(200);
            case "fleetAffiliation" -> withAdmin(()->{
                new org.springframework.transaction.support.TransactionTemplate(transactions).executeWithoutResult(status->{
                    drivers.endAssignment(driverId);
                    UUID affiliation=runtime.queryForObject("SELECT id FROM taxido.fleet_driver_affiliation WHERE driver_id=? AND ended_at IS NULL",UUID.class,driverId);
                    fleets.endAffiliation(UUID.fromString(fleet),eu.taxido.backend.fleet.domain.FleetAffiliation.Resource.DRIVER,affiliation,"Isolated test");
                });
                return null;
            });
            default -> throw new AssertionError(change);
        }
        assertThat(tree(getOffer(offer.offerId(),driver)).get("actionable").asBoolean()).isFalse();
        assertThat(offerState()).isEqualTo("OFFERED");
        var events=driverEvents(driver,watermark).stream().filter(e->e.eventType()==RealtimeEvent.EventType.OFFER_CHANGED).toList();
        assertThat(events).allSatisfy(event->assertThat(event.aggregateId()).isEqualTo(offer.offerId()));
        var revisions=events.stream().map(RealtimeEvent::aggregateRevision).toList();
        switch(change) {
            case "fleetActivity" -> assertThat(revisions).isEmpty();
            case "fleetAffiliation" -> assertThat(revisions).containsExactly(2L,3L);
            default -> assertThat(revisions).containsExactly(2L);
        }
    }

    private List<RealtimeEvent> driverEvents(Actor actor,String watermark) throws Exception {
        var page=withActor(actor,()->replay.replay(RealtimeReplay.Role.DRIVER,watermark,20));
        assertThat(page.status()).isEqualTo(RealtimeReplay.ReplayStatus.OK);
        return page.events();
    }

    @Test void fleetActivityRecoveryUsesPhysicalOfferStatusWhileReplayIsHealthy() throws Exception {
        String path="/api/v1/admin/fleets/"+attachFleet()+"/activity";
        var foreign=seed("fleet-foreign-driver@example.test","DRIVER",passwords.encode(PASSWORD));
        readyDriver(foreign,"BA456CD");
        migration.update("UPDATE taxido.realtime_policy SET enabled=true");
        clock.now=databaseNow();
        var offer=offer();
        var baseline=withActor(driver,()->replay.snapshot(RealtimeReplay.Role.DRIVER,()->dispatch.own(offer.offerId())));
        assertThat(baseline.value().actionable()).isTrue();
        assertThat(getOffer(offer.offerId(),foreign).statusCode()).isEqualTo(404);
        var recovery=new OfferRecoveryContractTest.Recovery();
        recovery.observe(baseline.value().status(),baseline.value().actionable(),
                Duration.between(baseline.value().serverNow(),baseline.value().expiresAt()).toMillis(),0,0);
        var stream=outboxState();
        assertThat(recovery.canRespond(0)).isTrue();

        assertThat(post(path,Map.of("active",false,"reason","Isolated test"),admin,null).statusCode()).isEqualTo(200);
        assertThat(driverEvents(driver,baseline.watermark())).isEmpty();
        clock.now=offer.createdAt().plusSeconds(5);
        var first=recovery.begin(5_000);
        var inactive=readOwnOffer(offer.offerId());
        assertThat(inactive.status()).isEqualTo("OFFERED");
        assertThat(inactive.effectiveStatus()).isEqualTo("REVOKED");
        assertThat(inactive.actionable()).isFalse();
        assertThat(recovery.complete(first,inactive.status(),inactive.actionable(),
                Duration.between(inactive.serverNow(),inactive.expiresAt()).toMillis(),5_000)).isTrue();
        assertThat(recovery.canRespond(5_000)).isFalse();

        assertThat(post(path,Map.of("active",true),admin,null).statusCode()).isEqualTo(200);
        assertThat(driverEvents(driver,baseline.watermark())).isEmpty();
        assertThat(outboxState()).isEqualTo(stream);
        assertThat(recovery.begin(9_999)).isNull();
        clock.now=offer.createdAt().plusSeconds(10);
        var second=recovery.begin(10_000);
        var active=readOwnOffer(offer.offerId());
        assertThat(active.status()).isEqualTo("OFFERED");
        assertThat(active.effectiveStatus()).isEqualTo("OFFERED");
        assertThat(active.actionable()).isTrue();
        assertThat(recovery.complete(second,active.status(),active.actionable(),
                Duration.between(active.serverNow(),active.expiresAt()).toMillis(),10_000)).isTrue();
        assertThat(recovery.canRespond(10_000)).isTrue();
        assertOffers(1,1);

        assertThat(decline(offer.offerId(),driver).statusCode()).isEqualTo(200);
        var committed=outboxState();
        var terminal=readOwnOffer(offer.offerId());
        assertThat(terminal.status()).isEqualTo("DECLINED");
        recovery.observe(terminal.status(),terminal.actionable(),5_000,10_000,10_000);
        assertThat(recovery.canRespond(10_000)).isFalse();
        assertThat(recovery.begin(10_000)).isNull();
        assertThat(recovery.begin(15_000)).isNull();
        assertThat(driverEvents(driver,baseline.watermark())).singleElement().satisfies(event->{
            assertThat(event.aggregateId()).isEqualTo(offer.offerId());
            assertThat(event.aggregateRevision()).isEqualTo(2L);
        });
        assertThat(decline(offer.offerId(),driver).statusCode()).isEqualTo(200);
        assertThat(getOffer(offer.offerId(),foreign).statusCode()).isEqualTo(404);
        assertThat(outboxState()).isEqualTo(committed);
    }

    private eu.taxido.backend.dispatch.application.OfferView readOwnOffer(UUID offer) throws Exception {
        var response=getOffer(offer,driver);
        assertThat(response.statusCode()).isEqualTo(200);
        return mapper.readValue(response.body(),eu.taxido.backend.dispatch.application.OfferView.class);
    }

    @Test void acceptsOwnOfferAtomicallyWithServerIdentifiersAndBothAudits() throws Exception {
        var o=offer();String snapshot=runtime.queryForObject("SELECT (to_jsonb(b)-'status')::text FROM taxido.booking b",String.class);
        var response=accept(o.offerId(),driver);assertThat(response.statusCode()).isEqualTo(200);
        var result=tree(response);assertThat(result.get("bookingId").asString()).isEqualTo(bookingId);assertThat(result.get("acceptedOfferId").asString()).isEqualTo(o.offerId().toString());
        assertThat(result.get("driverId").asString()).isEqualTo(driverId.toString());assertThat(result.get("vehicleId").asString()).isEqualTo(vehicleId.toString());assertThat(Instant.parse(result.get("confirmedAt").asString())).isEqualTo(clock.now);
        assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");assertAssigned(o.offerId());
        assertThat(runtime.queryForObject("SELECT (to_jsonb(b)-'status')::text FROM taxido.booking b",String.class)).isEqualTo(snapshot);
        assertThat(runtime.queryForMap("SELECT actor_type,actor_account_id,actor_driver_id,reason_code FROM taxido.booking_transition_audit WHERE operation='ASSIGN'"))
                .containsEntry("actor_type","DRIVER").containsEntry("actor_account_id",driver.id()).containsEntry("actor_driver_id",driverId).containsEntry("reason_code","DRIVER_ACCEPTED");
    }
    @Test void responseLossRetryReturnsOriginalResultAfterTtlAndOperationalChanges() throws Exception {
        var o=offer();String lostResponse=accept(o.offerId(),driver).body();assertAssigned(o.offerId());clock.now=clock.now.plusSeconds(121);invalidate("offline");invalidate("assignment");
        var retried=accept(o.offerId(),driver);assertThat(retried.statusCode()).isEqualTo(200);assertThat(retried.body()).isEqualTo(lostResponse);assertAssigned(o.offerId());
    }
    @Test void closingSocketWithoutReadingCommittedHttpResponseDoesNotDuplicateAcceptance() throws Exception {
        var o=offer();byte[] body="{}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        try(var socket=new java.net.Socket("127.0.0.1",port)) {
            String headers="POST "+OFFERS+"/"+o.offerId()+"/accept HTTP/1.1\r\nHost: 127.0.0.1:"+port+"\r\nAuthorization: Bearer "+driver.token()+"\r\nContent-Type: application/json\r\nContent-Length: "+body.length+"\r\nConnection: close\r\n\r\n";
            socket.getOutputStream().write(headers.getBytes(java.nio.charset.StandardCharsets.US_ASCII));socket.getOutputStream().write(body);socket.getOutputStream().flush();
            long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);while(count("dispatch_capacity_reservation")==0 && System.nanoTime()<until)java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));assertAssigned(o.offerId());
        }
        assertThat(accept(o.offerId(),driver).statusCode()).isEqualTo(200);assertAssigned(o.offerId());
    }
    @ParameterizedTest @ValueSource(strings={"account","role","session"})
    void successfulAcceptanceReplayStillRequiresLiveAuthorizedDriver(String cause) throws Exception {
        var o=offer();assertThat(accept(o.offerId(),driver).statusCode()).isEqualTo(200);
        if(cause.equals("session"))migration.update("UPDATE taxido.identity_session SET revoked_at=now() WHERE account_id=?",driver.id());else invalidate(cause);
        assertThat(accept(o.offerId(),driver).statusCode()).isIn(401,403);assertAssigned(o.offerId());
    }
    @Test void concurrentRetryHasOneReservationAndOneTransition() throws Exception {
        var o=offer();var results=race(()->accept(o.offerId(),driver),()->accept(o.offerId(),driver));assertThat(results).allSatisfy(r->assertThat(r.statusCode()).isEqualTo(200));assertThat(results.get(0).body()).isEqualTo(results.get(1).body());assertAssigned(o.offerId());
    }
    @Test void foreignOfferCannotBeAcceptedOrReplayed() throws Exception {
        var o=offer();Actor second=seed("second@example.test","DRIVER",passwords.encode(PASSWORD));readyDriver(second,"BA456CD");
        assertThat(accept(o.offerId(),second).statusCode()).isEqualTo(404);assertThat(accept(UUID.randomUUID(),second).body()).isEqualTo(accept(o.offerId(),second).body());
        assertThat(accept(o.offerId(),driver).statusCode()).isEqualTo(200);assertThat(accept(o.offerId(),second).statusCode()).isEqualTo(404);assertAssigned(o.offerId());
    }
    @Test void anonymousCustomerAndAdminCannotAccept() throws Exception {
        var o=offer();assertThat(request("POST",OFFERS+"/"+o.offerId()+"/accept",Map.of(),null,null,null,new LinkedHashMap<>()).statusCode()).isEqualTo(403);
        for(Actor actor:List.of(customer,admin))assertThat(accept(o.offerId(),actor).statusCode()).isEqualTo(403);assertUnassigned();
    }
    @ParameterizedTest @ValueSource(strings={"driverId","vehicleId","bookingId","status","price","actor"})
    void acceptanceRejectsClientAuthority(String field) throws Exception {var o=offer();assertThat(post(OFFERS+"/"+o.offerId()+"/accept",Map.of(field,"untrusted"),driver,null).statusCode()).isEqualTo(400);assertUnassigned();}
    @Test void cookieAcceptanceRequiresCsrfAndRejectsMixedTransport() throws Exception {
        var o=offer();csrf();assertThat(request("POST","/api/v1/web/auth/login",Map.of("email",driver.email(),"password",PASSWORD),null,null,jar.get(cookies.csrfCookieName()),jar).statusCode()).isEqualTo(204);csrf();
        assertThat(request("POST",OFFERS+"/"+o.offerId()+"/accept",Map.of(),null,null,null,jar).statusCode()).isEqualTo(403);
        assertThat(request("POST",OFFERS+"/"+o.offerId()+"/accept",Map.of(),driver.token(),null,jar.get(cookies.csrfCookieName()),jar).statusCode()).isEqualTo(400);
        assertThat(request("POST",OFFERS+"/"+o.offerId()+"/accept",Map.of(),null,null,jar.get(cookies.csrfCookieName()),jar).statusCode()).isEqualTo(200);assertAssigned(o.offerId());
    }
    @ParameterizedTest @ValueSource(strings={"ttl","DECLINED","EXPIRED","REVOKED","CANCELLED","bookingExpired","searchDeadline"})
    void rejectsTerminalOrEffectivelyExpiredState(String cause) throws Exception {
        if(cause.equals("searchDeadline") || cause.equals("bookingExpired"))clock.now=clock.now.plusSeconds(585);
        var o=offer();
        switch(cause) {
            case "ttl" -> clock.now=o.expiresAt();
            case "DECLINED" -> {assertThat(decline(o.offerId(),driver).statusCode()).isEqualTo(200);}
            case "EXPIRED" -> {clock.now=o.expiresAt();dispatch.reconcileBatch();}
            case "REVOKED" -> {invalidate("offline");dispatch.reconcileBatch();}
            case "CANCELLED" -> {assertThat(post(API+"/"+bookingId+"/cancel",Map.of(),customer,null).statusCode()).isEqualTo(200);}
            case "bookingExpired" -> {clock.now=clock.now.plusSeconds(15);assertThat(bookings.expireDueBatch()).isEqualTo(1);}
            case "searchDeadline" -> clock.now=clock.now.plusSeconds(15);
            default -> throw new AssertionError(cause);
        }
        int audits=count("dispatch_offer_audit");assertThat(accept(o.offerId(),driver).statusCode()).isEqualTo(409);assertThat(count("dispatch_offer_audit")).isEqualTo(audits);assertThat(count("dispatch_capacity_reservation")).isZero();assertThat(offerState()).isNotEqualTo("ACCEPTED");
    }
    @ParameterizedTest @ValueSource(strings={"account","role","pending","suspended","offline","assignment","vehicleActive","vehicleApproval","category","fleet"})
    void rechecksAllCurrentEligibilityAtAcceptance(String cause) throws Exception {
        String fleet=cause.equals("fleet")?attachFleet():null;var o=offer();
        if(fleet!=null)assertThat(post("/api/v1/admin/fleets/"+fleet+"/activity",Map.of("active",false,"reason","Isolated test"),admin,null).statusCode()).isEqualTo(200);else invalidate(cause);
        assertThat(accept(o.offerId(),driver).statusCode()).isIn(401,403,409);assertUnassigned();assertOffers(1,1);
    }
    @Test void onePendingOfferPreventsCompetingBookingAndDriverOffers() throws Exception {
        var first=offer();
        Actor second=seed("second@example.test","DRIVER",passwords.encode(PASSWORD));
        UUID secondId=readyDriver(second,"BA456CD");
        String another=anotherBooking();
        var failures=race(
                ()->creationConflict(UUID.fromString(bookingId),secondId),
                ()->creationConflict(UUID.fromString(another),driverId));
        assertThat(failures).containsExactly("AUTOMATIC_OFFER_PENDING","CAPACITY_UNAVAILABLE");
        assertThat(accept(first.offerId(),second).statusCode()).isEqualTo(404);
        assertThat(accept(first.offerId(),driver).statusCode()).isEqualTo(200);
        assertAssigned(first.offerId());
        assertOffers(1,2);
        assertIntegrity();
    }
    private String creationConflict(UUID booking,UUID driver) {
        try {eu.taxido.backend.dispatch.application.AutomaticOfferFixture.offer(app,booking,driver);return "UNEXPECTED_CREATE";}
        catch(eu.taxido.backend.dispatch.application.DispatchException conflict) {return conflict.code();}
    }
    @Test void reservedVehicleCannotBeReusedByAnotherDriverAfterAdministrativeReassignment() throws Exception {
        var o=offer();assertThat(accept(o.offerId(),driver).statusCode()).isEqualTo(200);
        Actor second=seed("second@example.test","DRIVER",passwords.encode(PASSWORD));UUID secondId=readyDriver(second,"BA456CD");
        for(UUID id:List.of(driverId,secondId))assertThat(post("/api/v1/admin/drivers/"+id+"/vehicle-assignments/current/end",null,admin,null).statusCode()).isEqualTo(204);
        assertThat(post("/api/v1/admin/drivers/"+secondId+"/vehicle-assignments",Map.of("vehicleId",vehicleId),admin,null).statusCode()).isEqualTo(201);
        assertThat(creationConflict(UUID.fromString(anotherBooking()),secondId)).isEqualTo("CAPACITY_UNAVAILABLE");assertThat(count("dispatch_capacity_reservation")).isEqualTo(1);assertIntegrity();
    }
    @Test void cancellationRacingAcceptanceHasOneFinalBookingTransition() throws Exception {
        var o=offer();var results=race(()->accept(o.offerId(),driver),()->post(API+"/"+bookingId+"/cancel",Map.of(),customer,null));
        assertThat(results.stream().map(HttpResponse::statusCode)).containsExactlyInAnyOrder(200,409);assertThat(count("booking_transition_audit")).isEqualTo(2);
        assertThat(count("dispatch_capacity_reservation")).isEqualTo(bookingState().equals("ASSIGNED")?1:0);assertIntegrity();
    }
    @Test void declineRacingAcceptanceHasOneOfferExit() throws Exception {
        var o=offer();var results=race(()->accept(o.offerId(),driver),()->decline(o.offerId(),driver));assertThat(results.stream().map(HttpResponse::statusCode)).containsExactlyInAnyOrder(200,409);
        assertOffers(1,2);assertThat(count("dispatch_capacity_reservation")).isEqualTo(offerState().equals("ACCEPTED")?1:0);assertIntegrity();
    }
    @ParameterizedTest @ValueSource(strings={"booking","offer"})
    void expirationWinningAtDeadlinePreventsAcceptance(String kind) throws Exception {
        if(kind.equals("booking"))clock.now=clock.now.plusSeconds(585);var o=offer();clock.now=kind.equals("offer")?o.expiresAt():clock.now.plusSeconds(15);
        race(()->{assertThat(accept(o.offerId(),driver).statusCode()).isEqualTo(409);return 0;},()->kind.equals("offer")?dispatch.reconcileBatch():bookings.expireDueBatch());
        assertThat(kind.equals("offer")?offerState():bookingState()).isEqualTo("EXPIRED");assertThat(count("dispatch_capacity_reservation")).isZero();assertIntegrity();
    }
    @ParameterizedTest @ValueSource(strings={"reserve","offerAudit","bookingAudit","competitorAudit"})
    @ExtendWith(OutputCaptureExtension.class)
    void storageFailureRollsBackAllAcceptanceWritesAndRetrySucceeds(String stage,CapturedOutput output) throws Exception {
        var o=offer();if(stage.equals("competitorAudit")){Actor second=seed("second@example.test","DRIVER",passwords.encode(PASSWORD));HistoricalRideFixture.offer(migration,UUID.fromString(bookingId),drivers.dispatchCandidate(readyDriver(second,"BA456CD")),clock.now);}
        var failed=new AtomicBoolean();
        if(stage.equals("reserve"))doAnswer(i->{i.callRealMethod();if(failed.compareAndSet(false,true))throw failure();return null;}).when(offers).reserve(any(),any(),any());
        else if(stage.equals("bookingAudit"))doAnswer(i->{i.callRealMethod();if(failed.compareAndSet(false,true))throw failure();return null;}).when(bookingRepository).assignmentAudit(any(),any(),any(),any(),any());
        else doAnswer(i->{i.callRealMethod();if(failed.compareAndSet(false,true))throw failure();return null;}).when(offers).audit(any(),org.mockito.ArgumentMatchers.eq(stage.equals("offerAudit")?"ACCEPTED":"REVOKED"),any(),any());
        var response=accept(o.offerId(),driver);assertThat(response.statusCode()).isEqualTo(503);assertThat(response.body()).doesNotContain("sensitive","SQL",driver.token());assertThat(output.getAll()).doesNotContain("sensitive dispatch SQL",driver.token());
        assertUnassigned();assertThat(runtime.queryForList("SELECT status FROM taxido.dispatch_offer",String.class)).containsOnly("OFFERED");assertThat(count("dispatch_offer_audit")).isEqualTo(count("dispatch_offer"));
        assertThat(accept(o.offerId(),driver).statusCode()).isEqualTo(200);assertIntegrity();
    }
    @ParameterizedTest @ValueSource(strings={"cancel","decline","driver","vehicle","vehicleActive","assignment","fleet"})
    void acceptanceLocksSerializeConflictingOperationsUntilCommit(String change) throws Exception {
        String fleet=change.equals("fleet")?attachFleet():null;var o=offer();var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var pid=new java.util.concurrent.atomic.AtomicInteger();
        doAnswer(i->{pid.set(runtime.queryForObject("SELECT pg_backend_pid()",Integer.class));entered.countDown();assertThat(release.await(10,TimeUnit.SECONDS)).isTrue();return i.callRealMethod();}).when(offers).reserve(any(),any(),any());
        try(var pool=Executors.newFixedThreadPool(2)) {
            var acceptance=pool.submit(()->accept(o.offerId(),driver));assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();
            var mutation=pool.submit(()->switch(change) {
                case "cancel" -> post(API+"/"+bookingId+"/cancel",Map.of(),customer,null);
                case "decline" -> decline(o.offerId(),driver);
                case "driver" -> post("/api/v1/admin/drivers/"+driverId+"/suspend",Map.of("reason","Isolated test"),admin,null);
                case "vehicle" -> post("/api/v1/admin/vehicles/"+vehicleId+"/suspend",Map.of("reason","Isolated test"),admin,null);
                case "vehicleActive" -> post("/api/v1/admin/vehicles/"+vehicleId+"/activity",Map.of("active",false),admin,null);
                case "assignment" -> post("/api/v1/admin/drivers/"+driverId+"/vehicle-assignments/current/end",null,admin,null);
                case "fleet" -> post("/api/v1/admin/fleets/"+fleet+"/activity",Map.of("active",false,"reason","Isolated test"),admin,null);
                default -> throw new AssertionError(change);
            });
            try {awaitBlockedBy(pid.get());assertThat(mutation.isDone()).isFalse();}finally {release.countDown();}
            assertThat(acceptance.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(200);assertThat(mutation.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(change.equals("cancel") || change.equals("decline")?409:change.equals("assignment")?204:200);
        }finally {release.countDown();}
        assertAssigned(o.offerId());
    }
    @ParameterizedTest @ValueSource(strings={"booking","offer"})
    void committedAssignmentIsNotExpiredEvenWhenClockPassesDeadlineBeforeCommit(String kind) throws Exception {
        if(kind.equals("booking"))clock.now=clock.now.plusSeconds(585);var o=offer();var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        doAnswer(i->{i.callRealMethod();entered.countDown();assertThat(release.await(10,TimeUnit.SECONDS)).isTrue();return null;}).when(bookingRepository).assignmentAudit(any(),any(),any(),any(),any());
        try(var pool=Executors.newSingleThreadExecutor()) {
            var acceptance=pool.submit(()->accept(o.offerId(),driver));assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();clock.now=kind.equals("offer")?o.expiresAt():clock.now.plusSeconds(15);
            try {assertThat(kind.equals("offer")?dispatch.reconcileBatch():bookings.expireDueBatch()).isZero();}finally {release.countDown();}
            assertThat(acceptance.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(200);
        }finally {release.countDown();}
        assertAssigned(o.offerId());assertThat(bookings.expireDueBatch()).isZero();assertThat(dispatch.reconcileBatch()).isZero();
    }
    @Test void runtimeReservationPrivilegesAndV13ValidationProtectHistory() throws Exception {
        var o=offer();assertThat(accept(o.offerId(),driver).statusCode()).isEqualTo(200);assertThat(flyway.info().current().getVersion().toString()).isEqualTo("69");assertThat(flyway.validateWithResult().validationSuccessful).isTrue();assertThat(flyway.migrate().migrationsExecuted).isZero();
        for(String sql:List.of("UPDATE taxido.dispatch_capacity_reservation SET status='RELEASED',released_at=created_at","UPDATE taxido.dispatch_capacity_reservation SET driver_id=driver_id","DELETE FROM taxido.dispatch_capacity_reservation","TRUNCATE taxido.dispatch_capacity_reservation","ALTER TABLE taxido.dispatch_capacity_reservation ADD bad integer","UPDATE taxido.booking_transition_audit SET reservation_id=reservation_id"))assertThatThrownBy(()->runtime.execute(sql)).isInstanceOf(DataAccessException.class);
        assertAssigned(o.offerId());
    }
    @Test void bookingAssignmentBoundaryRequiresLiveDriverAndRealReservation() {
        assertThatThrownBy(()->bookings.assignDriver(UUID.fromString(bookingId),driver.id(),driverId,UUID.randomUUID(),clock.now)).isInstanceOf(org.springframework.transaction.IllegalTransactionStateException.class);assertUnassigned();
    }
    @Test void administrationAuditByTheAcceptingAccountDoesNotReverseAccountVehicleLocks() throws Exception {
        var o=offer();migration.update("INSERT INTO taxido.identity_account_role VALUES (?,'ADMIN')",driver.id());var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var pid=new java.util.concurrent.atomic.AtomicInteger();
        doAnswer(i->{pid.set(runtime.queryForObject("SELECT pg_backend_pid()",Integer.class));entered.countDown();assertThat(release.await(10,TimeUnit.SECONDS)).isTrue();return i.callRealMethod();})
                .when(vehicleAudits).append(any(),org.mockito.ArgumentMatchers.eq("SUSPEND"),any(),any(),any(),org.mockito.ArgumentMatchers.anyBoolean(),any(),any(),any());
        try(var pool=Executors.newFixedThreadPool(2)) {
            var suspension=pool.submit(()->post("/api/v1/admin/vehicles/"+vehicleId+"/suspend",Map.of("reason","Isolated test"),driver,null));assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();var acceptance=pool.submit(()->accept(o.offerId(),driver));
            try {awaitBlockedBy(pid.get());}finally {release.countDown();}
            assertThat(suspension.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(200);assertThat(acceptance.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(409);
        }finally {release.countDown();}
        assertUnassigned();
    }
    @Test void reservationCannotCommitWithoutMatchingAcceptedOfferAndCannotReferenceMissingEntities() {
        var o=offer();
        assertThatThrownBy(()->offers.reserve(UUID.randomUUID(),new eu.taxido.backend.dispatch.domain.DispatchOffer(o.offerId(),o.bookingId(),driverId,vehicleId,
                drivers.dispatchCandidate(driverId).assignmentId(),"OFFERED",o.createdAt(),o.expiresAt(),null,null,null,o.vehicleCategory(),false),clock.now)).isInstanceOf(DataAccessException.class);
        assertThat(count("dispatch_capacity_reservation")).isZero();assertUnassigned();
        assertThatThrownBy(()->runtime.update("INSERT INTO taxido.dispatch_capacity_reservation(id,booking_id,driver_id,vehicle_id,accepted_offer_id,status,created_at) VALUES (?,?,?,?,?,'ACTIVE',?)",UUID.randomUUID(),UUID.randomUUID(),driverId,vehicleId,o.offerId(),java.sql.Timestamp.from(clock.now))).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(()->runtime.update("UPDATE taxido.dispatch_offer SET status='ACCEPTED',responded_at=expires_at,closed_at=expires_at,reason_code='DRIVER_ACCEPTED' WHERE id=?",o.offerId())).isInstanceOf(DataAccessException.class);assertUnassigned();
    }
    @Test void historicalReleasedReservationIsRetainedAndDoesNotOccupyDriverOrVehicle() throws Exception {
        var o=offer();assertThat(accept(o.offerId(),driver).statusCode()).isEqualTo(200);
        for(String action:List.of("arrive","start","complete"))assertThat(post("/api/v1/drivers/me/bookings/"+bookingId+"/"+action,ArrivalFixture.body(action,Map.of()),driver,null).statusCode()).isEqualTo(200);
        var second=eu.taxido.backend.dispatch.application.AutomaticOfferFixture.offer(app,UUID.fromString(anotherBooking()),driverId);assertThat(accept(second.offerId(),driver).statusCode()).isEqualTo(200);
        assertThat(count("dispatch_capacity_reservation")).isEqualTo(2);assertThat(runtime.queryForList("SELECT status FROM taxido.dispatch_capacity_reservation",String.class)).containsExactlyInAnyOrder("ACTIVE","RELEASED");
        // The authorized completion preserves history and releases only this reservation.
    }
    @Test void v12ToV13UpgradePreservesHistoricalOffersBookingsSnapshotsAndAudits() throws Exception {
        var declined=offer();assertThat(decline(declined.offerId(),driver).statusCode()).isEqualTo(200);eu.taxido.backend.dispatch.application.AutomaticOfferFixture.offer(app,UUID.fromString(anotherBooking()),driverId);
        assertThat(post(API+"/"+bookingId+"/cancel",Map.of(),customer,null).statusCode()).isEqualTo(200);
        String database="acceptance_upgrade_"+UUID.randomUUID().toString().replace("-","");
        var bootstrap=new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword()));bootstrap.execute("CREATE DATABASE "+database+" OWNER taxido_migration");
        String url="jdbc:postgresql://"+POSTGRES.getHost()+":"+POSTGRES.getMappedPort(5432)+"/"+database;
        try {
            var old=new JdbcTemplate(new DriverManagerDataSource(url,"taxido_migration",MIGRATION_PASSWORD));old.execute("CREATE SCHEMA taxido AUTHORIZATION taxido_migration");old.execute("GRANT USAGE ON SCHEMA taxido TO taxido_app");
            Flyway.configure().dataSource(url,"taxido_migration",MIGRATION_PASSWORD).defaultSchema("taxido").createSchemas(false).target("12").load().migrate();
            for(String table:List.of("identity_account","identity_account_role","identity_credentials","identity_session","customer_profile","driver_profile","vehicle","driver_vehicle_assignment","pricing_tariff_version","pricing_quote","booking","booking_stop","booking_transition_audit","booking_creation_idempotency","dispatch_offer","dispatch_offer_audit")) {
                String rows=HistoricalRideFixture.copyRowsToHistoricalSchema(migration,table);
                // Build a pre-card historical fixture; preserve the source CARD records verbatim.
                if(rows!=null)rows=rows.replaceAll("(\"(?:payment_method|paymentMethod)\"\\s*:\\s*)\"CARD\"","$1\"CASH\"");
                if(rows!=null)old.update("INSERT INTO taxido."+table+" SELECT * FROM json_populate_recordset(NULL::taxido."+table+",CAST(? AS json))",rows);
            }
            var historical=new LinkedHashMap<String,List<String>>();for(String table:List.of("booking","booking_stop","booking_transition_audit","dispatch_offer","dispatch_offer_audit","pricing_quote"))historical.put(table,old.queryForList("SELECT to_jsonb(t)::text FROM taxido."+table+" t ORDER BY id",String.class));
            var upgraded=Flyway.configure().dataSource(url,"taxido_migration",MIGRATION_PASSWORD).defaultSchema("taxido").createSchemas(false).target("13").load();assertThat(upgraded.migrate().migrationsExecuted).isEqualTo(1);assertThat(upgraded.validateWithResult().validationSuccessful).isTrue();assertThat(upgraded.migrate().migrationsExecuted).isZero();
            for(var entry:historical.entrySet()) {
                String row=entry.getKey().equals("booking_transition_audit")?"(to_jsonb(t)-ARRAY['actor_driver_id','reservation_id','customer_actor_account_id'])":"to_jsonb(t)";
                assertThat(old.queryForList("SELECT "+row+"::text FROM taxido."+entry.getKey()+" t ORDER BY id",String.class)).isEqualTo(entry.getValue());
            }
            assertThat(old.queryForObject("SELECT count(*) FROM taxido.dispatch_capacity_reservation",Integer.class)).isZero();
        }finally {bootstrap.execute("DROP DATABASE "+database);}
    }
    @Test void independentAcceptancesReachReservationTogetherWithoutGlobalDispatchSerialization() throws Exception {
        var first=offer();Actor second=seed("second@example.test","DRIVER",passwords.encode(PASSWORD));UUID secondId=readyDriver(second,"BA456CD");
        String secondBooking=tree(create(createQuote(other,false),key(),other)).get("bookingId").asString();var secondOffer=eu.taxido.backend.dispatch.application.AutomaticOfferFixture.offer(app,UUID.fromString(secondBooking),secondId);var both=new CountDownLatch(2);
        doAnswer(i->{both.countDown();assertThat(both.await(8,TimeUnit.SECONDS)).as("unrelated acceptances coexist under shared Fleet context").isTrue();return i.callRealMethod();}).when(offers).reserve(any(),any(),any());
        var results=race(()->accept(first.offerId(),driver),()->accept(secondOffer.offerId(),second));assertThat(results).allSatisfy(r->assertThat(r.statusCode()).isEqualTo(200));assertThat(count("dispatch_capacity_reservation")).isEqualTo(2);assertIntegrity();
    }
    @ParameterizedTest @ValueSource(strings={"booking","driver","vehicle"})
    void partialUniqueIndexesBlockRealConcurrentReservationInserts(String resource) throws Exception {
        var first=offer();Actor second=seed("second@example.test","DRIVER",passwords.encode(PASSWORD));UUID secondDriver=readyDriver(second,"BA456CD");
        UUID secondBooking=UUID.fromString(anotherBooking());var secondOffer=eu.taxido.backend.dispatch.application.AutomaticOfferFixture.offer(app,secondBooking,secondDriver);UUID secondVehicle=secondOffer.vehicleId();
        var inserted=new CountDownLatch(1);var release=new CountDownLatch(1);var pid=new java.util.concurrent.atomic.AtomicInteger();
        doAnswer(i->{i.callRealMethod();pid.set(runtime.queryForObject("SELECT pg_backend_pid()",Integer.class));inserted.countDown();assertThat(release.await(10,TimeUnit.SECONDS)).isTrue();return null;}).when(offers).reserve(any(),any(),any());
        try(var pool=Executors.newFixedThreadPool(2)) {
            var acceptance=pool.submit(()->accept(first.offerId(),driver));assertThat(inserted.await(10,TimeUnit.SECONDS)).isTrue();
            var conflicting=pool.submit(()-> {
                try(var c=java.sql.DriverManager.getConnection(POSTGRES.getJdbcUrl(),"taxido_app",APP_PASSWORD)) {
                    c.setAutoCommit(false);
                    try(var statement=c.prepareStatement("INSERT INTO taxido.dispatch_capacity_reservation(id,booking_id,driver_id,vehicle_id,accepted_offer_id,status,created_at) VALUES (?,?,?,?,?,'ACTIVE',?)")) {
                        statement.setObject(1,UUID.randomUUID());statement.setObject(2,resource.equals("booking")?UUID.fromString(bookingId):secondBooking);statement.setObject(3,resource.equals("driver")?driverId:secondDriver);statement.setObject(4,resource.equals("vehicle")?vehicleId:secondVehicle);statement.setObject(5,secondOffer.offerId());statement.setTimestamp(6,java.sql.Timestamp.from(clock.now));
                        try {statement.executeUpdate();c.commit();return "unexpected commit";}catch(java.sql.SQLException rejected) {c.rollback();assertThat(rejected.getSQLState()).isEqualTo("23505");return rejected.getMessage();}
                    }
                }
            });
            try {awaitBlockedBy(pid.get());}finally {release.countDown();}
            assertThat(acceptance.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(200);assertThat(conflicting.get(10,TimeUnit.SECONDS)).contains("dispatch_capacity_active_"+resource+"_idx");
        }finally {release.countDown();}
        assertAssigned(first.offerId());assertThat(runtime.queryForObject("SELECT status FROM taxido.dispatch_offer WHERE id=?",String.class,secondOffer.offerId())).isEqualTo("OFFERED");
    }
    @ParameterizedTest @ValueSource(strings={"driver","vehicle","assignment","fleetRemoval"})
    void eligibilityMutationCommittedWhileAcceptanceWaitsIsRevalidated(String change) throws Exception {
        String fleet=change.equals("fleetRemoval")?attachFleet():null;var o=offer();var changed=new CountDownLatch(1);var release=new CountDownLatch(1);var pid=new java.util.concurrent.atomic.AtomicInteger();
        try(var pool=Executors.newFixedThreadPool(2)) {
            var mutation=pool.submit(()->withAdmin(()->new org.springframework.transaction.support.TransactionTemplate(transactions).execute(s->{
                switch(change) {
                    case "driver" -> drivers.suspend(driverId,"Isolated test");
                    case "vehicle" -> vehiclesSuspend();
                    case "assignment" -> drivers.endAssignment(driverId);
                    case "fleetRemoval" -> {
                        drivers.endAssignment(driverId);
                        UUID affiliation=runtime.queryForObject("SELECT id FROM taxido.fleet_driver_affiliation WHERE driver_id=? AND ended_at IS NULL",UUID.class,driverId);
                        fleets.endAffiliation(UUID.fromString(fleet),eu.taxido.backend.fleet.domain.FleetAffiliation.Resource.DRIVER,affiliation,"Isolated test");
                    }
                    default -> throw new AssertionError(change);
                }
                pid.set(runtime.queryForObject("SELECT pg_backend_pid()",Integer.class));changed.countDown();
                try {assertThat(release.await(10,TimeUnit.SECONDS)).isTrue();}catch(InterruptedException interrupted){Thread.currentThread().interrupt();throw new IllegalStateException(interrupted);}return 0;
            })));
            assertThat(changed.await(10,TimeUnit.SECONDS)).isTrue();var acceptance=pool.submit(()->accept(o.offerId(),driver));
            try {awaitBlockedBy(pid.get());}finally {release.countDown();}
            mutation.get(10,TimeUnit.SECONDS);assertThat(acceptance.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(409);
        }finally {release.countDown();}
        assertUnassigned();assertOffers(1,1);if(fleet!=null)assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.fleet_driver_affiliation WHERE ended_at IS NOT NULL",Integer.class)).isEqualTo(1);
    }
    @Autowired private eu.taxido.backend.vehicles.application.VehicleService vehicles;
    private void vehiclesSuspend() {vehicles.suspend(vehicleId,"Isolated test");}
    private <T> T withAdmin(Callable<T> action) throws Exception {
        return withActor(admin,action);
    }
    private <T> T withActor(Actor actor,Callable<T> action) throws Exception {
        var principal=identities.authenticate(tokens.hash(actor.token()),clock.now).orElseThrow();
        var authorities=principal.roles().stream().map(role->new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_"+role)).toList();
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated(principal,null,authorities));
        try {return action.call();}finally {org.springframework.security.core.context.SecurityContextHolder.clearContext();}
    }
    private void awaitBlockedBy(int pid) {
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);boolean blocked=false;
        while(System.nanoTime()<until) {blocked=Boolean.TRUE.equals(migration.queryForObject("SELECT EXISTS (SELECT 1 FROM pg_stat_activity WHERE ?=ANY(pg_blocking_pids(pid)))",Boolean.class,pid));if(blocked)break;java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));}
        assertThat(blocked).as("real PostgreSQL lock wait on acceptance transaction").isTrue();
    }
    private void assertUnassigned() {assertThat(bookingState()).isEqualTo("SEARCHING");assertThat(count("dispatch_capacity_reservation")).isZero();assertThat(count("booking_transition_audit")).isEqualTo(1);}
    private void assertAssigned(UUID offer) {
        assertThat(bookingState()).isEqualTo("ASSIGNED");assertThat(runtime.queryForObject("SELECT status FROM taxido.dispatch_offer WHERE id=?",String.class,offer)).isEqualTo("ACCEPTED");assertThat(count("dispatch_capacity_reservation")).isEqualTo(1);
        assertThat(runtime.queryForMap("SELECT booking_id,driver_id,vehicle_id,accepted_offer_id,status,released_at FROM taxido.dispatch_capacity_reservation"))
                .containsEntry("booking_id",UUID.fromString(bookingId)).containsEntry("driver_id",driverId).containsEntry("vehicle_id",vehicleId).containsEntry("accepted_offer_id",offer).containsEntry("status","ACTIVE").containsEntry("released_at",null);
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.booking_transition_audit WHERE booking_id=?",Integer.class,UUID.fromString(bookingId))).isEqualTo(2);assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.dispatch_offer_audit WHERE new_state='ACCEPTED'",Integer.class)).isEqualTo(1);assertIntegrity();
    }
    private void assertIntegrity() {
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.dispatch_capacity_reservation r JOIN taxido.booking b ON b.id=r.booking_id JOIN taxido.dispatch_offer o ON o.id=r.accepted_offer_id WHERE b.status<>'ASSIGNED' OR o.status<>'ACCEPTED' OR o.driver_id<>r.driver_id OR o.vehicle_id<>r.vehicle_id OR o.booking_id<>r.booking_id",Integer.class)).isZero();
        for(String key:List.of("booking_id","driver_id","vehicle_id"))assertThat(runtime.queryForObject("SELECT count(*) FROM (SELECT "+key+" FROM taxido.dispatch_capacity_reservation WHERE status='ACTIVE' GROUP BY "+key+" HAVING count(*)>1) d",Integer.class)).isZero();
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.booking b WHERE b.status='ASSIGNED' AND NOT EXISTS (SELECT 1 FROM taxido.dispatch_capacity_reservation r WHERE r.booking_id=b.id AND r.status='ACTIVE')",Integer.class)).isZero();
    }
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
