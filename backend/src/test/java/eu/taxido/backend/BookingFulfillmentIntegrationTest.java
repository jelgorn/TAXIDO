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
import java.util.concurrent.TimeUnit;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import eu.taxido.backend.bookings.application.BookingService;
import eu.taxido.backend.identity.infrastructure.TokenSecrets;
import eu.taxido.backend.identity.infrastructure.WebCookiePolicy;
import eu.taxido.backend.realtime.application.RealtimeEvent;
import eu.taxido.backend.realtime.application.RealtimeReplay;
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
@Import({BookingFulfillmentIntegrationTest.Configuration.class,GoPayTestConfiguration.class})
class BookingFulfillmentIntegrationTest {
    @Autowired private eu.taxido.backend.payments.application.GoPayLifecycle goPayWorker;
    private static final String PASSWORD="Booking-integration-password",APP_PASSWORD=UUID.randomUUID().toString(),MIGRATION_PASSWORD=UUID.randomUUID().toString();
    private static final String API="/api/v1/bookings",TARIFFS="/api/v1/admin/pricing/tariffs";
    private static final OsrmMock OSRM=new OsrmMock();
    private static Path coverage;
    private static Flyway flyway;
    @Container static final PostgreSQLContainer POSTGRES=new PostgisTestContainer()
            .withDatabaseName("taxido_i15_fulfillment_test").withUsername("test_bootstrap").withPassword(UUID.randomUUID().toString())
            .withEnv("TAXIDO_DB_APP_PASSWORD",APP_PASSWORD).withEnv("TAXIDO_DB_MIGRATION_PASSWORD",MIGRATION_PASSWORD)
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/00-bootstrap.sh").toAbsolutePath()),"/docker-entrypoint-initdb.d/00-bootstrap.sh")
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/bootstrap.sql").toAbsolutePath()),"/opt/taxido/bootstrap.sql");
    @DynamicPropertySource static void configure(DynamicPropertyRegistry registry) throws Exception {
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD).defaultSchema("taxido").createSchemas(false).target("11").load().migrate();
        flyway=Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD).defaultSchema("taxido").createSchemas(false).load();
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(50);
        coverage=Files.createTempDirectory(Path.of("target").toAbsolutePath(),"booking-test-").resolve("coverage.json");
        Files.writeString(coverage,"""
                {"approvalReference":"ISOLATED_BOOKING_TEST","cells":[{"regionCode":"TEST","municipalityCode":"TEST_CITY",
                "minLatitude":48,"maxLatitude":49,"minLongitude":17,"maxLongitude":18}]}
                """);
        registry.add("taxido.dispatch.offers.enabled",()->true);registry.add("taxido.dispatch.automatic.enabled",()->true);registry.add("taxido.dispatch.automatic.provider",()->"DISABLED");registry.add("taxido.dispatch.offers.batch-size",()->2);
        registry.add("taxido.bookings.search.enabled",()->true);registry.add("taxido.bookings.search.timeout",()->"PT10M");
        registry.add("spring.datasource.url",POSTGRES::getJdbcUrl);registry.add("spring.datasource.password",()->APP_PASSWORD);
        registry.add("taxido.realtime.cursor-key",()->java.util.Base64.getUrlEncoder().encodeToString(new byte[32]));
        registry.add("taxido.pricing.retained-snapshot-writes",()->true);
        registry.add("taxido.pricing.routing.provider",()->"OSRM");
        registry.add("taxido.pricing.osrm.enabled",()->true);registry.add("taxido.pricing.osrm.base-url",OSRM::origin);
        registry.add("taxido.pricing.osrm.allowed-addresses",()->"127.0.0.1");registry.add("taxido.pricing.osrm.allow-loopback",()->true);
        registry.add("taxido.pricing.osrm.coverage-file",()->coverage.toString());registry.add("taxido.pricing.osrm.requests-per-minute",()->600);
    }
    @MockitoSpyBean private JdbcTemplate runtime;
    @MockitoSpyBean private eu.taxido.backend.bookings.repository.BookingRepository bookingRepository;
    @MockitoSpyBean private eu.taxido.backend.dispatch.repository.DispatchRepository dispatchRepository;
    @Autowired private org.springframework.context.ApplicationContext app;
    @Autowired private eu.taxido.backend.dispatch.application.BookingFulfillmentReads fulfillment;
    @Autowired private eu.taxido.backend.identity.repository.IdentityRepository identities;
    @Autowired private PasswordEncoder passwords;
    @Autowired private TokenSecrets tokens;
    @Autowired private WebCookiePolicy cookies;
    @Autowired private ObjectMapper mapper;
    @Autowired private MutableClock clock;
    @Autowired private BookingService bookings;
    @Autowired private RealtimeReplay replay;
    @Autowired private org.springframework.transaction.PlatformTransactionManager transactions;
    @Autowired private eu.taxido.backend.drivers.application.DriverService drivers;
    @LocalServerPort private int port;
    private JdbcTemplate migration;
    private Actor admin,customer,other,driver;
    private String tariffId,quote,bookingId;
    private UUID driverId,vehicleId;
    private static final String OFFERS="/api/v1/drivers/me/offers";
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
    private eu.taxido.backend.dispatch.repository.AutomaticDispatchRepository offerClock;
    @BeforeEach void fixture() throws Exception {
        org.mockito.Mockito.doAnswer(invocation->clock.instant().truncatedTo(java.time.temporal.ChronoUnit.MICROS)).when(offerClock).now();
        migration=new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD));
        migration.update("UPDATE taxido.realtime_policy SET enabled=false");
        migration.execute("TRUNCATE taxido.realtime_event,taxido.realtime_revision,taxido.realtime_head");
        migration.execute("TRUNCATE taxido.pricing_tariff_version CASCADE");migration.execute("TRUNCATE taxido.identity_account CASCADE");migration.execute("TRUNCATE taxido.identity_rate_limit");
        OSRM.reset();clock.now=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);String hash=passwords.encode(PASSWORD);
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
    @AfterAll static void stop() throws Exception {OSRM.close();if(coverage!=null) {Files.deleteIfExists(coverage);Files.deleteIfExists(coverage.getParent());}}


    private static final String COMMAND="/api/v1/admin/dispatch/offers",QUEUE="/api/v1/admin/dispatch/queue",CONTACT="/api/v1/drivers/me/active-booking/customer-contact";
    private static final String HISTORY="/api/v1/drivers/me/bookings/history";
    private String assignment(){return API+"/"+bookingId+"/assignment";}
    private String createOffer()throws Exception {
        return eu.taxido.backend.dispatch.application.AutomaticOfferFixture.offer(app,UUID.fromString(bookingId),driverId).offerId().toString();
    }
    private void accept(String offer)throws Exception {
        var response=post(OFFERS+"/"+offer+"/accept",Map.of(),driver,null);
        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(200);
    }
    private void accepted()throws Exception {accept(createOffer());}
    private void arrive()throws Exception {assertThat(post("/api/v1/drivers/me/bookings/"+bookingId+"/arrive",Map.of(),driver,null).statusCode()).isEqualTo(200);}
    private void start()throws Exception {arrive();assertThat(post("/api/v1/drivers/me/bookings/"+bookingId+"/start",Map.of(),driver,null).statusCode()).isEqualTo(200);}
    private HttpResponse<String> complete()throws Exception {return post("/api/v1/drivers/me/bookings/"+bookingId+"/complete",Map.of(),driver,null);}
    private HttpResponse<String> abort()throws Exception {HistoricalRideFixture.abort(migration,UUID.fromString(bookingId),admin.id());return getPath(API+"/"+bookingId,customer);}
    private void put(String path,Object body)throws Exception {assertThat(request("PUT",path,body,admin.token(),null,null,new LinkedHashMap<>()).statusCode()).isEqualTo(204);}
    @Test void customerProfileErrorsUseSanitizedDriverContract()throws Exception {
        String path="/api/v1/admin/drivers/"+driverId+"/customer-profile";
        error(request("PUT",path,Map.of("displayName"," "),admin.token(),null,null,new LinkedHashMap<>()),400,"INVALID_REQUEST");
        error(getPath("/api/v1/admin/drivers/"+UUID.randomUUID()+"/customer-profile",admin),404,"DRIVER_NOT_FOUND");
        try(var client=HttpClient.newHttpClient()) {
            for(byte[] bytes:List.of(new byte[]{1,2,3},new byte[524289])) {
                var upload=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path+"/image")).header("Authorization","Bearer "+admin.token()).header("Content-Type","image/png").PUT(HttpRequest.BodyPublishers.ofByteArray(bytes)).build();
                error(client.send(upload,HttpResponse.BodyHandlers.ofString()),400,"INVALID_REQUEST");
            }
        }
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.driver_profile_image",Integer.class)).isZero();
    }
    @Test void concurrentRatingsCreateOneImmutableRating()throws Exception {
        accepted();start();assertThat(complete().statusCode()).isEqualTo(200);
        var ready=new java.util.concurrent.CountDownLatch(2);var release=new java.util.concurrent.CountDownLatch(1);
        try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<HttpResponse<String>> vote=()->{ready.countDown();assertThat(release.await(5,java.util.concurrent.TimeUnit.SECONDS)).isTrue();return post(API+"/"+bookingId+"/rating",Map.of("stars",4),customer,null);};
            var a=pool.submit(vote);var b=pool.submit(vote);assertThat(ready.await(5,java.util.concurrent.TimeUnit.SECONDS)).isTrue();release.countDown();
            var first=a.get(10,java.util.concurrent.TimeUnit.SECONDS);var second=b.get(10,java.util.concurrent.TimeUnit.SECONDS);
            assertThat(List.of(first.statusCode(),second.statusCode())).containsExactlyInAnyOrder(200,409);
            error(first.statusCode()==409?first:second,409,"RATING_EXISTS");
        }finally{release.countDown();}
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.booking_driver_rating WHERE booking_id=?",Integer.class,UUID.fromString(bookingId))).isEqualTo(1);
        var detail=ok(API+"/"+bookingId,customer);assertThat(detail.get("rating").asInt()).isEqualTo(4);assertThat(detail.get("driver").get("ratingCount").asInt()).isEqualTo(1);
    }
    @Test void detailReadDuringAcceptanceCannotMixBookingAndDriverSnapshots()throws Exception {
        String offer=createOffer();var entered=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);var once=new java.util.concurrent.atomic.AtomicBoolean();
        org.mockito.Mockito.doAnswer(i->{Object result=i.callRealMethod();assertReadTransaction();if(once.compareAndSet(false,true)){entered.countDown();assertThat(release.await(8,java.util.concurrent.TimeUnit.SECONDS)).isTrue();}return result;}).when(bookingRepository).own(any(),any());
        try(var pool=java.util.concurrent.Executors.newSingleThreadExecutor()) {
            var pending=pool.submit(()->getPath(API+"/"+bookingId,customer));assertThat(entered.await(5,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            try{accept(offer);}finally{release.countDown();}
            var before=tree(pending.get(5,java.util.concurrent.TimeUnit.SECONDS));assertThat(before.get("status").asString()).isEqualTo("SEARCHING");assertThat(before.has("driver")).isFalse();assertThat(before.has("vehicle")).isFalse();
        }finally{release.countDown();}
        var after=ok(API+"/"+bookingId,customer);assertThat(after.get("status").asString()).isEqualTo("ASSIGNED");assertThat(after.get("driver").get("driverId").asString()).isEqualTo(driverId.toString());assertThat(after.get("vehicle").get("vehicleId").asString()).isEqualTo(vehicleId.toString());
    }
    @Test void ratingsAndPhotosDenyForeignAnonymousAndWrongRoleReaders()throws Exception {
        accepted();start();assertThat(complete().statusCode()).isEqualTo(200);
        for(Actor actor:List.of(admin,driver)) {
            error(post(API+"/"+bookingId+"/rating",Map.of("stars",5),actor,null),403,"FORBIDDEN");
            error(getPath(API+"/"+bookingId+"/driver-image",actor),403,"FORBIDDEN");
        }
        error(request("POST",API+"/"+bookingId+"/rating",Map.of("stars",5),null,null,null,new LinkedHashMap<>()),403,"CSRF_INVALID");
        error(request("POST",API+"/"+bookingId+"/rating",Map.of("stars",5),"invalid-fixture-token",null,null,new LinkedHashMap<>()),401,"UNAUTHENTICATED");
        var foreign=post(API+"/"+bookingId+"/rating",Map.of("stars",5),other,null);
        var unknown=post(API+"/"+UUID.randomUUID()+"/rating",Map.of("stars",5),other,null);
        error(foreign,404,"BOOKING_NOT_FOUND");assertThat(unknown.body()).isEqualTo(foreign.body());assertThat(unknown.statusCode()).isEqualTo(404);
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.booking_driver_rating",Integer.class)).isZero();
    }
    @Test void runtimePermissionsAndRatingConstraintsProtectHistoricalRows()throws Exception {
        accepted();UUID id=UUID.fromString(bookingId);
        UUID reservation=runtime.queryForObject("SELECT reservation_id FROM taxido.dispatch_ride_snapshot WHERE booking_id=?",UUID.class,id);
        String insert="INSERT INTO taxido.booking_driver_rating VALUES (?,?,?,?,?,now())";
        assertThatThrownBy(()->runtime.update(insert,id,customer.id(),reservation,driverId,4)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        start();assertThat(complete().statusCode()).isEqualTo(200);
        assertThatThrownBy(()->runtime.update(insert,id,other.id(),reservation,driverId,4)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThatThrownBy(()->runtime.update(insert,id,customer.id(),reservation,UUID.randomUUID(),4)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        for(int stars:List.of(0,6))assertThatThrownBy(()->runtime.update(insert,id,customer.id(),reservation,driverId,stars)).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThat(post(API+"/"+bookingId+"/rating",Map.of("stars",4),customer,null).statusCode()).isEqualTo(200);
        for(String sql:List.of("UPDATE taxido.dispatch_ride_snapshot SET display_name='Changed'","DELETE FROM taxido.dispatch_ride_snapshot","UPDATE taxido.driver_profile_image SET png=png","DELETE FROM taxido.driver_profile_image","UPDATE taxido.booking_driver_rating SET stars=1","DELETE FROM taxido.booking_driver_rating")) {
            assertThatThrownBy(()->runtime.update(sql)).hasRootCauseInstanceOf(org.postgresql.util.PSQLException.class).satisfies(e->assertThat(((org.postgresql.util.PSQLException)e.getCause()).getSQLState()).isEqualTo("42501"));
        }
        assertThat(runtime.queryForObject("SELECT stars FROM taxido.booking_driver_rating WHERE booking_id=?",Integer.class,id)).isEqualTo(4);
    }
    @Test void customerSnapshotAndRatingRemainBoundToCompletedDriverAndVehicle()throws Exception {
        put("/api/v1/admin/drivers/"+driverId+"/customer-profile",Map.of("displayName","Skutočný vodič"));
        put("/api/v1/admin/vehicles/"+vehicleId+"/color",Map.of("color","Biela"));
        assertThat(getPath(API+"/"+bookingId,customer).body()).doesNotContain("displayName","registrationNumber");
        error(post(API+"/"+bookingId+"/rating",Map.of("stars",5),customer,null),409,"RATING_NOT_ALLOWED");
        accepted();var active=ok(API+"/"+bookingId,customer);
        assertThat(active.get("driver").get("displayName").asString()).isEqualTo("Skutočný vodič");
        assertThat(active.get("driver").get("ratingCount").asLong()).isZero();
        assertThat(active.get("driver").get("ratingAverage").isNull()).isTrue();
        assertThat(active.get("vehicle").get("color").asString()).isEqualTo("Biela");
        start();assertThat(complete().statusCode()).isEqualTo(200);
        put("/api/v1/admin/drivers/"+driverId+"/customer-profile",Map.of("displayName","Nové meno"));
        put("/api/v1/admin/vehicles/"+vehicleId+"/color",Map.of("color","Čierna"));
        error(post(API+"/"+bookingId+"/rating",Map.of("stars",5),other,null),404,"BOOKING_NOT_FOUND");
        error(post(API+"/"+bookingId+"/rating",Map.of("stars",6),customer,null),400,"INVALID_REQUEST");
        for(Object invalid:List.of("5",new BigDecimal("4.5"),true))error(post(API+"/"+bookingId+"/rating",Map.of("stars",invalid),customer,null),400,"INVALID_REQUEST");
        error(post(API+"/"+bookingId+"/rating",Map.of(),customer,null),400,"INVALID_REQUEST");
        var rated=post(API+"/"+bookingId+"/rating",Map.of("stars",4),customer,null);assertThat(rated.statusCode()).isEqualTo(200);
        var historical=tree(rated);
        assertThat(historical.get("driver").get("displayName").asString()).isEqualTo("Skutočný vodič");
        assertThat(historical.get("driver").get("driverId").asString()).isEqualTo(driverId.toString());
        assertThat(historical.get("driver").get("ratingAverage").decimalValue()).isEqualByComparingTo("4");
        assertThat(historical.get("driver").get("ratingCount").asLong()).isEqualTo(1);
        assertThat(historical.get("vehicle").get("vehicleId").asString()).isEqualTo(vehicleId.toString());
        assertThat(historical.get("vehicle").get("color").asString()).isEqualTo("Biela");
        assertThat(historical.get("rating").asInt()).isEqualTo(4);
        assertThat(historical.get("payment").get("status").asString()).isEqualTo("AUTHORIZED");
        error(post(API+"/"+bookingId+"/rating",Map.of("stars",3),customer,null),409,"RATING_EXISTS");
        assertThat(getPath(API+"/"+bookingId,other).statusCode()).isEqualTo(404);
        assertThat(request("PUT","/api/v1/admin/drivers/"+driverId+"/customer-profile",Map.of("displayName","Wrong"),customer.token(),null,null,new LinkedHashMap<>()).statusCode()).isEqualTo(403);
    }
    @Test void ratingInvalidatesOnlyOwnBookingAndOtherAggregatesRefreshThroughRest()throws Exception {
        migration.update("UPDATE taxido.realtime_policy SET enabled=true");
        accepted();start();assertThat(complete().statusCode()).isEqualTo(200);
        UUID ratedBooking=UUID.fromString(bookingId);
        bookingId=tree(create(createQuote(other,false),key(),other)).get("bookingId").asString();
        accepted();
        UUID otherBooking=UUID.fromString(bookingId);
        var before=asActor(customer,()->replay.snapshot(RealtimeReplay.Role.CUSTOMER,()->bookings.get(ratedBooking)));
        var foreign=asActor(other,()->replay.snapshot(RealtimeReplay.Role.CUSTOMER,()->bookings.get(otherBooking)));
        var driverBefore=asActor(driver,()->replay.snapshot(RealtimeReplay.Role.DRIVER,()->bookings.driverRating(driverId)));
        assertThat(before.value().rating()).isNull();
        assertThat(foreign.value().driver().ratingCount()).isZero();
        assertThat(driverBefore.value().count()).isZero();
        long previousRevision=runtime.queryForObject("""
                SELECT revision FROM taxido.realtime_revision
                WHERE account_id=? AND event_type='booking.changed' AND aggregate_id=?
                """,Long.class,customer.id(),ratedBooking);

        asActor(customer,()->{
            new org.springframework.transaction.support.TransactionTemplate(transactions).executeWithoutResult(status->{
                assertThat(bookings.rate(ratedBooking,2).rating()).isEqualTo(2);
                status.setRollbackOnly();
            });
            return null;
        });
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.booking_driver_rating",Integer.class)).isZero();
        assertThat(ratingEvents(customer,RealtimeReplay.Role.CUSTOMER,before.watermark())).isEmpty();

        String path=API+"/"+ratedBooking;
        var rated=post(path+"/rating",Map.of("stars",4),customer,null);
        assertThat(rated.statusCode()).isEqualTo(200);
        assertThat(tree(rated)).isEqualTo(ok(path,customer));
        var events=ratingEvents(customer,RealtimeReplay.Role.CUSTOMER,before.watermark());
        assertThat(events).singleElement().satisfies(event->{
            assertThat(event.eventType()).isEqualTo(RealtimeEvent.EventType.BOOKING_CHANGED);
            assertThat(event.aggregateId()).isEqualTo(ratedBooking);
            assertThat(event.aggregateRevision()).isEqualTo(previousRevision+1);
        });
        var event=events.getFirst();
        var reconciled=asActor(customer,()->replay.reconcile(RealtimeReplay.Role.CUSTOMER,event.eventId(), event.cursor(), ignored ->bookings.get(ratedBooking))).orElseThrow();
        assertThat(reconciled.aggregateRevision()).isEqualTo(event.aggregateRevision());
        assertThat(reconciled.value().rating()).isEqualTo(4);
        error(post(path+"/rating",Map.of("stars",3),customer,null),409,"RATING_EXISTS");
        assertThat(ratingEvents(customer,RealtimeReplay.Role.CUSTOMER,event.cursor())).isEmpty();
        assertThat(ratingEvents(other,RealtimeReplay.Role.CUSTOMER,foreign.watermark())).isEmpty();
        assertThat(ratingEvents(driver,RealtimeReplay.Role.DRIVER,driverBefore.watermark())).isEmpty();

        var refreshed=ok(API+"/"+otherBooking,other);
        assertThat(refreshed.has("rating")).isFalse();
        for(var projection:List.of(refreshed.get("driver"),ok("/api/v1/drivers/me/profile",driver))) {
            assertThat(projection.get("ratingCount").asLong()).isEqualTo(1);
            assertThat(projection.get("ratingAverage").decimalValue()).isEqualByComparingTo("4");
        }
    }

    private List<RealtimeEvent> ratingEvents(Actor actor,RealtimeReplay.Role role,String watermark) {
        var page=asActor(actor,()->replay.replay(role,watermark,20));
        assertThat(page.status()).isEqualTo(RealtimeReplay.ReplayStatus.OK);
        return page.events();
    }

    private <T> T asActor(Actor actor,java.util.function.Supplier<T> action) {
        var principal=identities.authenticate(tokens.hash(actor.token()),clock.now).orElseThrow();
        var authorities=principal.roles().stream().map(role->new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_"+role)).toList();
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
                org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated(principal,null,authorities));
        try {return action.get();} finally {org.springframework.security.core.context.SecurityContextHolder.clearContext();}
    }

    @Test void persistedAddressLabelsSurviveFreshLoginAndRemainUnverified()throws Exception {
        var input=new HashMap<String,Object>();input.put("pickup",Map.of("latitude",48.1,"longitude",17.1));input.put("dropoff",Map.of("latitude",48.4,"longitude",17.4));input.put("serviceType","TAXI");input.put("vehicleCategory","ECONOMY");
        input.put("labels",List.of(Map.of("name","Nástup","formattedAddress","Adresa vybraná zákazníkom","source","MAP"),Map.of("source","MAP")));
        var q=post("/api/v1/quotes",input,customer,null);assertThat(q.statusCode()).isEqualTo(201);
        var created=create(tree(q).get("quoteId").asString(),key(),customer);assertThat(created.statusCode()).isEqualTo(201);String id=tree(created).get("bookingId").asString();
        var jar=cookieLogin(customer);
        var detail=request("GET",API+"/"+id,null,null,null,null,jar);assertThat(detail.statusCode()).isEqualTo(200);
        var stop=tree(detail).get("stops").get(0);
        assertThat(stop.get("formattedAddress").asString()).isEqualTo("Adresa vybraná zákazníkom");
        assertThat(stop.get("placeId").isNull()).isTrue();assertThat(stop.get("verification").asString()).isEqualTo("UNVERIFIED");
        assertThat(tree(detail).get("stops").get(1).get("formattedAddress").isNull()).isTrue();
        assertThat(ok(API+"?scope=ACTIVE",customer).get("items").toString()).contains("Adresa vybraná zákazníkom");
        assertThat(getPath(API+"/"+bookingId,customer).body()).contains("UNKNOWN");
    }
    @Test void expiredRouteCannotReturnThroughDetailReplayOrActiveRideAndCleanupPreservesPrice() throws Exception {
        clock.now=runtime.queryForObject("SELECT clock_timestamp()",java.sql.Timestamp.class).toInstant();
        accepted();
        start();
        UUID id=UUID.fromString(bookingId);
        var before=ok(API+"/"+bookingId,customer);
        UUID quote=UUID.fromString(before.get("quoteId").asString());
        UUID intent=runtime.queryForObject("SELECT payment_intent_id FROM taxido.booking WHERE id=?",UUID.class,id);
        String facts=runtime.queryForObject("SELECT quote_snapshot::text FROM taxido.booking WHERE id=?",String.class,id);
        assertThat(mapper.readTree(facts).has("route")).isFalse();
        assertThat(before.get("stops").get(0).get("latitude").isNumber()).isTrue();
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.booking_stop WHERE booking_id=? AND latitude IS NOT NULL",Integer.class,id)).isZero();
        assertThat(runtime.queryForObject("SELECT response_snapshot->'stops' FROM taxido.booking_creation_idempotency WHERE booking_id=?",String.class,id)).isEqualTo("[]");
        assertThatThrownBy(()->runtime.update("UPDATE taxido.pricing_quote_route SET expires_at=now() WHERE quote_id=?",quote))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(()->runtime.queryForObject("SELECT route::text FROM taxido.pricing_quote_route WHERE quote_id=?",String.class,quote))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);

        // Migration owner simulates a backup whose original deadline has already passed.
        migration.update("""
                UPDATE taxido.pricing_quote_route
                SET acquired_at=statement_timestamp()-interval '30 days',expires_at=statement_timestamp()-interval '24 hours'
                WHERE quote_id=?
                """,quote);
        error(getPath("/api/v1/quotes/"+quote,customer),409,"QUOTE_EXPIRED");
        var expired=ok(API+"/"+bookingId,customer);
        assertThat(expired.get("price")).isEqualTo(before.get("price"));
        assertThat(expired.get("stops").size()).isEqualTo(before.get("stops").size());
        assertThat(expired.get("stops").get(0).get("latitude").isNull()).isTrue();
        var active=ok("/api/v1/drivers/me/active-booking",driver);
        assertThat(active.get("status").asString()).isEqualTo("IN_PROGRESS");
        assertThat(active.get("stops").get(0).get("latitude").isNull()).isTrue();
        assertThat(active.has("trip")).isFalse();
        var replay=post(API,Map.of("quoteId",quote,"paymentMethod","CARD"),customer,intent.toString());
        assertThat(replay.statusCode()).isEqualTo(201);
        assertThat(tree(replay).get("price")).isEqualTo(before.get("price"));
        assertThat(tree(replay).get("stops").get(0).get("latitude").isNull()).isTrue();
        try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var a=pool.submit(()->runtime.queryForObject("SELECT taxido.remove_expired_operational_routes()",Integer.class));
            var b=pool.submit(()->runtime.queryForObject("SELECT taxido.remove_expired_operational_routes()",Integer.class));
            assertThat(a.get()+b.get()).isBetween(0,1);
        }
        assertThat(migration.queryForObject("SELECT count(*) FROM taxido.pricing_quote_route WHERE quote_id=?",Integer.class,quote)).isZero();
        assertThat(runtime.queryForObject("SELECT taxido.remove_expired_operational_routes()",Integer.class)).isZero();
        assertThat(runtime.queryForObject("SELECT quote_snapshot::text FROM taxido.booking WHERE id=?",String.class,id)).isEqualTo(facts);
        assertThat(complete().statusCode()).isEqualTo(200);
        assertThat(ok(API+"/"+bookingId,customer).get("price")).isEqualTo(before.get("price"));
    }

    @Test void placesCoordinatesAreRejectedBeforeRoutingOrCoverage() throws Exception {
        var input=new HashMap<String,Object>();
        input.put("pickup",Map.of("latitude",48.1,"longitude",17.1));
        input.put("dropoff",Map.of("latitude",48.4,"longitude",17.4));
        input.put("serviceType","TAXI");input.put("vehicleCategory","ECONOMY");
        input.put("labels",List.of(Map.of("source","PLACES"),Map.of("source","GPS")));
        int before=count("pricing_quote");
        error(post("/api/v1/quotes",input,customer,null),422,"ROUTE_POINT_SOURCE_UNSUPPORTED");
        assertThat(count("pricing_quote")).isEqualTo(before);
    }

    @Test void optionalOnboardingNameAndVehicleColorHaveRealAdministrativeSources()throws Exception {
        var actor=seed("named-driver@example.test","CUSTOMER",passwords.encode(PASSWORD));
        var response=post("/api/v1/admin/drivers",Map.of("accountId",actor.id(),"displayName","Skutočné meno"),admin,null);assertThat(response.statusCode()).isEqualTo(201);
        String id=tree(response).get("driverId").asString();assertThat(ok("/api/v1/admin/drivers/"+id+"/customer-profile",admin).get("displayName").asString()).isEqualTo("Skutočné meno");
        var invalid=seed("invalid-profile@example.test","CUSTOMER",passwords.encode(PASSWORD));
        error(post("/api/v1/admin/drivers",Map.of("accountId",invalid.id(),"displayName"," "),admin,null),400,"INVALID_REQUEST");
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.driver_profile WHERE account_id=?",Integer.class,invalid.id())).isZero();
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.identity_account_role WHERE account_id=? AND role='DRIVER'",Integer.class,invalid.id())).isZero();
        var vehicle=post("/api/v1/admin/vehicles",Map.of("registrationNumber","COLOR01","brand","Test","model","Car","passengerCapacity",4,"category","ECONOMY","color","Modrá"),admin,null);
        assertThat(vehicle.statusCode()).isEqualTo(201);assertThat(tree(vehicle).get("color").asString()).isEqualTo("Modrá");
    }
    @Test void driverImageIsPrivateSanitizedAndFrozenAtAcceptance()throws Exception {
        var image=new java.awt.image.BufferedImage(8,8,java.awt.image.BufferedImage.TYPE_INT_RGB);var out=new java.io.ByteArrayOutputStream();javax.imageio.ImageIO.write(image,"png",out);
        String upload="/api/v1/admin/drivers/"+driverId+"/customer-profile/image";
        try(var client=HttpClient.newHttpClient()) {
            var put=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+upload)).header("Authorization","Bearer "+admin.token()).header("Content-Type","image/png").PUT(HttpRequest.BodyPublishers.ofByteArray(out.toByteArray())).build();
            var beforeImage=runtime.queryForObject("SELECT updated_at FROM taxido.driver_profile WHERE id=?",java.sql.Timestamp.class,driverId);
            clock.now=clock.now.plusMillis(1);
            assertThat(client.send(put,HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(204);
            assertThat(runtime.queryForObject("SELECT updated_at FROM taxido.driver_profile WHERE id=?",java.sql.Timestamp.class,driverId)).isAfter(beforeImage);
            String ownImage="/api/v1/drivers/me/profile-image";
            var own=ok("/api/v1/drivers/me/profile",driver);
            assertThat(own.get("profileImageReference").asString()).isEqualTo(ownImage);
            assertThat(own.get("ratingCount").asLong()).isZero();
            assertThat(getPath(ownImage,driver).statusCode()).isEqualTo(200);
            assertThat(getPath(ownImage,customer).statusCode()).isEqualTo(403);
            assertThat(getPath("/api/v1/drivers/me/profile",customer).statusCode()).isEqualTo(403);
            assertThat(getPath(ownImage,null).statusCode()).isEqualTo(401);
            accepted();String path=API+"/"+bookingId+"/driver-image";
            var beforeName=runtime.queryForObject("SELECT updated_at FROM taxido.driver_profile WHERE id=?",java.sql.Timestamp.class,driverId);
            var originalDriver=ok(API+"/"+bookingId,customer).get("driver");
            clock.now=clock.now.plusMillis(1);
            put("/api/v1/admin/drivers/"+driverId+"/customer-profile",Map.of("displayName","Nové meno"));
            assertThat(runtime.queryForObject("SELECT updated_at FROM taxido.driver_profile WHERE id=?",java.sql.Timestamp.class,driverId)).isAfter(beforeName);
            assertThat(ok(API+"/"+bookingId,customer).get("driver")).isEqualTo(originalDriver);
            var get=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).header("Authorization","Bearer "+customer.token()).GET().build();
            var original=client.send(get,HttpResponse.BodyHandlers.ofByteArray());assertThat(original.statusCode()).isEqualTo(200);assertThat(original.headers().firstValue("content-type")).contains("image/png");assertThat(original.headers().firstValue("cache-control")).contains("no-store");
            image.setRGB(0,0,0xff00ff);out.reset();javax.imageio.ImageIO.write(image,"png",out);
            var replacement=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+upload)).header("Authorization","Bearer "+admin.token()).header("Content-Type","image/png").PUT(HttpRequest.BodyPublishers.ofByteArray(out.toByteArray())).build();
            assertThat(client.send(replacement,HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(204);
            assertThat(client.send(get,HttpResponse.BodyHandlers.ofByteArray()).body()).isEqualTo(original.body());
            var currentImage=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+ownImage))
                    .header("Authorization","Bearer "+driver.token()).GET().build();
            assertThat(client.send(currentImage,HttpResponse.BodyHandlers.ofByteArray()).body()).isNotEqualTo(original.body());
            assertThat(getPath(path,other).statusCode()).isEqualTo(404);assertThat(getPath(path,null).statusCode()).isEqualTo(401);
            assertThat(getPath(path,admin).statusCode()).isEqualTo(403);
            assertThat(abort().statusCode()).isEqualTo(200);
            assertThat(ok(API+"/"+bookingId,customer).get("driver")).isEqualTo(originalDriver);
            assertThat(ok(API+"/"+bookingId,customer).get("vehicle").get("vehicleId").asString()).isEqualTo(vehicleId.toString());
            assertThat(client.send(get,HttpResponse.BodyHandlers.ofByteArray()).body()).isEqualTo(original.body());
            error(post(API+"/"+bookingId+"/rating",Map.of("stars",4),customer,null),409,"RATING_NOT_ALLOWED");
            migration.update("UPDATE taxido.identity_session SET revoked_at=created_at WHERE account_id=?",customer.id());
            assertThat(getPath(path,customer).statusCode()).isEqualTo(401);
            assertThat(post(API+"/"+bookingId+"/rating",Map.of("stars",4),customer,null).statusCode()).isEqualTo(401);
        }
    }
    @ParameterizedTest @ValueSource(ints={-10,0,10})
    void profileWritesFollowApplicationTimeAndOnboardingReturnsTheStoredView(int skewSeconds)throws Exception {
        String collection="/api/v1/admin/drivers";
        var named=seed("timestamp-named@example.test","CUSTOMER",passwords.encode(PASSWORD));
        var unnamed=seed("timestamp-unnamed@example.test","CUSTOMER",passwords.encode(PASSWORD));
        clock.now=runtime.queryForObject("SELECT clock_timestamp()",java.sql.Timestamp.class).toInstant().plusSeconds(skewSeconds);
        clock.ticks=new java.util.concurrent.atomic.AtomicLong();
        tools.jackson.databind.JsonNode withName,withoutName;
        try {
            var namedResponse=post(collection,Map.of("accountId",named.id(),"displayName","Profile Name"),admin,null);
            var unnamedResponse=post(collection,Map.of("accountId",unnamed.id()),admin,null);
            assertThat(namedResponse.statusCode()).isEqualTo(201);
            assertThat(unnamedResponse.statusCode()).isEqualTo(201);
            withName=tree(namedResponse);withoutName=tree(unnamedResponse);
        } finally {
            clock.ticks=null;
        }
        for (var view:List.of(withName,withoutName)) {
            UUID id=UUID.fromString(view.get("driverId").asString());
            assertThat(view).isEqualTo(ok(collection+"/"+id,admin));
            var stored=runtime.queryForMap("SELECT account_id,approval_status,online,created_at,updated_at,display_name FROM taxido.driver_profile WHERE id=?",id);
            assertThat(stored.get("account_id")).isEqualTo(UUID.fromString(view.get("accountId").asString()));
            assertThat(stored.get("approval_status")).isEqualTo(view.get("approvalStatus").asString());
            assertThat(stored.get("online")).isEqualTo(view.get("online").asBoolean());
            assertThat(((java.sql.Timestamp)stored.get("created_at")).toInstant()).isEqualTo(Instant.parse(view.get("createdAt").asString()));
            assertThat(((java.sql.Timestamp)stored.get("updated_at")).toInstant()).isEqualTo(Instant.parse(view.get("updatedAt").asString()));
            assertThat(stored.get("display_name")).isEqualTo(view==withName ? "Profile Name" : null);
        }
        UUID id=UUID.fromString(withName.get("driverId").asString());
        assertThat(profileUpdatedAt(id)).isAfter(Instant.parse(withName.get("createdAt").asString()));
        assertThat(withoutName.get("updatedAt")).isEqualTo(withoutName.get("createdAt"));
        String profile=collection+"/"+id+"/customer-profile";
        var png=new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(2,2,java.awt.image.BufferedImage.TYPE_INT_RGB),"png",png);
        var upload=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+profile+"/image"))
                .header("Authorization","Bearer "+admin.token()).header("Content-Type","image/png")
                .PUT(HttpRequest.BodyPublishers.ofByteArray(png.toByteArray())).build();
        try(var http=HttpClient.newHttpClient()) {
            clock.now=clock.now.plusMillis(1);
            put(profile,Map.of("displayName","New Profile Name"));
            assertThat(profileUpdatedAt(id)).isEqualTo(clock.now);
            clock.now=clock.now.plusMillis(1);
            assertThat(http.send(upload,HttpResponse.BodyHandlers.discarding()).statusCode()).isEqualTo(204);
            Instant latest=profileUpdatedAt(id);
            assertThat(latest).isEqualTo(clock.now);
            clock.now=clock.now.minusMillis(1);
            try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)) {
                var start=new java.util.concurrent.CyclicBarrier(2);
                var name=pool.submit(()->{start.await(5,TimeUnit.SECONDS);put(profile,Map.of("displayName","Concurrent Name"));return null;});
                var photo=pool.submit(()->{start.await(5,TimeUnit.SECONDS);return http.send(upload,HttpResponse.BodyHandlers.discarding()).statusCode();});
                name.get(10,TimeUnit.SECONDS);
                assertThat(photo.get(10,TimeUnit.SECONDS)).isEqualTo(204);
            }
            assertThat(profileUpdatedAt(id)).isEqualTo(latest);
            assertThat(ok(profile,admin).get("displayName").asString()).isEqualTo("Concurrent Name");
            assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.driver_profile_image WHERE driver_id=?",Integer.class,id)).isEqualTo(2);
            assertThat(post(collection+"/"+id+"/approve",null,admin,null).statusCode()).isEqualTo(200);
            assertThat(profileUpdatedAt(id)).isEqualTo(latest);
        }
    }
    private Instant profileUpdatedAt(UUID id) {
        return runtime.queryForObject("SELECT updated_at FROM taxido.driver_profile WHERE id=?",java.sql.Timestamp.class,id).toInstant();
    }
    @Test void legacyAssignmentWithoutSnapshotDoesNotInventProfileOrAllowRating()throws Exception {
        accepted();start();assertThat(complete().statusCode()).isEqualTo(200);
        migration.update("DELETE FROM taxido.dispatch_ride_snapshot WHERE booking_id=?",UUID.fromString(bookingId));
        var legacy=ok(API+"/"+bookingId,customer);assertThat(legacy.has("driver")).isFalse();assertThat(legacy.has("vehicle")).isFalse();
        error(post(API+"/"+bookingId+"/rating",Map.of("stars",5),customer,null),409,"RATING_NOT_ALLOWED");
    }
    @Test void httpOnlyFulfillmentLifecycleAndPrivacy()throws Exception {
        assertThat(getPath(QUEUE,admin).statusCode()).isEqualTo(404);
        assertThat(getPath(QUEUE+"/"+bookingId+"/candidates",admin).statusCode()).isEqualTo(404);
        denied(getPath(assignment(),customer));denied(getPath(CONTACT,driver));String offer=createOffer();
        denied(getPath(assignment(),customer));denied(getPath(CONTACT,driver));assertThat(ok(OFFERS+"/"+offer,driver).has("customer")).isFalse();
        accept(offer);assertThat(bookingState()).isEqualTo("ASSIGNED");assertAssignment(ok(assignment(),customer),"ASSIGNED");assertContact(ok(CONTACT,driver),bookingId,"Test Customer","+421900123456");
        denied(getPath(assignment(),other));var outsider=seed("outsider@example.test","DRIVER",passwords.encode(PASSWORD));readyDriver(outsider,"BA222AB");denied(getPath(CONTACT,outsider));
        arrive();assertAssignment(ok(assignment(),customer),"ARRIVED");startAfterArrival();assertContact(ok(CONTACT,driver),bookingId,"Test Customer","+421900123456");
        assertThat(complete().statusCode()).isEqualTo(200);denied(getPath(assignment(),customer));denied(getPath(CONTACT,driver));
        assertThat(getPath(API+"/"+bookingId,customer).statusCode()).isEqualTo(200);assertThat(ok(API+"?scope=HISTORY",customer).get("items").get(0).get("status").asString()).isEqualTo("COMPLETED");
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.dispatch_capacity_reservation WHERE status='ACTIVE'",Integer.class)).isZero();
        Files.writeString(Path.of("target/i15-http-e2e.txt"),"PASS: disposable PostgreSQL 17; synthetic identities/session bootstrap; real HTTP customer profile/quote/CASH booking and ADMIN tariff/onboarding/approval/assignment; I12 ONLINE, I13 queue/candidates, I14 create, pre-accept assignment/contact denied, DRIVER accept, owner vehicle and assigned-driver immutable contact, foreign actors denied, HTTP ARRIVE/START/COMPLETE, terminal fulfillment denied, original detail/history retained; no trusted offer bridge or paid provider.\n");
    }
    private void startAfterArrival()throws Exception {assertThat(post("/api/v1/drivers/me/bookings/"+bookingId+"/start",Map.of(),driver,null).statusCode()).isEqualTo(200);}
    @ParameterizedTest @ValueSource(strings={"ASSIGNED","ARRIVED","IN_PROGRESS"}) void bothReadsUseActiveAcceptedContext(String status)throws Exception {
        accepted();if(status.equals("ARRIVED"))arrive();if(status.equals("IN_PROGRESS"))start();
        String before=snapshot();assertAssignment(ok(assignment(),customer),status);assertContact(ok(CONTACT,driver),bookingId,"Test Customer","+421900123456");assertThat(snapshot()).isEqualTo(before);
    }
    @ParameterizedTest @ValueSource(strings={"COMPLETED","ABORTED","CANCELLED","EXPIRED"}) void terminalStatesCannotExposeFulfillment(String status)throws Exception {
        if(status.equals("CANCELLED"))assertThat(post(API+"/"+bookingId+"/cancel",Map.of(),customer,null).statusCode()).isEqualTo(200);
        else if(status.equals("EXPIRED")){clock.now=clock.now.plusSeconds(600);assertThat(bookings.expireDueBatch()).isEqualTo(1);}
        else {accepted();if(status.equals("COMPLETED")){start();assertThat(complete().statusCode()).isEqualTo(200);}else assertThat(abort().statusCode()).isEqualTo(200);}
        String before=snapshot();denied(getPath(assignment(),customer));denied(getPath(CONTACT,driver));assertThat(snapshot()).isEqualTo(before);assertThat(bookingState()).isEqualTo(status);
    }
    @Test void immutableBookingContactSurvivesCustomerProfileEdits()throws Exception {
        accepted();assertThat(request("PATCH","/api/v1/customers/me",Map.of("firstName","Changed","lastName","Profile","phoneNumber","+421900999999"),customer.token(),null,null,new LinkedHashMap<>()).statusCode()).isEqualTo(200);
        assertContact(ok(CONTACT,driver),bookingId,"Test Customer","+421900123456");assertThat(getPath(API+"/"+bookingId,customer).body()).contains("+421900123456").doesNotContain("+421900999999");
    }
    @Test void offlineAndAdministrativeReassignmentKeepOriginalAcceptedVehicle()throws Exception {
        accepted();UUID reservedVehicle=vehicleId;
        // Recreate unexpected persisted availability while preserving the original reservation.
        runtime.update("UPDATE taxido.driver_profile SET online=false WHERE id=?",driverId);
        assertThat(post("/api/v1/admin/drivers/"+driverId+"/vehicle-assignments/current/end",null,admin,null).statusCode()).isEqualTo(204);
        var response=post("/api/v1/admin/vehicles",Map.of("registrationNumber","BA555AB","brand","Other","model","Replacement","passengerCapacity",4,"category","ECONOMY"),admin,null);
        assertThat(response.statusCode()).isEqualTo(201);UUID replacement=UUID.fromString(tree(response).get("vehicleId").asString());
        post("/api/v1/admin/vehicles/"+replacement+"/approve",null,admin,null);post("/api/v1/admin/vehicles/"+replacement+"/activity",Map.of("active",true),admin,null);
        assertThat(post("/api/v1/admin/drivers/"+driverId+"/vehicle-assignments",Map.of("vehicleId",replacement),admin,null).statusCode()).isEqualTo(201);
        assertThat(drivers.dispatchCandidate(driverId).vehicleId()).isEqualTo(replacement);
        String before=snapshot();var result=ok(assignment(),customer);assertThat(result.get("vehicle").get("vehicleId").asString()).isEqualTo(reservedVehicle.toString());assertThat(result.get("vehicle").get("registrationNumber").asString()).isEqualTo("BA123AB");
        assertContact(ok(CONTACT,driver),bookingId,"Test Customer","+421900123456");assertThat(snapshot()).isEqualTo(before);assertThat(count("dispatch_capacity_reservation")).isEqualTo(1);
        var detail=ok(API+"/"+bookingId,customer);assertThat(detail.get("vehicle").get("vehicleId").asString()).isEqualTo(reservedVehicle.toString());assertThat(detail.get("driver").get("driverId").asString()).isEqualTo(driverId.toString());
        start();assertThat(complete().statusCode()).isEqualTo(200);
        var history=ok(HISTORY+"/"+bookingId,driver);
        assertThat(history.get("vehicle").get("vehicleId").asString()).isEqualTo(reservedVehicle.toString());
        assertThat(history.get("vehicle").get("registrationNumber").asString()).isEqualTo("BA123AB");
    }
    @Test void driverHistoryUsesTerminalAcceptedRidesOnlyAndPagesWithoutDuplicates()throws Exception {
        assertThat(ok(HISTORY,driver).get("items").size()).isZero();
        error(getPath(HISTORY+"?size=11",driver),400,"INVALID_REQUEST");
        error(getPath(HISTORY+"?page=-1",driver),400,"INVALID_REQUEST");
        assertThat(getPath(HISTORY,null).statusCode()).isEqualTo(401);
        assertThat(getPath(HISTORY,customer).statusCode()).isEqualTo(403);
        assertThat(getPath(HISTORY,admin).statusCode()).isEqualTo(403);
        String offered=createOffer();
        assertThat(ok(HISTORY,driver).get("items").size()).isZero();
        error(getPath(HISTORY+"/"+bookingId,driver),404,"BOOKING_NOT_FOUND");
        accept(offered);start();assertThat(complete().statusCode()).isEqualTo(200);
        assertThat(complete().statusCode()).isEqualTo(200);
        String completed=bookingId;
        var historical=ok(HISTORY+"/"+completed,driver);
        assertThat(historical.propertyNames()).containsExactlyInAnyOrder("ride","vehicle","payment");
        assertThat(historical.get("vehicle").propertyNames()).containsExactlyInAnyOrder("vehicleId","brand","model",
                "color","registrationNumber","category");
        assertThat(historical.get("payment").propertyNames()).containsExactlyInAnyOrder("status","mode","environment","reconciliation");
        assertHistoryRideShape(historical.get("ride"));
        assertThat(historical.get("ride").get("status").asString()).isEqualTo("COMPLETED");
        assertThat(historical.get("payment").get("status").asString()).isEqualTo("AUTHORIZED");
        assertThat(historical.get("ride").get("grossTotal").decimalValue())
                .isEqualByComparingTo(ok(API+"/"+completed,customer).get("price").get("grossTotal").decimalValue());
        assertThat(historical.toString()).doesNotContain("contact","customerId","latitude","longitude","providerPaymentId","phoneNumber","quoteId");
        var colleague=seed("history-colleague@example.test","DRIVER",passwords.encode(PASSWORD));
        readyDriver(colleague,"BA222HI");
        assertThat(ok(HISTORY,colleague).get("items").size()).isZero();
        var foreign=getPath(HISTORY+"/"+completed,colleague);
        error(foreign,404,"BOOKING_NOT_FOUND");
        assertThat(foreign.body()).isEqualTo(getPath(HISTORY+"/"+UUID.randomUUID(),colleague).body());
        bookingId=tree(create(createQuote(customer,true),key(),customer)).get("bookingId").asString();
        accepted();assertThat(abort().statusCode()).isEqualTo(200);
        assertThat(ok(HISTORY+"/"+bookingId,driver).get("ride").get("stops").size()).isEqualTo(4);
        var first=ok(HISTORY+"?size=1",driver);var second=ok(HISTORY+"?size=1&page=1",driver);
        assertThat(first.propertyNames()).containsExactlyInAnyOrder("items","page","size","hasMore");
        assertHistoryRideShape(first.get("items").get(0));
        assertThat(first.get("items").get(0).get("bookingId").asString()).isEqualTo(bookingId);
        assertThat(first.get("items").get(0).get("status").asString()).isEqualTo("ABORTED");
        assertThat(first.get("items").get(0).get("stops").size()).isEqualTo(2);
        assertThat(first.get("hasMore").asBoolean()).isTrue();
        assertThat(second.get("items").get(0).get("bookingId").asString()).isEqualTo(completed);
        assertThat(second.get("hasMore").asBoolean()).isFalse();
        assertThat(ok(HISTORY+"?size=1&page=2",driver).get("items").size()).isZero();
        assertThat(count("driver_earning")).isZero();
    }
    private static void assertHistoryRideShape(JsonNode ride) {
        assertThat(ride.propertyNames()).containsExactlyInAnyOrder("bookingId","status","createdAt","arrivedAt","startedAt",
                "endedAt","vehicleCategory","grossTotal","currency","paymentMethod","stops");
        for(var stop:ride.get("stops")) {
            assertThat(stop.propertyNames()).containsExactlyInAnyOrder("position","kind","name","formattedAddress");
        }
    }
    @Test void customerAndDriverCookiesUseExistingTransportWithoutCsrfForGet()throws Exception {
        accepted();var customerJar=cookieLogin(customer);var driverJar=cookieLogin(driver);
        var a=request("GET",assignment(),null,null,null,null,customerJar);var c=request("GET",CONTACT,null,null,null,null,driverJar);
        assertThat(a.statusCode()).isEqualTo(200);assertThat(c.statusCode()).isEqualTo(200);assertThat(a.headers().firstValue("cache-control")).contains("no-store");assertThat(c.headers().firstValue("cache-control")).contains("no-store");
        assertAssignment(tree(a),"ASSIGNED");assertContact(tree(c),bookingId,"Test Customer","+421900123456");
        error(request("GET",CONTACT,null,driver.token(),null,null,driverJar),400,"AMBIGUOUS_CREDENTIALS");
    }
    @Test void foreignAndUnknownBookingAreIndistinguishableAndRolesExplicit()throws Exception {
        accepted();var foreign=getPath(assignment(),other);var unknown=getPath(API+"/"+UUID.randomUUID()+"/assignment",other);denied(foreign);denied(unknown);assertThat(foreign.body()).isEqualTo(unknown.body());
        for(Actor wrong:List.of(admin,driver))error(getPath(assignment(),wrong),403,"FORBIDDEN");for(Actor wrong:List.of(admin,customer))error(getPath(CONTACT,wrong),403,"FORBIDDEN");
        for(String path:List.of(assignment(),CONTACT))error(getPath(path,null),401,"UNAUTHENTICATED");
    }
    @Test void applicationBoundaryRequiresLiveRoleEvenWithoutHttpMatchers()throws Exception {
        accepted();var principal=identities.authenticate(tokens.hash(admin.token()),clock.now).orElseThrow();
        var roles=principal.roles().stream().map(r->new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_"+r.name())).toList();
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(org.springframework.security.authentication.UsernamePasswordAuthenticationToken.authenticated(principal,null,roles));
        try {
            assertThatThrownBy(()->fulfillment.assignment(UUID.fromString(bookingId))).isInstanceOf(eu.taxido.backend.identity.application.IdentityException.class);
            assertThatThrownBy(fulfillment::customerContact).isInstanceOf(eu.taxido.backend.identity.application.IdentityException.class);
        } finally {org.springframework.security.core.context.SecurityContextHolder.clearContext();}
    }
    @ParameterizedTest @ValueSource(strings={"customerRole","customerSession","customerDisabled","driverRole","driverSession","driverDisabled"})
    void liveIdentityRevocationDeniesReadsWithoutReleasingCapacity(String cause)throws Exception {
        accepted();boolean owner=cause.startsWith("customer");Actor actor=owner?customer:driver;
        if(cause.endsWith("Role"))migration.update("DELETE FROM taxido.identity_account_role WHERE account_id=?",actor.id());
        if(cause.endsWith("Session"))migration.update("UPDATE taxido.identity_session SET revoked_at=created_at WHERE account_id=?",actor.id());
        if(cause.endsWith("Disabled"))migration.update("UPDATE taxido.identity_account SET state='DISABLED' WHERE id=?",actor.id());
        String before=snapshot();error(getPath(owner?assignment():CONTACT,actor),cause.endsWith("Role")?403:401,cause.endsWith("Role")?"FORBIDDEN":"UNAUTHENTICATED");assertThat(snapshot()).isEqualTo(before);
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.dispatch_capacity_reservation WHERE status='ACTIVE'",Integer.class)).isEqualTo(1);
        assertThat(getPath(owner?CONTACT:assignment(),owner?driver:customer).statusCode()).isEqualTo(200);
    }
    @Test void suspendedDriverLosesContactButRideAndOwnerAssignmentRemain()throws Exception {
        accepted();assertThat(post("/api/v1/admin/drivers/"+driverId+"/suspend",Map.of("reason","Isolated I15 suspension"),admin,null).statusCode()).isEqualTo(200);
        String before=snapshot();denied(getPath(CONTACT,driver));assertAssignment(ok(assignment(),customer),"ASSIGNED");assertThat(snapshot()).isEqualTo(before);assertThat(bookingState()).isEqualTo("ASSIGNED");
    }
    @Test void fleetColleagueAndLosingOfferNeverGrantCustomerContact()throws Exception {
        var colleague=seed("colleague@example.test","DRIVER",passwords.encode(PASSWORD));UUID secondId=readyDriver(colleague,"BA333AB");UUID secondVehicle=drivers.dispatchCandidate(secondId).vehicleId();String fleet=fleet();
        for(UUID id:List.of(driverId,secondId)){post("/api/v1/admin/drivers/"+id+"/vehicle-assignments/current/end",null,admin,null);assertThat(post("/api/v1/admin/fleets/"+fleet+"/drivers",Map.of("driverId",id),admin,null).statusCode()).isEqualTo(201);}
        for(UUID id:List.of(vehicleId,secondVehicle))assertThat(post("/api/v1/admin/fleets/"+fleet+"/vehicles",Map.of("vehicleId",id),admin,null).statusCode()).isEqualTo(201);
        post("/api/v1/admin/drivers/"+driverId+"/vehicle-assignments",Map.of("vehicleId",vehicleId),admin,null);post("/api/v1/admin/drivers/"+secondId+"/vehicle-assignments",Map.of("vehicleId",secondVehicle),admin,null);
        var losing=mapper.valueToTree(eu.taxido.backend.dispatch.application.AutomaticOfferFixture.offer(app,UUID.fromString(bookingId),secondId));assertThat(post(OFFERS+"/"+losing.get("offerId").asString()+"/decline",null,colleague,null).statusCode()).isEqualTo(200);String first=createOffer();accept(first);
        denied(getPath(CONTACT,colleague));assertThat(ok(OFFERS+"/"+losing.get("offerId").asString(),colleague).has("customer")).isFalse();
        assertThat(getPath("/api/v1/admin/bookings/"+bookingId,admin).statusCode()).isEqualTo(404);
    }
    @Test void finishingAAndAcceptingBNeverLeaksAContactIntoB()throws Exception {
        String a=bookingId;String offerA=createOffer();accept(offerA);start();assertThat(complete().statusCode()).isEqualTo(200);denied(getPath(CONTACT,driver));
        request("PATCH","/api/v1/customers/me",Map.of("firstName","Second","lastName","Customer","phoneNumber","+421900222222"),other.token(),null,null,new LinkedHashMap<>());
        bookingId=tree(create(createQuote(other,false),key(),other)).get("bookingId").asString();String b=bookingId;accepted();
        assertContact(ok(CONTACT,driver),b,"Second Customer","+421900222222");denied(getPath(API+"/"+a+"/assignment",customer));denied(getPath(assignment(),customer));assertAssignment(ok(assignment(),other),"ASSIGNED");
        assertThat(ok(OFFERS+"/"+offerA,driver).has("customer")).isFalse();
        assertContact(ok(CONTACT+"?bookingId="+a+"&offerId="+offerA,driver),b,"Second Customer","+421900222222");
    }
    @Test void missingAcceptanceOrAssignmentConfirmationFailsClosed()throws Exception {
        accepted();org.mockito.Mockito.doReturn(false).when(dispatchRepository).acceptedReceipt(any());denied(getPath(assignment(),customer));denied(getPath(CONTACT,driver));
        org.mockito.Mockito.doCallRealMethod().when(dispatchRepository).acceptedReceipt(any());
        org.mockito.Mockito.doReturn(java.util.Optional.empty()).when(bookingRepository).assignmentTime(any(),any(),any());denied(getPath(assignment(),customer));denied(getPath(CONTACT,driver));
        org.mockito.Mockito.doReturn(java.util.Optional.of(clock.now.plusSeconds(1))).when(bookingRepository).assignmentTime(any(),any(),any());denied(getPath(assignment(),customer));denied(getPath(CONTACT,driver));
    }
    @ParameterizedTest @ValueSource(strings={"booking","dispatch","vehicle"}) void unavailableOwningStoreReturnsSafe503(String store)throws Exception {
        accepted();
        if(store.equals("booking"))org.mockito.Mockito.doThrow(failure()).when(bookingRepository).activeContact(any());
        if(store.equals("dispatch"))org.mockito.Mockito.doThrow(failure()).when(dispatchRepository).acceptedReceipt(any());
        if(store.equals("vehicle"))org.mockito.Mockito.doThrow(failure()).when(vehicleRepository).findById(any());
        error(getPath(store.equals("vehicle")?assignment():CONTACT,store.equals("vehicle")?customer:driver),503,"DISPATCH_UNAVAILABLE");
    }
    @MockitoSpyBean private eu.taxido.backend.vehicles.repository.VehicleRepository vehicleRepository;
    @ParameterizedTest @ValueSource(strings={"accept","complete","abort"}) void concurrentWritesAndCustomerReadUseOneConsistentSnapshot(String transition)throws Exception {
        String offer=createOffer();if(!transition.equals("accept")){accept(offer);if(transition.equals("complete"))start();}
        var entered=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);var once=new java.util.concurrent.atomic.AtomicBoolean();
        org.mockito.Mockito.doAnswer(i->{Object result=i.callRealMethod();assertReadTransaction();if(once.compareAndSet(false,true)){entered.countDown();assertThat(release.await(8,java.util.concurrent.TimeUnit.SECONDS)).isTrue();}return result;}).when(bookingRepository).ownActiveStatus(any(),any());
        try(var pool=java.util.concurrent.Executors.newSingleThreadExecutor()) {
            var pending=pool.submit(()->getPath(assignment(),customer));assertThat(entered.await(5,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            try {if(transition.equals("accept"))accept(offer);else assertThat((transition.equals("complete")?complete():abort()).statusCode()).isEqualTo(200);}finally{release.countDown();}
            var response=pending.get(5,java.util.concurrent.TimeUnit.SECONDS);if(transition.equals("accept"))denied(response);else assertThat(response.statusCode()).isEqualTo(200);
        }finally{release.countDown();}
        var fresh=getPath(assignment(),customer);if(transition.equals("accept"))assertAssignment(tree(fresh),"ASSIGNED");else denied(fresh);
    }
    @ParameterizedTest @ValueSource(strings={"complete","abort"}) void contactReadCannotMixReleasedReservationWithDifferentBookingSnapshot(String transition)throws Exception {
        accepted();if(transition.equals("complete"))start();
        var entered=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);var once=new java.util.concurrent.atomic.AtomicBoolean();
        org.mockito.Mockito.doAnswer(i->{Object result=i.callRealMethod();assertReadTransaction();if(once.compareAndSet(false,true)){entered.countDown();assertThat(release.await(8,java.util.concurrent.TimeUnit.SECONDS)).isTrue();}return result;}).when(dispatchRepository).activeReservation(any(),any());
        try(var pool=java.util.concurrent.Executors.newSingleThreadExecutor()) {
            var pending=pool.submit(()->getPath(CONTACT,driver));assertThat(entered.await(5,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            try {assertThat((transition.equals("complete")?complete():abort()).statusCode()).isEqualTo(200);}finally{release.countDown();}
            assertContact(tree(pending.get(5,java.util.concurrent.TimeUnit.SECONDS)),bookingId,"Test Customer","+421900123456");
        }finally{release.countDown();}
        denied(getPath(CONTACT,driver));
    }
    @Test void repeatedAcceptDoesNotChangeFulfillmentOrCreateNewReservation()throws Exception {
        String offer=createOffer();accept(offer);String before=snapshot();assertAssignment(ok(assignment(),customer),"ASSIGNED");assertContact(ok(CONTACT,driver),bookingId,"Test Customer","+421900123456");assertThat(snapshot()).isEqualTo(before);
        accept(offer);assertThat(count("dispatch_capacity_reservation")).isEqualTo(1);assertContact(ok(CONTACT,driver),bookingId,"Test Customer","+421900123456");
    }
    private void assertReadTransaction() {
        assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isCurrentTransactionReadOnly()).isTrue();
        assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.getCurrentTransactionIsolationLevel()).isEqualTo(java.sql.Connection.TRANSACTION_REPEATABLE_READ);
        assertThat(runtime.queryForObject("SHOW transaction_isolation",String.class)).isEqualTo("repeatable read");
    }
    private void assertAssignment(JsonNode value,String status) {
        assertThat(mapper.convertValue(value,Map.class).keySet()).containsExactlyInAnyOrder("bookingId","status","driverId","vehicle");assertThat(value.get("bookingId").asString()).isEqualTo(bookingId);assertThat(value.get("status").asString()).isEqualTo(status);assertThat(value.get("driverId").asString()).isEqualTo(driverId.toString());
        var vehicle=value.get("vehicle");assertThat(mapper.convertValue(vehicle,Map.class).keySet()).containsExactlyInAnyOrder("vehicleId","registrationNumber","brand","model","category");assertThat(vehicle.get("vehicleId").asString()).isEqualTo(vehicleId.toString());assertThat(vehicle.get("registrationNumber").asString()).isEqualTo("BA123AB");
    }
    private void assertContact(JsonNode value,String id,String name,String phone) {
        assertThat(mapper.convertValue(value,Map.class).keySet()).containsExactlyInAnyOrder("bookingId","customer");assertThat(value.get("bookingId").asString()).isEqualTo(id);assertThat(mapper.convertValue(value.get("customer"),Map.class).keySet()).containsExactlyInAnyOrder("name","phoneNumber");assertThat(value.get("customer").get("name").asString()).isEqualTo(name);assertThat(value.get("customer").get("phoneNumber").asString()).isEqualTo(phone);
    }
    private void denied(HttpResponse<String> response) {error(response,404,"FULFILLMENT_NOT_FOUND");assertThat(response.body()).doesNotContain("Test Customer","contact_name","BA123AB");}
    private Map<String,String> cookieLogin(Actor actor)throws Exception {
        var cookiesJar=new LinkedHashMap<String,String>();assertThat(request("GET","/api/v1/web/auth/csrf",null,null,null,null,cookiesJar).statusCode()).isEqualTo(200);
        assertThat(request("POST","/api/v1/web/auth/login",Map.of("email",actor.email(),"password",PASSWORD),null,null,cookiesJar.get(cookies.csrfCookieName()),cookiesJar).statusCode()).isEqualTo(204);return cookiesJar;
    }
    private String snapshot() {
        var result=new StringBuilder();for(String table:List.of("booking","booking_stop","booking_transition_audit","booking_creation_idempotency","customer_profile","driver_profile","driver_administration_audit","vehicle","vehicle_administration_audit","driver_vehicle_assignment","dispatch_offer","dispatch_offer_audit","dispatch_capacity_reservation","dispatch_capacity_release_audit","fleet","fleet_membership","fleet_driver_affiliation","fleet_vehicle_affiliation","fleet_audit"))
            result.append(runtime.queryForObject("SELECT COALESCE(jsonb_agg(to_jsonb(t) ORDER BY to_jsonb(t)::text),'[]'::jsonb)::text FROM taxido."+table+" t",String.class));return result.toString();
    }
    private JsonNode ok(String path,Actor actor)throws Exception {var response=getPath(path,actor);assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(200);assertThat(response.headers().firstValue("cache-control")).contains("no-store");return tree(response);}
    private void error(HttpResponse<String> r,int status,String code) {assertThat(r.statusCode()).describedAs(r.body()).isEqualTo(status);assertThat(r.headers().firstValue("cache-control")).contains("no-store");assertThat(tree(r).get("code").asString()).isEqualTo(code);assertThat(mapper.convertValue(tree(r),Map.class).keySet()).containsExactlyInAnyOrder("status","code","message");assertThat(r.body()).doesNotContain("SQL","@example.test","+421");}
    private String bookingState(){return runtime.queryForObject("SELECT status FROM taxido.booking WHERE id=?",String.class,UUID.fromString(bookingId));}
    private UUID readyDriver(Actor actor,String plate)throws Exception {
        var profile=post("/api/v1/admin/drivers",Map.of("accountId",actor.id()),admin,null);assertThat(profile.statusCode()).isEqualTo(201);UUID id=UUID.fromString(tree(profile).get("driverId").asString());assertThat(post("/api/v1/admin/drivers/"+id+"/approve",null,admin,null).statusCode()).isEqualTo(200);
        var vehicle=post("/api/v1/admin/vehicles",Map.of("registrationNumber",plate,"brand","Test","model","Car","passengerCapacity",4,"category","ECONOMY"),admin,null);assertThat(vehicle.statusCode()).isEqualTo(201);String vid=tree(vehicle).get("vehicleId").asString();assertThat(post("/api/v1/admin/vehicles/"+vid+"/approve",null,admin,null).statusCode()).isEqualTo(200);assertThat(post("/api/v1/admin/vehicles/"+vid+"/activity",Map.of("active",true),admin,null).statusCode()).isEqualTo(200);
        assertThat(post("/api/v1/admin/drivers/"+id+"/vehicle-assignments",Map.of("vehicleId",vid),admin,null).statusCode()).isEqualTo(201);
        assertThat(request("PATCH","/api/v1/drivers/me/presence",Map.of("online",true),actor.token(),null,null,new LinkedHashMap<>()).statusCode()).isEqualTo(200);return id;
    }
    private String fleet()throws Exception{var result=post("/api/v1/admin/fleets",Map.of("name","Isolated test fleet"),admin,null);assertThat(result.statusCode()).isEqualTo(201);String id=tree(result).get("fleetId").asString();assertThat(post("/api/v1/admin/fleets/"+id+"/activity",Map.of("active",true),admin,null).statusCode()).isEqualTo(200);return id;}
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
    private HttpResponse<String> request(String method,String path,Object body,String bearer,String key,String csrf,Map<String,String> cookieJar) throws Exception {
        var b=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(20));
        if(!cookieJar.isEmpty()) b.header("Cookie",cookieJar.entrySet().stream().map(e->e.getKey()+"="+e.getValue()).collect(java.util.stream.Collectors.joining("; ")));
        if(bearer!=null) b.header("Authorization","Bearer "+bearer);if(key!=null) b.header("Idempotency-Key",key);if(csrf!=null) b.header("X-XSRF-TOKEN",csrf);if(body!=null) b.header("Content-Type","application/json");
        b.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)));
        try(var client=HttpClient.newHttpClient()) {var r=client.send(b.build(),HttpResponse.BodyHandlers.ofString());for(String header:r.headers().allValues("set-cookie")) {var c=HttpCookie.parse(header).getFirst();if(c.getMaxAge()==0) cookieJar.remove(c.getName());else cookieJar.put(c.getName(),c.getValue());}return r;}
    }
    private record Actor(UUID id,String email,String token) {@Override public String toString() {return "Actor[id="+id+"]";}}
    @TestConfiguration(proxyBeanMethods=false) static class Configuration {@Bean @Primary MutableClock bookingClock() {return new MutableClock();}}
    static class MutableClock extends Clock {
        volatile Instant now=Instant.now();
        volatile java.util.concurrent.atomic.AtomicLong ticks;
        public ZoneId getZone() {return ZoneOffset.UTC;}
        public Clock withZone(ZoneId zone) {return Clock.fixed(instant(),zone);}
        public Instant instant() {
            var sequence=ticks;
            return sequence==null ? now : now.plusNanos(sequence.getAndIncrement()*1_000);
        }
    }
}
