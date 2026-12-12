package eu.taxido.backend;

import java.math.BigDecimal;
import java.net.HttpCookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;

import eu.taxido.backend.identity.application.IdentityService;
import eu.taxido.backend.identity.application.PasswordResetService;
import eu.taxido.backend.identity.application.RefreshSessionService;
import eu.taxido.backend.identity.domain.SessionTransport;
import eu.taxido.backend.identity.infrastructure.TokenSecrets;
import eu.taxido.backend.identity.infrastructure.WebCookiePolicy;
import eu.taxido.backend.identity.repository.IdentityRepository;
import eu.taxido.backend.pricing.application.PricingException;
import eu.taxido.backend.pricing.application.QuoteService;
import eu.taxido.backend.pricing.application.TariffService;
import eu.taxido.backend.pricing.domain.PriceQuote;
import eu.taxido.backend.pricing.domain.RouteRequest;
import eu.taxido.backend.pricing.domain.RoutingProvider;
import eu.taxido.backend.pricing.domain.TariffVersion;
import eu.taxido.backend.pricing.repository.PricingRepository;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.CsvSource;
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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.doAnswer;

@Testcontainers
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles("test")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
        "taxido.pricing.public.enabled=true","taxido.pricing.public.verified-instance-count=1",
        "taxido.pricing.public.client-requests-per-minute=10"})
@Import(PricingIntegrationTest.Configuration.class)
class PricingIntegrationTest {
    private static final String PASSWORD="Pricing-integration-password";
    private static final String APP_PASSWORD=UUID.randomUUID().toString();
    private static final String MIGRATION_PASSWORD=UUID.randomUUID().toString();
    private static final String API="/api/v1/quotes";
    @Container static final PostgreSQLContainer POSTGRES=new PostgisTestContainer()
            .withDatabaseName("taxido_pricing_test").withUsername("test_bootstrap").withPassword(UUID.randomUUID().toString())
            .withEnv("TAXIDO_DB_APP_PASSWORD",APP_PASSWORD).withEnv("TAXIDO_DB_MIGRATION_PASSWORD",MIGRATION_PASSWORD)
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/00-bootstrap.sh").toAbsolutePath()),"/docker-entrypoint-initdb.d/00-bootstrap.sh")
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/bootstrap.sql").toAbsolutePath()),"/opt/taxido/bootstrap.sql");
    private static Flyway flyway;
    @DynamicPropertySource static void configure(DynamicPropertyRegistry registry) {
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD)
                .defaultSchema("taxido").createSchemas(false).target("8").load().migrate();
        flyway=Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD)
                .defaultSchema("taxido").createSchemas(false).load();
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(56);
        registry.add("spring.datasource.url",POSTGRES::getJdbcUrl);registry.add("spring.datasource.password",()->APP_PASSWORD);
    }
    @Autowired private JdbcTemplate runtime;
    @Autowired private PasswordEncoder passwords;
    @Autowired private TokenSecrets tokens;
    @Autowired private IdentityRepository identities;
    @Autowired private IdentityService identity;
    @Autowired private PasswordResetService resets;
    @Autowired private RefreshSessionService refresh;
    @Autowired private TariffService tariffs;
    @Autowired private QuoteService quotes;
    @Autowired private eu.taxido.backend.pricing.application.PublicRideOptionsService publicOptions;
    @Autowired private ObjectMapper mapper;
    @Autowired private WebCookiePolicy cookiePolicy;
    @Autowired private TestRouting routing;
    @Autowired private MutableClock clock;
    @Autowired private TransactionTemplate transactions;
    @MockitoSpyBean private PricingRepository repository;
    @LocalServerPort private int port;
    private JdbcTemplate migration;
    private Actor admin,customer,other,driver;
    private TariffVersion tariff;
    private final Map<String,String> jar=new LinkedHashMap<>();

    @BeforeEach void fixture() {
        migration=new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD));
        migration.execute("TRUNCATE taxido.pricing_tariff_version CASCADE");migration.execute("TRUNCATE taxido.identity_account CASCADE");
        migration.execute("TRUNCATE taxido.identity_rate_limit");jar.clear();routing.reset();clock.now=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        String hash=passwords.encode(PASSWORD);admin=seed("admin@example.test","ADMIN",hash);customer=seed("customer@example.test","CUSTOMER",hash);
        other=seed("other@example.test","CUSTOMER",hash);driver=seed("driver@example.test","DRIVER",hash);
        install(admin);tariff=legacy(draft(1,null,"ECONOMY","1","1.5","6","23"));
    }
    @AfterEach void clearActor() {SecurityContextHolder.clearContext();}

    @Test void anonymousPricesAllCategoriesWithSnapshotParityAndNoBusinessWrites() throws Exception {
        for(String category:List.of("BUSINESS","FIRST_CLASS","XX7"))
            legacy(draft(1,null,category,"2","3","6","23"));
        var publicBody=new LinkedHashMap<>(body());publicBody.remove("serviceType");publicBody.remove("vehicleCategory");
        int bookings=runtime.queryForObject("SELECT count(*) FROM taxido.booking",Integer.class);
        var result=request("POST","/api/v1/public/ride-options",publicBody,null,null,new LinkedHashMap<>());
        assertThat(result.statusCode()).isEqualTo(200);assertThat(result.headers().firstValue("cache-control")).contains("no-store");
        assertThat(result.headers().allValues("set-cookie")).isEmpty();assertThat(routing.calls.get()).isEqualTo(1);assertThat(routing.sawTransaction).isFalse();
        assertThat(count()).isZero();assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.booking",Integer.class)).isEqualTo(bookings);
        var response=tree(result);assertThat(response.get("categories").size()).isEqualTo(4);assertThat(response.get("acceptanceGuaranteed").asBoolean()).isFalse();
        assertThat(Duration.between(Instant.parse(response.get("calculatedAt").asString()),Instant.parse(response.get("expiresAt").asString()))).isEqualTo(Duration.ofSeconds(90));
        assertThat(result.body()).doesNotContain("tariff","quoteId","driverId","vehicleId","fleetId","latitude","longitude");
        assertThat(response.get("route").get("provider").asString()).isEqualTo("deterministic_test");
        assertThat(response.get("provider")).isNull();
        for(var option:response.get("categories")) {
            var quoteBody=new LinkedHashMap<>(body());quoteBody.put("vehicleCategory",option.get("category").asString());
            var quote=tree(post(quoteBody,customer));
            assertThat(option.get("grossTotal").asDecimal()).isEqualByComparingTo(quote.get("breakdown").get("grossTotal").asDecimal());
            assertThat(option.get("availability").asString()).isEqualTo("SERVICE_NOT_READY");
        }
    }

    @Test void publicRegionalSelectionAndUnpricedCategoriesUseAuthoritativeTariffs() throws Exception {
        legacy(draft(1,"TEST_REGION","ECONOMY","2","3","6","23"));
        var publicBody=new LinkedHashMap<>(body());publicBody.remove("serviceType");publicBody.remove("vehicleCategory");
        var result=request("POST","/api/v1/public/ride-options",publicBody,null,null,new LinkedHashMap<>());
        assertThat(result.statusCode()).isEqualTo(200);var options=tree(result).get("categories");
        assertThat(options.get(0).get("grossTotal").asDecimal()).isEqualByComparingTo("30.37");
        for(int i=1;i<4;i++) {assertThat(options.get(i).get("grossTotal").isNull()).isTrue();assertThat(options.get(i).get("availability").asString()).isEqualTo("UNPRICED");}
        assertThat(count()).isZero();
    }
    @Test void laterAuthenticatedQuoteRecalculatesAfterTariffChange() throws Exception {
        var estimate=publicOptions.estimate(route());assertThat(count()).isZero();
        tariffs.activate(draftSet(2,null,"2","6").id());
        install(customer);var quote=quotes.create(route(),"TAXI","ECONOMY");
        assertThat(estimate.categories().getFirst().grossTotal()).isEqualByComparingTo("15.19");
        assertThat(quote.breakdown().grossTotal()).isEqualByComparingTo("30.37");
    }

    @Test void publicCredentialsAreRejectedAndProtectedPathsRemainProtected() throws Exception {
        for(var cookies:List.of(Map.of("arbitrary","cookie")))
            assertThat(request("POST","/api/v1/public/ride-options",body(),null,null,new LinkedHashMap<>(cookies)).statusCode()).isEqualTo(400);
        assertThat(request("POST","/api/v1/public/ride-options",body(),customer.token(),null,new LinkedHashMap<>()).statusCode()).isEqualTo(400);
        assertThat(request("POST",API,body(),null,null,new LinkedHashMap<>()).statusCode()).isIn(401,403);
        assertThat(request("POST","/api/v1/bookings",Map.of(),null,null,new LinkedHashMap<>()).statusCode()).isIn(401,403);
        assertThat(request("POST","/api/v1/public/other",Map.of(),null,null,new LinkedHashMap<>()).statusCode()).isIn(401,403);
        assertThat(routing.calls.get()).isZero();
    }
    @Test void publicChunkedMalformedAndUnknownPayloadsFailBeforeRoutingAndInvalidRouteFailsSafely() throws Exception {
        try(var client=HttpClient.newHttpClient()) {
            for(String raw:List.of(" ".repeat(4097),"{","{\"tariffId\":1}")) {
                var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1/public/ride-options"))
                        .header("Content-Type","application/json").timeout(Duration.ofSeconds(10))
                        .POST(HttpRequest.BodyPublishers.ofInputStream(()->new java.io.ByteArrayInputStream(raw.getBytes(java.nio.charset.StandardCharsets.UTF_8)))).build();
                var response=client.send(request,HttpResponse.BodyHandlers.ofString());
                assertThat(response.statusCode()).isEqualTo(raw.length()>4096?413:400);
                assertThat(response.headers().firstValue("cache-control")).contains("no-store");
            }
        }
        assertThat(routing.calls.get()).isZero();routing.mode="INVALID";
        var publicBody=new LinkedHashMap<>(body());publicBody.remove("serviceType");publicBody.remove("vehicleCategory");
        var response=request("POST","/api/v1/public/ride-options",publicBody,null,null,new LinkedHashMap<>());
        assertThat(response.statusCode()).isEqualTo(503);assertThat(tree(response).get("code").asString()).isEqualTo("ESTIMATE_UNAVAILABLE");assertThat(count()).isZero();
    }

    @Test void publicRoutingCannotJoinCallerTransaction() {
        assertThatThrownBy(()->transactions.execute(status->{publicOptions.estimate(route());return null;}))
                .isInstanceOf(IllegalTransactionStateException.class);
        assertThat(routing.calls.get()).isZero();
    }
    @Test void publicReadUsesCommittedTariffsWithoutWaitingForAWritersRowLock() throws Exception {
        try(var connection=observerConnection()) {
            connection.setAutoCommit(false);var observer=observer(connection);
            observer.queryForObject("SELECT id FROM taxido.pricing_tariff_version WHERE id=? FOR SHARE",UUID.class,tariff.id());
            assertThat(publicOptions.estimate(route()).categories().getFirst().grossTotal()).isEqualByComparingTo("15.19");
            install(customer);assertThat(quotes.create(route(),"TAXI","ECONOMY").breakdown().grossTotal()).isEqualByComparingTo("15.19");
            connection.rollback();
            observer.queryForObject("SELECT id FROM taxido.pricing_tariff_version WHERE id=? FOR UPDATE",UUID.class,tariff.id());
            long start=System.nanoTime();assertThat(publicOptions.estimate(route()).categories().getFirst().grossTotal()).isEqualByComparingTo("15.19");
            assertThat(Duration.ofNanos(System.nanoTime()-start)).isLessThan(Duration.ofSeconds(2));connection.rollback();
        }
    }

    @Test void customerCreatesAuthoritativeImmutableSnapshotAndReadsSameQuote() throws Exception {
        var response=post(body(),customer);assertThat(response.statusCode()).isEqualTo(201);var q=tree(response);
        assertThat(q.get("ownerAccountId").asString()).isEqualTo(customer.id().toString());
        assertThat(q.get("breakdown").get("netTotal").asDecimal()).isEqualByComparingTo("12.35");
        assertThat(q.get("breakdown").get("grossTotal").asDecimal()).isEqualByComparingTo("15.19");
        assertThat(q.get("route").get("distanceMeters").asDecimal()).isEqualByComparingTo("12345.678");
        assertThat(q.get("route").get("durationSeconds").asDecimal()).isEqualByComparingTo("780.5");
        assertThat(q.get("tariff").get("id").asString()).isEqualTo(tariff.id().toString());
        assertThat(q.get("currency").asString()).isEqualTo("EUR");
        assertThat(Duration.between(Instant.parse(q.get("createdAt").asString()),Instant.parse(q.get("expiresAt").asString()))).isEqualTo(Duration.ofMinutes(5));
        var fetched=get(q.get("quoteId").asString(),customer);assertThat(fetched.statusCode()).isEqualTo(200);assertThat(tree(fetched)).isEqualTo(q);
        assertThat(response.headers().firstValue("location")).contains(API+"/"+q.get("quoteId").asString());
        assertThat(fetched.headers().firstValue("cache-control")).contains("no-store");assertThat(count()).isEqualTo(1);
    }

    @ParameterizedTest @ValueSource(strings={"price","grossTotal","distanceMeters","durationSeconds","tariffVersionId","ownerAccountId","regionCode","pickupCityHint","driverId","fleetId","surcharges","promoCode","stops","scheduledAt"})
    void clientCannotOverrideFinancialRoutingOwnershipOrUnsupportedInputs(String field) throws Exception {
        var input=new HashMap<String,Object>(body());input.put(field,"untrusted");
        assertThat(post(input,customer).statusCode()).isEqualTo(400);assertThat(count()).isZero();assertThat(routing.calls.get()).isZero();
    }

    @Test void onlyOwnerCanReadAndOtherCustomerCannotDistinguishMissingQuote() throws Exception {
        String id=created();var foreign=get(id,other);var absent=get(UUID.randomUUID().toString(),other);
        assertThat(foreign.statusCode()).isEqualTo(404);assertThat(foreign.body()).isEqualTo(absent.body());
        assertThat(foreign.body()).doesNotContain(customer.id().toString(),"15.19");
    }

    @Test void adminAndDriverWithoutCustomerRoleHaveNoQuoteBypass() throws Exception {
        String id=created();for(Actor actor:List.of(admin,driver)) {
            assertThat(post(body(),actor).statusCode()).isEqualTo(403);assertThat(get(id,actor).statusCode()).isEqualTo(403);
        }
        assertThat(get(id,null).statusCode()).isEqualTo(401);
    }

    @ParameterizedTest @ValueSource(strings={"latitude","longitude","precision","same","missing","service","category"})
    void invalidRoutesAndUnsupportedModesFailBeforeRouting(String invalid) throws Exception {
        var input=new HashMap<String,Object>(body());
        switch(invalid) {
            case "latitude"->input.put("pickup",Map.of("latitude",91,"longitude",17));
            case "longitude"->input.put("pickup",Map.of("latitude",48,"longitude",181));
            case "precision"->input.put("pickup",Map.of("latitude",new BigDecimal("48.12345678"),"longitude",17));
            case "same"->input.put("dropoff",input.get("pickup"));
            case "missing"->input.remove("dropoff");case "service"->input.put("serviceType","TOVAR");case "category"->input.put("vehicleCategory","UNKNOWN");
            default->throw new IllegalArgumentException();
        }
        assertThat(post(input,customer).statusCode()).isEqualTo(400);assertThat(count()).isZero();assertThat(routing.calls.get()).isZero();
    }

    @ParameterizedTest @ValueSource(strings={"UNAVAILABLE","NO_ROUTE","INVALID","MISMATCH","UNKNOWN_REGION","BAD_METRIC","UNEXPECTED"})
    void unavailableOrUntrustworthyRoutingNeverCreatesFallbackPrice(String mode) throws Exception {
        routing.mode=mode;var response=post(body(),customer);
        assertThat(response.statusCode()).isEqualTo(mode.equals("NO_ROUTE")?422:503);
        assertThat(response.body()).doesNotContain("sensitive",customer.token(),"OSRM secret");assertThat(count()).isZero();
    }

    @Test void routingRunsWithoutTransactionAndCreationCannotJoinExistingTransaction() throws Exception {
        created();assertThat(routing.sawTransaction).isFalse();install(customer);
        assertThatThrownBy(()->transactions.execute(status->quotes.create(route(),"TAXI","ECONOMY"))).isInstanceOf(IllegalTransactionStateException.class);
    }

    @Test void accountDeactivatedDuringRoutingCannotPersistQuote() throws Exception {
        routing.mode="BLOCK";
        try(var pool=Executors.newSingleThreadExecutor()) {
            var future=pool.submit(()->post(body(),customer));assertThat(routing.entered.await(5,TimeUnit.SECONDS)).isTrue();
            migration.update("UPDATE taxido.identity_account SET state='DISABLED' WHERE id=?",customer.id());routing.release.countDown();
            assertThat(future.get(10,TimeUnit.SECONDS).statusCode()).isEqualTo(403);
        } finally {routing.release.countDown();}
        assertThat(count()).isZero();
    }

    @Test void absentInactiveFutureAndExpiredTariffsNeverInventPrice() throws Exception {
        tariffs.retire(tariff.id());assertThat(post(body(),customer).statusCode()).isEqualTo(409);
        var draft=draftSet(2,null,"1","6");
        assertThat(post(body(),customer).statusCode()).isEqualTo(409);
        migration.update("UPDATE taxido.pricing_tariff_version SET valid_from=now()+interval '1 day',valid_until=now()+interval '2 days' WHERE version_number=2");
        assertThatThrownBy(()->tariffs.activate(draft.id())).isInstanceOf(PricingException.class);
        var future=draft(3,null,"ECONOMY","1","1","6","23");
        legacy(new TariffService.Draft(future.versionNumber(),null,"TAXI","ECONOMY","EUR",BigDecimal.ZERO,BigDecimal.ZERO,
                BigDecimal.ZERO,future.perKmNet(),future.outsidePerKmNet(),future.minimumNet(),future.vatPercent(),
                clock.now.plus(Duration.ofDays(1)),clock.now.plus(Duration.ofDays(2))));
        assertThat(post(body(),customer).statusCode()).isEqualTo(409);
        migration.execute("UPDATE taxido.identity_session SET expires_at=now()+interval '10 days'");
        clock.now=clock.now.plus(Duration.ofDays(3));install(admin);
        assertThat(post(body(),customer).statusCode()).isEqualTo(409);
        assertThatThrownBy(()->tariffs.activate(tariff.id())).isInstanceOf(PricingException.class);
        assertThat(count()).isZero();
    }

    @Test void regionSpecificTariffHasPriorityOverExplicitGlobalDefault() throws Exception {
        var regional=tariffs.activate(draftSet(1,"TEST_REGION","2","12").id());
        var q=tree(post(body(),customer));assertThat(q.get("tariff").get("id").asString()).isEqualTo(regional.id().toString());
        assertThat(q.get("breakdown").get("grossTotal").asDecimal()).isEqualByComparingTo("30.37");
        routing.region="OTHER_REGION";var global=tree(post(body(),customer));assertThat(global.get("tariff").get("id").asString()).isEqualTo(tariff.id().toString());
    }

    @Test void categoryMustHaveItsOwnActiveTariffWithoutEconomyFallback() throws Exception {
        var input=new HashMap<String,Object>(body());input.put("vehicleCategory","BUSINESS");
        assertThat(post(input,customer).statusCode()).isEqualTo(409);
        var business=legacy(draft(1,null,"BUSINESS","1.5","2","9","23"));
        var result=tree(post(input,customer));assertThat(result.get("tariff").get("id").asString()).isEqualTo(business.id().toString());
    }

    @Test void tariffVersionChangeCannotRepriceExistingQuote() throws Exception {
        String id=created();var before=tree(get(id,customer));
        var next=tariffs.activate(draftSet(2,null,"2","12").id());
        assertThat(tree(get(id,customer))).isEqualTo(before);
        assertThat(tree(post(body(),customer)).get("tariff").get("id").asString()).isEqualTo(next.id().toString());
        var historicalPath="/api/v1/admin/pricing/tariffs/"+tariff.id();
        assertThat(request("GET",historicalPath,null,customer.token(),null,new LinkedHashMap<>()).statusCode()).isEqualTo(403);
        var historical=request("GET",historicalPath,null,admin.token(),null,new LinkedHashMap<>());
        assertThat(historical.statusCode()).isEqualTo(200);
        assertThat(tree(historical).get("status").asString()).isEqualTo("RETIRED");
        assertThat(tree(historical).get("perKmNet").asDecimal()).isEqualByComparingTo("1.0000");
        install(customer);assertThat(quotes.validateForBooking(UUID.fromString(id),expected())).isNotNull();
    }

    @Test void quoteExpiryIsCheckedAtExactBoundaryWhileHistoricalGetStaysImmutable() throws Exception {
        String id=created();var before=tree(get(id,customer));clock.now=Instant.parse(before.get("expiresAt").asString());install(customer);
        assertThatThrownBy(()->quotes.validateForBooking(UUID.fromString(id),expected())).isInstanceOf(PricingException.class)
                .hasMessage("Price quote has expired.");
        assertThat(tree(get(id,customer))).isEqualTo(before);
    }

    @ParameterizedTest @ValueSource(strings={"route","category","currency","price","service"})
    void futureBookingValidationRejectsAnySnapshotMismatch(String mismatch) throws Exception {
        String id=created();install(customer);var e=expected();
        var changed=new QuoteService.Expectation(mismatch.equals("route")?new RouteRequest(route().dropoff(),route().pickup()):e.route(),
                mismatch.equals("service")?"TOVAR":e.serviceType(),mismatch.equals("category")?"BUSINESS":e.vehicleCategory(),
                mismatch.equals("currency")?"USD":e.currency(),mismatch.equals("price")?new BigDecimal("0.01"):e.grossTotal());
        assertThatThrownBy(()->quotes.validateForBooking(UUID.fromString(id),changed)).isInstanceOf(PricingException.class).hasMessage("Price quote does not match the requested booking inputs.");
        install(other);assertThatThrownBy(()->quotes.validateForBooking(UUID.fromString(id),e)).isInstanceOf(PricingException.class).hasMessage("Price quote was not found.");
    }

    @Test void atomicBookingBoundaryRequiresCallerTransactionAndDoesNotConsumeQuote() throws Exception {
        UUID id=UUID.fromString(created());install(customer);
        assertThatThrownBy(()->quotes.lockAndValidateForBooking(id,expected())).isInstanceOf(IllegalTransactionStateException.class);
        var snapshot=transactions.execute(status->quotes.lockAndValidateForBooking(id,expected()));
        assertThat(snapshot.quoteId()).isEqualTo(id);assertThat(quotes.validateForBooking(id,expected())).isEqualTo(snapshot);
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.pricing_quote",Integer.class)).isEqualTo(1);
    }

    @Test void parallelQuoteRequestsPersistDistinctConsistentSnapshots() throws Exception {
        var start=new CountDownLatch(1);try(var pool=Executors.newFixedThreadPool(4)) {
            var tasks=java.util.stream.IntStream.range(0,4).mapToObj(i->pool.submit(()->{start.await();return post(body(),customer);})).toList();start.countDown();
            var ids=new java.util.HashSet<String>();for(var task:tasks) {var r=task.get(15,TimeUnit.SECONDS);assertThat(r.statusCode()).isEqualTo(201);ids.add(tree(r).get("quoteId").asString());}
            assertThat(ids).hasSize(4);
        }
        assertThat(count()).isEqualTo(4);
        assertThat(runtime.queryForList("SELECT DISTINCT gross_total FROM taxido.pricing_quote",BigDecimal.class)).containsExactly(new BigDecimal("15.19"));
    }

    @ParameterizedTest @ValueSource(strings={"quote","retire"})
    void quoteAndRetireBySameCustomerAdminHaveNoAccountTariffFkDeadlock(String first) throws Exception {
        customerIsAdmin();var quoteGate=new TransactionGate();var retireGate=new TransactionGate();var retireAttempt=new CountDownLatch(1);
        var retirePid=new AtomicInteger();var sqlState=new AtomicReference<String>();
        doAnswer(i->{if(first.equals("quote"))quoteGate.hold(runtime);try{return i.callRealMethod();}catch(RuntimeException e){recordSqlState(e,sqlState);throw e;}})
                .when(repository).activeTariff(any(),any(),any());
        doAnswer(i->{retirePid.set(runtime.queryForObject("SELECT pg_backend_pid()",Integer.class));retireAttempt.countDown();
            try{i.callRealMethod();retireGate.hold(runtime);return null;}catch(RuntimeException e){recordSqlState(e,sqlState);throw e;}})
                .when(repository).retire(any(),any(),any());
        try(var connection=observerConnection();var pool=Executors.newFixedThreadPool(2)) {
            var observer=observer(connection);
            if(first.equals("quote")) {
                var quote=pool.submit(()->post(body(),customer));assertThat(quoteGate.entered.await(8,TimeUnit.SECONDS)).isTrue();
                var retirement=pool.submit(()->tariffAction("retire",tariff.id()));assertThat(retireAttempt.await(8,TimeUnit.SECONDS)).isTrue();
                // Old FOR UPDATE blocks the retired_by FK; the fixed lock lets UPDATE finish.
                awaitCondition(()->retireGate.entered.getCount()==0 || blockedBy(observer,quoteGate.pid.get(),retirePid.get()));
                quoteGate.release.countDown();awaitBlockedBy(observer,retirePid.get());retireGate.release.countDown();
                var quoteResult=quote.get(12,TimeUnit.SECONDS);var retireResult=retirement.get(12,TimeUnit.SECONDS);
                assertThat(sqlState.get()).as("SQLSTATE from real Pricing repository statements").isNull();
                assertThat(quoteResult.statusCode()).isEqualTo(409);assertThat(retireResult.statusCode()).isEqualTo(200);
            } else {
                var retirement=pool.submit(()->tariffAction("retire",tariff.id()));assertThat(retireGate.entered.await(8,TimeUnit.SECONDS)).isTrue();
                var quote=pool.submit(()->post(body(),customer));awaitBlockedBy(observer,retireGate.pid.get());retireGate.release.countDown();
                assertThat(retirement.get(12,TimeUnit.SECONDS).statusCode()).isEqualTo(200);
                assertThat(quote.get(12,TimeUnit.SECONDS).statusCode()).isEqualTo(409);assertThat(sqlState.get()).isNull();
            }
        } finally {quoteGate.release.countDown();retireGate.release.countDown();}
        assertThat(count()).isZero();assertThat(runtime.queryForMap("SELECT status,retired_by FROM taxido.pricing_tariff_version WHERE id=?",tariff.id()))
                .containsEntry("status","RETIRED").containsEntry("retired_by",customer.id());
    }

    @ParameterizedTest @CsvSource({"deactivate,identity","role,identity","reset,identity","refresh,identity","logout,identity",
            "deactivate,quote","role,quote","reset,quote","refresh,quote","logout,quote"})
    void quoteAndIdentityMutationSerializeAndRecheckAfterActualAccountWait(String change,String first) throws Exception {
        // Existing seed() uses DB now(); keep the controlled Identity clock after those session timestamps.
        clock.now=migration.queryForObject("SELECT max(created_at) FROM taxido.identity_session",java.sql.Timestamp.class).toInstant().plusSeconds(1);
        var login=identity.login(customer.email(),PASSWORD,"pricing-lock-test");customer=new Actor(customer.id(),customer.email(),login.token());
        String resetToken=tokens.generate();
        if(change.equals("reset")) migration.update("INSERT INTO taxido.identity_password_reset(id,account_id,token_hash,created_at,expires_at) VALUES (?,?,?,?,?)",
                UUID.randomUUID(),customer.id(),tokens.hash(resetToken),java.sql.Timestamp.from(clock.now),java.sql.Timestamp.from(clock.now.plusSeconds(900)));
        var quoteGate=new TransactionGate();var identityGate=new TransactionGate();
        if(first.equals("quote")) doAnswer(i->{i.callRealMethod();quoteGate.hold(runtime);return null;}).when(repository).insertQuote(any(),any(),any());
        try(var connection=observerConnection();var pool=Executors.newFixedThreadPool(2)) {
            var observer=observer(connection);
            if(first.equals("identity")) {
                var mutation=pool.submit(()->mutateIdentity(change,login,resetToken,identityGate));assertThat(identityGate.entered.await(8,TimeUnit.SECONDS)).isTrue();
                var quote=pool.submit(()->post(body(),customer));awaitBlockedBy(observer,identityGate.pid.get());identityGate.release.countDown();
                mutation.get(12,TimeUnit.SECONDS);assertThat(quote.get(12,TimeUnit.SECONDS).statusCode()).isEqualTo(403);assertThat(count()).isZero();
            } else {
                var quote=pool.submit(()->post(body(),customer));assertThat(quoteGate.entered.await(8,TimeUnit.SECONDS)).isTrue();
                var mutation=pool.submit(()->mutateIdentity(change,login,resetToken,identityGate));awaitBlockedBy(observer,quoteGate.pid.get());quoteGate.release.countDown();
                var result=quote.get(12,TimeUnit.SECONDS);assertThat(result.statusCode()).isEqualTo(201);
                assertThat(identityGate.entered.await(8,TimeUnit.SECONDS)).isTrue();identityGate.release.countDown();mutation.get(12,TimeUnit.SECONDS);
                assertThat(count()).isEqualTo(1);assertThat(storedQuote()).isEqualTo(tree(result));
            }
        } finally {quoteGate.release.countDown();identityGate.release.countDown();}
        switch(change) {
            case "deactivate"->assertThat(runtime.queryForObject("SELECT state FROM taxido.identity_account WHERE id=?",String.class,customer.id())).isEqualTo("DISABLED");
            case "role"->assertThat(identities.isActiveCustomer(customer.id())).isFalse();
            case "reset"->{assertThat(passwords.matches("Replacement-pricing-password",runtime.queryForObject("SELECT password_hash FROM taxido.identity_credentials WHERE account_id=?",String.class,customer.id()))).isTrue();
                assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.identity_session WHERE account_id=? AND revoked_at IS NULL",Integer.class,customer.id())).isZero();
                assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.identity_password_reset WHERE consumed_at IS NOT NULL",Integer.class)).isEqualTo(1);}
            case "refresh"->{assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.identity_refresh_credential WHERE consumed_at IS NOT NULL",Integer.class)).isEqualTo(1);
                assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.identity_session WHERE account_id=? AND family_id IS NOT NULL AND revoked_at IS NULL",Integer.class,customer.id())).isEqualTo(1);}
            case "logout"->assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.identity_refresh_family WHERE revoked_at IS NOT NULL",Integer.class)).isEqualTo(1);
            default->throw new AssertionError(change);
        }
        if(List.of("reset","refresh","logout").contains(change)) assertThat(identities.authenticate(tokens.hash(login.token()),clock.now)).isEmpty();
    }

    @ParameterizedTest @ValueSource(strings={"quote","activate"})
    void quoteAndRegionalTariffActivationUseOnlyCommittedValidVersion(String first) throws Exception {
        customerIsAdmin();install(customer);var regional=draftSet(2,"TEST_REGION","2","12");
        var quoteGate=new TransactionGate();var activateGate=new TransactionGate();
        if(first.equals("quote")) doAnswer(i->{quoteGate.hold(runtime);return i.callRealMethod();}).when(repository).activeTariff(any(),any(),any());
        else doAnswer(i->{i.callRealMethod();activateGate.hold(runtime);return null;}).when(repository).activate(any(),any(),any());
        try(var pool=Executors.newFixedThreadPool(2)) {
            if(first.equals("quote")) {
                var quote=pool.submit(()->post(body(),customer));assertThat(quoteGate.entered.await(8,TimeUnit.SECONDS)).isTrue();
                var activation=pool.submit(()->tariffAction("activate",regional.id()));assertThat(activation.get(8,TimeUnit.SECONDS).statusCode()).isEqualTo(200);
                quoteGate.release.countDown();var result=quote.get(12,TimeUnit.SECONDS);assertThat(result.statusCode()).isEqualTo(201);
                assertThat(tree(result).get("tariff").get("id").asString()).isEqualTo(regional.id().toString());
            } else {
                var activation=pool.submit(()->tariffAction("activate",regional.id()));assertThat(activateGate.entered.await(8,TimeUnit.SECONDS)).isTrue();
                var quote=pool.submit(()->post(body(),customer));var result=quote.get(8,TimeUnit.SECONDS);assertThat(result.statusCode()).isEqualTo(201);
                assertThat(tree(result).get("tariff").get("id").asString()).isEqualTo(tariff.id().toString());
                activateGate.release.countDown();assertThat(activation.get(12,TimeUnit.SECONDS).statusCode()).isEqualTo(200);
            }
        } finally {quoteGate.release.countDown();activateGate.release.countDown();}
        assertThat(count()).isEqualTo(1);assertThat(runtime.queryForObject("SELECT status FROM taxido.pricing_tariff_version WHERE id=?",String.class,regional.id())).isEqualTo("ACTIVE");
    }

    @Test void quoteWaitingOnLegacyTariffSelectsReplacementAtItsValidityStart() throws Exception {
        var replacement=draftSet(2,null,"2","12");
        var starts=clock.now.plusSeconds(5);
        migration.update("UPDATE taxido.pricing_tariff_version SET valid_from=? WHERE version_number=2",java.sql.Timestamp.from(starts));
        var publicationGate=new TransactionGate();
        doAnswer(call->{
            call.callRealMethod();
            runtime.queryForObject("SELECT id FROM taxido.pricing_tariff_version WHERE id=? FOR NO KEY UPDATE",UUID.class,tariff.id());
            publicationGate.hold(runtime);
            return null;
        }).when(repository).lockTariffs();

        try(var connection=observerConnection();var pool=Executors.newFixedThreadPool(2)) {
            try {
                var publication=pool.submit(()->tariffAction("activate",replacement.id(),admin));
                assertThat(publicationGate.entered.await(8,TimeUnit.SECONDS)).isTrue();
                var quote=pool.submit(()->post(body(),customer));
                awaitBlockedBy(observer(connection),publicationGate.pid.get());
                clock.now=starts;
                publicationGate.release.countDown();
                assertThat(publication.get(12,TimeUnit.SECONDS).statusCode()).isEqualTo(200);
                var result=quote.get(12,TimeUnit.SECONDS);
                assertThat(result.statusCode()).as("quote response %s",result.body()).isEqualTo(201);
                assertThat(tree(result).get("tariff").get("id").asString()).isEqualTo(replacement.id().toString());
                assertThat(tree(result).get("breakdown").get("grossTotal").asDecimal()).isEqualByComparingTo("30.37");
            } finally {publicationGate.release.countDown();}
        }
        assertThat(count()).isOne();
    }

    @Test void sameCustomerQuotesWaitOnAccountAndBothCommitConsistentSnapshots() throws Exception {
        var gate=new TransactionGate();var once=new AtomicBoolean();
        doAnswer(i->{i.callRealMethod();if(once.compareAndSet(false,true))gate.hold(runtime);return null;}).when(repository).insertQuote(any(),any(),any());
        try(var connection=observerConnection();var pool=Executors.newFixedThreadPool(2)) {
            var first=pool.submit(()->post(body(),customer));assertThat(gate.entered.await(8,TimeUnit.SECONDS)).isTrue();
            var second=pool.submit(()->post(body(),customer));awaitBlockedBy(observer(connection),gate.pid.get());gate.release.countDown();
            var a=first.get(12,TimeUnit.SECONDS);var b=second.get(12,TimeUnit.SECONDS);assertThat(a.statusCode()).isEqualTo(201);assertThat(b.statusCode()).isEqualTo(201);
            assertThat(tree(a).get("quoteId")).isNotEqualTo(tree(b).get("quoteId"));assertThat(tree(a).get("breakdown")).isEqualTo(tree(b).get("breakdown"));
        } finally {gate.release.countDown();}
        assertThat(count()).isEqualTo(2);
    }

    @ParameterizedTest @ValueSource(strings={"role","revoked","expired","tariff"})
    void quoteRechecksAuthorityAndTariffValidityAfterTariffLockWait(String change) throws Exception {
        try(var connection=observerConnection();var pool=Executors.newSingleThreadExecutor()) {
            var writer=observer(connection);connection.setAutoCommit(false);
            writer.queryForObject("SELECT id FROM taxido.pricing_tariff_version WHERE id=? FOR UPDATE",UUID.class,tariff.id());
            int pid=writer.queryForObject("SELECT pg_backend_pid()",Integer.class);var quote=pool.submit(()->post(body(),customer));
            try(var observerConnection=observerConnection()) {
                var observer=observer(observerConnection);awaitBlockedBy(observer,pid);
                switch(change) {
                    // Direct privileged role/session writes deliberately exercise final live revalidation.
                    case "role"->observer.update("DELETE FROM taxido.identity_account_role WHERE account_id=? AND role='CUSTOMER'",customer.id());
                    case "revoked"->observer.update("UPDATE taxido.identity_session SET revoked_at=now() WHERE account_id=?",customer.id());
                    case "expired"->clock.now=clock.now.plusSeconds(901);
                    case "tariff"->{observer.update("UPDATE taxido.identity_session SET expires_at=?",java.sql.Timestamp.from(clock.now.plus(Duration.ofDays(10))));clock.now=tariff.validUntil();}
                    default->throw new AssertionError(change);
                }
                connection.commit();assertThat(quote.get(12,TimeUnit.SECONDS).statusCode()).isEqualTo(change.equals("tariff")?409:403);
            } finally {connection.rollback();}
        }
        assertThat(count()).isZero();
    }

    @Test void failureAfterRealQuoteInsertRollsBackAndNextRequestCanAcquireLocks() throws Exception {
        var once=new AtomicBoolean();doAnswer(i->{i.callRealMethod();if(once.compareAndSet(false,true))throw new DataAccessResourceFailureException("Injected after quote insert");return null;})
                .when(repository).insertQuote(any(),any(),any());
        assertThat(post(body(),customer).statusCode()).isEqualTo(503);assertThat(count()).isZero();
        assertThat(post(body(),customer).statusCode()).isEqualTo(201);assertThat(count()).isEqualTo(1);
    }

    @Test void quoteSnapshotRemainsExactAfterSameOwnerAdministratorRetiresTariff() throws Exception {
        customerIsAdmin();var result=post(body(),customer);assertThat(result.statusCode()).isEqualTo(201);var before=tree(result);
        assertThat(tariffAction("retire",tariff.id()).statusCode()).isEqualTo(200);
        assertThat(tree(get(before.get("quoteId").asString(),customer))).isEqualTo(before);
        assertThat(storedQuote()).isEqualTo(before);
        assertThat(post(body(),customer).statusCode()).isEqualTo(409);assertThat(count()).isEqualTo(1);
    }

    @Test void restrictedProviderResultCannotEnterQuoteStorage() throws Exception {
        routing.mode="GOOGLE_TAG";
        var response=post(body(),customer);
        assertThat(response.statusCode()).isEqualTo(503);
        assertThat(tree(response).get("code").asString()).isEqualTo("ROUTING_UNAVAILABLE");
        assertThat(count()).isZero();
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.pricing_quote_route",Integer.class)).isZero();
    }

    private JsonNode storedQuote() {
        return mapper.readTree(runtime.queryForObject("""
                SELECT (q.snapshot || jsonb_build_object('route',r.route || jsonb_build_object('request',q.confirmed_inputs->'request')))::text
                FROM taxido.pricing_quote q JOIN taxido.pricing_quote_route r ON r.quote_id=q.id
                """,String.class));
    }

    private void customerIsAdmin() {migration.update("INSERT INTO taxido.identity_account_role VALUES (?,'ADMIN')",customer.id());}
    private HttpResponse<String> tariffAction(String action,UUID id) throws Exception {
        return tariffAction(action,id,customer);
    }
    private HttpResponse<String> tariffAction(String action,UUID id,Actor actor) throws Exception {
        return request("POST","/api/v1/admin/pricing/tariffs/"+id+"/"+action,null,actor.token(),null,new LinkedHashMap<>());
    }
    private java.sql.Connection observerConnection() throws SQLException {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD);
    }
    private JdbcTemplate observer(java.sql.Connection connection) {return new JdbcTemplate(new SingleConnectionDataSource(connection,true));}
    private boolean blockedBy(JdbcTemplate observer,int blocker,int waiter) {
        return Boolean.TRUE.equals(observer.queryForObject("SELECT ? = ANY(pg_blocking_pids(?))",Boolean.class,blocker,waiter));
    }
    private void awaitBlockedBy(JdbcTemplate observer,int blocker) {
        awaitCondition(()->Boolean.TRUE.equals(observer.queryForObject("SELECT EXISTS (SELECT 1 FROM pg_stat_activity WHERE datname=current_database() AND ? = ANY(pg_blocking_pids(pid)))",Boolean.class,blocker)));
    }
    private void awaitCondition(java.util.function.BooleanSupplier ready) {
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);
        while(System.nanoTime()<deadline) {if(ready.getAsBoolean())return;LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));}
        assertThat(ready.getAsBoolean()).as("controlled PostgreSQL lock wait or completed write").isTrue();
    }
    private void recordSqlState(Throwable failure,AtomicReference<String> state) {
        for(Throwable current=failure;current!=null;current=current.getCause()) if(current instanceof SQLException sql)state.set(sql.getSQLState());
    }
    private Void mutateIdentity(String change,IdentityService.LoginResult login,String resetToken,TransactionGate gate) throws Exception {
        if(change.equals("role")) {
            try(var connection=observerConnection()) {connection.setAutoCommit(false);var writer=observer(connection);
                try {writer.queryForObject("SELECT id FROM taxido.identity_account WHERE id=? FOR UPDATE",UUID.class,customer.id());
                    writer.update("DELETE FROM taxido.identity_account_role WHERE account_id=? AND role='CUSTOMER'",customer.id());gate.hold(writer);connection.commit();
                } finally {connection.rollback();}
            }
        } else transactions.executeWithoutResult(status->{
            identities.lockAccount(customer.id()).orElseThrow();
            switch(change) {
                case "deactivate"->runtime.update("UPDATE taxido.identity_account SET state='DISABLED' WHERE id=?",customer.id());
                case "reset"->resets.confirm(resetToken,"Replacement-pricing-password","pricing-lock-test");
                case "refresh"->refresh.rotate(login.refreshToken(),SessionTransport.MOBILE);
                case "logout"->refresh.logout(identities.authenticate(tokens.hash(login.token()),clock.now).orElseThrow());
                default->throw new AssertionError(change);
            }
            gate.hold(runtime);
        });
        return null;
    }
    private static final class TransactionGate {
        final CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);final AtomicInteger pid=new AtomicInteger();
        void hold(JdbcTemplate connection) {
            pid.set(connection.queryForObject("SELECT pg_backend_pid()",Integer.class));entered.countDown();
            try {assertThat(release.await(10,TimeUnit.SECONDS)).as("release controlled transaction").isTrue();}
            catch(InterruptedException e) {Thread.currentThread().interrupt();throw new IllegalStateException(e);}
        }
    }

    @Test void onlyOneActiveTariffPerScopeCanBePublishedEvenConcurrently() throws Exception {
        var a=draftSet(2,null,"1","6");
        var b=draftSet(3,null,"2","12");var start=new CountDownLatch(1);
        try(var pool=Executors.newFixedThreadPool(2)) {
            var one=pool.submit(()->activateOutcome(a.id(),start));var two=pool.submit(()->activateOutcome(b.id(),start));start.countDown();
            assertThat(one.get(10,TimeUnit.SECONDS)).isIn("active","conflict");
            assertThat(two.get(10,TimeUnit.SECONDS)).isEqualTo("active");
        }
        assertThat(runtime.queryForList("SELECT version_number FROM taxido.pricing_tariff_version WHERE status='ACTIVE'",Long.class)).containsExactly(3L,3L,3L,3L);
    }

    @Test void incompleteMismatchedAndDuplicateSetCannotReplaceActiveTariffs() throws Exception {
        var old=tariffs.activate(draftSet(2,null,"1","6").id());
        var incompleteInput=draft(3,null,"ECONOMY","2","2","6","23");
        var incomplete=tariffs.createDraft(incompleteInput);
        assertThat(tariffAction("activate",incomplete.id(),admin).statusCode()).isEqualTo(409);
        assertThatThrownBy(()->tariffs.createDraft(incompleteInput)).isInstanceOf(DataIntegrityViolationException.class);
        for(var category:List.of("BUSINESS","FIRST_CLASS","XX7")) tariffs.createDraft(draft(3,null,category,"2","2","6","23"));
        migration.update("UPDATE taxido.pricing_tariff_version SET valid_until=valid_until+interval '1 second' WHERE id=?",incomplete.id());
        assertThat(tariffAction("activate",incomplete.id(),admin).statusCode()).isEqualTo(409);
        var partial=tariffs.createDraft(draft(1,"REGION_TWO","ECONOMY","2","2","6","23"));
        assertThatThrownBy(()->runtime.update("""
                UPDATE taxido.pricing_tariff_version SET status='ACTIVE',activated_by=?,activated_at=now() WHERE id=?
                """,admin.id(),partial.id())).isInstanceOf(DataIntegrityViolationException.class)
                .rootCause().hasMessageContaining("Published tariff set requires four matching categories");
        assertThat(repository.tariff(old.id()).orElseThrow().status()).isEqualTo("ACTIVE");
    }

    @Test void replacementExpiringDuringActivationPreservesPreviousTariffSet() throws Exception {
        var previous=tariffs.activate(draftSet(2,null,"1","6").id());
        var replacement=draftSet(3,null,"2","12");
        var expires=clock.now.plusSeconds(5);
        migration.update("UPDATE taxido.pricing_tariff_version SET valid_until=? WHERE version_number=3",java.sql.Timestamp.from(expires));
        String memberRows="""
                SELECT to_jsonb(t)::text FROM taxido.pricing_tariff_version t
                WHERE version_number=? ORDER BY vehicle_category
                """;
        var previousRows=runtime.queryForList(memberRows,String.class,2L);
        var draftRows=runtime.queryForList(memberRows,String.class,3L);

        try(var connection=observerConnection();var monitor=observerConnection();var pool=Executors.newSingleThreadExecutor()) {
            connection.setAutoCommit(false);
            var reader=observer(connection);
            reader.queryForObject("SELECT id FROM taxido.pricing_tariff_version WHERE id=? FOR SHARE",UUID.class,previous.id());
            int readerPid=reader.queryForObject("SELECT pg_backend_pid()",Integer.class);
            try {
                var publication=pool.submit(()->tariffAction("activate",replacement.id(),admin));
                awaitBlockedBy(observer(monitor),readerPid);
                clock.now=expires;
                connection.commit();
                var result=publication.get(12,TimeUnit.SECONDS);
                assertThat(result.statusCode()).as("activation response %s",result.body()).isEqualTo(409);
                assertThat(tree(result).get("code").asString()).isEqualTo("TARIFF_STATE_CONFLICT");
            } finally {connection.rollback();}
        }
        assertThat(runtime.queryForList(memberRows,String.class,2L)).isEqualTo(previousRows);
        assertThat(runtime.queryForList(memberRows,String.class,3L)).isEqualTo(draftRows);
        assertThat(tariffAction("activate",replacement.id(),admin).statusCode()).isEqualTo(409);
        assertThat(publicOptions.estimate(route()).categories()).hasSize(4)
                .allSatisfy(option->assertThat(option.grossTotal()).isEqualByComparingTo("15.19"));
        var quote=post(body(),customer);
        assertThat(quote.statusCode()).isEqualTo(201);
        assertThat(tree(quote).get("tariff").get("id").asString()).isEqualTo(previous.id().toString());
    }

    @Test void sameScopeReplacementIsAtomicForEstimatesQuotesAndAuditedRollback() throws Exception {
        var old=tariffs.activate(draftSet(2,"TEST_REGION","1","6").id());
        var next=draftSet(3,"TEST_REGION","2","12");
        var gate=new TransactionGate();
        doAnswer(call->{call.callRealMethod();gate.hold(runtime);return null;}).when(repository).activate(eq(next.id()),any(),any());
        try(var pool=Executors.newSingleThreadExecutor()) {
            var publication=pool.submit(()->tariffAction("activate",next.id(),admin));
            assertThat(gate.entered.await(8,TimeUnit.SECONDS)).isTrue();
            assertThat(publicOptions.estimate(route()).categories()).hasSize(4)
                    .allSatisfy(option->assertThat(option.grossTotal()).isEqualByComparingTo("15.19"));
            assertThat(tree(post(body(),customer)).get("tariff").get("id").asString()).isEqualTo(old.id().toString());
            gate.release.countDown();assertThat(publication.get(8,TimeUnit.SECONDS).statusCode()).isEqualTo(200);
        } finally {gate.release.countDown();}
        assertThat(tariffAction("activate",next.id(),admin).statusCode()).isEqualTo(200);
        assertThat(publicOptions.estimate(route()).categories()).hasSize(4)
                .allSatisfy(option->assertThat(option.grossTotal()).isEqualByComparingTo("30.37"));
        assertThat(tree(post(body(),customer)).get("tariff").get("id").asString()).isEqualTo(next.id().toString());
        assertThatThrownBy(()->migration.update("UPDATE taxido.pricing_tariff_version SET minimum_net=42 WHERE id=?",old.id()))
                .isInstanceOf(DataIntegrityViolationException.class);
        var rollback=tariffs.activate(draftSet(4,"TEST_REGION","1","6").id());
        assertThat(runtime.queryForList("""
                SELECT activated_by FROM taxido.pricing_tariff_version WHERE region_code='TEST_REGION' AND version_number=4
                """,UUID.class)).containsExactly(admin.id(),admin.id(),admin.id(),admin.id());
        assertThat(runtime.queryForList("""
                SELECT retired_by FROM taxido.pricing_tariff_version WHERE region_code='TEST_REGION' AND version_number=3
                """,UUID.class)).containsExactly(admin.id(),admin.id(),admin.id(),admin.id());
        assertThat(tree(post(body(),customer)).get("tariff").get("id").asString()).isEqualTo(rollback.id().toString());
        assertThat(publicOptions.estimate(route()).categories()).hasSize(4)
                .allSatisfy(option->assertThat(option.grossTotal()).isEqualByComparingTo("15.19"));
    }

    @ParameterizedTest @ValueSource(strings={"entry","fixed","minute","negative","vat","currency","precision","outside"})
    void unsupportedOrInvalidTariffParametersCannotBePublished(String invalid) {
        var d=draft(2,null,"ECONOMY","1","1","6","23");
        var input=new TariffService.Draft(d.versionNumber(),d.regionCode(),d.serviceType(),d.vehicleCategory(),invalid.equals("currency")?"USD":"EUR",
                invalid.equals("entry")?BigDecimal.ONE:BigDecimal.ZERO,invalid.equals("fixed")?BigDecimal.ONE:BigDecimal.ZERO,
                invalid.equals("minute")?BigDecimal.ONE:BigDecimal.ZERO,invalid.equals("negative")?new BigDecimal("-1"):invalid.equals("precision")?new BigDecimal("1.00001"):d.perKmNet(),
                invalid.equals("outside")?new BigDecimal("1.5"):d.outsidePerKmNet(),d.minimumNet(),invalid.equals("vat")?new BigDecimal("101"):d.vatPercent(),d.validFrom(),d.validUntil());
        assertThatThrownBy(()->tariffs.createDraft(input)).isInstanceOf(PricingException.class);
    }

    @Test void draftActiveRetiredLifecycleRequiresLiveAdminAndPreservesActors() {
        var draft=draftSet(2,"REGION_TWO","1","6");
        install(customer);assertThatThrownBy(()->tariffs.activate(draft.id())).isInstanceOf(eu.taxido.backend.identity.application.IdentityException.class);
        install(admin);tariffs.activate(draft.id());tariffs.retire(draft.id());
        assertThatThrownBy(()->tariffs.activate(draft.id())).isInstanceOf(PricingException.class);
        assertThat(runtime.queryForObject("SELECT activated_by FROM taxido.pricing_tariff_version WHERE id=?",UUID.class,draft.id())).isEqualTo(admin.id());
        assertThat(runtime.queryForObject("SELECT retired_by FROM taxido.pricing_tariff_version WHERE id=?",UUID.class,draft.id())).isEqualTo(admin.id());
    }

    @Test void routingMunicipalitiesAndTwentyKmRuleChooseOutsideTariff() throws Exception {
        routing.dropoffMunicipality="OTHER";var q=tree(post(body(),customer));
        assertThat(q.get("breakdown").get("outsideRateApplied").asBoolean()).isTrue();
        assertThat(q.get("breakdown").get("perKmNetUsed").asDecimal()).isEqualByComparingTo("1.5");
        routing.dropoffMunicipality="SAME";routing.distance=new BigDecimal("20000");
        assertThat(tree(post(body(),customer)).get("breakdown").get("grossTotal").asDecimal()).isEqualByComparingTo("36.90");
    }

    @Test void longDurationNeverIntroducesUnconfirmedMinuteOrEntryCharges() throws Exception {
        var before=tree(post(body(),customer)).get("breakdown");routing.duration=new BigDecimal("86400");
        assertThat(tree(post(body(),customer)).get("breakdown")).isEqualTo(before);
        assertThat(before.get("timeChargeNet").asDecimal()).isZero();assertThat(before.get("entryFeeNet").asDecimal()).isZero();
    }

    @Test void quotePersistenceFailureRollsBackWithoutExposingRouteOrSecrets() throws Exception {
        doThrow(new DataAccessResourceFailureException("sensitive pricing SQL")).when(repository).insertQuote(any(),any(),any());
        var r=post(body(),customer);assertThat(r.statusCode()).isEqualTo(503);assertThat(r.body()).doesNotContain("sensitive",customer.token(),"48.1234567");assertThat(count()).isZero();
    }

    @Test void cookieCustomerRequiresCsrfAndMixedCredentialsAreRejected() throws Exception {
        csrf();assertThat(request("POST","/api/v1/web/auth/login",Map.of("email",customer.email(),"password",PASSWORD),null,jar.get(cookiePolicy.csrfCookieName()),jar).statusCode()).isEqualTo(204);
        assertThat(request("POST",API,body(),null,null,jar).statusCode()).isEqualTo(403);csrf();
        assertThat(request("POST",API,body(),null,"invalid",jar).statusCode()).isEqualTo(403);
        var created=request("POST",API,body(),null,jar.get(cookiePolicy.csrfCookieName()),jar);assertThat(created.statusCode()).isEqualTo(201);
        String id=tree(created).get("quoteId").asString();assertThat(request("GET",API+"/"+id,null,null,null,jar).statusCode()).isEqualTo(200);
        assertThat(request("GET",API+"/"+id,null,customer.token(),null,jar).statusCode()).isEqualTo(400);
    }

    @Test void removedCustomerRoleAndRevokedSessionImmediatelyStopQuoteAccess() throws Exception {
        String id=created();migration.update("DELETE FROM taxido.identity_account_role WHERE account_id=?",customer.id());
        assertThat(get(id,customer).statusCode()).isEqualTo(403);assertThat(post(body(),customer).statusCode()).isEqualTo(403);
        migration.update("INSERT INTO taxido.identity_account_role VALUES (?,'CUSTOMER')",customer.id());
        migration.update("UPDATE taxido.identity_session SET revoked_at=now() WHERE account_id=?",customer.id());assertThat(get(id,customer).statusCode()).isEqualTo(401);
    }

    @Test void v9IsRepeatableAndRuntimeCannotMutateSnapshotsTariffRulesOrDdl() throws Exception {
        created();assertThat(flyway.migrate().migrationsExecuted).isZero();assertThat(flyway.validateWithResult().validationSuccessful).isTrue();
        assertThat(flyway.info().current().getVersion().toString()).isEqualTo("64");
        for(String table:List.of("pricing_quote","pricing_tariff_version")) {
            for(String sql:List.of("ALTER TABLE taxido."+table+" ADD bad integer","DROP TABLE taxido."+table,"DELETE FROM taxido."+table,"TRUNCATE taxido."+table)) {
                assertThatThrownBy(()->runtime.execute(sql)).isInstanceOf(DataAccessException.class);
            }
        }
        for(String sql:List.of("UPDATE taxido.pricing_quote SET gross_total=1","UPDATE taxido.pricing_quote SET snapshot='{}'::jsonb",
                "UPDATE taxido.pricing_tariff_version SET per_km_net=2","UPDATE taxido.pricing_tariff_version SET valid_until=now()")) {
            assertThatThrownBy(()->runtime.execute(sql)).isInstanceOf(DataAccessException.class);
        }
        assertThatThrownBy(()->runtime.execute("CREATE TABLE taxido.bad_quote(id integer)")).isInstanceOf(DataAccessException.class);
    }

    @Test void databaseRejectsInvalidTariffStatesFinancialValuesAndQuoteSnapshotMismatch() throws Exception {
        String id=created();
        for(String sql:List.of("UPDATE taxido.pricing_tariff_version SET per_km_net=-1","UPDATE taxido.pricing_tariff_version SET per_km_net='NaN'",
                "UPDATE taxido.pricing_tariff_version SET vat_percent=101","UPDATE taxido.pricing_tariff_version SET entry_fee_net=1",
                "UPDATE taxido.pricing_tariff_version SET activated_at=NULL,activated_by=NULL WHERE status='ACTIVE'",
                "UPDATE taxido.pricing_quote SET gross_total=0","UPDATE taxido.pricing_quote SET snapshot='{}'::jsonb")) {
            assertThatThrownBy(()->migration.execute(sql)).isInstanceOf(DataAccessException.class);
        }
        assertThatThrownBy(()->migration.update("UPDATE taxido.pricing_quote SET owner_account_id=? WHERE id=?",other.id(),UUID.fromString(id))).isInstanceOf(DataAccessException.class);
    }

    @Test @ExtendWith(OutputCaptureExtension.class)
    void normalRequestsDoNotLogFinancialOrLocationInputsAndCredentials(CapturedOutput output) throws Exception {
        get(created(),customer);assertThat(output.getAll()).doesNotContain(PASSWORD,APP_PASSWORD,customer.token(),customer.email(),"48.1234567");
    }

    private TariffVersion draftSet(long version,String region,String rate,String minimum) {
        TariffVersion economy=null;
        for(var category:TariffFixtures.CATEGORIES) {
            var member=tariffs.createDraft(draft(version,region,category,rate,rate,minimum,"23"));
            if(category.equals("ECONOMY")) economy=member;
        }
        return java.util.Objects.requireNonNull(economy);
    }
    private TariffVersion legacy(TariffService.Draft d) {
        var row=new TariffVersion(UUID.randomUUID(),d.versionNumber(),d.regionCode(),d.serviceType(),d.vehicleCategory(),
                d.currency(),TariffVersion.ALGORITHM,d.entryFeeNet(),d.fixedFeeNet(),d.perMinuteNet(),d.perKmNet(),
                d.outsidePerKmNet(),d.minimumNet(),d.vatPercent(),d.validFrom(),d.validUntil(),"ACTIVE");
        return TariffFixtures.legacyActive(migration,row,admin.id(),clock.now);
    }
    private TariffService.Draft draft(long version,String region,String category,String km,String outside,String minimum,String vat) {
        return new TariffService.Draft(version,region,"TAXI",category,"EUR",BigDecimal.ZERO,BigDecimal.ZERO,BigDecimal.ZERO,
                new BigDecimal(km),new BigDecimal(outside),new BigDecimal(minimum),new BigDecimal(vat),clock.now.minus(Duration.ofDays(1)),clock.now.plus(Duration.ofDays(1)));
    }
    private String activateOutcome(UUID id,CountDownLatch start) throws Exception {
        start.await();install(admin);try {tariffs.activate(id);return "active";} catch(PricingException expected) {return "conflict";} finally {SecurityContextHolder.clearContext();}
    }
    private int count() {return runtime.queryForObject("SELECT count(*) FROM taxido.pricing_quote",Integer.class);}
    private Actor seed(String email,String role,String hash) {
        UUID id=UUID.randomUUID();migration.update("INSERT INTO taxido.identity_account VALUES (?,?,'ACTIVE',now(),now())",id,email);
        migration.update("INSERT INTO taxido.identity_credentials VALUES (?,?)",id,hash);migration.update("INSERT INTO taxido.identity_account_role VALUES (?,?)",id,role);
        String token=tokens.generate();migration.update("INSERT INTO taxido.identity_session(id,account_id,token_hash,created_at,expires_at) VALUES (?,?,?,now(),now()+interval '15 minutes')",UUID.randomUUID(),id,tokens.hash(token));return new Actor(id,email,token);
    }
    private void install(Actor actor) {
        var principal=identities.authenticate(tokens.hash(actor.token()),clock.instant()).orElseThrow();
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(principal,null,
                principal.roles().stream().map(r->new SimpleGrantedAuthority("ROLE_"+r.name())).toList()));
    }
    private RouteRequest route() {return new RouteRequest(new RouteRequest.Point(new BigDecimal("48.1234567"),new BigDecimal("17.1234567")),new RouteRequest.Point(new BigDecimal("48.2345678"),new BigDecimal("17.2345678")));}
    private QuoteService.Expectation expected() {return new QuoteService.Expectation(route(),"TAXI","ECONOMY","EUR",new BigDecimal("15.19"));}
    private Map<String,Object> body() {return Map.of("pickup",Map.of("latitude",route().pickup().latitude(),"longitude",route().pickup().longitude()),"dropoff",Map.of("latitude",route().dropoff().latitude(),"longitude",route().dropoff().longitude()),"serviceType","TAXI","vehicleCategory","ECONOMY");}
    private String created() throws Exception {var r=post(body(),customer);assertThat(r.statusCode()).isEqualTo(201);return tree(r).get("quoteId").asString();}
    private JsonNode tree(HttpResponse<String> r) {return mapper.readTree(r.body());}
    private HttpResponse<String> post(Object body,Actor actor) throws Exception {return request("POST",API,body,actor.token(),null,new LinkedHashMap<>());}
    private HttpResponse<String> get(String id,Actor actor) throws Exception {return request("GET",API+"/"+id,null,actor==null?null:actor.token(),null,new LinkedHashMap<>());}
    private void csrf() throws Exception {assertThat(request("GET","/api/v1/web/auth/csrf",null,null,null,jar).statusCode()).isEqualTo(200);}
    private HttpResponse<String> request(String method,String path,Object body,String bearer,String csrf,Map<String,String> cookieJar) throws Exception {
        var builder=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(20));
        if(!cookieJar.isEmpty()) builder.header("Cookie",cookieJar.entrySet().stream().map(e->e.getKey()+"="+e.getValue()).collect(java.util.stream.Collectors.joining("; ")));
        if(bearer!=null) builder.header("Authorization","Bearer "+bearer);if(csrf!=null) builder.header("X-XSRF-TOKEN",csrf);if(body!=null) builder.header("Content-Type","application/json");
        builder.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)));
        try(var client=HttpClient.newHttpClient()) {var response=client.send(builder.build(),HttpResponse.BodyHandlers.ofString());
            for(String header:response.headers().allValues("set-cookie")) {var c=HttpCookie.parse(header).getFirst();if(c.getMaxAge()==0) cookieJar.remove(c.getName());else cookieJar.put(c.getName(),c.getValue());}return response;}
    }
    private record Actor(UUID id,String email,String token) {@Override public String toString() {return "Actor[id="+id+"]";}}
    @TestConfiguration(proxyBeanMethods=false) static class Configuration {
        @Bean @Primary TestRouting testRouting() {return new TestRouting();}
        @Bean @Primary MutableClock testClock() {return new MutableClock();}
    }
    static class MutableClock extends Clock {
        volatile Instant now=Instant.now();public ZoneId getZone() {return ZoneOffset.UTC;}public Clock withZone(ZoneId zone) {return Clock.fixed(now,zone);}public Instant instant() {return now;}
    }
    static class TestRouting implements RoutingProvider {
        volatile String mode,region,dropoffMunicipality;volatile BigDecimal distance,duration;volatile boolean sawTransaction;
        final AtomicInteger calls=new AtomicInteger();CountDownLatch entered,release;
        void reset() {mode="OK";region="TEST_REGION";dropoffMunicipality="SAME";distance=new BigDecimal("12345.678");duration=new BigDecimal("780.500");sawTransaction=false;calls.set(0);entered=new CountDownLatch(1);release=new CountDownLatch(1);}
        public VerifiedRoute route(RouteRequest input) {
            calls.incrementAndGet();sawTransaction=TransactionSynchronizationManager.isActualTransactionActive();
            if(mode.equals("UNAVAILABLE")) throw new PricingException(HttpStatus.SERVICE_UNAVAILABLE,"ROUTING_UNAVAILABLE","Trusted routing unavailable.");
            if(mode.equals("NO_ROUTE")) throw new PricingException(HttpStatus.UNPROCESSABLE_CONTENT,"ROUTE_NOT_FOUND","No trusted route was found.");
            if(mode.equals("UNEXPECTED")) throw new IllegalStateException("sensitive OSRM secret");
            if(mode.equals("INVALID")) return null;
            if(mode.equals("BLOCK")) {entered.countDown();try {if(!release.await(8,TimeUnit.SECONDS)) throw new IllegalStateException("Timeout");} catch(InterruptedException e) {Thread.currentThread().interrupt();throw new IllegalStateException(e);}}
            return new VerifiedRoute(mode.equals("MISMATCH")?new RouteRequest(input.dropoff(),input.pickup()):input,
                    mode.equals("BAD_METRIC")?new BigDecimal("-1"):distance,duration,mode.equals("UNKNOWN_REGION")?null:region,"SAME",dropoffMunicipality,mode.equals("GOOGLE_TAG")?"Google_restricted":"deterministic_test");
        }
    }
}
