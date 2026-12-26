package eu.taxido.backend;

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

/** RIDE-INTEGRITY-01: adversarial and legitimate rides over real HTTP and PostgreSQL. */
@Testcontainers
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles("test")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import({RideIntegrityIntegrationTest.Configuration.class,GoPayTestConfiguration.class})
class RideIntegrityIntegrationTest {
    private static final String PASSWORD="Booking-integration-password",APP_PASSWORD=UUID.randomUUID().toString(),MIGRATION_PASSWORD=UUID.randomUUID().toString();
    private static final String API="/api/v1/bookings",TARIFFS="/api/v1/admin/pricing/tariffs";
    private static final GoogleRoutesMock ROUTING=new GoogleRoutesMock();
    @Container static final PostgreSQLContainer POSTGRES=new PostgisTestContainer()
            .withDatabaseName("taxido_dispatch_test").withUsername("test_bootstrap").withPassword(UUID.randomUUID().toString())
            .withEnv("TAXIDO_DB_APP_PASSWORD",APP_PASSWORD).withEnv("TAXIDO_DB_MIGRATION_PASSWORD",MIGRATION_PASSWORD)
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/00-bootstrap.sh").toAbsolutePath()),"/docker-entrypoint-initdb.d/00-bootstrap.sh")
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/bootstrap.sql").toAbsolutePath()),"/opt/taxido/bootstrap.sql");
    @DynamicPropertySource static void configure(DynamicPropertyRegistry registry) throws Exception {
        var flyway=Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD).defaultSchema("taxido").createSchemas(false).load();
        flyway.migrate();
        registry.add("taxido.dispatch.offers.enabled",()->true);registry.add("taxido.dispatch.automatic.enabled",()->true);registry.add("taxido.dispatch.automatic.provider",()->"DISABLED");registry.add("taxido.dispatch.offers.batch-size",()->2);
        registry.add("taxido.bookings.search.enabled",()->true);registry.add("taxido.bookings.search.timeout",()->"PT10M");
        registry.add("spring.datasource.url",POSTGRES::getJdbcUrl);registry.add("spring.datasource.password",()->APP_PASSWORD);
        registry.add("taxido.earnings.sandbox.enabled",()->true);registry.add("taxido.earnings.sandbox.activation-at",()->"2026-01-01T00:00:00Z");
        registry.add("taxido.earnings.sandbox.policy-version",()->"1");registry.add("taxido.earnings.sandbox.activation-reference",()->"CONTROLLED_INTEGRITY_TEST");
        ROUTING.configure(registry);
    }
    @Autowired private eu.taxido.backend.payments.application.GoPayLifecycle goPayWorker;
    @Autowired private JdbcTemplate runtime;
    @Autowired private PasswordEncoder passwords;
    @Autowired private TokenSecrets tokens;
    @Autowired private WebCookiePolicy cookies;
    @Autowired private ObjectMapper mapper;
    @Autowired private MutableClock clock;
    @Autowired private BookingService bookings;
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
    private double dropoff;
    @BeforeEach void fixture(org.junit.jupiter.api.TestInfo test) throws Exception {
        org.mockito.Mockito.doAnswer(invocation->clock.instant().truncatedTo(java.time.temporal.ChronoUnit.MICROS)).when(offerClock).now();
        migration=new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD));
        migration.execute("TRUNCATE taxido.pricing_tariff_version CASCADE");migration.execute("TRUNCATE taxido.identity_account CASCADE");migration.execute("TRUNCATE taxido.identity_rate_limit");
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
        assertThat(post(TARIFFS+"/"+tariffId+"/activate",null,admin,null).statusCode()).isEqualTo(200);dropoff=test.getTestMethod().orElseThrow().getName().startsWith("veryShort")?48.1008:test.getTestMethod().orElseThrow().getName().startsWith("shortRide")?48.1027:48.4;quote=createQuote(customer,true);
        bookingId=tree(create(quote,key(),customer)).get("bookingId").asString();driverId=readyDriver(driver,"BA123AB");vehicleId=drivers.dispatchCandidate(driverId).vehicleId();
        acceptedOffer=offer().offerId();if(test.getTestMethod().orElseThrow().getName().startsWith("teleport"))gps(48.145,17.1,10);assertThat(accept(acceptedOffer,driver).statusCode()).isEqualTo(200);
    }
    @AfterAll static void stop() throws Exception {ROUTING.close();}

    // Pickup 48.1/17.1, dropoff 48.4/17.4 (about 40 km apart); 0.001 degree of latitude is about 111 m.
    @Test void standardRideIsCapturedOnceWithOneConfirmedEarning() throws Exception {
        gps(48.1,17.1,10);
        ok("arrive",Map.of("mode","STANDARD"));ok("start",Map.of());
        gps(48.25,17.25,10);gps(48.4,17.4,10);
        ok("complete",Map.of());ok("complete",Map.of());
        settle();settle();
        assertCharged();
        assertThat(evidenceSteps()).containsExactly("ACCEPT","ARRIVE","START","COMPLETE");
    }
    @ParameterizedTest @ValueSource(doubles={48.1027,48.1043})
    void manualArrivalForANearbyWaitingPlaceStaysAvailable(double latitude) throws Exception {
        gps(latitude,17.1,10);
        assertThat(tree(command("arrive",Map.of("mode","STANDARD"))).get("code").asString()).isEqualTo("ARRIVAL_OUTSIDE_ZONE");
        ok("arrive",ArrivalFixture.MANUAL);ok("start",Map.of());gps(48.25,17.25,10);ok("complete",Map.of());settle();
        assertCharged();
    }
    @Test void manualArrivalBeyondTheNearbyRadiusIsRejected() throws Exception {
        gps(48.1055,17.1,10);
        assertThat(command("arrive",ArrivalFixture.MANUAL).statusCode()).isEqualTo(409);
        assertThat(bookingState()).isEqualTo("ASSIGNED");
    }
    @Test void manualArrivalFrom100KilometresCannotProduceAPaidRide() throws Exception {
        gps(49.0,17.1,10);
        var arrive=command("arrive",ArrivalFixture.MANUAL);
        var start=command("start",Map.of());
        var complete=command("complete",Map.of());
        settle();
        System.out.println("QA-REPRO arrive="+arrive.statusCode()+" start="+start.statusCode()+" complete="+complete.statusCode()
                +" payment="+paymentRecord()+" earnings="+count("sandbox_driver_earning")+" booking="+bookingState());
        assertThat(arrive.statusCode()).isEqualTo(409);
        assertThat(tree(arrive).get("code").asString()).isEqualTo("ARRIVAL_OUTSIDE_ZONE");
        assertThat(start.statusCode()).isEqualTo(409);assertThat(complete.statusCode()).isEqualTo(409);
        assertThat(paymentRecord()).isEqualTo("AUTHORIZED");
        assertThat(count("sandbox_driver_earning")).isZero();assertThat(captureOperations()).isZero();
        // A stale sample two minutes old does not make 100 km reachable.
        clock.now=clock.now.plusSeconds(120);
        assertThat(command("arrive",ArrivalFixture.MANUAL).statusCode()).isEqualTo(409);
        assertThat(command("arrive",Map.of()).statusCode()).isEqualTo(409);
    }
    @Test void directApiCallsCannotSkipStatesOrSupplyTheirOwnEvidence() throws Exception {
        assertThat(command("start",Map.of()).statusCode()).isEqualTo(409);
        assertThat(command("complete",Map.of()).statusCode()).isEqualTo(409);
        assertThat(command("arrive",Map.of("mode","MANUAL","latitude",48.1,"longitude",17.1)).statusCode()).isEqualTo(400);
        for(var observed:List.of(clock.now.minusSeconds(600),clock.now.plusSeconds(600)))
            assertThat(request("PUT","/api/v1/drivers/me/location",Map.of("latitude",48.1,"longitude",17.1,"accuracyMeters",10,"observedAt",observed),
                    driver.token(),null,null,new LinkedHashMap<>()).statusCode()).isNotEqualTo(200);
        assertThat(bookingState()).isEqualTo("ASSIGNED");
    }
    @Test void instantStartAndCompleteWithoutMovementKeepsTheHoldForReview() throws Exception {
        gps(48.1,17.1,10);
        ok("arrive",ArrivalFixture.MANUAL);ok("start",Map.of());ok("complete",Map.of());settle();settle();
        assertHeld("NO_RIDE_MOVEMENT");
    }
    @Test void veryShortRideIsCharged() throws Exception {
        // Dropoff is about 90 m from pickup.
        gps(48.1,17.1,10);
        ok("arrive",ArrivalFixture.MANUAL);ok("start",Map.of());gps(48.1008,17.1,10);ok("complete",Map.of());settle();
        assertCharged();
    }
    @Test void shortRideOfThreeHundredMetresIsCharged() throws Exception {
        gps(48.1,17.1,10);
        ok("arrive",ArrivalFixture.MANUAL);ok("start",Map.of());gps(48.1027,17.1,10);ok("complete",Map.of());settle();
        assertCharged();
    }
    @Test void customerLeavingEarlyIsCharged() throws Exception {
        gps(48.1,17.1,10);
        ok("arrive",ArrivalFixture.MANUAL);ok("start",Map.of());gps(48.118,17.118,10);ok("complete",Map.of());settle();
        assertCharged();
    }
    @Test void gpsAndInternetOutageDuringTheRideDoesNotBlockPayment() throws Exception {
        gps(48.1,17.1,10);
        ok("arrive",ArrivalFixture.MANUAL);ok("start",Map.of());
        clock.now=clock.now.plusSeconds(600);dropLocation();
        // Offline: the command arrives late and is then repeated because its reply was lost.
        ok("complete",Map.of());ok("complete",Map.of());settle();settle();
        assertCharged();
    }
    @Test void rideWithoutAnyLocationCompletesButIsNotChargedAutomatically() throws Exception {
        dropLocation();
        ok("arrive",ArrivalFixture.MANUAL);ok("start",Map.of());ok("complete",Map.of());settle();
        assertHeld("PRESENCE_UNVERIFIED");
    }
    @Test void locationRestoredAtTheDestinationVerifiesTheRide() throws Exception {
        dropLocation();
        ok("arrive",ArrivalFixture.MANUAL);ok("start",Map.of());gps(48.4,17.4,10);ok("complete",Map.of());settle();
        assertCharged();
    }
    @Test void inaccurateAndStalePositionsStillAllowALegitimateRide() throws Exception {
        gps(48.1047,17.1,90);
        clock.now=clock.now.plusSeconds(90);
        assertThat(tree(command("arrive",Map.of("mode","STANDARD"))).get("code").asString()).isEqualTo("ARRIVAL_GPS_STALE");
        ok("arrive",ArrivalFixture.MANUAL);ok("start",Map.of());gps(48.25,17.25,90);ok("complete",Map.of());settle();
        assertCharged();
    }
    @Test void teleportFromFarAwayToThePickupIsNotChargedAutomatically() throws Exception {
        // Accepted about 5 km away, then "at the pickup" three seconds later.
        gps(48.1,17.1,10);
        ok("arrive",Map.of("mode","STANDARD"));ok("start",Map.of());gps(48.25,17.25,10);ok("complete",Map.of());settle();
        assertHeld("IMPOSSIBLE_MOVEMENT");
    }
    @Test void aCoordinateJumpAfterStartDoesNotBlockPayment() throws Exception {
        gps(48.1,17.1,10);
        ok("arrive",ArrivalFixture.MANUAL);ok("start",Map.of());gps(49.5,17.1,10);ok("complete",Map.of());settle();
        assertCharged();
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void concurrentCompletionMakesOneDecision(boolean moved) throws Exception {
        gps(48.1,17.1,10);
        ok("arrive",ArrivalFixture.MANUAL);ok("start",Map.of());if(moved)gps(48.25,17.25,10);
        try(var pool=java.util.concurrent.Executors.newFixedThreadPool(4)) {
            var calls=new java.util.ArrayList<java.util.concurrent.Future<HttpResponse<String>>>();
            for(int i=0;i<4;i++) calls.add(pool.submit(()->command("complete",Map.of())));
            var bodies=new java.util.HashSet<String>();
            for(var call:calls) {assertThat(call.get().statusCode()).isEqualTo(200);bodies.add(call.get().body());}
            assertThat(bodies).hasSize(1);
            var one=pool.submit(()->goPayWorker.runBatch());var two=pool.submit(()->goPayWorker.runBatch());one.get();two.get();
        }
        settle();
        assertThat(count("sandbox_driver_earning")).isEqualTo(1);
        assertThat(captureOperations()).isEqualTo(moved?1:0);
        assertThat(count("payment_capture_hold")).isEqualTo(moved?0:1);
    }
    @Test void operatorCanCaptureAHeldRideExactlyOnce() throws Exception {
        heldRide();
        assertThat(decide("CAPTURE",customer).statusCode()).isEqualTo(403);
        assertThat(decide("CAPTURE",driver).statusCode()).isEqualTo(403);
        assertThat(post(holdPath(),Map.of("decision","CAPTURE"),admin,null).statusCode()).isEqualTo(400);
        assertThat(decide("CAPTURE",admin).statusCode()).isEqualTo(202);
        assertThat(decide("CAPTURE",admin).statusCode()).isEqualTo(202);
        assertThat(decide("VOID",admin).statusCode()).isEqualTo(409);
        settle();settle();
        assertCharged(1);
        assertThatThrownBy(()->runtime.update("UPDATE taxido.payment_capture_hold SET decision='VOID'")).isInstanceOf(DataAccessException.class);
    }
    @Test void operatorCanReleaseAHeldRide() throws Exception {
        heldRide();
        assertThat(decide("VOID",admin).statusCode()).isEqualTo(202);
        assertThat(decide("CAPTURE",admin).statusCode()).isEqualTo(409);
        settle();settle();
        assertReleased("VOID");
        // The released ride never blocks the Customer's next one.
        assertThat(anotherBooking()).isNotBlank();
    }
    @Test void anUndecidedHoldIsReleasedAfterTheConfiguredWindow() throws Exception {
        heldRide();
        clock.now=clock.now.plusSeconds(71*3600);settle();
        assertThat(paymentRecord()).isEqualTo("AUTHORIZED");
        clock.now=clock.now.plusSeconds(2*3600);settle();settle();
        assertReleased("EXPIRED_VOID");
    }
    @Test void theDatabaseRefusesACaptureOfAHeldRide() throws Exception {
        heldRide();
        assertThatThrownBy(()->runtime.update("""
                INSERT INTO taxido.gopay_operation(id,intent_id,kind,amount_cents,key_hash)
                SELECT gen_random_uuid(),intent_id,'CAPTURE',amount_cents,decode(repeat('ab',32),'hex') FROM taxido.gopay_payment
                """)).isInstanceOf(DataAccessException.class).rootCause().hasMessageContaining("held ride payment");
        assertThat(captureOperations()).isZero();
    }
    private void heldRide() throws Exception {
        gps(48.1,17.1,10);
        ok("arrive",ArrivalFixture.MANUAL);ok("start",Map.of());ok("complete",Map.of());settle();
        assertHeld("NO_RIDE_MOVEMENT");
    }
    private void assertHeld(String reason) throws Exception {
        assertThat(bookingState()).isEqualTo("COMPLETED");
        assertThat(runtime.queryForObject("SELECT status FROM taxido.dispatch_capacity_reservation",String.class)).isEqualTo("RELEASED");
        assertThat(paymentRecord()).isEqualTo("AUTHORIZED");
        assertThat(captureOperations()).isZero();
        assertThat(runtime.queryForObject("SELECT reasons FROM taxido.payment_capture_hold",String.class)).contains(reason);
        assertThat(runtime.queryForObject("SELECT decision FROM taxido.payment_capture_hold",String.class)).isNull();
        assertThat(runtime.queryForObject("SELECT disposition FROM taxido.gopay_payment",String.class)).isEqualTo("REVIEW");
        assertThat(earningStatus()).isEqualTo("REVIEW");
        assertThat(tree(getPath(API+"/"+bookingId+"/payment",customer)).get("reconciliation").asString()).isEqualTo("REVIEW");
    }
    private void assertCharged() {
        assertThat(count("payment_capture_hold")).isZero();
        assertCharged(0);
    }
    private void assertCharged(int holds) {
        assertThat(count("payment_capture_hold")).isEqualTo(holds);
        assertThat(paymentRecord()).isEqualTo("CAPTURED");
        assertThat(captureOperations()).isEqualTo(1);
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.payment_event WHERE status='CAPTURED'",Integer.class)).isEqualTo(1);
        assertThat(count("sandbox_driver_earning")).isEqualTo(1);
        assertThat(earningStatus()).isEqualTo("CONFIRMED");
    }
    private void assertReleased(String decision) {
        assertThat(runtime.queryForObject("SELECT decision FROM taxido.payment_capture_hold",String.class)).isEqualTo(decision);
        assertThat(paymentRecord()).isEqualTo("VOIDED");
        assertThat(captureOperations()).isZero();
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.gopay_operation WHERE kind='VOID'",Integer.class)).isEqualTo(1);
        assertThat(earningStatus()).isEqualTo("VOIDED");
    }
    private HttpResponse<String> decide(String decision,Actor actor) throws Exception {
        return post(holdPath(),Map.of("decision",decision,"approvalReference","SYNTHETIC-APPROVAL-1"),actor,null);
    }
    private String holdPath() {return "/api/v1/admin/bookings/"+bookingId+"/payment-hold";}
    private void gps(double latitude,double longitude,double accuracy) throws Exception {
        clock.now=clock.now.plusSeconds(3);
        var point=Map.of("latitude",latitude,"longitude",longitude,"accuracyMeters",accuracy,"observedAt",clock.now);
        assertThat(request("PUT","/api/v1/drivers/me/location",point,driver.token(),null,null,new LinkedHashMap<>()).statusCode()).isEqualTo(200);
    }
    private void dropLocation() {migration.update("DELETE FROM taxido.driver_current_location");}
    private void settle() {for(int i=0;i<3;i++) goPayWorker.runBatch();}
    private HttpResponse<String> command(String action,Object body) throws Exception {
        return post("/api/v1/drivers/me/bookings/"+bookingId+"/"+action,body,driver,null);
    }
    private void ok(String action,Object body) throws Exception {
        var response=command(action,body);
        assertThat(response.statusCode()).as(action+" "+response.body()).isEqualTo(200);
    }
    private String paymentRecord() {return runtime.queryForObject("SELECT status FROM taxido.payment_record WHERE booking_id=?",String.class,UUID.fromString(bookingId));}
    private String earningStatus() {return runtime.queryForObject("SELECT status FROM taxido.sandbox_earning_read WHERE booking_id=?",String.class,UUID.fromString(bookingId));}
    private int captureOperations() {return runtime.queryForObject("SELECT count(*) FROM taxido.gopay_operation WHERE kind='CAPTURE'",Integer.class);}
    private List<String> evidenceSteps() {
        return runtime.queryForList("SELECT step FROM taxido.booking_ride_evidence WHERE booking_id=? ORDER BY received_at,CASE step WHEN 'ACCEPT' THEN 0 WHEN 'ARRIVE' THEN 1 WHEN 'START' THEN 2 ELSE 3 END",String.class,UUID.fromString(bookingId));
    }

    private int count(String table) {return runtime.queryForObject("SELECT count(*) FROM taxido."+table,Integer.class);}
    private String key() {return UUID.randomUUID().toString();}
    private String createQuote(Actor actor,boolean stops) throws Exception {
        var input=new HashMap<String,Object>();input.put("pickup",Map.of("latitude",48.1,"longitude",17.1));input.put("dropoff",Map.of("latitude",dropoff,"longitude",dropoff==48.4?17.4:17.1));input.put("serviceType","TAXI");input.put("vehicleCategory","ECONOMY");
        var response=post("/api/v1/quotes",input,actor,null);assertThat(response.statusCode()).isEqualTo(201);return tree(response).get("quoteId").asString();
    }
    private Actor seed(String email,String role,String hash) {
        UUID id=UUID.randomUUID();migration.update("INSERT INTO taxido.identity_account VALUES (?,?,'ACTIVE',now(),now())",id,email);migration.update("INSERT INTO taxido.identity_credentials VALUES (?,?)",id,hash);migration.update("INSERT INTO taxido.identity_account_role VALUES (?,?)",id,role);
        String token=tokens.generate();migration.update("INSERT INTO taxido.identity_session(id,account_id,token_hash,created_at,expires_at) VALUES (?,?,?,now(),now()+interval '15 minutes')",UUID.randomUUID(),id,tokens.hash(token));return new Actor(id,email,token);
    }
    private JsonNode tree(HttpResponse<String> response) {return mapper.readTree(response.body());}
    private HttpResponse<String> create(String q,String key,Actor actor) throws Exception {return GoPayCardFixture.create(q,key,actor.id(),(path,body,requestKey)->post(path,body,actor,requestKey),goPayWorker,mapper);}
    private HttpResponse<String> accept(UUID id,Actor actor)throws Exception{return post(OFFERS+"/"+id+"/accept",Map.of(),actor,null);}
    private eu.taxido.backend.dispatch.application.OfferView offer(){return eu.taxido.backend.dispatch.application.AutomaticOfferFixture.offer(app,UUID.fromString(bookingId),driverId);}
    private String bookingState(){return runtime.queryForObject("SELECT status FROM taxido.booking WHERE id=?",String.class,UUID.fromString(bookingId));}
    private String anotherBooking()throws Exception{return tree(create(createQuote(customer,false),key(),customer)).get("bookingId").asString();}
    private HttpResponse<String> post(String path,Object body,Actor actor,String key) throws Exception {return request("POST",path,body,actor.token(),key,null,new LinkedHashMap<>());}
    private HttpResponse<String> getPath(String path,Actor actor) throws Exception {return request("GET",path,null,actor==null?null:actor.token(),null,null,new LinkedHashMap<>());}
    private UUID readyDriver(Actor actor,String plate)throws Exception {
        var profile=post("/api/v1/admin/drivers",Map.of("accountId",actor.id()),admin,null);assertThat(profile.statusCode()).isEqualTo(201);UUID id=UUID.fromString(tree(profile).get("driverId").asString());assertThat(post("/api/v1/admin/drivers/"+id+"/approve",null,admin,null).statusCode()).isEqualTo(200);
        var vehicle=post("/api/v1/admin/vehicles",Map.of("registrationNumber",plate,"brand","Test","model","Car","passengerCapacity",4,"category","ECONOMY"),admin,null);assertThat(vehicle.statusCode()).isEqualTo(201);String vid=tree(vehicle).get("vehicleId").asString();assertThat(post("/api/v1/admin/vehicles/"+vid+"/approve",null,admin,null).statusCode()).isEqualTo(200);assertThat(post("/api/v1/admin/vehicles/"+vid+"/activity",Map.of("active",true),admin,null).statusCode()).isEqualTo(200);
        assertThat(post("/api/v1/admin/drivers/"+id+"/vehicle-assignments",Map.of("vehicleId",vid),admin,null).statusCode()).isEqualTo(201);
        var principal=identities.authenticate(tokens.hash(admin.token()),clock.now).orElseThrow();org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated(principal,null,List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_ADMIN"))));
        try{drivers.setOnline(id,true);}finally{org.springframework.security.core.context.SecurityContextHolder.clearContext();}return id;
    }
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
