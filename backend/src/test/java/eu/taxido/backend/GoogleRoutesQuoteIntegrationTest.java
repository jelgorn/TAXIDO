package eu.taxido.backend;

import java.math.BigDecimal;
import java.net.HttpCookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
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
import eu.taxido.backend.pricing.application.PlaceLabel;
import eu.taxido.backend.pricing.application.QuoteService;
import eu.taxido.backend.pricing.domain.PriceQuote;
import eu.taxido.backend.pricing.domain.RouteRequest;
import eu.taxido.backend.pricing.domain.RoutingProvider.VerifiedRoute;
import eu.taxido.backend.pricing.repository.PricingRepository;
import eu.taxido.backend.identity.repository.IdentityRepository;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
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
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles("test")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(GoogleRoutesQuoteIntegrationTest.Configuration.class)
class GoogleRoutesQuoteIntegrationTest {
    private static final String PASSWORD="Routing-integration-password";
    private static final String APP_PASSWORD=UUID.randomUUID().toString(),MIGRATION_PASSWORD=UUID.randomUUID().toString();
    private static final String QUOTES="/api/v1/quotes",TARIFFS="/api/v1/admin/pricing/tariffs";
    private static final GoogleRoutesMock GOOGLE=new GoogleRoutesMock();
    @Container static final PostgreSQLContainer POSTGRES=new PostgisTestContainer()
            .withDatabaseName("taxido_google_routes_test").withUsername("test_bootstrap").withPassword(UUID.randomUUID().toString())
            .withEnv("TAXIDO_DB_APP_PASSWORD",APP_PASSWORD).withEnv("TAXIDO_DB_MIGRATION_PASSWORD",MIGRATION_PASSWORD)
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/00-bootstrap.sh").toAbsolutePath()),"/docker-entrypoint-initdb.d/00-bootstrap.sh")
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/bootstrap.sql").toAbsolutePath()),"/opt/taxido/bootstrap.sql");
    @DynamicPropertySource static void configure(DynamicPropertyRegistry registry) throws Exception {
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD).defaultSchema("taxido").createSchemas(false).load().migrate();
        registry.add("spring.datasource.url",POSTGRES::getJdbcUrl);registry.add("spring.datasource.password",()->APP_PASSWORD);
        registry.add("taxido.pricing.routing.provider",()->"GOOGLE");
        registry.add("taxido.pricing.google-routes.api-key",()->"isolated-test-server-key-no-access");
        registry.add("taxido.pricing.google-routes.endpoint",GOOGLE::endpoint);
        registry.add("taxido.pricing.google-routes.isolated-test",()->true);
        registry.add("taxido.pricing.google-routes.connect-timeout",()->"PT0.5S");
        registry.add("taxido.pricing.google-routes.response-timeout",()->"PT1S");
        registry.add("taxido.pricing.google-routes.requests-per-minute",()->600);
        registry.add("taxido.google.usage.routes.daily-limit",()->4);
        registry.add("taxido.google.usage.routes.monthly-limit",()->4);
        registry.add("taxido.google.usage.routes.daily-owned-reserve",()->1);
        registry.add("taxido.google.usage.routes.monthly-owned-reserve",()->1);
        registry.add("taxido.google.usage.owned-quote.max-requests",()->5);
    }
    @Autowired private JdbcTemplate runtime;
    @Autowired private PasswordEncoder passwords;
    @Autowired private TokenSecrets tokens;
    @Autowired private WebCookiePolicy cookies;
    @Autowired private ObjectMapper mapper;
    @Autowired private QuoteService quotes;
    @Autowired private PricingRepository pricing;
    @Autowired private TransactionTemplate transactions;
    @Autowired private eu.taxido.backend.pricing.domain.RoutingProvider routing;
    @Autowired private io.micrometer.core.instrument.MeterRegistry meters;
    @Autowired private eu.taxido.backend.pricing.application.GoogleUsageBudget budget;
    @Autowired private IdentityRepository identities;
    @Autowired private MutableClock clock;
    @LocalServerPort private int port;
    private JdbcTemplate migration;
    private Actor admin,customer,other;
    private String currentTariff;
    private final Map<String,String> jar=new LinkedHashMap<>();
    @BeforeEach void fixture() throws Exception {
        migration=new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD));
        migration.update("UPDATE taxido.google_billing_policy SET approved_scope='taxido-test' WHERE approved_scope IS NULL");
        migration.execute("TRUNCATE taxido.pricing_tariff_version CASCADE");migration.execute("TRUNCATE taxido.identity_account CASCADE");migration.execute("TRUNCATE taxido.identity_rate_limit");
        migration.execute("TRUNCATE taxido.google_usage_counter");
        GOOGLE.reset();jar.clear();clock.now=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);String hash=passwords.encode(PASSWORD);
        admin=seed("admin@example.test","ADMIN",hash);customer=seed("customer@example.test","CUSTOMER",hash);other=seed("other@example.test","CUSTOMER",hash);
        currentTariff=tariffSet(tariff(1));
        assertThat(post(TARIFFS+"/"+currentTariff+"/activate",null,admin).statusCode()).isEqualTo(200);
    }
    @AfterEach void clear() {SecurityContextHolder.clearContext();}
    @AfterAll static void closeMock() {GOOGLE.close();}

    @Test void confirmedPinsRouteByCoordinateAndRejectMixedAuthorityBeforeCallingGoogle() throws Exception {
        var pickup=new RouteRequest.Point(new BigDecimal("48.145"),new BigDecimal("17.119"));
        var dropoff=new RouteRequest.Point(new BigDecimal("48.19"),new BigDecimal("17.15"));
        var body=new HashMap<String,Object>(Map.of("serviceType","TAXI","vehicleCategory","ECONOMY","pickup",pickup,"dropoff",dropoff));
        body.put("labels",List.of(Map.of("source","MAP","placeId","old-object"),Map.of("source","GPS")));
        assertThat(post(QUOTES,body,customer).statusCode()).isEqualTo(422);
        assertThat(GOOGLE.calls.get()).isZero();

        body.put("labels",List.of(Map.of("source","PLACES"),Map.of("source","MAP")));
        var response=post(QUOTES,body,customer);
        assertThat(response.statusCode()).isEqualTo(201);
        var quote=tree(response);
        assertThat(quote.at("/route/request/pickup/latitude").asDecimal()).isEqualByComparingTo(pickup.latitude());
        assertThat(quote.at("/route/request/dropoff/latitude").asDecimal()).isEqualByComparingTo(dropoff.latitude());
        assertThat(quote.at("/route/operationalRequest").isMissingNode()).isTrue();
        assertThat(GOOGLE.requests).singleElement().satisfies(request->{
            assertThat(request.at("/origin/location/latLng/latitude").asDecimal()).isEqualByComparingTo(pickup.latitude());
            assertThat(request.at("/destination/location/latLng/latitude").asDecimal()).isEqualByComparingTo(dropoff.latitude());
            assertThat(request.at("/origin/placeId").isMissingNode()).isTrue();
            assertThat(request.at("/destination/placeId").isMissingNode()).isTrue();
        });
    }

    @Test void nationwidePlacesQuoteUsesStandardDistanceRateBeyondTwentyKm() throws Exception {
        var pickup=new RouteRequest.Point(new BigDecimal("49.0794"),new BigDecimal("19.3075"));
        var dropoff=new RouteRequest.Point(new BigDecimal("49.2232"),new BigDecimal("18.7394"));
        GOOGLE.placeLocations=Map.of("r-test",pickup,"z-test",dropoff);
        GOOGLE.legMeters=25000;
        var body=Map.of("serviceType","TAXI","vehicleCategory","ECONOMY","pickup",pickup,"dropoff",dropoff,
                "labels",List.of(Map.of("source","PLACES","placeId","r-test"),Map.of("source","PLACES","placeId","z-test")));
        var response=post(QUOTES,body,customer);
        assertThat(response.statusCode()).isEqualTo(201);
        var quote=tree(response);
        assertThat(quote.at("/breakdown/outsideRateApplied").asBoolean()).isFalse();
        assertThat(quote.at("/breakdown/grossTotal").asDecimal()).isEqualByComparingTo("30.75");
        assertThat(quote.path("placesPositions").toString()).isEqualTo("[0,1]");
        assertThat(quote.toString()).doesNotContain("r-test","z-test");
        assertThat(GOOGLE.requests.getFirst().at("/origin/placeId").asString()).isEqualTo("r-test");
        assertThat(GOOGLE.requests.getFirst().at("/destination/placeId").asString()).isEqualTo("z-test");
        var replay=tree(get(QUOTES+"/"+quote.path("quoteId").asString(),customer));
        assertThat(replay.path("breakdown")).isEqualTo(quote.path("breakdown"));
        assertThat(replay.at("/route/distanceMeters").isNull()).isTrue();
        assertThat(GOOGLE.calls.get()).isOne();
    }

    @Test void customerPostThroughGoogleRoutesAdapterAndPostgresCanReadSameImmutableQuote() throws Exception {
        var created=post(QUOTES,body(false),customer);assertThat(created.statusCode()).isEqualTo(201);var q=tree(created);
        assertThat(q.get("route").get("distanceMeters").asDecimal()).isEqualByComparingTo("1000");
        assertThat(q.get("route").get("durationSeconds").asDecimal()).isEqualByComparingTo("60");
        assertThat(q.get("breakdown").get("grossTotal").asDecimal()).isEqualByComparingTo("1.23");
        assertThat(q.get("route").get("provider").asString()).startsWith("fixture_google_");
        assertThat(q.get("route").get("encodedPolyline").asString()).isNotBlank();
        assertThat(GOOGLE.calls.get()).isEqualTo(1);
        assertThat(usage()).containsExactly(1L,1L);
        String id=q.get("quoteId").asString();assertThat(tree(get(QUOTES+"/"+id,customer))).isEqualTo(q);
        assertThat(GOOGLE.calls.get()).isEqualTo(1);
        assertThat(usage()).containsExactly(1L,1L);
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.pricing_quote",Integer.class)).isEqualTo(1);
        assertThat(runtime.queryForObject("SELECT owner_account_id FROM taxido.pricing_quote",UUID.class)).isEqualTo(customer.id());
    }
    @Test void transientGoogleQuoteCanBeReadAndLockedForBookingWithoutAStoredRoute() throws Exception {
        var created=post(QUOTES,body(false),customer);
        assertThat(created.statusCode()).isEqualTo(201);
        var fixtureId=UUID.fromString(tree(created).path("quoteId").asString());
        var fixture=pricing.ownQuote(fixtureId,customer.id()).orElseThrow();
        var route=fixture.route();
        var liveStyleRoute=new VerifiedRoute(route.request(),route.distanceMeters(),route.durationSeconds(),
                route.pickupRegionCode(),route.pickupMunicipalityCode(),route.dropoffMunicipalityCode(),
                "google_test",route.encodedPolyline());
        var quote=new PriceQuote(UUID.randomUUID(),customer.id(),liveStyleRoute,fixture.tariff(),fixture.currency(),
                fixture.breakdown(),fixture.createdAt(),fixture.expiresAt());
        var labels=List.of(new PlaceLabel(null,null,null,"MAP"),new PlaceLabel(null,null,null,"GPS"));
        transactions.executeWithoutResult(status->pricing.insertQuote(quote,labels,clock.instant()));
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.pricing_quote_route WHERE quote_id=?",
                Integer.class,quote.quoteId())).isZero();
        assertThat(runtime.queryForObject("SELECT confirmed_inputs::text FROM taxido.pricing_quote WHERE id=?",
                String.class,quote.quoteId())).doesNotContain("distanceMeters","durationSeconds","encodedPolyline");

        var response=get(QUOTES+"/"+quote.quoteId(),customer);
        assertThat(response.statusCode()).isEqualTo(200);
        var read=tree(response);
        assertThat(read.at("/route/provider").asString()).isEqualTo("google_test");
        assertThat(read.at("/route/distanceMeters").isNull()).isTrue();
        assertThat(read.at("/route/durationSeconds").isNull()).isTrue();
        assertThat(read.at("/breakdown/grossTotal").asDecimal()).isEqualByComparingTo(fixture.breakdown().grossTotal());
        assertThat(get(QUOTES+"/"+quote.quoteId(),other).statusCode()).isEqualTo(404);
        var booking=transactions.execute(status->quotes.lockForBookingCreation(quote.quoteId(),customer.id()));
        assertThat(booking.stops()).hasSize(2);
        assertThat(booking.grossTotal()).isEqualByComparingTo(quote.breakdown().grossTotal());
        assertThat(GOOGLE.calls.get()).isEqualTo(1);
    }

    @Test void committedReservationAcrossPacificResetCannotSendOrCreateAQuote() throws Exception {
        var periodView=migration.queryForObject("SELECT pg_get_viewdef('taxido.google_usage_period'::regclass)",String.class);
        migration.execute("CREATE TABLE taxido.test_google_clock (observed_at timestamptz NOT NULL)");
        migration.execute("INSERT INTO taxido.test_google_clock VALUES ('2099-07-01T06:59:58Z')");
        try {
            migration.execute("CREATE OR REPLACE VIEW taxido.google_usage_period AS "
                    +periodView.replace("clock_timestamp()", "(SELECT observed_at FROM taxido.test_google_clock)"));
            migration.execute("""
                    CREATE FUNCTION taxido.test_google_reset_on_commit() RETURNS trigger
                    LANGUAGE plpgsql SECURITY DEFINER SET search_path=pg_catalog,pg_temp AS $$
                    BEGIN
                        UPDATE taxido.test_google_clock SET observed_at='2099-07-01T07:00:00Z';
                        RETURN NULL;
                    END
                    $$
                    """);
            migration.execute("""
                    CREATE CONSTRAINT TRIGGER test_google_reset_on_commit AFTER UPDATE ON taxido.google_usage_counter
                    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW WHEN (NEW.period_kind='MONTH')
                    EXECUTE FUNCTION taxido.test_google_reset_on_commit()
                    """);
            var response=post(QUOTES,body(false),customer);
            assertThat(response.statusCode()).isEqualTo(503);
            assertThat(GOOGLE.calls.get()).isZero();
            assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.pricing_quote",Integer.class)).isZero();
            assertThat(usage()).containsExactly(1L,1L);
            assertThat(runtime.queryForObject("SELECT period_start FROM taxido.google_usage_counter WHERE period_kind='MONTH'",
                    java.time.LocalDate.class)).isEqualTo(java.time.LocalDate.of(2099,6,1));
        } finally {
            migration.execute("DROP TRIGGER IF EXISTS test_google_reset_on_commit ON taxido.google_usage_counter");
            migration.execute("DROP FUNCTION IF EXISTS taxido.test_google_reset_on_commit()");
            migration.execute("CREATE OR REPLACE VIEW taxido.google_usage_period AS "+periodView);
            migration.execute("DROP TABLE taxido.test_google_clock");
        }
    }

    @Test void orderedStopsFlowThroughHttpRoutingPricingAndStoredSnapshot() throws Exception {
        var response=post(QUOTES,body(true),customer);assertThat(response.statusCode()).isEqualTo(201);var q=tree(response);
        assertThat(GOOGLE.requests.getFirst().get("intermediates").size()).isEqualTo(2);
        assertThat(q.get("route").get("distanceMeters").asDecimal()).isEqualByComparingTo("3000");
        assertThat(q.get("breakdown").get("grossTotal").asDecimal()).isEqualByComparingTo("3.69");
        assertThat(q.get("route").get("request").get("stops").size()).isEqualTo(2);
        assertThat(tree(get(QUOTES+"/"+q.get("quoteId").asString(),customer))).isEqualTo(q);
    }
    @ParameterizedTest @ValueSource(strings={"JSON","ZERO","HTTP503","NO_ROUTE","EMPTY"})
    void routingFailuresCannotInsertQuote(String mode) throws Exception {
        double allowed=meter("taxido.google.quote.admission","decision","allowed");
        double reserved=meter("taxido.google.usage.reservation.units","unit","ROUTES_HTTP_ATTEMPT");
        double retries=meter("taxido.google.provider.attempts","unit","ROUTES_HTTP_ATTEMPT","attempt","retry");
        GOOGLE.mode=mode;var response=post(QUOTES,body(false),customer);
        assertThat(response.statusCode()).isEqualTo((mode.equals("NO_ROUTE") || mode.equals("EMPTY"))?422:503);
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.pricing_quote",Integer.class)).isZero();
        assertThat(GOOGLE.calls.get()).isEqualTo(mode.equals("HTTP503")?2:1);
        long attempts=GOOGLE.calls.get();
        assertThat(usage()).containsExactly(attempts,attempts);
        assertThat(meter("taxido.google.quote.admission","decision","allowed")-allowed).isEqualTo(1);
        assertThat(meter("taxido.google.usage.reservation.units","unit","ROUTES_HTTP_ATTEMPT")-reserved).isEqualTo(attempts);
        assertThat(meter("taxido.google.provider.attempts","unit","ROUTES_HTTP_ATTEMPT","attempt","retry")-retries).isEqualTo(attempts-1);
    }

    @Test void accountStorageFailureReturns503WithNoGoogleCallsAndRecordsReason() throws Exception {
        double previous=meter("taxido.google.usage.rejected","unit","ROUTES_HTTP_ATTEMPT","reason","account_unavailable");
        migration.execute("ALTER TABLE taxido.identity_rate_limit ADD CONSTRAINT finops_test_deny_quote CHECK(scope<>'GOOGLE_QUOTE_ACCOUNT')");
        try {
            var response=post(QUOTES,body(false),customer);
            assertThat(response.statusCode()).isEqualTo(503);
            assertThat(tree(response).get("code").asString()).isEqualTo("ROUTING_UNAVAILABLE");
            assertThat(GOOGLE.calls.get()).isZero();
            assertThat(usage()).isEmpty();
            assertThat(meter("taxido.google.usage.rejected","unit","ROUTES_HTTP_ATTEMPT","reason","account_unavailable")-previous).isEqualTo(1);
        } finally {
            migration.execute("ALTER TABLE taxido.identity_rate_limit DROP CONSTRAINT finops_test_deny_quote");
        }
    }

    @Test void capacityGaugesReadDatabaseAmountsAndConfiguredCaps() throws Exception {
        assertThat(post(QUOTES,body(false),customer).statusCode()).isEqualTo(201);
        budget.refreshCapacity();
        for(String period:List.of("DAY","MONTH")) {
            var query=meters.get("taxido.google.usage.limit").tags("unit","ROUTES_HTTP_ATTEMPT","period",period,"allocation","total");
            assertThat(query.gauge().value()).isEqualTo(4);
            assertThat(meters.get("taxido.google.usage.remaining").tags("unit","ROUTES_HTTP_ATTEMPT","period",period,"allocation","total").gauge().value()).isEqualTo(3);
            assertThat(meters.get("taxido.google.usage.reserved").tags("unit","ROUTES_HTTP_ATTEMPT","period",period,"allocation","total").gauge().value()).isEqualTo(1);
        }
    }

    private double meter(String name,String... tags) {
        var counter=meters.find(name).tags(tags).counter();
        return counter==null?0:counter.count();
    }

    @Test void onlyOwnedQuoteCanUseTheLastReservedUnitAndRetryNeedsItsOwnUnit() throws Exception {
        var request=new RouteRequest(new RouteRequest.Point(new BigDecimal("48.1"),new BigDecimal("17.1")),
                new RouteRequest.Point(new BigDecimal("48.4"),new BigDecimal("17.4")));
        routing.publicRoute(request);
        routing.route(request);
        routing.publicRoute(request);
        assertThatThrownBy(()->routing.publicRoute(request)).hasMessageContaining("limit");
        assertThatThrownBy(()->routing.route(request)).hasMessageContaining("limit");
        assertThat(GOOGLE.calls.get()).isEqualTo(3);
        assertThat(usage()).containsExactly(3L,3L);

        GOOGLE.mode="HTTP503";
        assertThat(post(QUOTES,body(false),customer).statusCode()).isEqualTo(429);
        assertThat(GOOGLE.calls.get()).isEqualTo(4);
        assertThat(usage()).containsExactly(4L,4L);
        assertThat(runtime.queryForList("SELECT nonowned_units FROM taxido.google_usage_counter ORDER BY period_kind",Long.class))
                .containsExactly(3L,3L);
    }

    @Test void databaseReservationFailurePreventsTheHttpCall() throws Exception {
        String function="taxido.reserve_google_usage(text,text,text,bigint,bigint,bigint,bigint,bigint)";
        migration.execute("REVOKE EXECUTE ON FUNCTION "+function+" FROM taxido_app");
        try {
            assertThat(post(QUOTES,body(false),customer).statusCode()).isEqualTo(503);
            assertThat(GOOGLE.calls.get()).isZero();
            assertThat(usage()).isEmpty();
        } finally {
            migration.execute("GRANT EXECUTE ON FUNCTION "+function+" TO taxido_app");
        }
    }

    @ParameterizedTest @ValueSource(strings={"DISCONNECT","TIMEOUT"})
    void everyWirePostHasItsOwnCommittedDailyAndMonthlyReservation(String failure) throws Exception {
        var observed=new java.util.concurrent.CopyOnWriteArrayList<List<Long>>();
        GOOGLE.beforeResponse=()->observed.add(usage());
        if(failure.equals("TIMEOUT")) GOOGLE.delayMillis=2000;
        else GOOGLE.mode=failure;

        assertThat(post(QUOTES,body(false),customer).statusCode()).isEqualTo(503);
        assertThat(GOOGLE.requestLines).containsExactly("POST HTTP/1.1","POST HTTP/1.1");
        assertThat(GOOGLE.upgrades.get()).isZero();
        assertThat(observed).containsExactly(List.of(1L,1L),List.of(2L,2L));
        assertThat(usage()).containsExactly(2L,2L);
    }

    private List<Long> usage() {
        return runtime.queryForList("SELECT reserved_units FROM taxido.google_usage_counter ORDER BY period_kind",Long.class);
    }
    @Test void missingTariffRefusesRealRoadRouteWithoutInventingFare() throws Exception {
        post(TARIFFS+"/"+currentTariff+"/retire",null,admin);
        var response=post(QUOTES,body(false),customer);assertThat(response.statusCode()).isEqualTo(409);
        assertThat(tree(response).get("code").asString()).isEqualTo("TARIFF_UNAVAILABLE");assertThat(GOOGLE.calls.get()).isEqualTo(1);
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
    @Test void requestCannotChooseProviderUrlAndInvalidStopsNeverReachGoogle() throws Exception {
        var input=new HashMap<String,Object>(body(false));input.put("routingUrl","http://169.254.169.254");
        assertThat(post(QUOTES,input,customer).statusCode()).isEqualTo(400);
        input=new HashMap<>(body(false));input.put("stops",java.util.Collections.nCopies(9,Map.of("latitude",48.2,"longitude",17.2)));
        assertThat(post(QUOTES,input,customer).statusCode()).isEqualTo(400);
        input=new HashMap<>(body(false));input.put("pickup",Map.of("latitude",91,"longitude",17));assertThat(post(QUOTES,input,customer).statusCode()).isEqualTo(400);
        assertThat(GOOGLE.calls.get()).isZero();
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
