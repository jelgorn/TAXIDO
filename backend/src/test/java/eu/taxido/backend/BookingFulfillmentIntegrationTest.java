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
@Import(BookingFulfillmentIntegrationTest.Configuration.class)
class BookingFulfillmentIntegrationTest {
    private static final String PASSWORD="Booking-integration-password",APP_PASSWORD=UUID.randomUUID().toString(),MIGRATION_PASSWORD=UUID.randomUUID().toString();
    private static final String API="/api/v1/bookings",TARIFFS="/api/v1/admin/pricing/tariffs";
    private static final OsrmMock OSRM=new OsrmMock();
    private static Path coverage;
    private static Flyway flyway;
    @Container static final PostgreSQLContainer POSTGRES=new PostgreSQLContainer("postgres:17.11-alpine")
            .withDatabaseName("taxido_i15_fulfillment_test").withUsername("test_bootstrap").withPassword(UUID.randomUUID().toString())
            .withEnv("TAXIDO_DB_APP_PASSWORD",APP_PASSWORD).withEnv("TAXIDO_DB_MIGRATION_PASSWORD",MIGRATION_PASSWORD)
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/00-bootstrap.sh").toAbsolutePath()),"/docker-entrypoint-initdb.d/00-bootstrap.sh")
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/bootstrap.sql").toAbsolutePath()),"/opt/taxido/bootstrap.sql");
    @DynamicPropertySource static void configure(DynamicPropertyRegistry registry) throws Exception {
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD).defaultSchema("taxido").createSchemas(false).target("11").load().migrate();
        flyway=Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD).defaultSchema("taxido").createSchemas(false).load();
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(12);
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
    @MockitoSpyBean private eu.taxido.backend.bookings.repository.BookingRepository bookingRepository;
    @MockitoSpyBean private eu.taxido.backend.dispatch.repository.DispatchRepository dispatchRepository;
    @Autowired private eu.taxido.backend.dispatch.application.BookingFulfillmentReads fulfillment;
    @Autowired private eu.taxido.backend.identity.repository.IdentityRepository identities;
    @Autowired private PasswordEncoder passwords;
    @Autowired private TokenSecrets tokens;
    @Autowired private WebCookiePolicy cookies;
    @Autowired private ObjectMapper mapper;
    @Autowired private MutableClock clock;
    @Autowired private BookingService bookings;
    @Autowired private eu.taxido.backend.drivers.application.DriverService drivers;
    @LocalServerPort private int port;
    private JdbcTemplate migration;
    private Actor admin,customer,other,driver;
    private String tariffId,quote,bookingId;
    private UUID driverId,vehicleId;
    private static final String OFFERS="/api/v1/drivers/me/offers";
    @BeforeEach void fixture() throws Exception {
        migration=new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD));
        migration.execute("TRUNCATE taxido.pricing_tariff_version CASCADE");migration.execute("TRUNCATE taxido.identity_account CASCADE");migration.execute("TRUNCATE taxido.identity_rate_limit");
        OSRM.reset();clock.now=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);String hash=passwords.encode(PASSWORD);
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


    private static final String COMMAND="/api/v1/admin/dispatch/offers",QUEUE="/api/v1/admin/dispatch/queue",CONTACT="/api/v1/drivers/me/active-booking/customer-contact";
    private String assignment(){return API+"/"+bookingId+"/assignment";}
    private String createOffer()throws Exception {
        var response=post(COMMAND,Map.of("bookingId",bookingId,"driverId",driverId),admin,null);assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(201);return tree(response).get("offerId").asString();
    }
    private void accept(String offer)throws Exception {assertThat(post(OFFERS+"/"+offer+"/accept",Map.of(),driver,null).statusCode()).isEqualTo(200);}
    private void accepted()throws Exception {accept(createOffer());}
    private void arrive()throws Exception {assertThat(post("/api/v1/drivers/me/bookings/"+bookingId+"/arrive",Map.of(),driver,null).statusCode()).isEqualTo(200);}
    private void start()throws Exception {arrive();assertThat(post("/api/v1/drivers/me/bookings/"+bookingId+"/start",Map.of(),driver,null).statusCode()).isEqualTo(200);}
    private HttpResponse<String> complete()throws Exception {return post("/api/v1/drivers/me/bookings/"+bookingId+"/complete",Map.of(),driver,null);}
    private HttpResponse<String> abort()throws Exception {return post("/api/v1/admin/bookings/"+bookingId+"/abort",Map.of("reasonCode","OPERATIONAL_FAILURE"),admin,key());}
    @Test void httpOnlyFulfillmentLifecycleAndPrivacy()throws Exception {
        var waiting=ok(QUEUE,admin);assertThat(waiting.get("items").get(0).get("bookingId").asString()).isEqualTo(bookingId);
        assertThat(ok(QUEUE+"/"+bookingId+"/candidates",admin).get("items").get(0).get("driverId").asString()).isEqualTo(driverId.toString());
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
        accepted();UUID reservedVehicle=vehicleId;presence(driver,false);
        assertThat(post("/api/v1/admin/drivers/"+driverId+"/vehicle-assignments/current/end",null,admin,null).statusCode()).isEqualTo(204);
        var response=post("/api/v1/admin/vehicles",Map.of("registrationNumber","BA555AB","brand","Other","model","Replacement","passengerCapacity",4,"category","ECONOMY"),admin,null);
        assertThat(response.statusCode()).isEqualTo(201);UUID replacement=UUID.fromString(tree(response).get("vehicleId").asString());
        post("/api/v1/admin/vehicles/"+replacement+"/approve",null,admin,null);post("/api/v1/admin/vehicles/"+replacement+"/activity",Map.of("active",true),admin,null);
        assertThat(post("/api/v1/admin/drivers/"+driverId+"/vehicle-assignments",Map.of("vehicleId",replacement),admin,null).statusCode()).isEqualTo(201);
        assertThat(drivers.dispatchCandidate(driverId).vehicleId()).isEqualTo(replacement);
        String before=snapshot();var result=ok(assignment(),customer);assertThat(result.get("vehicle").get("vehicleId").asString()).isEqualTo(reservedVehicle.toString());assertThat(result.get("vehicle").get("registrationNumber").asString()).isEqualTo("BA123AB");
        assertContact(ok(CONTACT,driver),bookingId,"Test Customer","+421900123456");assertThat(snapshot()).isEqualTo(before);assertThat(count("dispatch_capacity_reservation")).isEqualTo(1);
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
        String first=createOffer();var losing=post(COMMAND,Map.of("bookingId",bookingId,"driverId",secondId),admin,null);assertThat(losing.statusCode()).isEqualTo(201);accept(first);
        denied(getPath(CONTACT,colleague));assertThat(ok(OFFERS+"/"+tree(losing).get("offerId").asString(),colleague).has("customer")).isFalse();
        var recovery=ok("/api/v1/admin/bookings/"+bookingId,admin);assertThat(recovery.has("customer")).isFalse();assertThat(recovery.has("contact")).isFalse();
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
    private void presence(Actor actor,boolean online)throws Exception {assertThat(request("PATCH","/api/v1/drivers/me/presence",Map.of("online",online),actor.token(),null,null,new LinkedHashMap<>()).statusCode()).isEqualTo(200);}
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
    private HttpResponse<String> create(String q,String key,Actor actor) throws Exception {return post(API,body(q),actor,key);}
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
    static class MutableClock extends Clock {volatile Instant now=Instant.now();public ZoneId getZone() {return ZoneOffset.UTC;}public Clock withZone(ZoneId zone) {return Clock.fixed(now,zone);}public Instant instant() {return now;}}
}
