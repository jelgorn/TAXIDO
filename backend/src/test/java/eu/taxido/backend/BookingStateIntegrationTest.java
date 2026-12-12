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
import eu.taxido.backend.bookings.domain.BookingStop;
import eu.taxido.backend.bookings.repository.BookingRepository;
import eu.taxido.backend.customers.application.CustomerService;
import eu.taxido.backend.identity.infrastructure.TokenSecrets;
import eu.taxido.backend.identity.infrastructure.WebCookiePolicy;
import eu.taxido.backend.pricing.domain.PriceCalculator;
import eu.taxido.backend.pricing.domain.PriceQuote;
import eu.taxido.backend.pricing.domain.RouteRequest;
import eu.taxido.backend.pricing.domain.RoutingProvider;
import eu.taxido.backend.pricing.domain.TariffVersion;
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
@Import({BookingStateIntegrationTest.Configuration.class,GoPayTestConfiguration.class})
class BookingStateIntegrationTest {
    private static final String PASSWORD="Booking-integration-password",APP_PASSWORD=UUID.randomUUID().toString(),MIGRATION_PASSWORD=UUID.randomUUID().toString();
    private static final String API="/api/v1/bookings",TARIFFS="/api/v1/admin/pricing/tariffs";
    private static final OsrmMock OSRM=new OsrmMock();
    private static Path coverage;
    private static Flyway flyway;
    private static Map<String,Object> historicalBefore,historicalAfter;
    private static Map<String,Object> historicalClassification;
    @Container static final PostgreSQLContainer POSTGRES=new PostgisTestContainer()
            .withDatabaseName("taxido_booking_state_test").withUsername("test_bootstrap").withPassword(UUID.randomUUID().toString())
            .withEnv("TAXIDO_DB_APP_PASSWORD",APP_PASSWORD).withEnv("TAXIDO_DB_MIGRATION_PASSWORD",MIGRATION_PASSWORD)
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/00-bootstrap.sh").toAbsolutePath()),"/docker-entrypoint-initdb.d/00-bootstrap.sh")
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/bootstrap.sql").toAbsolutePath()),"/opt/taxido/bootstrap.sql");
    @DynamicPropertySource static void configure(DynamicPropertyRegistry registry) throws Exception {
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD).defaultSchema("taxido").createSchemas(false).target("10").load().migrate();
        var upgradeJdbc=new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD));
        UUID historical=seedV10(upgradeJdbc);historicalBefore=history(upgradeJdbc,historical,false);
        var upgrade=Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD).defaultSchema("taxido").createSchemas(false);
        assertThat(upgrade.target("61").load().migrate().migrationsExecuted).isEqualTo(51);
        historicalAfter=history(upgradeJdbc,historical,true);
        V2SyntheticHistory.prepare(upgradeJdbc);
        flyway=upgrade.target("latest").load();
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(3);
        assertThat(upgradeJdbc.queryForObject("SELECT count(*) FROM taxido.booking_stop WHERE booking_id=? AND name IS NULL AND formatted_address IS NULL AND place_id IS NULL AND source='UNKNOWN' AND verification='UNVERIFIED'",Integer.class,historical)).isEqualTo(2);
        assertThat(upgradeJdbc.queryForObject("SELECT search_deadline FROM taxido.booking WHERE id=?",java.sql.Timestamp.class,historical)).isNull();
        historicalClassification=upgradeJdbc.queryForMap("SELECT actor_type,reason_code FROM taxido.booking_transition_audit WHERE booking_id=?",historical);
        coverage=Files.createTempDirectory(Path.of("target").toAbsolutePath(),"booking-test-").resolve("coverage.json");
        Files.writeString(coverage,"""
                {"approvalReference":"ISOLATED_BOOKING_TEST","cells":[{"regionCode":"TEST","municipalityCode":"TEST_CITY",
                "minLatitude":48,"maxLatitude":49,"minLongitude":17,"maxLongitude":18}]}
                """);
        registry.add("taxido.bookings.search.enabled",()->true);registry.add("taxido.bookings.search.timeout",()->"PT10M");registry.add("taxido.bookings.search.batch-size",()->2);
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
    @MockitoSpyBean private BookingRepository repository;
    @LocalServerPort private int port;
    private JdbcTemplate migration;
    private Actor admin,customer,other,driver;
    private String tariffId,quote;
    private final Map<String,String> jar=new LinkedHashMap<>();
    @BeforeEach void fixture() throws Exception {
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
        assertThat(post(TARIFFS+"/"+tariffId+"/activate",null,admin,null).statusCode()).isEqualTo(200);quote=createQuote(customer,false);
    }
    @AfterAll static void stop() throws Exception {OSRM.close();if(coverage!=null) {Files.deleteIfExists(coverage);Files.deleteIfExists(coverage.getParent());}}

    @Test void actualV10BookingSnapshotsAndCreateAuditSurviveUpgradeWithoutInventedDeadline() {
        assertThat(historicalAfter).isEqualTo(historicalBefore);
        assertThat(historicalClassification).containsEntry("actor_type","CUSTOMER").containsEntry("reason_code","BOOKING_CREATED");
    }
    @Test void customerCanCancelSearchingBookingWithOneImmutableAudit() throws Exception {
        String id=created();var original=immutable(id);var reply=cancel(id,customer);
        assertThat(reply.statusCode()).isEqualTo(200);assertThat(tree(reply).get("status").asString()).isEqualTo("CANCELLED");
        assertThat(immutable(id)).isEqualTo(original);assertThat(get(id,customer).body()).isEqualTo(reply.body());
        var audit=runtime.queryForMap("SELECT previous_state,new_state,actor_type,actor_account_id,reason_code,occurred_at FROM taxido.booking_transition_audit WHERE operation='CANCEL'");
        assertThat(audit).containsEntry("previous_state","SEARCHING").containsEntry("new_state","CANCELLED").containsEntry("actor_type","CUSTOMER")
                .containsEntry("actor_account_id",customer.id()).containsEntry("reason_code","CUSTOMER_CANCELLED");
        assertThat(((java.sql.Timestamp)audit.get("occurred_at")).toInstant()).isEqualTo(clock.now);assertCounts(1,2,2,1);
    }
    @Test void repeatedCancellationReturnsSameResultWithoutAnotherAudit() throws Exception {
        String id=created();var first=cancel(id,customer);assertThat(cancel(id,customer).body()).isEqualTo(first.body());assertCounts(1,2,2,1);
    }
    @ParameterizedTest @ValueSource(strings={"WAITING_PAYMENT","ASSIGNED","ARRIVED","IN_PROGRESS","COMPLETED","EXPIRED","ABORTED"})
    void cancellationOfUnsupportedStateIs409WithoutMutation(String status) throws Exception {
        String id=created();assertThatThrownBy(()->migration.update("UPDATE taxido.booking SET status=?,arrived_at=CASE WHEN ? IN ('ARRIVED','IN_PROGRESS') THEN created_at END,started_at=CASE WHEN ?='IN_PROGRESS' THEN created_at END WHERE id=?",status,status,status,UUID.fromString(id))).isInstanceOf(DataAccessException.class);
        doAnswer(i->BookingReceiptTestFixtures.status(i.callRealMethod(),status)).when(repository).lockOwn(any(),any());
        var reply=cancel(id,customer);assertThat(reply.statusCode()).isEqualTo(409);assertThat(tree(reply).get("code").asString()).isEqualTo("BOOKING_STATE_CONFLICT");
        assertThat(state(id)).isEqualTo("SEARCHING");assertCounts(1,2,1,1);
    }
    @Test void foreignAndMissingCancellationAreIndistinguishable404() throws Exception {
        String id=created();var foreign=cancel(id,other);var missing=cancel(UUID.randomUUID().toString(),other);
        assertThat(foreign.statusCode()).isEqualTo(404);assertThat(foreign.body()).isEqualTo(missing.body());assertThat(state(id)).isEqualTo("SEARCHING");assertCounts(1,2,1,1);
    }
    @Test void anonymousAdminAndDriverCannotCancel() throws Exception {
        String id=created();assertThat(request("POST",API+"/"+id+"/cancel",Map.of(),null,null,null,new LinkedHashMap<>()).statusCode()).isEqualTo(403);
        assertThat(cancel(id,admin).statusCode()).isEqualTo(403);assertThat(cancel(id,driver).statusCode()).isEqualTo(403);assertCounts(1,2,1,1);
    }
    @Test void disabledAccountRevokedSessionAndRemovedRoleCannotCancel() throws Exception {
        String id=created();migration.update("UPDATE taxido.identity_account SET state='DISABLED' WHERE id=?",customer.id());
        assertThat(cancel(id,customer).statusCode()).isIn(401,403);migration.update("UPDATE taxido.identity_account SET state='ACTIVE' WHERE id=?",customer.id());
        migration.update("DELETE FROM taxido.identity_account_role WHERE account_id=?",customer.id());assertThat(cancel(id,customer).statusCode()).isEqualTo(403);
        migration.update("INSERT INTO taxido.identity_account_role VALUES (?,'CUSTOMER')",customer.id());migration.update("UPDATE taxido.identity_session SET revoked_at=now() WHERE account_id=?",customer.id());
        assertThat(cancel(id,customer).statusCode()).isEqualTo(401);assertThat(state(id)).isEqualTo("SEARCHING");assertCounts(1,2,1,1);
    }
    @ParameterizedTest @ValueSource(strings={"status","customerId","driverId","reason","searchDeadline"})
    void cancellationDoesNotAcceptClientStateIdentityOrUnboundedReason(String field) throws Exception {
        String id=created();assertThat(post(API+"/"+id+"/cancel",Map.of(field,"untrusted"),customer,null).statusCode()).isEqualTo(400);assertCounts(1,2,1,1);
    }
    @Test void cookieCancellationKeepsCsrfAndRejectsMixedTransport() throws Exception {
        String id=created();csrf();assertThat(request("POST","/api/v1/web/auth/login",Map.of("email",customer.email(),"password",PASSWORD),null,null,jar.get(cookies.csrfCookieName()),jar).statusCode()).isEqualTo(204);
        assertThat(request("POST",API+"/"+id+"/cancel",Map.of(),null,null,null,jar).statusCode()).isEqualTo(403);csrf();
        assertThat(request("POST",API+"/"+id+"/cancel",Map.of(),null,null,"wrong",jar).statusCode()).isEqualTo(403);
        assertThat(request("POST",API+"/"+id+"/cancel",Map.of(),customer.token(),null,jar.get(cookies.csrfCookieName()),jar).statusCode()).isEqualTo(400);
        assertThat(request("POST",API+"/"+id+"/cancel",Map.of(),null,null,jar.get(cookies.csrfCookieName()),jar).statusCode()).isEqualTo(200);assertCounts(1,2,2,1);
    }
    @Test void bodylessCancellationIsSupported() throws Exception {assertThat(post(API+"/"+created()+"/cancel",null,customer,null).statusCode()).isEqualTo(200);}
    @Test void searchDeadlineIsServerOwnedAndIndependentOfQuoteExpiry() throws Exception {
        String id=created();Instant created=runtime.queryForObject("SELECT created_at FROM taxido.booking",java.sql.Timestamp.class).toInstant();
        assertThat(deadline(id)).isEqualTo(created.plusSeconds(600));clock.now=created.plusSeconds(301);
        assertThat(bookings.expireDueBatch()).isZero();assertThat(state(id)).isEqualTo("SEARCHING");assertThat(bookings.dispatchContext(UUID.fromString(id)).orElseThrow().ready()).isTrue();
        clock.now=created.plusSeconds(600);assertThat(bookings.dispatchContext(UUID.fromString(id)).orElseThrow().ready()).isFalse();assertThat(bookings.expireDueBatch()).isEqualTo(1);
        assertThat(state(id)).isEqualTo("EXPIRED");assertThat(get(id,customer).statusCode()).isEqualTo(200);
    }
    @Test void expirationAtExactDeadlineWritesSystemAuditAndPreservesSnapshots() throws Exception {
        String id=created();var original=immutable(id);clock.now=deadline(id).minusNanos(1000);assertThat(bookings.expireDueBatch()).isZero();
        clock.now=deadline(id);assertThat(bookings.expireDueBatch()).isEqualTo(1);assertThat(bookings.expireDueBatch()).isZero();
        assertThat(immutable(id)).isEqualTo(original);assertThat(state(id)).isEqualTo("EXPIRED");assertCounts(1,2,2,1);
        var audit=runtime.queryForMap("SELECT previous_state,new_state,actor_type,actor_account_id,reason_code,occurred_at FROM taxido.booking_transition_audit WHERE operation='EXPIRE'");
        assertThat(audit).containsEntry("previous_state","SEARCHING").containsEntry("new_state","EXPIRED").containsEntry("actor_type","SYSTEM")
                .containsEntry("actor_account_id",null).containsEntry("reason_code","SEARCH_DEADLINE_ELAPSED");
        assertThat(((java.sql.Timestamp)audit.get("occurred_at")).toInstant()).isEqualTo(clock.now);
    }
    @ParameterizedTest @ValueSource(strings={"CANCELLED","ASSIGNED","WAITING_PAYMENT","ARRIVED","IN_PROGRESS","COMPLETED","ABORTED"})
    void expirationNeverTouchesNonSearchingBooking(String status) throws Exception {
        String id=created();if(status.equals("CANCELLED")) cancel(id,customer);else {
            assertThatThrownBy(()->migration.update("UPDATE taxido.booking SET status=? WHERE id=?",status,UUID.fromString(id))).isInstanceOf(DataAccessException.class);
            doAnswer(i->BookingReceiptTestFixtures.states(i.callRealMethod(),status)).when(repository).lockDue(any(),org.mockito.ArgumentMatchers.anyInt());
        }
        int audits=count("booking_transition_audit");clock.now=deadline(id);
        if(status.equals("CANCELLED"))assertThat(bookings.expireDueBatch()).isZero();
        else assertThatThrownBy(()->bookings.expireDueBatch()).isInstanceOf(eu.taxido.backend.bookings.application.BookingException.class);
        assertThat(state(id)).isEqualTo(status.equals("CANCELLED")?status:"SEARCHING");assertThat(count("booking_transition_audit")).isEqualTo(audits);
    }
    @Test void bookingWithoutDeadlineIsNeverExpiredOrBackfilled() throws Exception {
        String id=created();migration.update("UPDATE taxido.booking SET search_deadline=NULL WHERE id=?",UUID.fromString(id));
        clock.now=clock.now.plusSeconds(86400);assertThat(bookings.expireDueBatch()).isZero();assertThat(deadline(id)).isNull();assertThat(state(id)).isEqualTo("SEARCHING");
    }
    @Test void disabledPolicyDoesNotExpirePreviouslyStampedDeadline() throws Exception {
        String id=created();clock.now=deadline(id);
        var disabled=new BookingService(org.mockito.Mockito.mock(eu.taxido.backend.bookings.application.BookingRideData.class),repository,customerService,null,clock,new eu.taxido.backend.bookings.application.BookingSearchPolicy(false,"",2),null,null,null,null,null);
        assertThat(disabled.expireDueBatch()).isZero();assertThat(state(id)).isEqualTo("SEARCHING");
    }
    @Test void parallelCancellationRequestsProduceOneTransition() throws Exception {
        String id=created();var replies=race(()->cancel(id,customer),()->cancel(id,customer));assertThat(replies).allSatisfy(r->assertThat(r.statusCode()).isEqualTo(200));
        assertThat(replies.get(0).body()).isEqualTo(replies.get(1).body());assertThat(state(id)).isEqualTo("CANCELLED");assertCounts(1,2,2,1);
    }
    @Test void parallelExpirationWorkersProduceOneTransition() throws Exception {
        String id=created();clock.now=deadline(id);var results=race(bookings::expireDueBatch,bookings::expireDueBatch);
        assertThat(results.stream().mapToInt(Integer::intValue).sum()).isEqualTo(1);assertThat(state(id)).isEqualTo("EXPIRED");assertCounts(1,2,2,1);
    }
    @Test void cancellationAndExpirationHaveOneWinnerAndMatchingAudit() throws Exception {
        String id=created();clock.now=deadline(id);var results=race(()->cancel(id,customer),()->bookings.expireDueBatch());
        var cancelled=(HttpResponse<?>)results.get(0);String state=state(id);assertThat(state).isIn("CANCELLED","EXPIRED");
        assertThat(cancelled.statusCode()).isEqualTo(state.equals("CANCELLED")?200:409);
        assertThat(runtime.queryForObject("SELECT new_state FROM taxido.booking_transition_audit WHERE previous_state='SEARCHING'",String.class)).isEqualTo(state);assertCounts(1,2,2,1);
    }
    @Test void overdueSearchingBookingCanStillBeCancelledBeforeWorkerWins() throws Exception {
        String id=created();clock.now=deadline(id);assertThat(cancel(id,customer).statusCode()).isEqualTo(200);assertThat(bookings.expireDueBatch()).isZero();assertThat(state(id)).isEqualTo("CANCELLED");
    }
    @Test void expirationUsesSkipLockedInsteadOfWaitingForContendedBooking() throws Exception {
        String id=created();clock.now=deadline(id);
        try(var connection=java.sql.DriverManager.getConnection(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD)) {
            connection.setAutoCommit(false);try(var statement=connection.prepareStatement("SELECT id FROM taxido.booking WHERE id=? FOR UPDATE")) {statement.setObject(1,UUID.fromString(id));statement.executeQuery().close();}
            assertThat(bookings.expireDueBatch()).isZero();assertThat(state(id)).isEqualTo("SEARCHING");connection.rollback();
        }
        assertThat(bookings.expireDueBatch()).isEqualTo(1);assertCounts(1,2,2,1);
    }
    @Test void batchesAreBoundedAndRepeatedWorkersDrainRemainingRows() throws Exception {
        String one=created();String two=tree(create(createQuote(customer,false),key(),customer)).get("bookingId").asString();
        String three=tree(create(createQuote(customer,false),key(),customer)).get("bookingId").asString();clock.now=deadline(one);
        assertThat(bookings.expireDueBatch()).isEqualTo(2);assertThat(bookings.expireDueBatch()).isEqualTo(1);assertThat(bookings.expireDueBatch()).isZero();
        for(String id:List.of(one,two,three)) assertThat(state(id)).isEqualTo("EXPIRED");assertCounts(3,6,6,3);
    }
    @Test void cancellationAuditFailureRollsBackStatusAndRetrySucceeds() throws Exception {
        String id=created();var original=immutable(id);var failed=new AtomicBoolean();
        doAnswer(i->{i.callRealMethod();if(failed.compareAndSet(false,true)) throw failure();return null;}).when(repository).transitionAudit(any(),any(),any(),any());
        assertThat(cancel(id,customer).statusCode()).isEqualTo(503);assertThat(state(id)).isEqualTo("SEARCHING");assertThat(immutable(id)).isEqualTo(original);assertCounts(1,2,1,1);
        assertThat(cancel(id,customer).statusCode()).isEqualTo(200);assertCounts(1,2,2,1);
    }
    @Test void expirationAuditFailureRollsBackEntireBatchAndRetrySucceeds() throws Exception {
        String id=created();create(createQuote(customer,false),key(),customer);clock.now=deadline(id);var audits=new java.util.concurrent.atomic.AtomicInteger();
        doAnswer(i->{i.callRealMethod();if(audits.incrementAndGet()==2) throw failure();return null;}).when(repository).transitionAudit(any(),any(),org.mockito.ArgumentMatchers.isNull(),any());
        assertThatThrownBy(bookings::expireDueBatch).isInstanceOf(DataAccessException.class);assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.booking WHERE status='SEARCHING'",Integer.class)).isEqualTo(2);assertCounts(2,4,2,2);
        assertThat(bookings.expireDueBatch()).isEqualTo(2);assertCounts(2,4,4,2);
    }
    @Test void creationReplayAfterCancellationKeepsOriginalSearchingResponseAndCannotReuseQuote() throws Exception {
        String key=key();var first=create(quote,key,customer);String id=tree(first).get("bookingId").asString();cancel(id,customer);
        assertThat(create(quote,key,customer).body()).isEqualTo(first.body());assertThat(tree(get(id,customer)).get("status").asString()).isEqualTo("CANCELLED");
        assertThat(create(quote,key(),customer).statusCode()).isEqualTo(409);assertCounts(1,2,2,1);
    }
    @Test void noGenericStatusDriverAcceptanceOrPublicExpirationApiExists() throws Exception {
        String id=created();for(String action:List.of("expire","accept","decline","status")) assertThat(post(API+"/"+id+"/"+action,Map.of(),customer,null).statusCode()).isEqualTo(403);
        assertThat(request("PATCH",API+"/"+id,Map.of("status","EXPIRED"),customer.token(),null,null,new LinkedHashMap<>()).statusCode()).isEqualTo(403);assertCounts(1,2,1,1);
    }
    @Test void v11GrantsOnlyStatusUpdateAndKeepsAllHistoricalDataAppendOnly() throws Exception {
        String id=created();assertThat(flyway.migrate().migrationsExecuted).isZero();assertThat(flyway.validateWithResult().validationSuccessful).isTrue();assertThat(flyway.info().current().getVersion().toString()).isEqualTo("64");
        for(String sql:List.of("UPDATE taxido.booking SET contact_name='X'","UPDATE taxido.booking SET quote_snapshot='{}'::jsonb","UPDATE taxido.booking SET quote_id=quote_id","UPDATE taxido.booking SET search_deadline=now()","UPDATE taxido.booking SET created_at=now()","UPDATE taxido.booking_stop SET position=position","UPDATE taxido.booking_transition_audit SET actor_type='SYSTEM'","UPDATE taxido.booking_creation_idempotency SET response_snapshot='{}'::jsonb","DELETE FROM taxido.booking","DELETE FROM taxido.booking_transition_audit","ALTER TABLE taxido.booking ADD bad integer")) assertThatThrownBy(()->runtime.execute(sql)).isInstanceOf(DataAccessException.class);
        assertThat(runtime.queryForObject("SELECT has_column_privilege(current_user,'taxido.booking','status','UPDATE')",Boolean.class)).isTrue();assertThat(cancel(id,customer).statusCode()).isEqualTo(200);
    }
    @Test void auditConstraintsRejectForgedActorEdgesAndDuplicateSearchExits() throws Exception {
        String id=created();cancel(id,customer);
        for(String sql:List.of("UPDATE taxido.booking SET search_deadline=created_at","UPDATE taxido.booking SET search_deadline='infinity'","UPDATE taxido.booking_transition_audit SET actor_type='SYSTEM' WHERE operation='CREATE'","UPDATE taxido.booking_transition_audit SET previous_state=NULL WHERE operation='CANCEL'","UPDATE taxido.booking_transition_audit SET actor_account_id=NULL WHERE operation='CANCEL'")) assertThatThrownBy(()->migration.execute(sql)).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(()->runtime.update("INSERT INTO taxido.booking_transition_audit VALUES (?,?,'EXPIRE','SEARCHING','EXPIRED',NULL,?,'SYSTEM','SEARCH_DEADLINE_ELAPSED')",UUID.randomUUID(),UUID.fromString(id),java.sql.Timestamp.from(clock.now))).isInstanceOf(DataAccessException.class);
        assertCounts(1,2,2,1);
    }
    private String created() throws Exception {var r=create(quote,key(),customer);assertThat(r.statusCode()).isEqualTo(201);return tree(r).get("bookingId").asString();}
    private HttpResponse<String> cancel(String id,Actor actor) throws Exception {return post(API+"/"+id+"/cancel",Map.of(),actor,null);}
    private String state(String id) {return runtime.queryForObject("SELECT status FROM taxido.booking WHERE id=?",String.class,UUID.fromString(id));}
    private Instant deadline(String id) {var value=runtime.queryForObject("SELECT search_deadline FROM taxido.booking WHERE id=?",java.sql.Timestamp.class,UUID.fromString(id));return value==null?null:value.toInstant();}
    private Map<String,Object> immutable(String id) {return runtime.queryForMap("SELECT to_jsonb(b)-'status' AS root,(SELECT jsonb_agg(to_jsonb(s) ORDER BY position) FROM taxido.booking_stop s WHERE booking_id=b.id) AS stops,(SELECT response_snapshot FROM taxido.booking_creation_idempotency WHERE booking_id=b.id) AS idem FROM taxido.booking b WHERE id=?",UUID.fromString(id));}
    @Autowired private CustomerService customerService;

    private static UUID seedV10(JdbcTemplate jdbc) {
        Instant now=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);var ts=java.sql.Timestamp.from(now);
        UUID owner=UUID.randomUUID(),profile=UUID.randomUUID(),id=UUID.randomUUID();var json=new ObjectMapper();
        jdbc.update("INSERT INTO taxido.identity_account VALUES (?,?,'ACTIVE',?,?)",owner,"v10-history@example.test",ts,ts);
        jdbc.update("INSERT INTO taxido.identity_account_role VALUES (?,'CUSTOMER')",owner);
        jdbc.update("INSERT INTO taxido.customer_profile VALUES (?,?,'Historical','Customer','+421900123456','sk',?,?)",profile,owner,ts,ts);
        var tariff=new TariffVersion(UUID.randomUUID(),1,null,"TAXI","ECONOMY","EUR",TariffVersion.ALGORITHM,BigDecimal.ZERO,BigDecimal.ZERO,BigDecimal.ZERO,
                BigDecimal.ONE,BigDecimal.ONE,BigDecimal.ZERO,new BigDecimal("23"),now.minusSeconds(60),now.plusSeconds(3600),"DRAFT");
        tariff=TariffFixtures.preV60Active(jdbc,tariff,owner,now);
        var route=new RoutingProvider.VerifiedRoute(new RouteRequest(new RouteRequest.Point(new BigDecimal("48.1"),new BigDecimal("17.1")),
                new RouteRequest.Point(new BigDecimal("48.4"),new BigDecimal("17.4"))),new BigDecimal("1000"),new BigDecimal("60"),"TEST","TEST_CITY","TEST_CITY","ISOLATED_MIGRATION_TEST");
        var price=new PriceCalculator().calculate(tariff,route.distanceMeters(),false);
        var quote=new PriceQuote(UUID.randomUUID(),owner,route,tariff,"EUR",price,now,now.plusSeconds(300));
        jdbc.update("""
                INSERT INTO taxido.pricing_quote(id,owner_account_id,tariff_version_id,created_at,expires_at,currency,net_total,vat_total,gross_total,snapshot)
                VALUES (?,?,?,?,?,?,?,?,?,CAST(? AS jsonb))
                """,quote.quoteId(),owner,tariff.id(),ts,java.sql.Timestamp.from(quote.expiresAt()),"EUR",price.netTotal(),price.vatTotal(),price.grossTotal(),json.writeValueAsString(quote));
        jdbc.update("INSERT INTO taxido.booking VALUES (?,?,?,?,'SEARCHING','CASH',?,'Historical Customer','+421900123456',?,'ECONOMY','EUR',?,?,?,CAST(? AS jsonb))",
                id,profile,owner,quote.quoteId(),ts,tariff.id(),price.netTotal(),price.vatTotal(),price.grossTotal(),json.writeValueAsString(quote));
        var bookings=new BookingRepository(jdbc,json);
        jdbc.update("INSERT INTO taxido.booking_stop(id,booking_id,position,kind,latitude,longitude) VALUES (?,?,?,?,?,?)",UUID.randomUUID(),id,0,"PICKUP",route.request().pickup().latitude(),route.request().pickup().longitude());
        jdbc.update("INSERT INTO taxido.booking_stop(id,booking_id,position,kind,latitude,longitude) VALUES (?,?,?,?,?,?)",UUID.randomUUID(),id,1,"DROPOFF",route.request().dropoff().latitude(),route.request().dropoff().longitude());bookings.audit(id,owner,now);
        var response=new eu.taxido.backend.bookings.application.BookingView(id,profile,quote.quoteId(),"SEARCHING","CASH",now,null,null,null,null,
                new eu.taxido.backend.bookings.application.BookingView.Contact("Historical Customer","+421900123456"),
                new eu.taxido.backend.bookings.application.BookingView.Price(tariff.id(),"ECONOMY","EUR",price.netTotal(),price.vatTotal(),price.grossTotal()),List.of());
        jdbc.update("""
                INSERT INTO taxido.booking_creation_idempotency(owner_account_id,operation,key_hash,request_hash,booking_id,created_at,response_snapshot)
                VALUES (?,'CREATE_BOOKING_V1',?,?,?,?,CAST(? AS jsonb))
                """,owner,new byte[32],new byte[32],id,ts,json.writeValueAsString(response));
        return id;
    }
    private static Map<String,Object> history(JdbcTemplate jdbc,UUID id,boolean upgraded) {
        String root=upgraded?"(to_jsonb(b)-'search_deadline'-'arrived_at'-'started_at'-'completed_at'-'completion_audit_booking_id'-'completion_audit_operation'-'aborted_at'-'capacity_released_at'-'abort_audit_booking_id'-'abort_audit_operation'-'payment_intent_id'-'quote_snapshot_schema_version')":"to_jsonb(b)";
        String stop=upgraded?"(to_jsonb(s)-'name'-'formatted_address'-'place_id'-'source'-'verification')":"to_jsonb(s)";
        String audit=upgraded?"(to_jsonb(a)-'actor_type'-'reason_code'-'actor_driver_id'-'reservation_id'-'customer_actor_account_id'-'completion_reservation_status'-'completion_release_reason'-'driver_actor_account_id'-'note'-'idempotency_key_hash'-'request_hash'-'abort_reservation_status'-'abort_release_reason')":"to_jsonb(a)";
        return jdbc.queryForMap("SELECT "+root+"::text AS root,(SELECT "+audit+"::text FROM taxido.booking_transition_audit a WHERE booking_id=b.id) AS audit,"
                +"(SELECT jsonb_agg("+stop+" ORDER BY position)::text FROM taxido.booking_stop s WHERE booking_id=b.id) AS stops,"
                +"(SELECT "+(upgraded?"(to_jsonb(i)-'response_snapshot_schema_version')":"to_jsonb(i)")+"::text FROM taxido.booking_creation_idempotency i WHERE booking_id=b.id) AS idem FROM taxido.booking b WHERE id=?",id);
    }
    private DataAccessResourceFailureException failure() {return new DataAccessResourceFailureException("sensitive booking SQL");}
    private void assertCounts(int booking,int stops,int audit,int idem) {assertThat(count("booking")).isEqualTo(booking);assertThat(count("booking_stop")).isEqualTo(stops);assertThat(count("booking_transition_audit")).isEqualTo(audit);assertThat(count("booking_creation_idempotency")).isEqualTo(idem);}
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
