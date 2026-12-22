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
@Import({DispatchOffersIntegrationTest.Configuration.class,GoPayTestConfiguration.class})
class DispatchOffersIntegrationTest {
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
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD).defaultSchema("taxido").createSchemas(false).target("11").load().migrate();
        flyway=Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD).defaultSchema("taxido").createSchemas(false).load();
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(58);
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
    private UUID driverId,vehicleId;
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
        assertThat(post(TARIFFS+"/"+tariffId+"/activate",null,admin,null).statusCode()).isEqualTo(200);quote=createQuote(customer,false);
        bookingId=tree(create(quote,key(),customer)).get("bookingId").asString();driverId=readyDriver(driver,"BA123AB");vehicleId=drivers.dispatchCandidate(driverId).vehicleId();
    }
    @AfterAll static void stop() throws Exception {ROUTING.close();if(coverage!=null) {Files.deleteIfExists(coverage);Files.deleteIfExists(coverage.getParent());}}

    @Test void trustedCreationStoresOfferContextAndSystemAuditWithoutBookingOrCapacityMutation() throws Exception {
        var o=offer();assertThat(o.status()).isEqualTo("OFFERED");assertThat(o.actionable()).isTrue();assertThat(o.vehicleId()).isEqualTo(vehicleId);
        assertThat(o.expiresAt()).isEqualTo(o.createdAt().plusSeconds(15));assertThat(bookingState()).isEqualTo("SEARCHING");assertOffers(1,1);
        var audit=runtime.queryForMap("SELECT previous_state,new_state,actor_type,actor_driver_id,reason_code FROM taxido.dispatch_offer_audit");
        assertThat(audit).containsEntry("previous_state",null).containsEntry("new_state","OFFERED").containsEntry("actor_type","SYSTEM").containsEntry("actor_driver_id",null).containsEntry("reason_code","OFFER_CREATED");
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.booking_transition_audit",Integer.class)).isEqualTo(1);
    }
    @Test void creationIsDisabledWithoutApprovedPolicy() {
        var disabled=new eu.taxido.backend.dispatch.application.DispatchService(offers,bookings,drivers,null,null,null,new eu.taxido.backend.dispatch.application.DispatchPolicy(false,2),clock,null,null,null,null,null,null,null,null,null,null);
        assertThatThrownBy(()->disabled.createAutomaticOffer(null)).isInstanceOf(eu.taxido.backend.dispatch.application.DispatchException.class).hasMessage("Automatic evaluation is disabled.");assertOffers(0,0);
    }
    @ParameterizedTest @ValueSource(strings={"WAITING_PAYMENT","ASSIGNED","ARRIVED","IN_PROGRESS","COMPLETED","CANCELLED","EXPIRED","ABORTED"})
    void onlySearchingBookingsCanBeOffered(String status) {
        assertThatThrownBy(()->migration.update("UPDATE taxido.booking SET status=?,arrived_at=CASE WHEN ? IN ('ARRIVED','IN_PROGRESS') THEN created_at END,started_at=CASE WHEN ?='IN_PROGRESS' THEN created_at END WHERE id=?",status,status,status,UUID.fromString(bookingId))).isInstanceOf(DataAccessException.class);
        doAnswer(i->BookingReceiptTestFixtures.status(i.callRealMethod(),status)).when(bookingRepository).forDispatch(any());
        doAnswer(i->BookingReceiptTestFixtures.status(i.callRealMethod(),status)).when(bookingRepository).lockForDispatch(any());
        assertThatThrownBy(this::offer).isInstanceOf(eu.taxido.backend.dispatch.application.DispatchException.class);assertOffers(0,0);
        assertThat(bookingState()).isEqualTo("SEARCHING");
    }
    @Test void bookingDeadlineIsAuthoritativeButQuoteExpiryIsNot() {
        clock.now=clock.now.plusSeconds(301);var original=offer();assertThat(original.actionable()).isTrue();clock.now=clock.now.plusSeconds(299);
        assertThat(dispatch.reconcileBatch()).isEqualTo(1);assertThat(offer().offerId()).isEqualTo(original.offerId());assertOffers(1,2);assertThat(bookingState()).isEqualTo("SEARCHING");
    }
    @Test void missingBookingAndCandidateFailClosed() {
        assertThatThrownBy(()->eu.taxido.backend.dispatch.application.AutomaticOfferFixture.offer(app,UUID.randomUUID(),driverId)).isInstanceOf(eu.taxido.backend.dispatch.application.DispatchException.class);
        assertThatThrownBy(()->eu.taxido.backend.dispatch.application.AutomaticOfferFixture.offer(app,UUID.fromString(bookingId),UUID.randomUUID())).isInstanceOf(eu.taxido.backend.dispatch.application.DispatchException.class);assertOffers(0,0);
    }
    @ParameterizedTest @ValueSource(strings={"account","role","pending","suspended","offline","assignment","vehicleActive","vehicleApproval","category"})
    void ineligibleDriverOrVehicleCannotReceiveOffer(String cause) throws Exception {invalidate(cause);assertThatThrownBy(this::offer).isInstanceOf(RuntimeException.class);assertOffers(0,0);}
    @Test void inconsistentFleetContextCannotReceiveOffer() throws Exception {
        String fleet=fleet();migration.update("INSERT INTO taxido.fleet_driver_affiliation(id,fleet_id,driver_id,started_by,started_at) VALUES (?,?,?,?,?)",UUID.randomUUID(),UUID.fromString(fleet),driverId,admin.id(),java.sql.Timestamp.from(clock.now));
        assertThatThrownBy(this::offer).isInstanceOf(RuntimeException.class);assertOffers(0,0);
    }
    @Test void sharedActiveFleetIsEligibleButInactiveFleetIsNot() throws Exception {
        String fleet=attachFleet();assertThat(offer().actionable()).isTrue();assertThat(post("/api/v1/admin/fleets/"+fleet+"/activity",Map.of("active",false,"reason","Isolated test"),admin,null).statusCode()).isEqualTo(200);
        String next=anotherBooking();
        assertThatThrownBy(()->eu.taxido.backend.dispatch.application.AutomaticOfferFixture.offer(app,UUID.fromString(next),driverId))
                .isInstanceOf(eu.taxido.backend.drivers.application.DriverException.class);
        assertThat(dispatch.reconcileBatch()).isEqualTo(1);assertThat(offerState()).isEqualTo("REVOKED");
    }
    @Test void repeatedCreationIncludingAfterDeclineNeverReoffersOrExtendsTtl() throws Exception {
        var first=offer();assertThat(offer().offerId()).isEqualTo(first.offerId());assertThat(decline(first.offerId(),driver).statusCode()).isEqualTo(200);
        var retried=offer();assertThat(retried.offerId()).isEqualTo(first.offerId());assertThat(retried.expiresAt()).isEqualTo(first.expiresAt());assertThat(retried.status()).isEqualTo("DECLINED");assertOffers(1,2);
    }
    @Test void driverReadsOwnOfferWithoutCustomerContactOrMoney() throws Exception {
        var o=offer();var response=getOffer(o.offerId(),driver);assertThat(response.statusCode()).isEqualTo(200);assertThat(response.body()).doesNotContain(customer.email(),customer.token(),"Test Customer","+421900123456","grossTotal","commission","accountId","sessionId","driverId");
        assertThat(tree(response).get("routePrecision").asString()).isEqualTo("APPROXIMATE_0_01_DEGREE");assertThat(tree(response).get("routePreview").size()).isEqualTo(2);
    }
    @Test void eligibleOwnOfferHasOnlyCoarseTripTotalsFromStoredQuote() throws Exception {
        var booking=UUID.fromString(bookingId);
        var offer=offer();
        migration.update("DELETE FROM taxido.pricing_quote_route WHERE quote_id=(SELECT quote_id FROM taxido.booking WHERE id=?)",booking);
        var withoutStoredRoute=getOffer(offer.offerId(),driver);
        assertThat(withoutStoredRoute.statusCode()).isEqualTo(200);
        assertThat(tree(withoutStoredRoute).has("tripEstimate")).isFalse();
        migration.update("""
                INSERT INTO taxido.pricing_quote_route(quote_id,provider,route,acquired_at)
                SELECT quote_id,'synthetic_route',CAST(? AS jsonb),now() FROM taxido.booking WHERE id=?
                ""","""
                {"provider":"synthetic_route","distanceMeters":2550,"durationSeconds":449,
                "encodedPolyline":"PRIVATE_GEOMETRY","pickupMunicipalityCode":"PRIVATE_CODE"}
                """,booking);
        var detail=getOffer(offer.offerId(),driver);
        assertThat(detail.statusCode()).isEqualTo(200);
        assertThat(tree(detail).get("tripEstimate").size()).isEqualTo(2);
        assertThat(tree(detail).get("tripEstimate").get("durationMinutes").asInt()).isEqualTo(7);
        assertThat(tree(detail).get("tripEstimate").get("distanceKilometers").asInt()).isEqualTo(3);
        assertThat(detail.body()).doesNotContain("PRIVATE_GEOMETRY","PRIVATE_CODE","distanceMeters","durationSeconds","grossTotal");
        assertThat(tree(getPath(OFFERS,driver)).get("items").get(0).get("tripEstimate"))
                .isEqualTo(tree(detail).get("tripEstimate"));
        // The offer states the booked price and payment method; both disappear with the live offer.
        var stored=migration.queryForMap("SELECT gross_total,currency,payment_method FROM taxido.booking WHERE id=?",booking);
        assertThat(tree(detail).get("payment").size()).isEqualTo(3);
        assertThat(tree(detail).get("payment").get("amount").decimalValue())
                .isEqualByComparingTo((java.math.BigDecimal)stored.get("gross_total"));
        assertThat(tree(detail).get("payment").get("currency").asText()).isEqualTo(stored.get("currency"));
        assertThat(tree(detail).get("payment").get("method").asText()).isEqualTo(stored.get("payment_method"));
        var declined=tree(decline(offer.offerId(),driver));
        assertThat(declined.has("payment")).isFalse();
        assertThat(declined.has("tripEstimate")).isFalse();
        assertThat(tree(getOffer(offer.offerId(),driver)).has("tripEstimate")).isFalse();
    }
    @Test void routePreviewRoundsCoordinatesOfPickupAndDropoff() throws Exception {
        var input=Map.of("pickup",Map.of("latitude",48.1234567,"longitude",17.1234567),"dropoff",Map.of("latitude",48.4567891,"longitude",17.4567891),"serviceType","TAXI","vehicleCategory","ECONOMY");
        var q=post("/api/v1/quotes",input,customer,null);String id=tree(create(tree(q).get("quoteId").asString(),key(),customer)).get("bookingId").asString();var o=eu.taxido.backend.dispatch.application.AutomaticOfferFixture.offer(app,UUID.fromString(id),driverId);
        var response=getOffer(o.offerId(),driver);assertThat(response.statusCode()).isEqualTo(200);
        var preview=tree(response).get("routePreview");
        assertThat(preview.size()).isEqualTo(2);
        assertThat(preview.get(0).get("latitude").asDecimal()).isEqualByComparingTo("48.12");
        assertThat(preview.get(1).get("kind").asString()).isEqualTo("DROPOFF");
        assertThat(preview.get(1).get("longitude").asDecimal()).isEqualByComparingTo("17.46");
    }
    @Test void foreignOfferAndMissingOfferHaveIdentical404AndForeignListIsEmpty() throws Exception {
        var o=offer();Actor second=seed("second@example.test","DRIVER",passwords.encode(PASSWORD));readyDriver(second,"BA456CD");
        var foreign=getOffer(o.offerId(),second);var missing=getOffer(UUID.randomUUID(),second);assertThat(foreign.statusCode()).isEqualTo(404);assertThat(foreign.body()).isEqualTo(missing.body());assertThat(tree(getPath(OFFERS,second)).get("items").size()).isZero();assertThat(decline(o.offerId(),second).statusCode()).isEqualTo(404);assertOffers(1,1);
    }
    @Test void anonymousCustomerAndAdminCannotReadOrDecline() throws Exception {
        var o=offer();assertThat(getPath(OFFERS,null).statusCode()).isEqualTo(401);for(Actor actor:List.of(customer,admin)) {assertThat(getOffer(o.offerId(),actor).statusCode()).isEqualTo(403);assertThat(decline(o.offerId(),actor).statusCode()).isEqualTo(403);}assertOffers(1,1);
    }
    @Test void roleRevocationAndSessionRevocationImmediatelyStopDriverAccess() throws Exception {
        var o=offer();migration.update("DELETE FROM taxido.identity_account_role WHERE account_id=?",driver.id());assertThat(getOffer(o.offerId(),driver).statusCode()).isEqualTo(403);
        migration.update("INSERT INTO taxido.identity_account_role VALUES (?,'DRIVER')",driver.id());migration.update("UPDATE taxido.identity_session SET revoked_at=now() WHERE account_id=?",driver.id());assertThat(getOffer(o.offerId(),driver).statusCode()).isEqualTo(401);assertOffers(1,1);
    }
    @Test void ownListHasBoundedPagesAndStableUniqueOrdering() throws Exception {
        var a=offer();assertThat(decline(a.offerId(),driver).statusCode()).isEqualTo(200);var b=eu.taxido.backend.dispatch.application.AutomaticOfferFixture.offer(app,UUID.fromString(anotherBooking()),driverId);assertThat(decline(b.offerId(),driver).statusCode()).isEqualTo(200);var c=eu.taxido.backend.dispatch.application.AutomaticOfferFixture.offer(app,UUID.fromString(anotherBooking()),driverId);
        var expected=java.util.stream.Stream.of(a.offerId(),b.offerId(),c.offerId()).map(UUID::toString).sorted(java.util.Comparator.reverseOrder()).toList();
        var first=tree(getPath(OFFERS+"?page=0&size=2",driver));var second=tree(getPath(OFFERS+"?page=1&size=2",driver));assertThat(first.get("hasNext").asBoolean()).isTrue();assertThat(second.get("hasNext").asBoolean()).isFalse();
        assertThat(first.get("items").get(0).get("offerId").asString()).isEqualTo(expected.get(0));assertThat(first.get("items").get(1).get("offerId").asString()).isEqualTo(expected.get(1));assertThat(second.get("items").get(0).get("offerId").asString()).isEqualTo(expected.get(2));
    }
    @ParameterizedTest @ValueSource(strings={"page=-1","page=10001","size=0","size=101","page=bad"}) void invalidPaginationIs400(String query) throws Exception {assertThat(getPath(OFFERS+"?"+query,driver).statusCode()).isEqualTo(400);}
    @Test void declineIsAtomicAndRepeatedDeclineHasOnlyOneDriverAudit() throws Exception {
        var o=offer();var first=decline(o.offerId(),driver);assertThat(first.statusCode()).isEqualTo(200);assertThat(tree(first).get("status").asString()).isEqualTo("DECLINED");assertThat(decline(o.offerId(),driver).body()).isEqualTo(first.body());assertOffers(1,2);
        var a=runtime.queryForMap("SELECT previous_state,new_state,actor_type,actor_driver_id,reason_code FROM taxido.dispatch_offer_audit WHERE new_state='DECLINED'");assertThat(a).containsEntry("previous_state","OFFERED").containsEntry("actor_type","DRIVER").containsEntry("actor_driver_id",driverId).containsEntry("reason_code","DRIVER_DECLINED");assertThat(bookingState()).isEqualTo("SEARCHING");
    }
    @ParameterizedTest @ValueSource(strings={"driverId","bookingId","status","reason","vehicleId"}) void declineRejectsUntrustedFields(String field) throws Exception {var o=offer();assertThat(post(OFFERS+"/"+o.offerId()+"/decline",Map.of(field,"untrusted"),driver,null).statusCode()).isEqualTo(400);assertOffers(1,1);}
    @Test void cookieOffersRequireCsrfAndRejectMixedTransport() throws Exception {
        var o=offer();csrf();assertThat(request("POST","/api/v1/web/auth/login",Map.of("email",driver.email(),"password",PASSWORD),null,null,jar.get(cookies.csrfCookieName()),jar).statusCode()).isEqualTo(204);csrf();
        assertThat(request("GET",OFFERS+"/"+o.offerId(),null,null,null,null,jar).statusCode()).isEqualTo(200);
        assertThat(request("POST",OFFERS+"/"+o.offerId()+"/decline",Map.of(),null,null,null,jar).statusCode()).isEqualTo(403);
        assertThat(request("POST",OFFERS+"/"+o.offerId()+"/decline",Map.of(),driver.token(),null,jar.get(cookies.csrfCookieName()),jar).statusCode()).isEqualTo(400);
        assertThat(request("POST",OFFERS+"/"+o.offerId()+"/decline",Map.of(),null,null,jar.get(cookies.csrfCookieName()),jar).statusCode()).isEqualTo(200);assertOffers(1,2);
    }
    @Test void ttlBoundaryMasksOfferBeforeWorkerAndExpiresExactlyOnce() throws Exception {
        var o=offer();clock.now=o.expiresAt().minusNanos(1000);assertThat(dispatch.reconcileBatch()).isZero();clock.now=o.expiresAt();
        var stale=tree(getOffer(o.offerId(),driver));assertThat(stale.get("status").asString()).isEqualTo("OFFERED");assertThat(stale.get("effectiveStatus").asString()).isEqualTo("EXPIRED");assertThat(stale.get("actionable").asBoolean()).isFalse();assertThat(decline(o.offerId(),driver).statusCode()).isEqualTo(409);
        assertThat(dispatch.reconcileBatch()).isEqualTo(1);assertThat(dispatch.reconcileBatch()).isZero();assertThat(offerState()).isEqualTo("EXPIRED");assertOffers(1,2);
    }
    @Test void cancelledBookingMasksThenRevokesOfferWithoutReverseDependency() throws Exception {
        var o=offer();assertThat(post(API+"/"+bookingId+"/cancel",Map.of(),customer,null).statusCode()).isEqualTo(200);
        var stale=tree(getOffer(o.offerId(),driver));assertThat(stale.get("effectiveStatus").asString()).isEqualTo("REVOKED");assertThat(stale.get("actionable").asBoolean()).isFalse();assertThat(offerState()).isEqualTo("OFFERED");assertThat(decline(o.offerId(),driver).statusCode()).isEqualTo(409);
        assertThat(dispatch.reconcileBatch()).isEqualTo(1);assertThat(dispatch.reconcileBatch()).isZero();assertThat(offerState()).isEqualTo("REVOKED");assertThat(bookingState()).isEqualTo("CANCELLED");assertOffers(1,2);
    }
    @Test void insufficientSearchWindowPreventsCreation() {
        clock.now=clock.now.plusSeconds(590);
        assertThatThrownBy(this::offer).isInstanceOf(eu.taxido.backend.dispatch.application.DispatchException.class)
                .hasMessage("Insufficient response window.");
        assertOffers(0,0);
    }
    @Test void expiredBookingRevokesAnOfferWhoseOwnTtlHasNotElapsed() throws Exception {
        var o=offer();migration.update("UPDATE taxido.booking SET search_deadline=? WHERE id=?",java.sql.Timestamp.from(clock.now.plusSeconds(5)),UUID.fromString(bookingId));clock.now=clock.now.plusSeconds(5);
        assertThat(bookings.expireDueBatch()).isEqualTo(1);assertThat(bookingState()).isEqualTo("EXPIRED");
        assertThat(tree(getOffer(o.offerId(),driver)).get("effectiveStatus").asString()).isEqualTo("REVOKED");
        assertThat(dispatch.reconcileBatch()).isEqualTo(1);assertThat(offerState()).isEqualTo("REVOKED");assertOffers(1,2);
    }
    @ParameterizedTest @ValueSource(strings={"offline","suspended","vehicleActive","vehicleApproval","assignment","category"})
    void changedEligibilityNeverAppearsActionableAndIsReconciled(String cause) throws Exception {var o=offer();invalidate(cause);assertThat(tree(getOffer(o.offerId(),driver)).get("actionable").asBoolean()).isFalse();assertThat(decline(o.offerId(),driver).statusCode()).isEqualTo(409);assertThat(dispatch.reconcileBatch()).isEqualTo(1);assertThat(offerState()).isEqualTo("REVOKED");assertOffers(1,2);}
    @Test void twoConcurrentCreationRetriesGetOnePermanentOffer() throws Exception {var results=race(this::offer,this::offer);assertThat(results.get(0).offerId()).isEqualTo(results.get(1).offerId());assertOffers(1,1);}
    @Test void concurrentCandidatesCanCreateOnlyOnePendingOfferWithoutReservation() throws Exception {
        Actor second=seed("second@example.test","DRIVER",passwords.encode(PASSWORD));
        UUID secondId=readyDriver(second,"BA456CD");
        var results=race(()->attemptOffer(driverId),()->attemptOffer(secondId));
        assertThat(results).containsExactlyInAnyOrder("CREATED","AUTOMATIC_OFFER_PENDING");
        assertOffers(1,1);
        assertThat(bookingState()).isEqualTo("SEARCHING");
        assertThat(count("dispatch_capacity_reservation")).isZero();
    }
    private String attemptOffer(UUID candidate) {
        try {eu.taxido.backend.dispatch.application.AutomaticOfferFixture.offer(app,UUID.fromString(bookingId),candidate);return "CREATED";}
        catch(eu.taxido.backend.dispatch.application.DispatchException conflict) {return conflict.code();}
    }
    @Test void parallelDeclinesHaveOneTransition() throws Exception {var o=offer();var replies=race(()->decline(o.offerId(),driver),()->decline(o.offerId(),driver));assertThat(replies).allSatisfy(r->assertThat(r.statusCode()).isEqualTo(200));assertOffers(1,2);}
    @Test void declineVsExpirationAtDeadlineHasOneTerminalAudit() throws Exception {var o=offer();clock.now=o.expiresAt();var results=race(()->decline(o.offerId(),driver),dispatch::reconcileBatch);assertThat(((HttpResponse<?>)results.get(0)).statusCode()).isEqualTo(409);assertThat(offerState()).isEqualTo("EXPIRED");assertOffers(1,2);}
    @Test void twoWorkersCannotExpireOneOfferTwice() throws Exception {var o=offer();clock.now=o.expiresAt();var results=race(dispatch::reconcileBatch,dispatch::reconcileBatch);assertThat(results.stream().mapToInt(Integer::intValue).sum()).isEqualTo(1);assertOffers(1,2);}
    @Test void bookingCancellationRacingCreationNeverLeavesActionableOffer() throws Exception {
        race(()->{try{return offer().offerId().toString();}catch(eu.taxido.backend.dispatch.application.DispatchException | eu.taxido.backend.drivers.application.DriverException | eu.taxido.backend.identity.application.IdentityException rejected){return "rejected";}},()->{assertThat(post(API+"/"+bookingId+"/cancel",Map.of(),customer,null).statusCode()).isEqualTo(200);return "cancelled";});
        assertThat(bookingState()).isEqualTo("CANCELLED");assertThat(count("dispatch_offer")).isBetween(0,1);if(count("dispatch_offer")==1){UUID id=runtime.queryForObject("SELECT id FROM taxido.dispatch_offer",UUID.class);assertThat(tree(getOffer(id,driver)).get("actionable").asBoolean()).isFalse();dispatch.reconcileBatch();assertThat(offerState()).isEqualTo("REVOKED");}
    }
    @ParameterizedTest @ValueSource(strings={"suspend","vehicle","assignment","fleet"}) void changingEligibilityRacingCreationIsSerializedOrInvalidated(String change) throws Exception {
        String fleet=change.equals("fleet")?attachFleet():null;
        race(()->{try{return offer().offerId().toString();}catch(eu.taxido.backend.dispatch.application.DispatchException | eu.taxido.backend.drivers.application.DriverException | eu.taxido.backend.identity.application.IdentityException rejected){return "rejected";}},()->{
            if(change.equals("suspend")) assertThat(post("/api/v1/admin/drivers/"+driverId+"/suspend",Map.of("reason","Isolated test"),admin,null).statusCode()).isEqualTo(200);
            if(change.equals("vehicle")) assertThat(post("/api/v1/admin/vehicles/"+vehicleId+"/suspend",Map.of("reason","Isolated test"),admin,null).statusCode()).isEqualTo(200);
            if(change.equals("assignment")) assertThat(post("/api/v1/admin/drivers/"+driverId+"/vehicle-assignments/current/end",null,admin,null).statusCode()).isEqualTo(204);
            if(change.equals("fleet")) assertThat(post("/api/v1/admin/fleets/"+fleet+"/activity",Map.of("active",false,"reason","Isolated test"),admin,null).statusCode()).isEqualTo(200);return "changed";});
        assertThat(count("dispatch_offer")).isBetween(0,1);if(count("dispatch_offer")==1){UUID id=runtime.queryForObject("SELECT id FROM taxido.dispatch_offer",UUID.class);assertThat(tree(getOffer(id,driver)).get("actionable").asBoolean()).isFalse();dispatch.reconcileBatch();assertThat(offerState()).isEqualTo("REVOKED");}
    }
    @Test void workerSkipsLockedOfferAndRetriesLater() throws Exception {
        var o=offer();clock.now=o.expiresAt();try(var connection=java.sql.DriverManager.getConnection(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD)) {connection.setAutoCommit(false);try(var statement=connection.prepareStatement("SELECT id FROM taxido.dispatch_offer WHERE id=? FOR UPDATE")){statement.setObject(1,o.offerId());statement.executeQuery().close();}assertThat(dispatch.reconcileBatch()).isZero();connection.rollback();}assertThat(dispatch.reconcileBatch()).isEqualTo(1);assertOffers(1,2);
    }
    @Test void reconciliationIsBoundedAndDoesNotStarveUncheckedOffers() throws Exception {offer();eu.taxido.backend.dispatch.application.AutomaticOfferFixture.offer(app,UUID.fromString(anotherBooking()),readyDriver(seed("second@example.test","DRIVER",passwords.encode(PASSWORD)),"BA456CD"));eu.taxido.backend.dispatch.application.AutomaticOfferFixture.offer(app,UUID.fromString(anotherBooking()),readyDriver(seed("third@example.test","DRIVER",passwords.encode(PASSWORD)),"BA789EF"));assertThat(dispatch.reconcileBatch()).isZero();assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.dispatch_offer WHERE last_checked_at IS NOT NULL",Integer.class)).isEqualTo(2);dispatch.reconcileBatch();assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.dispatch_offer WHERE last_checked_at IS NOT NULL",Integer.class)).isEqualTo(3);assertOffers(3,3);}
    @ParameterizedTest @ValueSource(strings={"insert","audit"}) void creationFailureRollsBackOfferAndAuditAndAllowsRetry(String stage) {
        var failed=new AtomicBoolean();if(stage.equals("insert"))doAnswer(i->{i.callRealMethod();if(failed.compareAndSet(false,true))throw failure();return null;}).when(offers).insert(any());else doAnswer(i->{i.callRealMethod();if(failed.compareAndSet(false,true))throw failure();return null;}).when(offers).audit(any(),any(),any(),any());
        assertThatThrownBy(this::offer).isInstanceOf(DataAccessException.class);assertOffers(0,0);assertThat(bookingState()).isEqualTo("SEARCHING");offer();assertOffers(1,1);
    }
    @Test void declineAuditFailureRollsBackStateAndHttpRetrySucceeds() throws Exception {var o=offer();var failed=new AtomicBoolean();doAnswer(i->{i.callRealMethod();if(failed.compareAndSet(false,true))throw failure();return null;}).when(offers).audit(any(),org.mockito.ArgumentMatchers.eq("DECLINED"),any(),any());assertThat(decline(o.offerId(),driver).statusCode()).isEqualTo(503);assertThat(offerState()).isEqualTo("OFFERED");assertOffers(1,1);assertThat(decline(o.offerId(),driver).statusCode()).isEqualTo(200);assertOffers(1,2);}
    @Test void workerAuditFailureRollsBackAlreadyChangedBatchRows() throws Exception {var o=offer();eu.taxido.backend.dispatch.application.AutomaticOfferFixture.offer(app,UUID.fromString(anotherBooking()),readyDriver(seed("second@example.test","DRIVER",passwords.encode(PASSWORD)),"BA456CD"));clock.now=o.expiresAt();var events=new java.util.concurrent.atomic.AtomicInteger();doAnswer(i->{i.callRealMethod();if(events.incrementAndGet()==2)throw failure();return null;}).when(offers).audit(any(),any(),any(),any());assertThatThrownBy(dispatch::reconcileBatch).isInstanceOf(DataAccessException.class);assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.dispatch_offer WHERE status='OFFERED'",Integer.class)).isEqualTo(2);assertOffers(2,2);assertThat(dispatch.reconcileBatch()).isEqualTo(2);assertOffers(2,4);}
    @Test void v12ConstraintsAndRuntimePrivilegesProtectPermanentContextAndHistory() throws Exception {
        var o=offer();assertThat(flyway.migrate().migrationsExecuted).isZero();assertThat(flyway.validateWithResult().validationSuccessful).isTrue();assertThat(flyway.info().current().getVersion().toString()).isEqualTo("69");
        for(String sql:List.of("UPDATE taxido.dispatch_offer SET booking_id=booking_id","UPDATE taxido.dispatch_offer SET driver_id=driver_id","UPDATE taxido.dispatch_offer SET vehicle_id=vehicle_id","UPDATE taxido.dispatch_offer SET assignment_id=assignment_id","UPDATE taxido.dispatch_offer SET expires_at=expires_at","UPDATE taxido.dispatch_offer SET route_preview='[]'::jsonb","UPDATE taxido.dispatch_offer_audit SET reason_code=reason_code","DELETE FROM taxido.dispatch_offer","DELETE FROM taxido.dispatch_offer_audit","ALTER TABLE taxido.dispatch_offer ADD bad integer"))assertThatThrownBy(()->runtime.execute(sql)).isInstanceOf(DataAccessException.class);
        for(String sql:List.of("UPDATE taxido.dispatch_offer SET status='ACCEPTED'","UPDATE taxido.dispatch_offer SET status='DECLINED'","UPDATE taxido.dispatch_offer SET status='DECLINED',responded_at=created_at,closed_at=NULL,reason_code='DRIVER_DECLINED'","UPDATE taxido.dispatch_offer SET status='EXPIRED',closed_at='infinity',reason_code='OFFER_TTL_ELAPSED'","UPDATE taxido.dispatch_offer SET status='EXPIRED',closed_at=created_at,reason_code='OFFER_TTL_ELAPSED'"))assertThatThrownBy(()->runtime.execute(sql)).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(()->runtime.update("INSERT INTO taxido.dispatch_offer SELECT ?,booking_id,driver_id,vehicle_id,assignment_id,status,created_at,expires_at,responded_at,closed_at,reason_code,route_preview,vehicle_category,last_checked_at,automatic FROM taxido.dispatch_offer WHERE id=?",UUID.randomUUID(),o.offerId())).isInstanceOf(DataAccessException.class);assertOffers(1,1);
    }
    @Test void noCustomerCandidateSelectionOrAdminOverrideAcceptanceExists() throws Exception {var o=offer();assertThat(post("/api/v1/dispatch/offers",Map.of("bookingId",bookingId,"driverId",driverId),customer,null).statusCode()).isEqualTo(403);assertThat(post(OFFERS+"/"+o.offerId()+"/accept",Map.of(),admin,null).statusCode()).isEqualTo(403);assertThat(bookingState()).isEqualTo("SEARCHING");assertOffers(1,1);}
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
