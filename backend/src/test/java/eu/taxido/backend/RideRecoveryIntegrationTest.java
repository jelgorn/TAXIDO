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
@Import(RideRecoveryIntegrationTest.Configuration.class)
class RideRecoveryIntegrationTest {
    private static final String PASSWORD="Booking-integration-password",APP_PASSWORD=UUID.randomUUID().toString(),MIGRATION_PASSWORD=UUID.randomUUID().toString();
    private static final String API="/api/v1/bookings",TARIFFS="/api/v1/admin/pricing/tariffs";
    private static final OsrmMock OSRM=new OsrmMock();
    private static Path coverage;
    private static Flyway flyway;
    private static org.springframework.jdbc.datasource.SingleConnectionDataSource recoveryOwner;
    @Container static final PostgreSQLContainer POSTGRES=new PostgreSQLContainer("postgres:17.11-alpine")
            .withDatabaseName("taxido_dispatch_test").withUsername("test_bootstrap").withPassword(UUID.randomUUID().toString())
            .withEnv("TAXIDO_DB_APP_PASSWORD",APP_PASSWORD).withEnv("TAXIDO_DB_MIGRATION_PASSWORD",MIGRATION_PASSWORD)
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/00-bootstrap.sh").toAbsolutePath()),"/docker-entrypoint-initdb.d/00-bootstrap.sh")
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/bootstrap.sql").toAbsolutePath()),"/opt/taxido/bootstrap.sql");
    @DynamicPropertySource static void configure(DynamicPropertyRegistry registry) throws Exception {
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD).defaultSchema("taxido").createSchemas(false).target("16").load().migrate();
        flyway=Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD).defaultSchema("taxido").createSchemas(false).load();
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(14);
        recoveryOwner=new org.springframework.jdbc.datasource.SingleConnectionDataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD,true);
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
    @Autowired private eu.taxido.backend.dispatch.application.DispatchService dispatch;
    @Autowired private eu.taxido.backend.drivers.application.DriverService drivers;
    @Autowired private eu.taxido.backend.vehicles.application.VehicleService vehicles;
    @Autowired private eu.taxido.backend.fleet.application.FleetService fleets;
    @Autowired private eu.taxido.backend.identity.repository.IdentityRepository identities;
    @LocalServerPort private int port;
    private JdbcTemplate migration;
    private Actor admin,customer,other,driver;
    private String tariffId,quote,bookingId,abortKey;
    private UUID driverId,vehicleId,acceptedOffer;
    private static final String OFFERS="/api/v1/drivers/me/offers";
    private final Map<String,String> jar=new LinkedHashMap<>();
    @BeforeEach void fixture() throws Exception {
        migration=new JdbcTemplate(recoveryOwner);
        migration.execute("TRUNCATE taxido.pricing_tariff_version CASCADE");migration.execute("TRUNCATE taxido.identity_account CASCADE");migration.execute("TRUNCATE taxido.identity_rate_limit");
        OSRM.reset();jar.clear();clock.now=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);String hash=passwords.encode(PASSWORD);
        admin=seed("admin@example.test","ADMIN",hash);customer=seed("customer@example.test","CUSTOMER",hash);other=seed("other@example.test","CUSTOMER",hash);driver=seed("driver@example.test","DRIVER",hash);
        for(Actor actor:List.of(customer,other)) assertThat(post("/api/v1/customers/me",Map.of("firstName","Test","lastName","Customer","phoneNumber","+421900123456"),actor,null).statusCode()).isEqualTo(201);
        var draft=new HashMap<String,Object>();draft.put("versionNumber",1);draft.put("serviceType","TAXI");draft.put("vehicleCategory","ECONOMY");draft.put("currency","EUR");
        draft.put("perKmNet",1);draft.put("outsidePerKmNet",new BigDecimal("1.5"));draft.put("minimumNet",0);draft.put("vatPercent",23);
        draft.put("validFrom",clock.now.minusSeconds(60));draft.put("validUntil",clock.now.plusSeconds(3600));
        var created=post(TARIFFS,draft,admin,null);assertThat(created.statusCode()).isEqualTo(201);tariffId=tree(created).get("id").asString();
        assertThat(post(TARIFFS+"/"+tariffId+"/activate",null,admin,null).statusCode()).isEqualTo(200);quote=createQuote(customer,true);
        bookingId=tree(create(quote,key(),customer)).get("bookingId").asString();driverId=readyDriver(driver,"BA123AB");vehicleId=drivers.dispatchCandidate(driverId).vehicleId();
        acceptedOffer=offer().offerId();assertThat(accept(acceptedOffer,driver).statusCode()).isEqualTo(200);
        clock.now=clock.now.plusSeconds(5);abortKey=key();
    }
    @AfterAll static void stop() throws Exception {if(recoveryOwner!=null)recoveryOwner.destroy();OSRM.close();if(coverage!=null) {Files.deleteIfExists(coverage);Files.deleteIfExists(coverage.getParent());}}

    @ParameterizedTest @ValueSource(strings={"ASSIGNED","ARRIVED","IN_PROGRESS"})
    void administrativeAbortFromEachAssignedPhasePreservesHistoryAndReleasesCapacity(String phase) throws Exception {
        advance(phase);String original=snapshot(),price=quoteSnapshot(),assignmentBefore=assignment(),reserved=capacityIdentity();var arrived=arrivalTime();var started=startedTime();
        var response=abort(admin);assertThat(response.statusCode()).isEqualTo(200);var result=tree(response);assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");assertThat(result.get("bookingId").asString()).isEqualTo(bookingId);assertThat(result.get("previousStatus").asString()).isEqualTo(phase);assertThat(result.get("status").asString()).isEqualTo("ABORTED");assertThat(result.get("capacityReleased").asBoolean()).isTrue();assertThat(Instant.parse(result.get("abortedAt").asString())).isEqualTo(clock.now);
        assertAborted(phase);assertThat(arrivalTime()).isEqualTo(arrived);assertThat(startedTime()).isEqualTo(started);assertThat(completedTime()).isNull();assertThat(snapshot()).isEqualTo(original);assertThat(quoteSnapshot()).isEqualTo(price);assertThat(assignment()).isEqualTo(assignmentBefore);assertThat(capacityIdentity()).isEqualTo(reserved);
        assertThat(runtime.queryForMap("SELECT actor_type,actor_account_id,actor_driver_id,previous_state,new_state,reason_code FROM taxido.booking_transition_audit WHERE operation='ABORT'"))
                .containsEntry("actor_type","ADMIN").containsEntry("actor_account_id",admin.id()).containsEntry("actor_driver_id",driverId).containsEntry("previous_state",phase).containsEntry("new_state","ABORTED").containsEntry("reason_code","DRIVER_UNAVAILABLE");
        assertThat(runtime.queryForMap("SELECT actor_type,actor_account_id,driver_id,reason_code,decision_id FROM taxido.dispatch_capacity_release_audit"))
                .containsEntry("actor_type","ADMIN").containsEntry("actor_account_id",admin.id()).containsEntry("driver_id",driverId).containsEntry("reason_code","RIDE_ABORTED").containsEntry("decision_id",UUID.fromString(result.get("decisionId").asString()));
        assertThat(runtime.queryForObject("SELECT payment_method FROM taxido.booking",String.class)).isEqualTo("CASH");assertThat(active(driver).statusCode()).isEqualTo(404);assertThat(adminRead(admin).statusCode()).isEqualTo(404);
        var customerRead=getPath(API+"/"+bookingId,customer);assertThat(customerRead.statusCode()).isEqualTo(200);var customerView=tree(customerRead);assertThat(customerView.get("status").asString()).isEqualTo("ABORTED");assertThat(Instant.parse(customerView.get("abortedAt").asString())).isEqualTo(abortedTime());assertThat(customerView.has("completedAt")).isFalse();assertThat(customerRead.body()).doesNotContain("note","reasonCode","idempotency","actor","decisionId");assertThat(getPath(API+"/"+bookingId,other).statusCode()).isEqualTo(404);
    }
    @Test void normalCompleteFlowStillProducesOnlyCompletedDriverReceipt() throws Exception {
        advance("IN_PROGRESS");String price=quoteSnapshot();assertThat(complete(driver).statusCode()).isEqualTo(200);assertCompleted();assertThat(abortedTime()).isNull();assertThat(quoteSnapshot()).isEqualTo(price);assertThat(abort(admin).statusCode()).isEqualTo(409);assertThat(countAbort()).isZero();assertThat(runtime.queryForObject("SELECT actor_type FROM taxido.dispatch_capacity_release_audit",String.class)).isEqualTo("DRIVER");
    }
    @ParameterizedTest @ValueSource(strings={"ASSIGNED","ARRIVED","IN_PROGRESS"})
    void adminReadIsMinimalValidatedAndAvailableForSuspendedDriver(String phase) throws Exception {
        advance(phase);invalidate("suspended");var response=adminRead(admin);assertThat(response.statusCode()).isEqualTo(200);assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");var result=tree(response);assertThat(result.get("status").asString()).isEqualTo(phase);assertThat(result.get("driverId").asString()).isEqualTo(driverId.toString());assertThat(result.get("vehicleId").asString()).isEqualTo(vehicleId.toString());assertThat(result.get("capacityReserved").asBoolean()).isTrue();assertThat(response.body()).doesNotContain("accountId","email","phone","contact","quote","price","hash","note","token");assertActive(phase);
    }
    @ParameterizedTest @ValueSource(strings={"DRIVER_UNAVAILABLE","VEHICLE_BREAKDOWN","SAFETY_INCIDENT","OPERATIONAL_FAILURE","OTHER"})
    void fixedReasonCodesAreStoredWithOneImmutableDecision(String reason) throws Exception {
        var response=abort(admin,reason,null,abortKey);assertThat(response.statusCode()).isEqualTo(200);assertThat(runtime.queryForObject("SELECT reason_code FROM taxido.booking_transition_audit WHERE operation='ABORT'",String.class)).isEqualTo(reason);assertThat(runtime.queryForObject("SELECT octet_length(idempotency_key_hash) FROM taxido.booking_transition_audit WHERE operation='ABORT'",Integer.class)).isEqualTo(32);assertThat(runtime.queryForObject("SELECT octet_length(request_hash) FROM taxido.booking_transition_audit WHERE operation='ABORT'",Integer.class)).isEqualTo(32);assertAborted("ASSIGNED");
    }
    @Test @org.junit.jupiter.api.extension.ExtendWith(org.springframework.boot.test.system.OutputCaptureExtension.class)
    void validInternalNoteIsBoundedStoredOnceAndNeverReturnedOrLogged(org.springframework.boot.test.system.CapturedOutput output) throws Exception {
        String note="private incident detail "+"x".repeat(476);assertThat(note.length()).isEqualTo(500);var first=abort(admin,"SAFETY_INCIDENT",note,abortKey);assertThat(first.statusCode()).isEqualTo(200);assertThat(abort(admin,"SAFETY_INCIDENT",note,abortKey).body()).isEqualTo(first.body());assertThat(runtime.queryForObject("SELECT note FROM taxido.booking_transition_audit WHERE operation='ABORT'",String.class)).isEqualTo(note);assertThat(first.body()).doesNotContain(note,abortKey,"hash","note","payment","price");assertThat(getPath(API+"/"+bookingId,customer).body()).doesNotContain(note,"SAFETY_INCIDENT");assertThat(output.getAll()).doesNotContain(note,abortKey);assertAborted("ASSIGNED");
    }
    @ParameterizedTest @ValueSource(strings={""," ","trailing "," leading","control\ncharacter","control\tcharacter"})
    void invalidNotesAreRejectedWithoutMutation(String note) throws Exception {
        assertThat(abort(admin,"OTHER",note,abortKey).statusCode()).isEqualTo(400);assertActive("ASSIGNED");
    }
    @Test void tooLongNoteMissingReasonUnknownReasonAndMissingBodyAreRejected() throws Exception {
        assertThat(abort(admin,"OTHER","x".repeat(501),abortKey).statusCode()).isEqualTo(400);
        for(Object body:List.of(Map.of(),Map.of("note","short"),Map.of("reasonCode","UNKNOWN"),Map.of("reasonCode",42)))assertThat(post(abortPath(),body,admin,abortKey).statusCode()).isEqualTo(400);
        assertThat(post(abortPath(),null,admin,abortKey).statusCode()).isEqualTo(400);assertActive("ASSIGNED");
    }
    @ParameterizedTest @ValueSource(strings={"driverId","vehicleId","status","abortedAt","releasedAt","reservationId","actorAccountId","price","paymentStatus","decisionId"})
    void adminCannotSupplyIdentityTargetStatusTimePriceOrDecisionAuthority(String field) throws Exception {
        assertThat(post(abortPath(),Map.of("reasonCode","OTHER",field,"untrusted"),admin,abortKey).statusCode()).isEqualTo(400);assertActive("ASSIGNED");
    }
    @ParameterizedTest @ValueSource(strings={"","short","invalid key with space","invalid/key/00000000"})
    void invalidIdempotencyKeysAreRejected(String key) throws Exception {
        assertThat(abort(admin,"OTHER",null,key).statusCode()).isEqualTo(400);assertActive("ASSIGNED");
    }
    @Test void missingTooLongAndDuplicateIdempotencyHeadersAreRejected() throws Exception {
        assertThat(abort(admin,"OTHER",null,null).statusCode()).isEqualTo(400);assertThat(abort(admin,"OTHER",null,"x".repeat(129)).statusCode()).isEqualTo(400);
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+abortPath())).header("Authorization","Bearer "+admin.token()).header("Content-Type","application/json").header("Idempotency-Key",abortKey).header("Idempotency-Key",key()).POST(HttpRequest.BodyPublishers.ofString("{\"reasonCode\":\"OTHER\"}")).build();
        try(var client=HttpClient.newHttpClient()){assertThat(client.send(request,HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(400);}assertActive("ASSIGNED");
    }
    @Test void anonymousDriverCustomerAndRealFleetManagerHaveNoGlobalRecoveryAuthority() throws Exception {
        String fleetId=attachFleet();assertThat(post("/api/v1/admin/fleets/"+fleetId+"/managers",Map.of("accountId",other.id()),admin,null).statusCode()).isEqualTo(200);assertThat(getPath("/api/v1/fleets/"+fleetId,other).statusCode()).isEqualTo(200);
        assertThat(request("POST",abortPath(),Map.of("reasonCode","OTHER"),null,abortKey,null,new LinkedHashMap<>()).statusCode()).isEqualTo(403);assertThat(adminRead(null).statusCode()).isEqualTo(401);
        for(Actor actor:List.of(driver,customer,other)){assertThat(abort(actor).statusCode()).isEqualTo(403);assertThat(adminRead(actor).statusCode()).isEqualTo(403);}assertActive("ASSIGNED");
    }
    @ParameterizedTest @ValueSource(strings={"account","role","session","expired"})
    void currentAdminPermissionsAreRequiredForFirstAttempt(String change) throws Exception {
        invalidateAdmin(change);assertThat(abort(admin).statusCode()).isIn(401,403);assertThat(adminRead(admin).statusCode()).isIn(401,403);assertActive("ASSIGNED");
    }
    @ParameterizedTest @ValueSource(strings={"account","role","session","expired"})
    void committedDecisionRetryCannotBypassNewAdminRestrictions(String change) throws Exception {
        assertThat(abort(admin).statusCode()).isEqualTo(200);var time=abortedTime();invalidateAdmin(change);assertThat(abort(admin).statusCode()).isIn(401,403);assertThat(abortedTime()).isEqualTo(time);assertAborted("ASSIGNED");
    }
    @Test void cookieRecoveryRequiresCsrfAndRejectsMixedAuthentication() throws Exception {
        csrf();assertThat(request("POST","/api/v1/web/auth/login",Map.of("email",admin.email(),"password",PASSWORD),null,null,jar.get(cookies.csrfCookieName()),jar).statusCode()).isEqualTo(204);csrf();assertThat(request("POST",abortPath(),Map.of("reasonCode","OTHER"),null,abortKey,null,jar).statusCode()).isEqualTo(403);assertActive("ASSIGNED");assertThat(request("POST",abortPath(),Map.of("reasonCode","OTHER"),admin.token(),abortKey,jar.get(cookies.csrfCookieName()),jar).statusCode()).isEqualTo(400);
        assertThat(request("GET","/api/v1/admin/bookings/"+bookingId,null,null,null,null,jar).statusCode()).isEqualTo(200);assertThat(request("POST",abortPath(),Map.of("reasonCode","OTHER"),null,abortKey,jar.get(cookies.csrfCookieName()),jar).statusCode()).isEqualTo(200);assertAborted("ASSIGNED");
    }
    @ParameterizedTest @ValueSource(strings={"suspended","role","account","session","expired","offline","vehicleActive","vehicleApproval","assignment"})
    void recoveryDoesNotDependOnOriginalDriverSessionRoleApprovalOrCurrentAssignment(String cause) throws Exception {
        advance("IN_PROGRESS");if(cause.equals("session"))migration.update("UPDATE taxido.identity_session SET revoked_at=now() WHERE account_id=?",driver.id());else if(cause.equals("expired"))migration.update("UPDATE taxido.identity_session SET expires_at=created_at+interval '1 microsecond' WHERE account_id=?",driver.id());else invalidate(cause);
        String profile=runtime.queryForObject("SELECT to_jsonb(d)::text FROM taxido.driver_profile d WHERE id=?",String.class,driverId),vehicle=runtime.queryForObject("SELECT to_jsonb(v)::text FROM taxido.vehicle v WHERE id=?",String.class,vehicleId);assertThat(abort(admin).statusCode()).isEqualTo(200);assertAborted("IN_PROGRESS");assertThat(runtime.queryForObject("SELECT to_jsonb(d)::text FROM taxido.driver_profile d WHERE id=?",String.class,driverId)).isEqualTo(profile);assertThat(runtime.queryForObject("SELECT to_jsonb(v)::text FROM taxido.vehicle v WHERE id=?",String.class,vehicleId)).isEqualTo(vehicle);
    }
    @Test void sameKeyRequestReturnsOriginalReceiptWithoutChangingHistoryOrNewActiveRide() throws Exception {
        advance("IN_PROGRESS");var first=abort(admin);assertThat(first.statusCode()).isEqualTo(200);var time=abortedTime();String oldCapacity=capacity();clock.now=clock.now.plusSeconds(20);assertThat(abort(admin).body()).isEqualTo(first.body());
        String nextBooking=anotherBooking();var next=dispatch.offer(UUID.fromString(nextBooking),driverId);assertThat(accept(next.offerId(),driver).statusCode()).isEqualTo(200);assertThat(abort(admin).body()).isEqualTo(first.body());assertThat(abortedTime()).isEqualTo(time);assertThat(runtime.queryForObject("SELECT to_jsonb(r)::text FROM taxido.dispatch_capacity_reservation r WHERE booking_id=?",String.class,UUID.fromString(bookingId))).isEqualTo(oldCapacity);assertThat(tree(active(driver)).get("bookingId").asString()).isEqualTo(nextBooking);assertAborted("IN_PROGRESS");
    }
    @Test void changedRequestNewKeyOrDifferentAdminCannotPretendToBeOriginalDecision() throws Exception {
        var first=abort(admin);assertThat(first.statusCode()).isEqualTo(200);assertThat(abort(admin,"OTHER",null,abortKey).statusCode()).isEqualTo(409);assertThat(tree(abort(admin,"OTHER",null,abortKey)).get("code").asString()).isEqualTo("IDEMPOTENCY_CONFLICT");assertThat(abort(admin,"DRIVER_UNAVAILABLE","different note",abortKey).statusCode()).isEqualTo(409);assertThat(abort(admin,"DRIVER_UNAVAILABLE",null,key()).statusCode()).isEqualTo(409);
        Actor second=seed("admin2@example.test","ADMIN",passwords.encode(PASSWORD));assertThat(abort(second).statusCode()).isEqualTo(409);assertThat(abort(second,"DRIVER_UNAVAILABLE",null,key()).statusCode()).isEqualTo(409);assertAborted("ASSIGNED");
        String another=anotherBooking();assertThat(post("/api/v1/admin/bookings/"+another+"/abort",Map.of("reasonCode","DRIVER_UNAVAILABLE"),admin,abortKey).statusCode()).isEqualTo(409);assertThat(abort(admin).body()).isEqualTo(first.body());
    }
    @Test void responseLostOnSocketCanRetryCommittedAdminDecision() throws Exception {
        try(var socket=new java.net.Socket("127.0.0.1",port)){
            String body="{\"reasonCode\":\"DRIVER_UNAVAILABLE\"}";String request="POST "+abortPath()+" HTTP/1.1\r\nHost: 127.0.0.1:"+port+"\r\nAuthorization: Bearer "+admin.token()+"\r\nIdempotency-Key: "+abortKey+"\r\nContent-Type: application/json\r\nContent-Length: "+body.length()+"\r\nConnection: close\r\n\r\n"+body;socket.getOutputStream().write(request.getBytes(java.nio.charset.StandardCharsets.US_ASCII));socket.getOutputStream().flush();long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);while(abortedTime()==null && System.nanoTime()<until)java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));assertAborted("ASSIGNED");
        }var original=abortedTime();assertThat(abort(admin).statusCode()).isEqualTo(200);assertThat(abortedTime()).isEqualTo(original);assertAborted("ASSIGNED");
    }
    @ParameterizedTest @ValueSource(strings={"SEARCHING","CANCELLED","EXPIRED","COMPLETED","WAITING_PAYMENT","ABORTED"})
    void unsupportedOrUnprovenTerminalStatesCannotBeAborted(String status) throws Exception {
        if(status.equals("COMPLETED")){advance("IN_PROGRESS");assertThat(complete(driver).statusCode()).isEqualTo(200);}else {
            assertThatThrownBy(()->migration.update("UPDATE taxido.booking SET status=? WHERE id=?",status,UUID.fromString(bookingId))).isInstanceOf(org.springframework.dao.DataAccessException.class);
            doAnswer(i->BookingReceiptTestFixtures.status(i.callRealMethod(),status)).when(bookingRepository).lockForDispatch(any());
            doAnswer(i->BookingReceiptTestFixtures.status(i.callRealMethod(),status)).when(bookingRepository).forDispatch(any());
        }
        assertThat(abort(admin).statusCode()).isEqualTo(409);assertThat(bookingState()).isEqualTo(status.equals("COMPLETED")?status:"ASSIGNED");assertThat(abortedTime()).isNull();assertThat(countAbort()).isZero();
    }
    @Test void searchingBookingWithoutReservationUsesExistingCancelAndExpiryInstead() throws Exception {
        String searching=anotherBooking();assertThat(post("/api/v1/admin/bookings/"+searching+"/abort",Map.of("reasonCode","OTHER"),admin,key()).statusCode()).isEqualTo(409);assertThat(post(API+"/"+searching+"/cancel",Map.of(),customer,null).statusCode()).isEqualTo(200);assertActive("ASSIGNED");
    }
    @Test void unknownOrMalformedBookingDoesNotMutateOwnCapacity() throws Exception {
        String path="/api/v1/admin/bookings/"+UUID.randomUUID();assertThat(post(path+"/abort",Map.of("reasonCode","OTHER"),admin,abortKey).statusCode()).isEqualTo(404);assertThat(getPath(path,admin).statusCode()).isEqualTo(404);assertThat(post("/api/v1/admin/bookings/bad/abort",Map.of("reasonCode","OTHER"),admin,abortKey).statusCode()).isEqualTo(400);assertActive("ASSIGNED");
    }
    @ParameterizedTest @ValueSource(strings={"ASSIGN","ARRIVE","START","OFFER_ACCEPT","time","missingReservation","released"})
    void inconsistentHistoryIsRefusedWithoutRepairOrPartialRelease(String corruption) throws Exception {
        advance("IN_PROGRESS");
        if(corruption.equals("OFFER_ACCEPT"))migration.execute("DELETE FROM taxido.dispatch_offer_audit WHERE new_state='ACCEPTED'");
        else if(corruption.equals("time"))migration.execute("UPDATE taxido.booking_transition_audit SET occurred_at=occurred_at-interval '1 second' WHERE operation='START'");
        else if(corruption.equals("missingReservation")){migration.execute("DELETE FROM taxido.booking_transition_audit WHERE reservation_id IS NOT NULL");migration.execute("DELETE FROM taxido.dispatch_capacity_reservation");}
        else if(corruption.equals("released")){
            assertThatThrownBy(()->runtime.execute("UPDATE taxido.dispatch_capacity_reservation SET status='RELEASED',released_at=created_at")).isInstanceOf(org.springframework.dao.DataAccessException.class);
            doAnswer(i->BookingReceiptTestFixtures.legacyReleased(i.callRealMethod())).when(offers).bookingReservation(any());
        }
        else migration.update("DELETE FROM taxido.booking_transition_audit WHERE operation=?",corruption);
        var response=abort(admin);assertThat(response.statusCode()).isEqualTo(409);assertThat(tree(response).get("code").asString()).isEqualTo("RECOVERY_STATE_INCONSISTENT");assertThat(adminRead(admin).statusCode()).isEqualTo(409);assertThat(bookingState()).isEqualTo("IN_PROGRESS");assertThat(abortedTime()).isNull();assertThat(countAbort()).isZero();assertThat(count("dispatch_capacity_release_audit")).isZero();
    }
    @Test void retryValidatesHistoricalReleaseProofInsteadOfOnlyAbortedStatus() throws Exception {
        assertThat(abort(admin).statusCode()).isEqualTo(200);var original=abortedTime();org.mockito.Mockito.doReturn(false).when(offers).abortReleaseConfirmed(any(),any(),any(),any());assertThat(abort(admin).statusCode()).isEqualTo(409);assertThat(abortedTime()).isEqualTo(original);assertAborted("ASSIGNED");
    }
    @ParameterizedTest @ValueSource(strings={"release","bookingAudit","dispatchAudit"})
    void failureAfterEachRealWriteRollsBackStateDecisionAndCapacity(String operation) throws Exception {
        advance("IN_PROGRESS");String original=snapshot(),reserved=capacity();var once=new AtomicBoolean();org.mockito.stubbing.Answer<Object> fault=i->{var result=i.callRealMethod();if(once.compareAndSet(false,true))throw failure();return result;};
        if(operation.equals("release"))doAnswer(fault).when(offers).releaseAborted(any(),any());if(operation.equals("bookingAudit"))doAnswer(fault).when(bookingRepository).abortAudit(any(),any(),any());if(operation.equals("dispatchAudit"))doAnswer(fault).when(offers).abortReleaseAudit(any(),any(),any(),any());
        var failed=abort(admin);assertThat(failed.statusCode()).isEqualTo(503);assertThat(failed.body()).doesNotContain("sensitive","SQL",abortKey,admin.token());assertActive("IN_PROGRESS");assertThat(snapshot()).isEqualTo(original);assertThat(capacity()).isEqualTo(reserved);assertThat(abort(admin).statusCode()).isEqualTo(200);assertAborted("IN_PROGRESS");
    }
    @Test void noAffectedReleaseRowRollsBackDecisionAndLeavesKeyReusable() throws Exception {
        org.mockito.Mockito.doReturn(false).when(offers).releaseAborted(any(),any());assertThat(abort(admin).statusCode()).isEqualTo(409);assertActive("ASSIGNED");org.mockito.Mockito.doCallRealMethod().when(offers).releaseAborted(any(),any());assertThat(abort(admin).statusCode()).isEqualTo(200);assertAborted("ASSIGNED");
    }
    @ParameterizedTest @ValueSource(strings={"ASSIGNED","ARRIVED","IN_PROGRESS"})
    void clockCannotAbortBeforeLastConfirmedFactButMayUseSameInstant(String phase) throws Exception {
        advance(phase);Instant last=phase.equals("IN_PROGRESS")?startedTime():phase.equals("ARRIVED")?arrivalTime():offers.bookingReservation(UUID.fromString(bookingId)).orElseThrow().createdAt();clock.now=last.minusNanos(1000);assertThat(abort(admin).statusCode()).isEqualTo(409);assertActive(phase);clock.now=last;assertThat(abort(admin).statusCode()).isEqualTo(200);assertThat(abortedTime()).isEqualTo(last);assertAborted(phase);
    }
    @ParameterizedTest @ValueSource(strings={"sameAdmin","differentAdmins"})
    void parallelAdminRequestsProduceOneDecisionAndOneRelease(String actors) throws Exception {
        Actor second=actors.equals("sameAdmin")?admin:seed("admin2@example.test","ADMIN",passwords.encode(PASSWORD));var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var pid=new java.util.concurrent.atomic.AtomicInteger();holdAbort(entered,release,pid);
        try(var pool=Executors.newFixedThreadPool(2)){
            var first=pool.submit(()->abort(admin));assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();var next=pool.submit(()->abort(second));try{awaitBlockedBy(pid.get());assertThat(migration.queryForObject("SELECT status FROM taxido.booking WHERE id=?",String.class,UUID.fromString(bookingId))).isEqualTo("ASSIGNED");}finally{release.countDown();}
            var a=first.get(10,TimeUnit.SECONDS);var b=next.get(10,TimeUnit.SECONDS);assertThat(a.statusCode()).isEqualTo(200);assertThat(b.statusCode()).isEqualTo(actors.equals("sameAdmin")?200:409);if(actors.equals("sameAdmin"))assertThat(b.body()).isEqualTo(a.body());
        }finally{release.countDown();}assertAborted("ASSIGNED");
    }
    @ParameterizedTest @ValueSource(strings={"abort","complete"})
    void abortAndCompleteCannotBothBecomeTerminalFacts(String winner) throws Exception {
        advance("IN_PROGRESS");var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var pid=new java.util.concurrent.atomic.AtomicInteger();if(winner.equals("abort"))holdAbort(entered,release,pid);else holdComplete(entered,release,pid);
        try(var pool=Executors.newFixedThreadPool(2)){
            var first=pool.submit(()->winner.equals("abort")?abort(admin):complete(driver));assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();var next=pool.submit(()->winner.equals("abort")?complete(driver):abort(admin));try{awaitBlockedBy(pid.get());}finally{release.countDown();}
            assertThat(first.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(200);assertThat(next.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(409);
        }finally{release.countDown();}if(winner.equals("abort")){assertAborted("IN_PROGRESS");assertThat(completedTime()).isNull();}else{assertCompleted();assertThat(abortedTime()).isNull();}assertThat(count("dispatch_capacity_release_audit")).isEqualTo(1);
    }
    @ParameterizedTest @ValueSource(strings={"abort","driver"})
    void abortAndStartRecordOnlyTheTransitionsThatActuallyWon(String winner) throws Exception {
        advance("ARRIVED");var arrived=arrivalTime();var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var pid=new java.util.concurrent.atomic.AtomicInteger();
        if(winner.equals("abort"))holdAbort(entered,release,pid);else doAnswer(i->{i.callRealMethod();pauseTransaction(entered,release,pid);return null;}).when(bookingRepository).startAudit(any(),any(),any(),any(),any());
        try(var pool=Executors.newFixedThreadPool(2)){
            var first=pool.submit(()->winner.equals("abort")?abort(admin):start(driver));assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();var next=pool.submit(()->winner.equals("abort")?start(driver):abort(admin));try{awaitBlockedBy(pid.get());}finally{release.countDown();}
            assertThat(first.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(200);assertThat(next.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(winner.equals("abort")?404:200);
        }finally{release.countDown();}assertThat(arrivalTime()).isEqualTo(arrived);assertAborted(winner.equals("abort")?"ARRIVED":"IN_PROGRESS");if(winner.equals("abort"))assertThat(startedTime()).isNull();else assertThat(startedTime()).isNotNull();
    }
    @ParameterizedTest @ValueSource(strings={"abort","driver"})
    void abortAndArrivalPreserveChronologicalHistoryInEitherOrder(String winner) throws Exception {
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var pid=new java.util.concurrent.atomic.AtomicInteger();
        if(winner.equals("abort"))holdAbort(entered,release,pid);else doAnswer(i->{i.callRealMethod();pauseTransaction(entered,release,pid);return null;}).when(bookingRepository).arrivalAudit(any(),any(),any(),any(),any());
        try(var pool=Executors.newFixedThreadPool(2)){
            var first=pool.submit(()->winner.equals("abort")?abort(admin):arrive(driver));assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();var next=pool.submit(()->winner.equals("abort")?arrive(driver):abort(admin));try{awaitBlockedBy(pid.get());}finally{release.countDown();}
            assertThat(first.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(200);assertThat(next.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(winner.equals("abort")?404:200);
        }finally{release.countDown();}assertAborted(winner.equals("abort")?"ASSIGNED":"ARRIVED");if(winner.equals("abort"))assertThat(arrivalTime()).isNull();else assertThat(arrivalTime()).isNotNull();assertThat(startedTime()).isNull();
    }
    @ParameterizedTest @ValueSource(strings={"abort","accept"})
    void newAcceptanceOfSameDriverCannotUseUncommittedRelease(String winner) throws Exception {
        String another=anotherBooking();var nextOffer=dispatch.offer(UUID.fromString(another),driverId);var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var pid=new java.util.concurrent.atomic.AtomicInteger();
        if(winner.equals("abort"))holdAbort(entered,release,pid);else doAnswer(i->{var result=i.callRealMethod();pauseTransaction(entered,release,pid);return result;}).when(offers).occupied(any(),any());
        try(var pool=Executors.newFixedThreadPool(2)){
            var first=pool.submit(()->winner.equals("abort")?abort(admin):accept(nextOffer.offerId(),driver));assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();var next=pool.submit(()->winner.equals("abort")?accept(nextOffer.offerId(),driver):abort(admin));
            try{awaitBlockedBy(pid.get());assertThat(migration.queryForObject("SELECT count(*) FROM taxido.dispatch_capacity_reservation WHERE status='ACTIVE'",Integer.class)).isEqualTo(1);}finally{release.countDown();}
            assertThat(first.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(winner.equals("abort")?200:409);assertThat(next.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(200);
        }finally{release.countDown();}if(winner.equals("accept"))assertThat(accept(nextOffer.offerId(),driver).statusCode()).isEqualTo(200);assertAborted("ASSIGNED");assertThat(tree(active(driver)).get("bookingId").asString()).isEqualTo(another);assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.dispatch_capacity_reservation WHERE status='ACTIVE'",Integer.class)).isEqualTo(1);
    }
    @ParameterizedTest @ValueSource(strings={"abort","accept"})
    void sameVehicleAcceptanceByAnotherDriverWaitsForAbortCommit(String winner) throws Exception {
        Actor second=seed("second@example.test","DRIVER",passwords.encode(PASSWORD));UUID secondId=readyDriver(second,"BA456CD");withAdmin(()->{drivers.endAssignment(driverId);drivers.endAssignment(secondId);drivers.assignVehicle(secondId,vehicleId);return null;});String another=anotherBooking();var nextOffer=dispatch.offer(UUID.fromString(another),secondId);
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var pid=new java.util.concurrent.atomic.AtomicInteger();if(winner.equals("abort"))holdAbort(entered,release,pid);else doAnswer(i->{var result=i.callRealMethod();pauseTransaction(entered,release,pid);return result;}).when(offers).occupied(any(),any());
        try(var pool=Executors.newFixedThreadPool(2)){
            var first=pool.submit(()->winner.equals("abort")?abort(admin):accept(nextOffer.offerId(),second));assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();var next=pool.submit(()->winner.equals("abort")?accept(nextOffer.offerId(),second):abort(admin));try{awaitBlockedBy(pid.get());assertThat(migration.queryForObject("SELECT count(*) FROM taxido.dispatch_capacity_reservation WHERE vehicle_id=? AND status='ACTIVE'",Integer.class,vehicleId)).isEqualTo(1);}finally{release.countDown();}
            assertThat(first.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(winner.equals("abort")?200:409);assertThat(next.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(200);
        }finally{release.countDown();}if(winner.equals("accept"))assertThat(accept(nextOffer.offerId(),second).statusCode()).isEqualTo(200);assertAborted("ASSIGNED");assertThat(tree(active(second)).get("vehicleId").asString()).isEqualTo(vehicleId.toString());
    }
    @ParameterizedTest @ValueSource(strings={"abort","suspend"})
    void suspensionAndRecoverySerializeWithoutReactivatingDriver(String winner) throws Exception {
        advance("IN_PROGRESS");var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var pid=new java.util.concurrent.atomic.AtomicInteger();if(winner.equals("abort"))holdAbort(entered,release,pid);
        Callable<Integer> suspend=()->withAdmin(()->new org.springframework.transaction.support.TransactionTemplate(transactions).execute(s->{drivers.suspend(driverId,"Isolated test");if(winner.equals("suspend"))pauseTransaction(entered,release,pid);return 0;}));
        try(var pool=Executors.newFixedThreadPool(2)){
            if(winner.equals("abort")){var first=pool.submit(()->abort(admin));assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();var next=pool.submit(suspend);try{awaitBlockedBy(pid.get());}finally{release.countDown();}assertThat(first.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(200);next.get(10,TimeUnit.SECONDS);}
            else{var first=pool.submit(suspend);assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();var next=pool.submit(()->abort(admin));try{awaitBlockedBy(pid.get());}finally{release.countDown();}first.get(10,TimeUnit.SECONDS);assertThat(next.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(200);}
        }finally{release.countDown();}assertAborted("IN_PROGRESS");assertThat(runtime.queryForObject("SELECT approval_status FROM taxido.driver_profile WHERE id=?",String.class,driverId)).isEqualTo("SUSPENDED");assertThat(runtime.queryForObject("SELECT online FROM taxido.driver_profile WHERE id=?",Boolean.class,driverId)).isFalse();assertThat(abort(admin).statusCode()).isEqualTo(200);
    }
    @ParameterizedTest @ValueSource(strings={"abort","vehicle"})
    void vehicleDeactivationAndRecoveryUseOriginalVehicleLockWithoutReapproval(String winner) throws Exception {
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var pid=new java.util.concurrent.atomic.AtomicInteger();if(winner.equals("abort"))holdAbort(entered,release,pid);
        Callable<Integer> change=()->withAdmin(()->new org.springframework.transaction.support.TransactionTemplate(transactions).execute(s->{vehicles.setActive(vehicleId,false);if(winner.equals("vehicle"))pauseTransaction(entered,release,pid);return 0;}));
        try(var pool=Executors.newFixedThreadPool(2)){
            if(winner.equals("abort")){var first=pool.submit(()->abort(admin));assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();var next=pool.submit(change);try{awaitBlockedBy(pid.get());}finally{release.countDown();}assertThat(first.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(200);next.get(10,TimeUnit.SECONDS);}
            else{var first=pool.submit(change);assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();var next=pool.submit(()->abort(admin));try{awaitBlockedBy(pid.get());}finally{release.countDown();}first.get(10,TimeUnit.SECONDS);assertThat(next.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(200);}
        }finally{release.countDown();}assertAborted("ASSIGNED");assertThat(vehicles.eligibility(vehicleId).active()).isFalse();
    }
    @ParameterizedTest @ValueSource(strings={"abort","assignment"})
    void assignmentChangeAndAbortCannotRedirectHistoricalCapacity(String winner) throws Exception {
        UUID replacement=createActiveVehicle("BA789EF");var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var pid=new java.util.concurrent.atomic.AtomicInteger();if(winner.equals("abort"))holdAbort(entered,release,pid);
        Callable<Integer> change=()->withAdmin(()->new org.springframework.transaction.support.TransactionTemplate(transactions).execute(s->{drivers.endAssignment(driverId);drivers.assignVehicle(driverId,replacement);if(winner.equals("assignment"))pauseTransaction(entered,release,pid);return 0;}));
        try(var pool=Executors.newFixedThreadPool(2)){
            if(winner.equals("abort")){var first=pool.submit(()->abort(admin));assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();var next=pool.submit(change);try{awaitBlockedBy(pid.get());}finally{release.countDown();}assertThat(first.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(200);next.get(10,TimeUnit.SECONDS);}
            else{var first=pool.submit(change);assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();var next=pool.submit(()->abort(admin));try{awaitBlockedBy(pid.get());}finally{release.countDown();}first.get(10,TimeUnit.SECONDS);assertThat(next.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(200);}
        }finally{release.countDown();}assertAborted("ASSIGNED");assertThat(drivers.dispatchCandidate(driverId).vehicleId()).isEqualTo(replacement);assertThat(offers.bookingReservation(UUID.fromString(bookingId)).orElseThrow().vehicleId()).isEqualTo(vehicleId);
    }
    @Test void fleetActivityMayCommitDuringAbortAndNoLateFleetGateIsAcquired() throws Exception {
        String fleetId=attachFleet();var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var pid=new java.util.concurrent.atomic.AtomicInteger();holdAbort(entered,release,pid);
        try(var pool=Executors.newSingleThreadExecutor()){
            var first=pool.submit(()->abort(admin));assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();try{assertThat(post("/api/v1/admin/fleets/"+fleetId+"/activity",Map.of("active",false,"reason","Isolated test"),admin,null).statusCode()).isEqualTo(200);}finally{release.countDown();}assertThat(first.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(200);
        }finally{release.countDown();}assertAborted("ASSIGNED");assertThat(drivers.dispatchCandidate(driverId).eligible()).isFalse();assertThat(abort(admin).statusCode()).isEqualTo(200);
    }
    @Test void abortDoesNotNeedFleetGateEvenWhenExclusiveChangeAlreadyHoldsIt() throws Exception {
        try(var connection=java.sql.DriverManager.getConnection(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD)){
            connection.setAutoCommit(false);try(var statement=connection.prepareStatement("SELECT pg_advisory_xact_lock(?)")){statement.setLong(1,812442901376L);statement.execute();}try{assertThat(abort(admin).statusCode()).isEqualTo(200);}finally{connection.rollback();}
        }assertAborted("ASSIGNED");
    }
    @ParameterizedTest @ValueSource(strings={"account","role","session"})
    void adminPermissionIsRecheckedAfterActualAccountLockWait(String change) throws Exception {
        try(var connection=java.sql.DriverManager.getConnection(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD);var pool=Executors.newSingleThreadExecutor()){
            connection.setAutoCommit(false);int pid;try(var statement=connection.prepareStatement("SELECT pg_backend_pid(),id FROM taxido.identity_account WHERE id=? FOR NO KEY UPDATE")){statement.setObject(1,admin.id());try(var rs=statement.executeQuery()){assertThat(rs.next()).isTrue();pid=rs.getInt(1);}}
            var pending=pool.submit(()->abort(admin));try{awaitBlockedBy(pid);String sql=switch(change){case "account"->"UPDATE taxido.identity_account SET state='DISABLED' WHERE id=?";case "role"->"DELETE FROM taxido.identity_account_role WHERE account_id=? AND role='ADMIN'";default->"UPDATE taxido.identity_session SET revoked_at=now() WHERE account_id=?";};try(var statement=connection.prepareStatement(sql)){statement.setObject(1,admin.id());statement.executeUpdate();}connection.commit();}finally{connection.rollback();}assertThat(pending.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(403);
        }assertActive("ASSIGNED");
    }
    @Test void adminWhoIsAlsoOriginalDriverUsesOneAccountLockAndStillActsAsAdmin() throws Exception {
        migration.update("INSERT INTO taxido.identity_account_role(account_id,role) VALUES (?,'ADMIN')",driver.id());assertThat(abort(driver).statusCode()).isEqualTo(200);assertAborted("ASSIGNED");assertThat(runtime.queryForObject("SELECT actor_account_id FROM taxido.booking_transition_audit WHERE operation='ABORT'",UUID.class)).isEqualTo(driver.id());
    }
    @Test void workersCancelAndDriverMutationsCannotReactivateAbortedRide() throws Exception {
        advance("IN_PROGRESS");assertThat(abort(admin).statusCode()).isEqualTo(200);var time=abortedTime();clock.now=clock.now.plusSeconds(601);assertThat(bookings.expireDueBatch()).isZero();assertThat(dispatch.reconcileBatch()).isZero();assertThat(start(driver).statusCode()).isEqualTo(404);assertThat(arrive(driver).statusCode()).isEqualTo(404);assertThat(complete(driver).statusCode()).isEqualTo(409);assertThat(post(API+"/"+bookingId+"/cancel",Map.of(),customer,null).statusCode()).isEqualTo(409);assertThat(abortedTime()).isEqualTo(time);assertAborted("IN_PROGRESS");
    }
    @Test void v17RejectsPartialAbortInvalidTimesAndTerminalRegressionAtCommit() throws Exception {
        advance("IN_PROGRESS");assertThat(flyway.info().current().getVersion().toString()).isEqualTo("30");assertThat(flyway.validateWithResult().validationSuccessful).isTrue();assertThat(flyway.migrate().migrationsExecuted).isZero();
        for(String sql:List.of("UPDATE taxido.booking SET status='ABORTED'","UPDATE taxido.booking SET status='ABORTED',aborted_at='infinity'","UPDATE taxido.booking SET status='ABORTED',aborted_at=started_at-interval '1 second'","UPDATE taxido.booking SET status='ABORTED',aborted_at=started_at","UPDATE taxido.dispatch_capacity_reservation SET status='RELEASED',released_at=created_at,release_reason='RIDE_ABORTED'","UPDATE taxido.dispatch_capacity_reservation SET status='RELEASED',released_at=created_at,release_reason='OTHER'"))assertThatThrownBy(()->runtime.execute(sql)).isInstanceOf(DataAccessException.class);
        assertActive("IN_PROGRESS");assertThat(abort(admin).statusCode()).isEqualTo(200);
        for(String sql:List.of("UPDATE taxido.booking SET status='IN_PROGRESS'","UPDATE taxido.booking SET status='COMPLETED',completed_at=aborted_at","UPDATE taxido.booking SET aborted_at=aborted_at+interval '1 second'","UPDATE taxido.booking SET started_at=started_at+interval '1 second'","UPDATE taxido.booking SET arrived_at=arrived_at+interval '1 second'","UPDATE taxido.dispatch_capacity_reservation SET status='ACTIVE',released_at=NULL,release_reason=NULL","UPDATE taxido.dispatch_capacity_reservation SET release_reason='RIDE_COMPLETED'","UPDATE taxido.dispatch_capacity_reservation SET released_at=released_at+interval '1 second'"))assertThatThrownBy(()->runtime.execute(sql)).isInstanceOf(DataAccessException.class);assertAborted("IN_PROGRESS");
    }
    @ParameterizedTest @ValueSource(strings={"UPDATE taxido.booking SET quote_snapshot=quote_snapshot","UPDATE taxido.booking SET contact_name=contact_name","UPDATE taxido.booking SET created_at=created_at","UPDATE taxido.dispatch_capacity_reservation SET driver_id=driver_id","UPDATE taxido.dispatch_capacity_reservation SET vehicle_id=vehicle_id","UPDATE taxido.dispatch_capacity_reservation SET accepted_offer_id=accepted_offer_id","UPDATE taxido.dispatch_capacity_reservation SET created_at=created_at","UPDATE taxido.booking_transition_audit SET note=note","UPDATE taxido.booking_transition_audit SET idempotency_key_hash=idempotency_key_hash","UPDATE taxido.booking_transition_audit SET request_hash=request_hash","UPDATE taxido.dispatch_capacity_release_audit SET decision_id=decision_id","DELETE FROM taxido.booking_transition_audit","DELETE FROM taxido.dispatch_capacity_release_audit","DELETE FROM taxido.dispatch_capacity_reservation","TRUNCATE taxido.booking_transition_audit","ALTER TABLE taxido.booking ADD bad integer","ALTER TABLE taxido.booking DISABLE TRIGGER booking_completion_guard"})
    void runtimeCannotRewriteHistoryIdentityIdempotencyOrSchema(String sql) throws Exception {
        assertThat(abort(admin).statusCode()).isEqualTo(200);assertThatThrownBy(()->runtime.execute(sql)).isInstanceOf(DataAccessException.class);assertAborted("ASSIGNED");
    }
    @Test void crossedAdminAndDriverAccountsForTwoRidesUseTheSameDeterministicOrder() throws Exception {
        Actor secondAdmin=seed("second-admin-driver@example.test","DRIVER",passwords.encode(PASSWORD));UUID adminDriver=readyDriver(secondAdmin,"BA456CD");for(Actor actor:List.of(driver,secondAdmin))migration.update("INSERT INTO taxido.identity_account_role(account_id,role) VALUES (?,'ADMIN')",actor.id());String secondBooking=anotherBooking();var secondOffer=dispatch.offer(UUID.fromString(secondBooking),adminDriver);assertThat(accept(secondOffer.offerId(),secondAdmin).statusCode()).isEqualTo(200);
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var pid=new java.util.concurrent.atomic.AtomicInteger();var once=new AtomicBoolean();doAnswer(i->{i.callRealMethod();if(once.compareAndSet(false,true))pauseTransaction(entered,release,pid);return null;}).when(offers).abortReleaseAudit(any(),any(),any(),any());
        try(var pool=Executors.newFixedThreadPool(2)){
            var first=pool.submit(()->abort(secondAdmin));assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();var next=pool.submit(()->post("/api/v1/admin/bookings/"+secondBooking+"/abort",Map.of("reasonCode","OTHER"),driver,key()));try{awaitBlockedBy(pid.get());}finally{release.countDown();}assertThat(first.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(200);assertThat(next.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(200);
        }finally{release.countDown();}assertAborted("ASSIGNED");assertThat(runtime.queryForObject("SELECT status FROM taxido.booking WHERE id=?",String.class,UUID.fromString(secondBooking))).isEqualTo("ABORTED");assertThat(count("dispatch_capacity_release_audit")).isEqualTo(2);
    }
    @ParameterizedTest @ValueSource(strings={"ASSIGNED","ARRIVED","IN_PROGRESS","COMPLETED","historicalAborted"})
    void v16ToV17PreservesExistingFactsIncludingCompletedReleaseReceipts(String history) throws Exception {
        if(history.equals("ARRIVED"))advance("ARRIVED");if(history.equals("IN_PROGRESS") || history.equals("COMPLETED"))advance("IN_PROGRESS");if(history.equals("COMPLETED"))assertThat(complete(driver).statusCode()).isEqualTo(200);
        String database="recovery_upgrade_"+UUID.randomUUID().toString().replace("-","");var bootstrap=new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword()));bootstrap.execute("CREATE DATABASE "+database+" OWNER taxido_migration");String url="jdbc:postgresql://"+POSTGRES.getHost()+":"+POSTGRES.getMappedPort(5432)+"/"+database;
        try{
            var source=new DriverManagerDataSource(url,"taxido_migration",MIGRATION_PASSWORD);var old=new JdbcTemplate(source);old.execute("CREATE SCHEMA taxido AUTHORIZATION taxido_migration");old.execute("GRANT USAGE ON SCHEMA taxido TO taxido_app");Flyway.configure().dataSource(url,"taxido_migration",MIGRATION_PASSWORD).defaultSchema("taxido").createSchemas(false).target("16").load().migrate();
            new org.springframework.transaction.support.TransactionTemplate(new org.springframework.jdbc.datasource.DataSourceTransactionManager(source)).execute(status->{
                for(String table:List.of("identity_account","identity_account_role","identity_credentials","identity_session","customer_profile","driver_profile","vehicle","driver_vehicle_assignment","pricing_tariff_version","pricing_quote","booking","booking_stop","dispatch_offer","dispatch_offer_audit","dispatch_capacity_reservation","booking_transition_audit","dispatch_capacity_release_audit","booking_creation_idempotency")){
                    String rows=migration.queryForObject("SELECT json_agg(t)::text FROM taxido."+table+" t",String.class);if(rows!=null){String columns=String.join(",",old.queryForList("SELECT column_name FROM information_schema.columns WHERE table_schema='taxido' AND table_name=? AND is_generated='NEVER' ORDER BY ordinal_position",String.class,table));String projection=table.equals("dispatch_capacity_reservation")?columns.replace("status","'ACTIVE'").replace("released_at","NULL::timestamptz").replace("release_reason","NULL::varchar"):columns;old.update("INSERT INTO taxido."+table+"("+columns+") SELECT "+projection+" FROM json_populate_recordset(NULL::taxido."+table+",CAST(? AS json))",rows);}
                }if(history.equals("COMPLETED"))old.update("UPDATE taxido.dispatch_capacity_reservation SET status='RELEASED',released_at=?,release_reason='RIDE_COMPLETED'",java.sql.Timestamp.from(completedTime()));return null;
            });
            if(history.equals("historicalAborted"))old.execute("UPDATE taxido.booking SET status='ABORTED'");
            var historical=new LinkedHashMap<String,List<String>>();for(String table:List.of("booking","booking_stop","booking_transition_audit","dispatch_offer","dispatch_offer_audit","dispatch_capacity_reservation","dispatch_capacity_release_audit","driver_vehicle_assignment","pricing_quote"))historical.put(table,old.queryForList("SELECT to_jsonb(t)::text FROM taxido."+table+" t ORDER BY id",String.class));
            var upgraded=Flyway.configure().dataSource(url,"taxido_migration",MIGRATION_PASSWORD).defaultSchema("taxido").createSchemas(false).target("17").load();assertThat(upgraded.migrate().migrationsExecuted).isEqualTo(1);assertThat(upgraded.validateWithResult().validationSuccessful).isTrue();assertThat(upgraded.migrate().migrationsExecuted).isZero();
            for(var entry:historical.entrySet()){
                String row=switch(entry.getKey()){case "booking"->"(to_jsonb(t)-'aborted_at'-'capacity_released_at'-'abort_audit_booking_id'-'abort_audit_operation')";case "booking_transition_audit"->"(to_jsonb(t)-'driver_actor_account_id'-'note'-'idempotency_key_hash'-'request_hash'-'abort_reservation_status'-'abort_release_reason')";case "dispatch_capacity_release_audit"->"(to_jsonb(t)-'driver_actor_account_id'-'actor_type'-'decision_id')";default->"to_jsonb(t)";};assertThat(old.queryForList("SELECT "+row+"::text FROM taxido."+entry.getKey()+" t ORDER BY id",String.class)).isEqualTo(entry.getValue());
            }
            assertThat(old.queryForObject("SELECT aborted_at FROM taxido.booking",java.sql.Timestamp.class)).isNull();assertThat(old.queryForObject("SELECT count(*) FROM taxido.booking_transition_audit WHERE operation='ABORT'",Integer.class)).isZero();
            if(history.equals("COMPLETED")){assertThat(old.queryForObject("SELECT booking_status FROM taxido.dispatch_capacity_release_audit",String.class)).isEqualTo("COMPLETED");assertThat(old.queryForObject("SELECT actor_type FROM taxido.dispatch_capacity_release_audit",String.class)).isEqualTo("DRIVER");}
        }finally{bootstrap.execute("DROP DATABASE "+database);}
    }
    private void advance(String phase) throws Exception {
        if(phase.equals("ARRIVED") || phase.equals("IN_PROGRESS")){assertThat(arrive(driver).statusCode()).isEqualTo(200);clock.now=clock.now.plusSeconds(7);}if(phase.equals("IN_PROGRESS")){assertThat(start(driver).statusCode()).isEqualTo(200);clock.now=clock.now.plusSeconds(11);}
    }
    private void holdAbort(CountDownLatch entered,CountDownLatch release,java.util.concurrent.atomic.AtomicInteger pid){doAnswer(i->{i.callRealMethod();pauseTransaction(entered,release,pid);return null;}).when(offers).abortReleaseAudit(any(),any(),any(),any());}
    private String abortPath(){return "/api/v1/admin/bookings/"+bookingId+"/abort";}
    private HttpResponse<String> abort(Actor actor)throws Exception{return abort(actor,"DRIVER_UNAVAILABLE",null,abortKey);}
    private HttpResponse<String> abort(Actor actor,String reason,String note,String key)throws Exception{var body=new LinkedHashMap<String,Object>();body.put("reasonCode",reason);if(note!=null)body.put("note",note);return post(abortPath(),body,actor,key);}
    private HttpResponse<String> adminRead(Actor actor)throws Exception{return getPath("/api/v1/admin/bookings/"+bookingId,actor);}
    private Instant abortedTime(){return runtime.queryForObject("SELECT aborted_at FROM taxido.booking WHERE id=?",(rs,row)->rs.getTimestamp(1)==null?null:rs.getTimestamp(1).toInstant(),UUID.fromString(bookingId));}
    private String capacityIdentity(){return runtime.queryForObject("SELECT (to_jsonb(r)-'status'-'released_at'-'release_reason'-'release_audit_reservation_id')::text FROM taxido.dispatch_capacity_reservation r WHERE booking_id=?",String.class,UUID.fromString(bookingId));}
    private int countAbort(){return runtime.queryForObject("SELECT count(*) FROM taxido.booking_transition_audit WHERE booking_id=? AND operation='ABORT'",Integer.class,UUID.fromString(bookingId));}
    private void assertActive(String phase){assertThat(bookingState()).isEqualTo(phase);assertThat(abortedTime()).isNull();assertThat(completedTime()).isNull();assertThat(countAbort()).isZero();var r=offers.bookingReservation(UUID.fromString(bookingId)).orElseThrow();assertThat(r.status()).isEqualTo("ACTIVE");assertThat(r.releasedAt()).isNull();assertThat(r.releaseReason()).isNull();assertThat(count("dispatch_capacity_release_audit")).isZero();}
    private void assertAborted(String phase){assertThat(bookingState()).isEqualTo("ABORTED");assertThat(abortedTime()).isNotNull();assertThat(completedTime()).isNull();assertThat(countAbort()).isEqualTo(1);assertThat(runtime.queryForObject("SELECT previous_state FROM taxido.booking_transition_audit WHERE booking_id=? AND operation='ABORT'",String.class,UUID.fromString(bookingId))).isEqualTo(phase);var r=offers.bookingReservation(UUID.fromString(bookingId)).orElseThrow();assertThat(r.status()).isEqualTo("RELEASED");assertThat(r.releaseReason()).isEqualTo("RIDE_ABORTED");assertThat(r.releasedAt()).isEqualTo(abortedTime());assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.dispatch_capacity_release_audit WHERE booking_id=?",Integer.class,UUID.fromString(bookingId))).isEqualTo(1);assertThat(runtime.queryForObject("SELECT occurred_at FROM taxido.dispatch_capacity_release_audit WHERE booking_id=?",java.sql.Timestamp.class,UUID.fromString(bookingId)).toInstant()).isEqualTo(abortedTime());}
    private void invalidateAdmin(String change){if(change.equals("account"))migration.update("UPDATE taxido.identity_account SET state='DISABLED' WHERE id=?",admin.id());if(change.equals("role"))migration.update("DELETE FROM taxido.identity_account_role WHERE account_id=? AND role='ADMIN'",admin.id());if(change.equals("session"))migration.update("UPDATE taxido.identity_session SET revoked_at=now() WHERE account_id=?",admin.id());if(change.equals("expired"))migration.update("UPDATE taxido.identity_session SET expires_at=created_at+interval '1 microsecond' WHERE account_id=?",admin.id());}
    private void holdComplete(CountDownLatch entered,CountDownLatch release,java.util.concurrent.atomic.AtomicInteger pid) {
        doAnswer(i->{i.callRealMethod();pauseTransaction(entered,release,pid);return null;}).when(offers).releaseAudit(any(),any(),any());
    }
    private String completePath(){return "/api/v1/drivers/me/bookings/"+bookingId+"/complete";}
    private HttpResponse<String> complete(Actor actor)throws Exception{return post(completePath(),Map.of(),actor,null);}
    private Instant completedTime(){return runtime.queryForObject("SELECT completed_at FROM taxido.booking WHERE id=?",(rs,row)->rs.getTimestamp(1)==null?null:rs.getTimestamp(1).toInstant(),UUID.fromString(bookingId));}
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
    private String snapshot(){return runtime.queryForObject("SELECT (to_jsonb(b)-'status'-'aborted_at'-'abort_audit_booking_id'-'abort_audit_operation'-'capacity_released_at')::text FROM taxido.booking b WHERE id=?",String.class,UUID.fromString(bookingId));}
    private String capacity(){return runtime.queryForObject("SELECT to_jsonb(r)::text FROM taxido.dispatch_capacity_reservation r",String.class);}
    private String assignment(){return runtime.queryForObject("SELECT jsonb_agg(to_jsonb(a) ORDER BY id)::text FROM taxido.driver_vehicle_assignment a",String.class);}
    private HttpResponse<String> accept(UUID id,Actor actor)throws Exception{return post(OFFERS+"/"+id+"/accept",Map.of(),actor,null);}
    private eu.taxido.backend.dispatch.application.OfferView offer(){return dispatch.offer(UUID.fromString(bookingId),driverId);}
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
