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
import eu.taxido.backend.identity.infrastructure.TokenSecrets;
import eu.taxido.backend.identity.infrastructure.WebCookiePolicy;
import eu.taxido.backend.pricing.application.QuoteService;
import eu.taxido.backend.pricing.domain.PriceQuote;
import eu.taxido.backend.pricing.domain.RouteRequest;
import eu.taxido.backend.pricing.infrastructure.PilotCoverage;
import eu.taxido.backend.pricing.infrastructure.PilotTariffDraftPlan;
import eu.taxido.backend.identity.repository.IdentityRepository;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles("test")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
        "taxido.pricing.public.enabled=true","taxido.pricing.public.verified-instance-count=1",
        "taxido.pricing.public.client-requests-per-minute=10"})
@Import(RoutingQuoteIntegrationTest.Configuration.class)
class RoutingQuoteIntegrationTest {
    private static final String PASSWORD="Routing-integration-password";
    private static final String APP_PASSWORD=UUID.randomUUID().toString(),MIGRATION_PASSWORD=UUID.randomUUID().toString();
    private static final String QUOTES="/api/v1/quotes",TARIFFS="/api/v1/admin/pricing/tariffs";
    private static final GoogleRoutesMock ROUTING=new GoogleRoutesMock();
    private static Path coverage;
    @Container static final PostgreSQLContainer POSTGRES=new PostgisTestContainer()
            .withDatabaseName("taxido_routing_test").withUsername("test_bootstrap").withPassword(UUID.randomUUID().toString())
            .withEnv("TAXIDO_DB_APP_PASSWORD",APP_PASSWORD).withEnv("TAXIDO_DB_MIGRATION_PASSWORD",MIGRATION_PASSWORD)
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/00-bootstrap.sh").toAbsolutePath()),"/docker-entrypoint-initdb.d/00-bootstrap.sh")
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/bootstrap.sql").toAbsolutePath()),"/opt/taxido/bootstrap.sql");
    @DynamicPropertySource static void configure(DynamicPropertyRegistry registry) throws Exception {
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD).defaultSchema("taxido").createSchemas(false).load().migrate();
        coverage=Files.createTempDirectory(Path.of("target").toAbsolutePath(),"routing-test-").resolve("coverage.json");
        Files.writeString(coverage,"""
                {"approvalReference":"LOCAL_MOCK_TEST_ONLY","cells":[{"regionCode":"TEST","municipalityCode":"TEST_CITY",
                "minLatitude":48,"maxLatitude":49,"minLongitude":17,"maxLongitude":18}]}
                """);
        registry.add("spring.datasource.url",POSTGRES::getJdbcUrl);registry.add("spring.datasource.password",()->APP_PASSWORD);
        ROUTING.configure(registry,coverage);
    }
    @Autowired private JdbcTemplate runtime;
    @Autowired private PasswordEncoder passwords;
    @Autowired private TokenSecrets tokens;
    @Autowired private WebCookiePolicy cookies;
    @Autowired private ObjectMapper mapper;
    @Autowired private QuoteService quotes;
    @Autowired private IdentityRepository identities;
    @Autowired private MutableClock clock;
    @LocalServerPort private int port;
    private JdbcTemplate migration;
    private Actor admin,customer,other;
    private String currentTariff;
    private final Map<String,String> jar=new LinkedHashMap<>();
    @BeforeEach void fixture() throws Exception {
        migration=new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD));
        migration.execute("TRUNCATE taxido.pricing_tariff_version CASCADE");migration.execute("TRUNCATE taxido.identity_account CASCADE");migration.execute("TRUNCATE taxido.identity_rate_limit");
        migration.update("UPDATE taxido.google_billing_policy SET approved_scope='taxido-test' WHERE approved_scope IS NULL");
        ROUTING.reset();jar.clear();clock.now=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);String hash=passwords.encode(PASSWORD);
        admin=seed("admin@example.test","ADMIN",hash);customer=seed("customer@example.test","CUSTOMER",hash);other=seed("other@example.test","CUSTOMER",hash);
        currentTariff=tariffSet(tariff(1));
        assertThat(post(TARIFFS+"/"+currentTariff+"/activate",null,admin).statusCode()).isEqualTo(200);
    }
    @AfterEach void clear() {SecurityContextHolder.clearContext();}
    @AfterAll static void closeMock() throws Exception {ROUTING.close();if(coverage!=null) {Files.deleteIfExists(coverage);Files.deleteIfExists(coverage.getParent());}}

    @ParameterizedTest @CsvSource({"2,5.00,7.00,10.00,9.00","5,5.00,7.00,10.00,9.00",
            "10,10.00,13.00,18.00,15.00","15,15.00,19.50,27.00,22.50"})
    void configuredPilotDraftsPriceAllCategoriesThroughHttpRoutingAndPostgres(int km,String economy,String business,String first,String xx7) throws Exception {
        assertThat(post(TARIFFS+"/"+currentTariff+"/retire",null,admin).statusCode()).isEqualTo(200);
        var ids=createPilotDrafts(2,clock.now.plusSeconds(3600));
        // DRAFTs do not make a tariff selectable, including when routing succeeds.
        assertThat(post(QUOTES,body(false),customer).statusCode()).isEqualTo(409);
        for(String id:ids) assertThat(post(TARIFFS+"/"+id+"/activate",null,admin).statusCode()).isEqualTo(200);
        ROUTING.reset();ROUTING.legMeters=Math.toIntExact(km*1000L);
        var response=publicEstimate(publicBody());assertThat(response.statusCode()).isEqualTo(200);
        var estimate=tree(response);assertThat(ROUTING.calls.get()).isEqualTo(1);
        assertThat(estimate.get("route").get("distanceMeters").asDecimal()).isEqualByComparingTo(BigDecimal.valueOf(km*1000L));
        assertThat(Instant.parse(estimate.get("expiresAt").asString())).isEqualTo(clock.now.plusSeconds(90));
        assertThat(estimate.get("acceptanceGuaranteed").asBoolean()).isFalse();
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.pricing_quote",Integer.class)).isZero();
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.booking",Integer.class)).isZero();
        var expected=List.of(economy,business,first,xx7);var categories=List.of("ECONOMY","BUSINESS","FIRST_CLASS","XX7");
        assertThat(estimate.get("categories").size()).isEqualTo(4);
        for(int i=0;i<4;i++) {
            var option=estimate.get("categories").get(i);assertThat(option.get("category").asString()).isEqualTo(categories.get(i));
            assertThat(option.get("grossTotal").asDecimal()).isEqualByComparingTo(expected.get(i));
            assertThat(option.get("currency").asString()).isEqualTo("EUR");assertThat(option.get("availability").asString()).isEqualTo("SERVICE_NOT_READY");
            var input=new HashMap<>(body(false));input.put("vehicleCategory",categories.get(i));
            var result=post(QUOTES,input,customer);assertThat(result.statusCode()).isEqualTo(201);var quote=tree(result);
            assertThat(quote.get("breakdown").get("grossTotal").asDecimal()).isEqualByComparingTo(option.get("grossTotal").asDecimal());
            assertThat(quote.get("tariff").path("regionCode").isNull()).isTrue();
            assertThat(quote.get("tariff").get("id").asString()).isEqualTo(ids.get(i));
            assertThat(quote.get("breakdown").get("netTotal").asDecimal().add(quote.get("breakdown").get("vatTotal").asDecimal())).isEqualByComparingTo(expected.get(i));
        }
        assertThat(ROUTING.calls.get()).isEqualTo(5);assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.pricing_quote",Integer.class)).isEqualTo(4);
    }
    @Test void nationwideSelectionIgnoresRegionalTariffAndExpiryPreservesHistoricalQuote() throws Exception {
        var regional=post(TARIFFS,pilotPlan(1,clock.now.plusSeconds(3600)).getFirst(),admin);
        assertThat(regional.statusCode()).isEqualTo(201);
        for(var draft:pilotPlan(1,clock.now.plusSeconds(3600)).subList(1,4))
            assertThat(post(TARIFFS,draft,admin).statusCode()).isEqualTo(201);
        assertThat(post(TARIFFS+"/"+tree(regional).get("id").asString()+"/activate",null,admin).statusCode()).isEqualTo(200);
        var deadline=clock.now.plusSeconds(30);var ids=createPilotDrafts(2,deadline);
        for(String id:ids) assertThat(post(TARIFFS+"/"+id+"/activate",null,admin).statusCode()).isEqualTo(200);
        ROUTING.legMeters=10000;
        var estimate=tree(publicEstimate(publicBody()));assertThat(Instant.parse(estimate.get("expiresAt").asString())).isEqualTo(deadline);
        assertThat(estimate.get("categories").get(0).get("grossTotal").asDecimal()).isEqualByComparingTo("10.00");
        var old=tree(post(QUOTES,body(false),customer));assertThat(old.get("tariff").get("id").asString()).isEqualTo(ids.getFirst());
        clock.now=deadline;
        var expired=tree(publicEstimate(publicBody())).get("categories");
        for(var option:expired) assertThat(option.get("grossTotal").isNull()).isTrue();
        for(String id:ids) assertThat(post(TARIFFS+"/"+id+"/retire",null,admin).statusCode()).isEqualTo(200);
        var next=createPilotDrafts(3,clock.now.plusSeconds(3600));
        for(String id:next) assertThat(post(TARIFFS+"/"+id+"/activate",null,admin).statusCode()).isEqualTo(200);
        assertThat(tree(get(QUOTES+"/"+old.get("quoteId").asString(),customer))).isEqualTo(old);
        assertThat(tree(post(QUOTES,body(false),customer)).get("tariff").get("id").asString()).isEqualTo(next.getFirst());
    }
    @Test void repeatedAndConcurrentPilotDraftSubmissionsNeverOverwriteOrActivate() throws Exception {
        var plan=pilotPlan(1,clock.now.plusSeconds(3600));var start=new java.util.concurrent.CountDownLatch(1);
        try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var a=pool.submit(()->{start.await();return post(TARIFFS,plan.getFirst(),admin).statusCode();});
            var b=pool.submit(()->{start.await();return post(TARIFFS,plan.getFirst(),admin).statusCode();});start.countDown();
            assertThat(List.of(a.get(15,java.util.concurrent.TimeUnit.SECONDS),b.get(15,java.util.concurrent.TimeUnit.SECONDS))).containsExactlyInAnyOrder(201,409);
        }
        for(var draft:plan.subList(1,4)) assertThat(post(TARIFFS,draft,admin).statusCode()).isEqualTo(201);
        for(var draft:plan) assertThat(post(TARIFFS,draft,admin).statusCode()).isEqualTo(409);
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.pricing_tariff_version WHERE region_code='TEST' AND status='DRAFT' AND created_by=?",Integer.class,admin.id())).isEqualTo(4);
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.pricing_tariff_version WHERE region_code='TEST' AND activated_at IS NOT NULL",Integer.class)).isZero();
    }
    @Test void nationwideTariffAllowsAnotherCityAndStillRequiresValidInputAndAdmin() throws Exception {
        for(String id:createPilotDrafts(2,clock.now.plusSeconds(3600))) assertThat(post(TARIFFS+"/"+id+"/activate",null,admin).statusCode()).isEqualTo(200);
        ROUTING.reset();var input=publicBody();input.put("dropoff",Map.of("latitude",49.0794,"longitude",19.3075));
        input.put("labels",List.of(Map.of("source","GPS"),Map.of("source","PLACES","placeId","ruzomberok-id")));
        ROUTING.placeLocations=Map.of("ruzomberok-id",new RouteRequest.Point(new BigDecimal("49.0794"),new BigDecimal("19.3075")));
        assertThat(publicEstimate(input).statusCode()).isEqualTo(200);assertThat(ROUTING.calls.get()).isOne();
        assertThat(ROUTING.requests.getFirst().at("/destination/placeId").asString()).isEqualTo("ruzomberok-id");
        assertThat(post(TARIFFS,pilotPlan(2,clock.now.plusSeconds(3600)).getFirst(),customer).statusCode()).isEqualTo(403);
        var invalid=publicBody();invalid.put("tariffVersionId",UUID.randomUUID());assertThat(publicEstimate(invalid).statusCode()).isEqualTo(400);
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.pricing_quote",Integer.class)).isZero();
    }
    private List<PilotTariffDraftPlan.DraftRequest> pilotPlan(long version,Instant until) throws Exception {
        return PilotTariffDraftPlan.generate(Path.of("config/pilot-tariffs.json"),new PilotCoverage(coverage,mapper),
                new RouteRequest.Point(new BigDecimal("48.1"),new BigDecimal("17.1")),version,clock.now.minusSeconds(60),until);
    }
    private List<String> createPilotDrafts(long version,Instant until) throws Exception {
        var ids=new java.util.ArrayList<String>();
        for(var draft:PilotTariffDraftPlan.generateNationwide(Path.of("config/pilot-tariffs.json"),version,clock.now.minusSeconds(60),until)) {
            var result=post(TARIFFS,draft,admin);assertThat(result.statusCode()).isEqualTo(201);var created=tree(result);
            assertThat(created.get("status").asString()).isEqualTo("DRAFT");assertThat(created.get("algorithm").asString()).isEqualTo("LEGACY_KM_MIN_V1");
            assertThat(created.get("entryFeeNet").asDecimal()).isZero();assertThat(created.get("fixedFeeNet").asDecimal()).isZero();assertThat(created.get("perMinuteNet").asDecimal()).isZero();
            ids.add(created.get("id").asString());
        }
        return ids;
    }
    private Map<String,Object> publicBody() {var input=new HashMap<>(body(false));input.remove("serviceType");input.remove("vehicleCategory");return input;}
    private HttpResponse<String> publicEstimate(Object input) throws Exception {return request("POST","/api/v1/public/ride-options",input,null,null,new LinkedHashMap<>());}

    @Test void customerPostThroughRealGoogleRoutesAdapterAndPostgresCanReadSameImmutableQuote() throws Exception {
        var created=post(QUOTES,body(false),customer);assertThat(created.statusCode()).isEqualTo(201);var q=tree(created);
        assertThat(q.get("route").get("distanceMeters").asDecimal()).isEqualByComparingTo("1000");
        assertThat(q.get("route").get("durationSeconds").asDecimal()).isEqualByComparingTo("60");
        assertThat(q.get("breakdown").get("grossTotal").asDecimal()).isEqualByComparingTo("1.23");
        assertThat(ROUTING.requests.getFirst().at("/origin/location/latLng/longitude").decimalValue()).isEqualByComparingTo("17.1");
        assertThat(ROUTING.requests.getFirst().at("/origin/location/latLng/latitude").decimalValue()).isEqualByComparingTo("48.1");
        assertThat(ROUTING.requests.getFirst().at("/destination/location/latLng/longitude").decimalValue()).isEqualByComparingTo("17.4");
        assertThat(ROUTING.requests.getFirst().at("/destination/location/latLng/latitude").decimalValue()).isEqualByComparingTo("48.4");
        String id=q.get("quoteId").asString();assertThat(tree(get(QUOTES+"/"+id,customer))).isEqualTo(q);
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.pricing_quote",Integer.class)).isEqualTo(1);
        assertThat(runtime.queryForObject("SELECT owner_account_id FROM taxido.pricing_quote",UUID.class)).isEqualTo(customer.id());
    }
    @Test void orderedStopsFlowThroughHttpRoutingPricingAndStoredSnapshot() throws Exception {
        var response=post(QUOTES,body(true),customer);assertThat(response.statusCode()).isEqualTo(201);var q=tree(response);
        assertThat(ROUTING.requests.getFirst().at("/origin/location/latLng/longitude").decimalValue()).isEqualByComparingTo("17.1");
        assertThat(ROUTING.requests.getFirst().at("/origin/location/latLng/latitude").decimalValue()).isEqualByComparingTo("48.1");
        assertThat(ROUTING.requests.getFirst().at("/intermediates/0/location/latLng/longitude").decimalValue()).isEqualByComparingTo("17.2");
        assertThat(ROUTING.requests.getFirst().at("/intermediates/0/location/latLng/latitude").decimalValue()).isEqualByComparingTo("48.2");
        assertThat(ROUTING.requests.getFirst().at("/intermediates/1/location/latLng/longitude").decimalValue()).isEqualByComparingTo("17.3");
        assertThat(ROUTING.requests.getFirst().at("/intermediates/1/location/latLng/latitude").decimalValue()).isEqualByComparingTo("48.3");
        assertThat(ROUTING.requests.getFirst().at("/destination/location/latLng/longitude").decimalValue()).isEqualByComparingTo("17.4");
        assertThat(ROUTING.requests.getFirst().at("/destination/location/latLng/latitude").decimalValue()).isEqualByComparingTo("48.4");
        assertThat(q.get("route").get("distanceMeters").asDecimal()).isEqualByComparingTo("3000");
        assertThat(q.get("breakdown").get("grossTotal").asDecimal()).isEqualByComparingTo("3.69");
        assertThat(q.get("route").get("request").get("stops").size()).isEqualTo(2);
        assertThat(tree(get(QUOTES+"/"+q.get("quoteId").asString(),customer))).isEqualTo(q);
    }
    @ParameterizedTest @ValueSource(strings={"JSON","ZERO","HTTP503","NO_ROUTE","HTTP400"})
    void routingFailuresCannotInsertQuote(String mode) throws Exception {
        ROUTING.mode=mode;var response=post(QUOTES,body(false),customer);
        assertThat(response.statusCode()).isEqualTo(mode.equals("NO_ROUTE")?422:503);
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.pricing_quote",Integer.class)).isZero();
        assertThat(ROUTING.calls.get()).isEqualTo(mode.equals("HTTP503")?2:1);
    }
    @Test void missingTariffRefusesRealRoadRouteWithoutInventingFare() throws Exception {
        post(TARIFFS+"/"+currentTariff+"/retire",null,admin);
        var response=post(QUOTES,body(false),customer);assertThat(response.statusCode()).isEqualTo(409);
        assertThat(tree(response).get("code").asString()).isEqualTo("TARIFF_UNAVAILABLE");assertThat(ROUTING.calls.get()).isEqualTo(1);
    }
    @Test void ownerAndExpiryChecksApplyToRealRoutedQuotes() throws Exception {
        var response=post(QUOTES,body(false),customer);var q=tree(response);String id=q.get("quoteId").asString();
        assertThat(get(QUOTES+"/"+id,other).statusCode()).isEqualTo(404);
        clock.now=Instant.parse(q.get("expiresAt").asString());install(customer);
        var request=new RouteRequest(new RouteRequest.Point(new BigDecimal("48.1"),new BigDecimal("17.1")),new RouteRequest.Point(new BigDecimal("48.4"),new BigDecimal("17.4")));
        assertThatThrownBy(()->quotes.validateForBooking(UUID.fromString(id),new QuoteService.Expectation(request,"TAXI","ECONOMY","EUR",new BigDecimal("1.23"))))
                .isInstanceOf(eu.taxido.backend.pricing.application.PricingException.class).hasMessage("Price quote has expired.");
        assertThat(tree(get(QUOTES+"/"+id,customer))).isEqualTo(q);
    }
    @Test void adminCanVersionAndPublishPilotTariffWithoutChangingExistingSnapshot() throws Exception {
        var old=tree(post(QUOTES,body(false),customer));
        var input=new HashMap<String,Object>(tariff(2));input.put("perKmNet",new BigDecimal("2"));input.put("outsidePerKmNet",new BigDecimal("2"));
        String id=tariffSet(input);
        assertThat(post(TARIFFS+"/"+id+"/activate",null,admin).statusCode()).isEqualTo(200);
        assertThat(tree(post(QUOTES,body(false),customer)).get("breakdown").get("grossTotal").asDecimal()).isEqualByComparingTo("2.46");
        assertThat(tree(get(QUOTES+"/"+old.get("quoteId").asString(),customer))).isEqualTo(old);
        assertThat(runtime.queryForObject("SELECT activated_by FROM taxido.pricing_tariff_version WHERE id=?",UUID.class,UUID.fromString(id))).isEqualTo(admin.id());
        assertThat(runtime.queryForObject("SELECT retired_by FROM taxido.pricing_tariff_version WHERE id=?",UUID.class,UUID.fromString(currentTariff))).isEqualTo(admin.id());
    }
    @Test void activeScopeAndDuplicateVersionConflictsAreControlled409() throws Exception {
        assertThat(post(TARIFFS,tariff(1),admin).statusCode()).isEqualTo(409);
        var created=post(TARIFFS,tariff(2),admin);String id=tree(created).get("id").asString();
        assertThat(post(TARIFFS+"/"+id+"/activate",null,admin).statusCode()).isEqualTo(409);
        assertThat(runtime.queryForObject("SELECT status FROM taxido.pricing_tariff_version WHERE id=?",String.class,UUID.fromString(id))).isEqualTo("DRAFT");
    }
    @Test void customerCannotCreateActivateOrRetireTariffs() throws Exception {
        assertThat(post(TARIFFS,tariff(2),customer).statusCode()).isEqualTo(403);
        for(String operation:List.of("activate","retire")) assertThat(post(TARIFFS+"/"+currentTariff+"/"+operation,null,customer).statusCode()).isEqualTo(403);
    }
    @ParameterizedTest @ValueSource(strings={"actorAccountId","status","algorithm","entryFeeNet","perMinuteNet","fixedFeeNet"})
    void adminCannotSmuggleUnsupportedTariffFields(String field) throws Exception {
        var body=new HashMap<String,Object>(tariff(2));body.put(field,"untrusted");assertThat(post(TARIFFS,body,admin).statusCode()).isEqualTo(400);
    }
    @Test void requestCannotChooseProviderUrlAndInvalidStopsNeverReachGoogleRoutes() throws Exception {
        var input=new HashMap<String,Object>(body(false));input.put("routingUrl","http://169.254.169.254");
        assertThat(post(QUOTES,input,customer).statusCode()).isEqualTo(400);
        input=new HashMap<>(body(false));input.put("stops",java.util.Collections.nCopies(9,Map.of("latitude",48.2,"longitude",17.2)));
        assertThat(post(QUOTES,input,customer).statusCode()).isEqualTo(400);
        input=new HashMap<>(body(false));input.put("pickup",Map.of("latitude",91,"longitude",17));assertThat(post(QUOTES,input,customer).statusCode()).isEqualTo(400);
        assertThat(ROUTING.calls.get()).isZero();
    }
    @Test void cookieQuoteAndTariffAdministrationKeepCsrfAndRoleProtection() throws Exception {
        login(customer);assertThat(request("POST",QUOTES,body(true),null,null,jar).statusCode()).isEqualTo(403);csrf();
        assertThat(request("POST",QUOTES,body(true),null,jar.get(cookies.csrfCookieName()),jar).statusCode()).isEqualTo(201);
        assertThat(request("POST",TARIFFS,tariff(2),null,jar.get(cookies.csrfCookieName()),jar).statusCode()).isEqualTo(403);
        jar.clear();login(admin);assertThat(request("POST",TARIFFS,tariff(2),null,null,jar).statusCode()).isEqualTo(403);csrf();
        var created=request("POST",TARIFFS,tariff(2),null,jar.get(cookies.csrfCookieName()),jar);assertThat(created.statusCode()).isEqualTo(201);
        String id=tree(created).get("id").asString();
        TariffFixtures.companions(tariff(2),body->{
            var response=request("POST",TARIFFS,body,null,jar.get(cookies.csrfCookieName()),jar);
            assertThat(response.statusCode()).isEqualTo(201);return tree(response).get("id").asString();
        });
        assertThat(request("POST",TARIFFS+"/"+currentTariff+"/retire",null,null,null,jar).statusCode()).isEqualTo(403);
        assertThat(request("POST",TARIFFS+"/"+currentTariff+"/retire",null,null,jar.get(cookies.csrfCookieName()),jar).statusCode()).isEqualTo(200);
        assertThat(request("POST",TARIFFS+"/"+id+"/activate",null,null,jar.get(cookies.csrfCookieName()),jar).statusCode()).isEqualTo(200);
    }
    private String tariffSet(Map<String,Object> primary) throws Exception {
        return TariffFixtures.drafts(primary,body->{
            var response=post(TARIFFS,body,admin);assertThat(response.statusCode()).isEqualTo(201);
            return tree(response).get("id").asString();
        });
    }
    private Map<String,Object> tariff(long version) {
        var body=new HashMap<String,Object>();body.put("versionNumber",version);body.put("serviceType","TAXI");body.put("vehicleCategory","ECONOMY");body.put("currency","EUR");
        body.put("perKmNet",BigDecimal.ONE);body.put("outsidePerKmNet",BigDecimal.ONE);body.put("minimumNet",BigDecimal.ZERO);body.put("vatPercent",new BigDecimal("23"));
        body.put("validFrom",clock.now.minusSeconds(60));body.put("validUntil",clock.now.plusSeconds(3600));return body;
    }
    private Map<String,Object> body(boolean stops) {
        var body=new HashMap<String,Object>();body.put("pickup",Map.of("latitude",new BigDecimal("48.1"),"longitude",new BigDecimal("17.1")));
        body.put("dropoff",Map.of("latitude",new BigDecimal("48.4"),"longitude",new BigDecimal("17.4")));body.put("serviceType","TAXI");body.put("vehicleCategory","ECONOMY");
        if(stops) body.put("stops",List.of(Map.of("latitude",48.2,"longitude",17.2),Map.of("latitude",48.3,"longitude",17.3)));return body;
    }
    private Actor seed(String email,String role,String hash) {
        UUID id=UUID.randomUUID();migration.update("INSERT INTO taxido.identity_account VALUES (?,?,'ACTIVE',now(),now())",id,email);
        migration.update("INSERT INTO taxido.identity_credentials VALUES (?,?)",id,hash);migration.update("INSERT INTO taxido.identity_account_role VALUES (?,?)",id,role);
        String token=tokens.generate();migration.update("INSERT INTO taxido.identity_session(id,account_id,token_hash,created_at,expires_at) VALUES (?,?,?,now(),now()+interval '15 minutes')",UUID.randomUUID(),id,tokens.hash(token));return new Actor(id,email,token);
    }
    private void install(Actor actor) {var p=identities.authenticate(tokens.hash(actor.token()),clock.instant()).orElseThrow();SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(p,null,p.roles().stream().map(r->new SimpleGrantedAuthority("ROLE_"+r)).toList()));}
    private JsonNode tree(HttpResponse<String> response) {return mapper.readTree(response.body());}
    private HttpResponse<String> post(String path,Object body,Actor actor) throws Exception {return request("POST",path,body,actor.token(),null,new LinkedHashMap<>());}
    private HttpResponse<String> get(String path,Actor actor) throws Exception {return request("GET",path,null,actor.token(),null,new LinkedHashMap<>());}
    private void csrf() throws Exception {assertThat(request("GET","/api/v1/web/auth/csrf",null,null,null,jar).statusCode()).isEqualTo(200);}
    private void login(Actor actor) throws Exception {csrf();assertThat(request("POST","/api/v1/web/auth/login",Map.of("email",actor.email(),"password",PASSWORD),null,jar.get(cookies.csrfCookieName()),jar).statusCode()).isEqualTo(204);}
    private HttpResponse<String> request(String method,String path,Object body,String bearer,String csrf,Map<String,String> cookieJar) throws Exception {
        var b=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(20));
        if(!cookieJar.isEmpty()) b.header("Cookie",cookieJar.entrySet().stream().map(e->e.getKey()+"="+e.getValue()).collect(java.util.stream.Collectors.joining("; ")));
        if(bearer!=null) b.header("Authorization","Bearer "+bearer);if(csrf!=null) b.header("X-XSRF-TOKEN",csrf);if(body!=null) b.header("Content-Type","application/json");
        b.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)));
        try(var client=HttpClient.newHttpClient()) {var response=client.send(b.build(),HttpResponse.BodyHandlers.ofString());for(String header:response.headers().allValues("set-cookie")) {var c=HttpCookie.parse(header).getFirst();if(c.getMaxAge()==0) cookieJar.remove(c.getName());else cookieJar.put(c.getName(),c.getValue());}return response;}
    }
    private record Actor(UUID id,String email,String token) {@Override public String toString() {return "Actor[id="+id+"]";}}
    @TestConfiguration(proxyBeanMethods=false) static class Configuration {@Bean @Primary MutableClock clock() {return new MutableClock();}}
    static class MutableClock extends Clock {volatile Instant now=Instant.now();public ZoneId getZone() {return ZoneOffset.UTC;}public Clock withZone(ZoneId zone) {return Clock.fixed(now,zone);}public Instant instant() {return now;}}
}
