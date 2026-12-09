package eu.taxido.backend;

import java.math.BigDecimal;
import java.net.HttpCookie;
import java.net.URI;
import java.net.Socket;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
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
import eu.taxido.backend.bookings.application.BookingView;
import eu.taxido.backend.bookings.domain.BookingStop;
import eu.taxido.backend.bookings.repository.BookingRepository;
import eu.taxido.backend.customers.application.BookingCustomerDetails;
import eu.taxido.backend.customers.application.CustomerService;
import eu.taxido.backend.identity.infrastructure.TokenSecrets;
import eu.taxido.backend.identity.infrastructure.WebCookiePolicy;
import eu.taxido.backend.pricing.domain.PriceQuote;
import eu.taxido.backend.pricing.repository.PricingRepository;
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
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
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
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;

@Testcontainers
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles("test")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import({BookingCreationIntegrationTest.Configuration.class,GoPayTestConfiguration.class})
class BookingCreationIntegrationTest {
    private static final String PASSWORD="Booking-integration-password",APP_PASSWORD=UUID.randomUUID().toString(),MIGRATION_PASSWORD=UUID.randomUUID().toString();
    private static final String API="/api/v1/bookings",TARIFFS="/api/v1/admin/pricing/tariffs";
    private static final OsrmMock OSRM=new OsrmMock();
    private static Path coverage;
    private static Flyway flyway;
    private static SingleConnectionDataSource migrationSource;
    @Container static final PostgreSQLContainer POSTGRES=new PostgisTestContainer()
            .withDatabaseName("taxido_bookings_test").withUsername("test_bootstrap").withPassword(UUID.randomUUID().toString())
            .withEnv("TAXIDO_DB_APP_PASSWORD",APP_PASSWORD).withEnv("TAXIDO_DB_MIGRATION_PASSWORD",MIGRATION_PASSWORD)
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/00-bootstrap.sh").toAbsolutePath()),"/docker-entrypoint-initdb.d/00-bootstrap.sh")
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/bootstrap.sql").toAbsolutePath()),"/opt/taxido/bootstrap.sql");
    @DynamicPropertySource static void configure(DynamicPropertyRegistry registry) throws Exception {
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD).defaultSchema("taxido").createSchemas(false).target("9").load().migrate();
        flyway=Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD).defaultSchema("taxido").createSchemas(false).load();
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(52);
        // Fixture setup runs on the test thread. Reuse its connection across JDBC statements.
        migrationSource=new SingleConnectionDataSource(POSTGRES.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD,true);
        coverage=Files.createTempDirectory(Path.of("target").toAbsolutePath(),"booking-test-").resolve("coverage.json");
        Files.writeString(coverage,"""
                {"approvalReference":"ISOLATED_BOOKING_TEST","cells":[{"regionCode":"TEST","municipalityCode":"TEST_CITY",
                "minLatitude":48,"maxLatitude":49,"minLongitude":17,"maxLongitude":18}]}
                """);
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
    @Autowired private PricingRepository prices;
    @Autowired private eu.taxido.backend.payments.infrastructure.GoPayPaymentGateway provider;
    private eu.taxido.backend.payments.infrastructure.GoPayPaymentGateway.State providerState;
    private Runnable beforeStatus=()->{};
    private boolean createTimeout;
    private static final java.util.concurrent.atomic.AtomicLong PROVIDER_IDS=new java.util.concurrent.atomic.AtomicLong(5000000000L);
    @MockitoSpyBean private eu.taxido.backend.payments.repository.PaymentRepository paymentRepository;
    @MockitoSpyBean private eu.taxido.backend.payments.repository.PaymentIntentRepository intents;
    @MockitoSpyBean private BookingRepository repository;
    @MockitoSpyBean private CustomerService customers;
    @LocalServerPort private int port;
    private JdbcTemplate migration;
    private Actor admin,customer,other,driver;
    private String tariffId,quote;
    private final Map<String,String> jar=new LinkedHashMap<>();
    @BeforeEach void fixture(org.junit.jupiter.api.TestInfo test) throws Exception {
        migration=new JdbcTemplate(migrationSource);
        migration.execute("TRUNCATE taxido.pricing_tariff_version CASCADE");migration.execute("TRUNCATE taxido.identity_account CASCADE");migration.execute("TRUNCATE taxido.identity_rate_limit");
        migration.execute("UPDATE taxido.payment_intent_retention_policy SET enabled=false,approval_reference=NULL,batch_size=50");
        OSRM.reset();jar.clear();providerState=eu.taxido.backend.payments.infrastructure.GoPayPaymentGateway.State.AUTHORIZED;createTimeout=false;beforeStatus=()->{};
        org.mockito.Mockito.clearInvocations(provider);
        doAnswer(call->{assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();assertThat(count("payment_intent")).isGreaterThan(0);
            if(createTimeout)throw new eu.taxido.backend.payments.application.PaymentException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,"GOPAY_OUTCOME_UNKNOWN","Controlled lost response");
            return new eu.taxido.backend.payments.infrastructure.GoPayPaymentGateway.Payment(Long.toString(PROVIDER_IDS.incrementAndGet()),call.getArgument(0),call.getArgument(1),"EUR",eu.taxido.backend.payments.infrastructure.GoPayPaymentGateway.State.CREATED,java.net.URI.create("https://gw.sandbox.gopay.com/gw/v3/checkout?token=isolated-fixture"));}).when(provider).create(any(),org.mockito.ArgumentMatchers.anyLong(),org.mockito.ArgumentMatchers.anyString());
        doAnswer(call->{assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();beforeStatus.run();return new eu.taxido.backend.payments.infrastructure.GoPayPaymentGateway.Payment(call.getArgument(0),call.getArgument(1),call.getArgument(2),"EUR",providerState,null);}).when(provider).status(org.mockito.ArgumentMatchers.anyString(),any(),org.mockito.ArgumentMatchers.anyLong());
        doAnswer(call->{providerState=eu.taxido.backend.payments.infrastructure.GoPayPaymentGateway.State.CANCELED;return new eu.taxido.backend.payments.infrastructure.GoPayPaymentGateway.Receipt(call.getArgument(0),eu.taxido.backend.payments.infrastructure.GoPayPaymentGateway.Result.ACCEPTED);}).when(provider).voidAuthorization(org.mockito.ArgumentMatchers.anyString());clock.now=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);String hash=passwords.encode(PASSWORD);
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
    @AfterAll static void stop() throws Exception {
        if(migrationSource!=null)migrationSource.destroy();
        OSRM.close();
        if(coverage!=null) {Files.deleteIfExists(coverage);Files.deleteIfExists(coverage.getParent());}
    }

    @Test void quoteFromLocalOsrmCreatesSearchingCardBookingWithAllSnapshotsAndAudit() throws Exception {
        var response=create(quote,key(),customer);assertThat(response.statusCode()).isEqualTo(201);var b=tree(response);String id=b.get("bookingId").asString();
        assertThat(b.get("quoteId").asString()).isEqualTo(quote);assertThat(b.get("status").asString()).isEqualTo("SEARCHING");
        assertThat(b.get("paymentMethod").asString()).isEqualTo("CARD");assertThat(b.get("contact").get("name").asString()).isEqualTo("Test Customer");
        assertThat(b.get("contact").get("phoneNumber").asString()).isEqualTo("+421900123456");
        assertThat(b.get("price").get("grossTotal").asDecimal()).isEqualByComparingTo("1.23");assertThat(b.get("price").get("currency").asString()).isEqualTo("EUR");
        assertThat(response.headers().firstValue("location")).contains(API+"/"+id);assertThat(response.headers().firstValue("cache-control")).contains("no-store");
        var expected=(tools.jackson.databind.node.ObjectNode)b.deepCopy();expected.set("payment",tree(request("GET",API+"/"+id+"/payment",null,customer.token(),null,null,new LinkedHashMap<>())));assertThat(tree(get(id,customer))).isEqualTo(expected);assertCounts(1,2,1,1);assertThat(OSRM.calls.get()).isEqualTo(1);
        assertThat(runtime.queryForObject("SELECT actor_account_id FROM taxido.booking_transition_audit",UUID.class)).isEqualTo(customer.id());
        assertThat(runtime.queryForObject("SELECT previous_state FROM taxido.booking_transition_audit",String.class)).isNull();
        assertThat(runtime.queryForObject("SELECT b.quote_snapshot=q.snapshot FROM taxido.booking b JOIN taxido.pricing_quote q ON q.id=b.quote_id",Boolean.class)).isTrue();
        assertThat(runtime.queryForObject("""
                SELECT q.snapshot_schema_version=1 AND b.quote_snapshot_schema_version=1
                    AND r.response_snapshot_schema_version=1
                    AND (q.id,q.tariff_version_id,q.currency,q.gross_total)=(p.quote_id,p.tariff_version_id,p.currency,p.amount)
                    AND (p.intent_id,p.amount,p.currency)=(i.id,i.amount,i.currency)
                FROM taxido.pricing_quote q JOIN taxido.booking b ON b.quote_id=q.id
                JOIN taxido.booking_creation_idempotency r ON r.booking_id=b.id
                JOIN taxido.payment_record p ON p.booking_id=b.id JOIN taxido.payment_intent i ON i.id=b.payment_intent_id
                """,Boolean.class)).isTrue();

        // The unchanged V50 JSON readers must still understand the JSON persisted by V51.
        String quoteJson=runtime.queryForObject("SELECT snapshot::text FROM taxido.pricing_quote",String.class);
        String receiptJson=runtime.queryForObject("SELECT response_snapshot::text FROM taxido.booking_creation_idempotency",String.class);
        assertThat(mapper.readValue(quoteJson,PriceQuote.class).breakdown().grossTotal()).isEqualByComparingTo("1.23");
        assertThat(mapper.readValue(receiptJson,BookingView.class).price().grossTotal()).isEqualByComparingTo("1.23");
        assertThat(mapper.readTree(receiptJson)).isEqualTo(b);
    }

    @Test void oldQuoteShapeWorksAndItsSnapshotIsCopiedWithoutRewriting() throws Exception {
        UUID id=UUID.fromString(quote);
        migration.update("""
                UPDATE taxido.pricing_quote SET snapshot_schema_version=0,
                    snapshot=(snapshot-'availability') #- '{route,encodedPolyline}' #- '{route,request,stops}' WHERE id=?
                """,id);
        var legacyQuote=getPath("/api/v1/quotes/"+quote,customer);
        assertThat(legacyQuote.statusCode()).isEqualTo(200);
        assertThat(tree(legacyQuote).get("route").get("request").get("stops").size()).isZero();
        assertThat(tree(legacyQuote).get("breakdown").get("grossTotal").asDecimal()).isEqualByComparingTo("1.23");
        assertThat(create(quote,key(),customer).statusCode()).isEqualTo(201);
        assertThat(runtime.queryForObject("""
                SELECT b.quote_snapshot=q.snapshot AND q.snapshot_schema_version=0 AND b.quote_snapshot_schema_version=0
                FROM taxido.booking b JOIN taxido.pricing_quote q ON q.id=b.quote_id
                """,Boolean.class)).isTrue();
    }

    @Test void corruptQuoteIsRejectedWithoutExposingThePayloadOrCreatingAnIntent() throws Exception {
        migration.update("UPDATE taxido.pricing_quote SET snapshot=(snapshot-'route') || '{\"unexpected\":\"internal-fixture-marker\"}'::jsonb");
        var read=getPath("/api/v1/quotes/"+quote,customer);
        assertThat(read.statusCode()).isEqualTo(503);
        assertThat(tree(read).get("code").asString()).isEqualTo("PRICING_UNAVAILABLE");
        assertThat(read.body()).doesNotContain("internal-fixture-marker");
        var createIntent=intent(key(),key(),customer);
        assertThat(createIntent.statusCode()).isEqualTo(503);
        assertThat(count("payment_intent")).isZero();
        assertCounts(0,0,0,0);
    }

    @Test void corruptCreationReceiptCannotReturnDataOrCreateADuplicateBooking() throws Exception {
        String requestKey=key();
        var created=create(quote,requestKey,customer);
        assertThat(created.statusCode()).isEqualTo(201);
        migration.update("UPDATE taxido.booking_creation_idempotency SET response_snapshot=response_snapshot-'price'");
        UUID intentId=UUID.nameUUIDFromBytes((customer.id()+":"+requestKey).getBytes(StandardCharsets.UTF_8));
        var replay=post(API,Map.of("quoteId",quote,"paymentMethod","CARD"),customer,intentId.toString());
        assertThat(replay.statusCode()).isEqualTo(503);
        assertThat(tree(replay).get("code").asString()).isEqualTo("BOOKINGS_UNAVAILABLE");
        assertThat(replay.body()).doesNotContain("Test Customer");
        assertCounts(1,2,1,1);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    void storedQuoteRejectsNonIntegerOrOutOfRangeTariffVersion(int version) throws Exception {
        UUID quoteId=UUID.fromString(quote);
        assertThat(runtime.queryForObject("SELECT current_user",String.class)).isEqualTo("taxido_app");
        for (String value : List.of("1.5", "2.0", "9223372036854775808", "-9223372036854775809")) {
            assertThat(migration.update("""
                    UPDATE taxido.pricing_quote SET snapshot_schema_version=?,
                        snapshot=jsonb_set(snapshot,'{tariff,versionNumber}',CAST(? AS jsonb)) WHERE id=?
                    """,version,value,quoteId)).isEqualTo(1);
            assertThatThrownBy(() -> prices.ownQuote(quoteId,customer.id()))
                    .isInstanceOf(DataRetrievalFailureException.class)
                    .hasMessage("Invalid stored quote snapshot.").hasNoCause();
            var read=getPath("/api/v1/quotes/"+quote,customer);
            assertThat(read.statusCode()).isEqualTo(503);
            assertThat(tree(read).get("code").asString()).isEqualTo("PRICING_UNAVAILABLE");
            assertThat(read.body()).doesNotContain(value);
        }
        assertThat(count("payment_intent")).isZero();
        assertCounts(0,0,0,0);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 1})
    void storedCreationReceiptRejectsNonIntegerOrOutOfRangeStopPosition(int version) throws Exception {
        String requestKey=key();
        var created=create(quote,requestKey,customer);
        assertThat(created.statusCode()).isEqualTo(201);
        UUID bookingId=UUID.fromString(tree(created).get("bookingId").asString());
        UUID intentId=UUID.nameUUIDFromBytes((customer.id()+":"+requestKey).getBytes(StandardCharsets.UTF_8));
        byte[] receiptKey=tokens.hash(intentId.toString());
        assertThat(runtime.queryForObject("SELECT current_user",String.class)).isEqualTo("taxido_app");
        for (String value : List.of("0.5", "0.00", "2147483648", "-2147483649")) {
            assertThat(migration.update("""
                    UPDATE taxido.booking_creation_idempotency SET response_snapshot_schema_version=?,
                        response_snapshot=jsonb_set(response_snapshot,'{stops,0,position}',CAST(? AS jsonb)) WHERE booking_id=?
                    """,version,value,bookingId)).isEqualTo(1);
            assertThatThrownBy(() -> repository.completed(customer.id(),receiptKey))
                    .isInstanceOf(DataRetrievalFailureException.class)
                    .hasMessage("Invalid stored booking creation receipt.").hasNoCause();
            var replay=post(API,Map.of("quoteId",quote,"paymentMethod","CARD"),customer,intentId.toString());
            assertThat(replay.statusCode()).isEqualTo(503);
            assertThat(tree(replay).get("code").asString()).isEqualTo("BOOKINGS_UNAVAILABLE");
            assertThat(replay.body()).doesNotContain("Test Customer",value);
        }
        assertThat(count("payment_intent")).isEqualTo(1);
        assertCounts(1,2,1,1);
    }
    @Test void missingProfileAndUnknownQuoteAreRefusedWithoutConsumption() throws Exception {
        migration.update("DELETE FROM taxido.customer_profile WHERE account_id=?",customer.id());
        var result=create(quote,key(),customer);assertThat(result.statusCode()).isEqualTo(404);assertThat(tree(result).get("code").asString()).isEqualTo("CUSTOMER_NOT_FOUND");assertCounts(0,0,0,0);
        assertThat(create(UUID.randomUUID().toString(),key(),other).statusCode()).isEqualTo(404);
    }
    @ParameterizedTest @ValueSource(strings={"name","phone","owner"})
    void malformedProfileBoundaryCannotCreateBooking(String invalid) throws Exception {
        UUID profile=runtime.queryForObject("SELECT id FROM taxido.customer_profile WHERE account_id=?",UUID.class,customer.id());
        var details=new BookingCustomerDetails(profile,invalid.equals("owner")?other.id():customer.id(),invalid.equals("name")?"":"Test","Customer",invalid.equals("phone")?"invalid":"+421900123456","en");
        doReturn(details).when(customers).requireActiveCustomer(customer.id());var response=create(quote,key(),customer);
        assertThat(response.statusCode()).isEqualTo(400);assertThat(tree(response).get("code").asString()).isEqualTo("INVALID_CUSTOMER_PROFILE");assertCounts(0,0,0,0);
    }
    @Test void anonymousAdminAndDriverWithoutCustomerRoleCannotCreateOrReadBooking() throws Exception {
        String id=tree(create(quote,key(),customer)).get("bookingId").asString();
        assertThat(get(id,null).statusCode()).isEqualTo(401);
        for(Actor actor:List.of(admin,driver)) {assertThat(create(quote,key(),actor).statusCode()).isEqualTo(403);assertThat(get(id,actor).statusCode()).isEqualTo(403);}
        assertCounts(1,2,1,1);
    }
    @Test void foreignQuoteIs404AndCannotBeConsumedByAnotherCustomer() throws Exception {
        var response=create(quote,key(),other);assertThat(response.statusCode()).isEqualTo(404);assertThat(tree(response).get("code").asString()).isEqualTo("QUOTE_NOT_FOUND");
        assertCounts(0,0,0,0);assertThat(create(quote,key(),customer).statusCode()).isEqualTo(201);
    }
    @Test void expiryAtExactBoundaryRejectsNewBooking() throws Exception {
        var q=tree(getPath("/api/v1/quotes/"+quote,customer));clock.now=Instant.parse(q.get("expiresAt").asString());
        var response=create(quote,key(),customer);assertThat(response.statusCode()).isEqualTo(409);assertThat(tree(response).get("code").asString()).isEqualTo("QUOTE_EXPIRED");assertCounts(0,0,0,0);
    }
    @ParameterizedTest @ValueSource(strings={"CASH","CARD","ONLINE","cash",""})
    void unsupportedPaymentNeverSimulatesSuccessfulPayment(String method) throws Exception {
        assertThat(post(API,Map.of("quoteId",quote,"paymentMethod",method),customer,key()).statusCode()).isEqualTo(java.util.Set.of("CASH","CARD").contains(method)?409:400);assertCounts(0,0,0,0);
    }
    @ParameterizedTest @ValueSource(strings={"customerId","driverId","vehicleId","price","currency","tariffVersionId","status","pickup","stops","paid"})
    void clientCannotOverrideQuoteOrBookingAuthority(String field) throws Exception {
        var input=new HashMap<String,Object>(body(quote));input.put(field,"untrusted");assertThat(post(API,input,customer,key()).statusCode()).isEqualTo(400);assertCounts(0,0,0,0);
    }
    @Test void immutableContactAndPriceDoNotChangeAfterProfileEditOrTariffRetirement() throws Exception {
        var created=tree(create(quote,key(),customer));String id=created.get("bookingId").asString();
        assertThat(request("PATCH","/api/v1/customers/me",Map.of("firstName","Updated","lastName","Name","phoneNumber","+421900654321"),customer.token(),null,null,new LinkedHashMap<>()).statusCode()).isEqualTo(200);
        assertThat(post(TARIFFS+"/"+tariffId+"/retire",null,admin,null).statusCode()).isEqualTo(200);
        var expected=(tools.jackson.databind.node.ObjectNode)created.deepCopy();
        expected.set("payment",tree(request("GET",API+"/"+id+"/payment",null,customer.token(),null,null,new LinkedHashMap<>())));
        assertThat(tree(get(id,customer))).isEqualTo(expected);assertThat(runtime.queryForObject("SELECT contact_name FROM taxido.booking",String.class)).isEqualTo("Test Customer");
    }
    @Test void allStopCoordinatesAndOrderAreCopiedFromAuthoritativeQuote() throws Exception {
        var q=createQuote(customer,true);var b=tree(create(q,key(),customer));var stops=b.get("stops");assertThat(stops.size()).isEqualTo(4);
        for(int i=0;i<4;i++) {assertThat(stops.get(i).get("position").asInt()).isEqualTo(i);assertThat(stops.get(i).get("latitude").asDecimal()).isEqualByComparingTo("48."+(i+1));}
        assertThat(stops.get(0).get("kind").asString()).isEqualTo("PICKUP");assertThat(stops.get(1).get("kind").asString()).isEqualTo("VIA");assertThat(stops.get(3).get("kind").asString()).isEqualTo("DROPOFF");
        assertThat(tree(get(b.get("bookingId").asString(),customer)).get("stops")).isEqualTo(stops);assertCounts(1,4,1,1);
    }
    @Test void sameKeyAndSemanticRequestReturnExactOriginalResultOnlyOnce() throws Exception {
        String key=key();var first=create(quote,key,customer);var second=create(quote,key,customer);
        assertThat(first.statusCode()).isEqualTo(201);assertThat(second.statusCode()).isEqualTo(201);assertThat(second.body()).isEqualTo(first.body());assertCounts(1,2,1,1);
        assertThat(runtime.queryForObject("SELECT octet_length(key_hash) FROM taxido.booking_creation_idempotency",Integer.class)).isEqualTo(32);
    }
    @Test void unversionedCreationReceiptReplaysWithOriginalLegacyStopFields() throws Exception {
        String requestKey=key();
        var created=create(quote,requestKey,customer);
        assertThat(created.statusCode()).isEqualTo(201);
        migration.update("""
                UPDATE taxido.booking_creation_idempotency SET response_snapshot_schema_version=0,
                    response_snapshot=jsonb_set(response_snapshot,'{stops}',
                        (SELECT jsonb_agg(stop-'name'-'formattedAddress'-'placeId'-'source'-'verification' ORDER BY ord)
                         FROM jsonb_array_elements(response_snapshot->'stops') WITH ORDINALITY AS legacy(stop,ord)))
                """);
        String json=runtime.queryForObject("SELECT response_snapshot::text FROM taxido.booking_creation_idempotency",String.class);
        var replay=create(quote,requestKey,customer);
        assertThat(replay.statusCode()).isEqualTo(201);
        assertThat(replay.body()).isEqualTo(mapper.writeValueAsString(mapper.readValue(json,BookingView.class)));
        assertCounts(1,2,1,1);
    }
    @Test void retryAfterQuoteExpiryAndContactChangeStillReturnsOriginalResponse() throws Exception {
        String key=key();var original=create(quote,key,customer);request("PATCH","/api/v1/customers/me",Map.of("firstName","Different"),customer.token(),null,null,new LinkedHashMap<>());
        clock.now=clock.now.plusSeconds(360);var retried=create(quote,key,customer);assertThat(retried.statusCode()).isEqualTo(201);assertThat(retried.body()).isEqualTo(original.body());assertCounts(1,2,1,1);
    }
    @Test void sameKeyWithDifferentQuoteConflictsWithoutConsumingSecondQuote() throws Exception {
        String key=key(),secondQuote=createQuote(customer,false);assertThat(create(quote,key,customer).statusCode()).isEqualTo(201);
        var conflict=create(secondQuote,key,customer);assertThat(conflict.statusCode()).isEqualTo(409);assertThat(tree(conflict).get("code").asString()).isEqualTo("IDEMPOTENCY_CONFLICT");
        assertThat(create(secondQuote,key(),customer).statusCode()).isEqualTo(201);assertCounts(2,4,2,2);
    }
    @Test void anotherKeyCannotConsumeTheSameQuoteAgain() throws Exception {
        assertThat(create(quote,key(),customer).statusCode()).isEqualTo(201);var response=create(quote,key(),customer);assertThat(response.statusCode()).isEqualTo(409);
        assertThat(tree(response).get("code").asString()).isEqualTo("QUOTE_ALREADY_USED");assertCounts(1,2,1,1);
    }
    @Test void idempotencyKeysAreScopedToAccountAndOperation() throws Exception {
        String shared=key(),otherQuote=createQuote(other,false);
        assertThat(create(quote,shared,customer).statusCode()).isEqualTo(201);assertThat(create(otherQuote,shared,other).statusCode()).isEqualTo(201);assertCounts(2,4,2,2);
    }
    @ParameterizedTest @ValueSource(strings={"", "short", "key with spaces rejected", "one,two"})
    void invalidOrMissingIdempotencyHeaderIsControlled400(String value) throws Exception {
        assertThat(create(quote,value,customer).statusCode()).isEqualTo(400);assertThat(create(quote,null,customer).statusCode()).isEqualTo(400);
        assertThat(create(quote,"x".repeat(129),customer).statusCode()).isEqualTo(400);assertCounts(0,0,0,0);
    }
    @Test void duplicateHeaderValuesAreRejected() throws Exception {
        var r=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+API)).header("Authorization","Bearer "+customer.token()).header("Content-Type","application/json")
                .header("Idempotency-Key",key()).header("Idempotency-Key",key()).POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body(quote)))).build();
        try(var client=HttpClient.newHttpClient()) {assertThat(client.send(r,HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(400);}assertCounts(0,0,0,0);
    }
    @Test void parallelSameKeyRetriesReplayOneBooking() throws Exception {
        String key=key();var responses=race(()->create(quote,key,customer),()->create(quote,key,customer));
        assertThat(responses).allSatisfy(r->assertThat(r.statusCode()).isEqualTo(201));assertThat(responses.get(0).body()).isEqualTo(responses.get(1).body());assertCounts(1,2,1,1);
    }
    @Test void parallelDifferentKeysOnOneQuoteHaveOneWinner() throws Exception {
        var responses=race(()->create(quote,key(),customer),()->create(quote,key(),customer));assertThat(responses.stream().map(HttpResponse::statusCode).toList()).containsExactlyInAnyOrder(201,409);assertCounts(1,2,1,1);
    }
    @Test void parallelDifferentQuotesOnOneKeyHaveOneWinnerAndNoLostIdempotency() throws Exception {
        String key=key(),secondQuote=createQuote(customer,false);var responses=race(()->create(quote,key,customer),()->create(secondQuote,key,customer));
        assertThat(responses.stream().map(HttpResponse::statusCode).toList()).containsExactlyInAnyOrder(201,409);assertCounts(1,2,1,1);
    }
    @ParameterizedTest @ValueSource(strings={"booking","stop","audit","idempotency"})
    void everyCreationStageRollsBackAndAllowsSafeRetryAfterFailure(String stage) throws Exception {
        var failed=new AtomicBoolean();
        if(stage.equals("booking")) doAnswer(i->{if(failed.compareAndSet(false,true)) throw failure();return i.callRealMethod();}).when(repository).insert(any(),any());
        if(stage.equals("stop")) doAnswer(i->{i.callRealMethod();if(((BookingStop)i.getArgument(1)).position()==1 && failed.compareAndSet(false,true)) throw failure();return null;}).when(repository).insertStop(any(),any(),any());
        if(stage.equals("audit")) doAnswer(i->{if(failed.compareAndSet(false,true)) throw failure();return i.callRealMethod();}).when(repository).audit(any(),any(),any());
        if(stage.equals("idempotency")) doAnswer(i->{if(failed.compareAndSet(false,true)) throw failure();return i.callRealMethod();}).when(repository).complete(any(),any(),any(),any(),anyBoolean());
        String key=key();assertThatThrownBy(()->create(quote,key,customer)).isInstanceOf(DataAccessResourceFailureException.class);assertCounts(0,0,0,0);assertThat(runtime.queryForObject("SELECT status FROM taxido.payment_intent",String.class)).isEqualTo("AUTHORIZED");
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.pricing_quote WHERE id=?",Integer.class,UUID.fromString(quote))).isEqualTo(1);
        assertThat(create(quote,key,customer).statusCode()).isEqualTo(201);assertCounts(1,2,1,1);
    }
    @Test void clientLosingHttpResponseCanRetryAfterCommitWithoutDuplication() throws Exception {
        String key=key();UUID intentId=UUID.nameUUIDFromBytes((customer.id()+":"+key).getBytes(StandardCharsets.UTF_8));byte[] bytes=mapper.writeValueAsString(Map.of("intentId",intentId,"quoteId",quote)).getBytes(StandardCharsets.UTF_8);
        try(var socket=new Socket("127.0.0.1",port)) {
            String headers="POST /api/v1/payment-intents HTTP/1.1\r\nHost: 127.0.0.1:"+port+"\r\nAuthorization: Bearer "+customer.token()+"\r\nIdempotency-Key: "+key+"\r\nContent-Type: application/json\r\nContent-Length: "+bytes.length+"\r\nConnection: close\r\n\r\n";
            socket.getOutputStream().write(headers.getBytes(StandardCharsets.US_ASCII));socket.getOutputStream().write(bytes);socket.getOutputStream().flush();
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);while(count("payment_intent")==0 && System.nanoTime()<deadline) Thread.sleep(20);
            assertThat(count("payment_intent")).isEqualTo(1);
            // Close without reading any HTTP response: the caller never learns the creation result.
        }
        var retried=create(quote,key,customer);assertThat(retried.statusCode()).isEqualTo(201);assertCounts(1,2,1,1);
        assertThat(tree(retried).get("bookingId").asString()).isEqualTo(runtime.queryForObject("SELECT id::text FROM taxido.booking",String.class));
    }
    @Test void foreignBookingAndMissingBookingAreIndistinguishable404() throws Exception {
        String id=tree(create(quote,key(),customer)).get("bookingId").asString();var foreign=get(id,other);var missing=get(UUID.randomUUID().toString(),other);
        assertThat(foreign.statusCode()).isEqualTo(404);assertThat(foreign.body()).isEqualTo(missing.body()).doesNotContain("Test Customer","+421900123456");
    }
    @Test void removedRoleDisabledAccountAndRevokedSessionStopAccess() throws Exception {
        String id=tree(create(quote,key(),customer)).get("bookingId").asString();migration.update("DELETE FROM taxido.identity_account_role WHERE account_id=?",customer.id());
        assertThat(get(id,customer).statusCode()).isEqualTo(403);migration.update("INSERT INTO taxido.identity_account_role VALUES (?,'CUSTOMER')",customer.id());
        migration.update("UPDATE taxido.identity_session SET revoked_at=now() WHERE account_id=?",customer.id());assertThat(get(id,customer).statusCode()).isEqualTo(401);
    }
    @Test void cookieBookingRequiresCsrfAndExistingRoleProtection() throws Exception {
        csrf();assertThat(request("POST","/api/v1/web/auth/login",Map.of("email",customer.email(),"password",PASSWORD),null,null,jar.get(cookies.csrfCookieName()),jar).statusCode()).isEqualTo(204);
        assertThat(request("POST",API,body(quote),null,key(),null,jar).statusCode()).isEqualTo(403);csrf();String key=key();
        assertThat(request("POST",API,body(quote),null,key,"invalid",jar).statusCode()).isEqualTo(403);
        UUID intentId=UUID.randomUUID();var created=request("POST","/api/v1/payment-intents",Map.of("intentId",intentId,"quoteId",quote),null,key,jar.get(cookies.csrfCookieName()),jar);assertThat(created.statusCode()).isEqualTo(200);goPayWorker.runBatch();goPayWorker.runBatch();String id=tree(request("GET","/api/v1/payment-intents/"+intentId,null,null,null,null,jar)).get("bookingId").asString();
        assertThat(request("GET",API+"/"+id,null,null,null,null,jar).statusCode()).isEqualTo(200);
        assertThat(request("GET",API+"/"+id,null,customer.token(),null,null,jar).statusCode()).isEqualTo(400);assertCounts(1,2,1,1);
    }
    @Test void dispatchBoundaryIsReadOnlySearchingReadinessWithoutContactData() throws Exception {
        String id=tree(create(quote,key(),customer)).get("bookingId").asString();var context=bookings.dispatchContext(UUID.fromString(id)).orElseThrow();
        assertThat(context.ready()).isTrue();assertThat(context.status()).isEqualTo("SEARCHING");assertThat(context.vehicleCategory()).isEqualTo("ECONOMY");assertThat(context.stops()).hasSize(2);
        assertThat(bookings.dispatchContext(UUID.randomUUID())).isEmpty();migration.update("UPDATE taxido.identity_account SET state='DISABLED' WHERE id=?",customer.id());
        assertThat(bookings.dispatchContext(UUID.fromString(id)).orElseThrow().ready()).isFalse();
        assertThat(getPath(API+"/"+id+"/dispatch",other).statusCode()).isEqualTo(403);
    }
    @Test void v10UpgradeRepeatAndRuntimeCanOnlyAppendBookingHistory() throws Exception {
        create(quote,key(),customer);assertThat(flyway.migrate().migrationsExecuted).isZero();assertThat(flyway.validateWithResult().validationSuccessful).isTrue();assertThat(flyway.info().current().getVersion().toString()).isEqualTo("61");
        for(String table:List.of("booking","booking_stop","booking_transition_audit","booking_creation_idempotency")) {
            for(String sql:List.of("DELETE FROM taxido."+table,"TRUNCATE taxido."+table,"DROP TABLE taxido."+table,"ALTER TABLE taxido."+table+" ADD bad integer")) assertThatThrownBy(()->runtime.execute(sql)).isInstanceOf(DataAccessException.class);
        }
        for(String sql:List.of("UPDATE taxido.booking SET contact_name='Changed'","UPDATE taxido.booking_stop SET position=position","UPDATE taxido.booking_transition_audit SET operation=operation","UPDATE taxido.booking_creation_idempotency SET response_snapshot='{}'::jsonb","UPDATE taxido.pricing_quote SET snapshot='{}'::jsonb","CREATE TABLE taxido.bad_booking(id integer)","UPDATE taxido.booking SET quote_snapshot_schema_version=0","UPDATE taxido.pricing_quote SET snapshot_schema_version=0","UPDATE taxido.booking_creation_idempotency SET response_snapshot_schema_version=0")) assertThatThrownBy(()->runtime.execute(sql)).isInstanceOf(DataAccessException.class);
    }
    @Test void databaseProtectsQuoteUniquenessSnapshotsCustomerBindingAndStopOrder() throws Exception {
        String id=tree(create(quote,key(),customer)).get("bookingId").asString();UUID bookingId=UUID.fromString(id);
        assertThatThrownBy(()->runtime.update("INSERT INTO taxido.booking SELECT ?,customer_id,owner_account_id,quote_id,status,payment_method,created_at,contact_name,contact_phone,tariff_version_id,vehicle_category,currency,net_total,vat_total,gross_total,quote_snapshot FROM taxido.booking WHERE id=?",UUID.randomUUID(),bookingId)).isInstanceOf(DataAccessException.class);
        for(String sql:List.of("UPDATE taxido.booking SET payment_method='CASH'","UPDATE taxido.booking SET status='FAKE'","UPDATE taxido.booking SET quote_snapshot='{}'::jsonb","UPDATE taxido.booking SET gross_total=0","UPDATE taxido.booking_transition_audit SET previous_state='SEARCHING'")) assertThatThrownBy(()->migration.execute(sql)).isInstanceOf(DataAccessException.class);
        UUID otherProfile=runtime.queryForObject("SELECT id FROM taxido.customer_profile WHERE account_id=?",UUID.class,other.id());
        assertThatThrownBy(()->migration.update("UPDATE taxido.booking SET customer_id=? WHERE id=?",otherProfile,bookingId)).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(()->runtime.update("INSERT INTO taxido.booking_stop(id,booking_id,position,kind,latitude,longitude) VALUES (?,?,0,'PICKUP',48,17)",UUID.randomUUID(),bookingId)).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(()->migration.execute("UPDATE taxido.booking_creation_idempotency SET response_snapshot='{}'::jsonb")).isInstanceOf(DataAccessException.class);
    }
    @Test @ExtendWith(OutputCaptureExtension.class)
    void normalCreationAndReplayDoNotLogContactKeysOrCredentials(CapturedOutput output) throws Exception {
        String key=key();create(quote,key,customer);create(quote,key,customer);
        assertThat(output.getAll()).doesNotContain(PASSWORD,APP_PASSWORD,customer.token(),customer.email(),key,"+421900123456","Test Customer");
    }


    @Test void demoCardPersistsRealMethodSnapshotAndAuthorizationAndOwnerScopedRead() throws Exception {
        
        var response=processedIntent(key(),key(),customer);assertThat(response.statusCode()).isEqualTo(200);
        String id=tree(response).get("bookingId").asString();
        var payment=getPath(API+"/"+id+"/payment",customer);assertThat(payment.statusCode()).isEqualTo(200);assertThat(payment.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(tree(payment).get("status").asString()).isEqualTo("AUTHORIZED");assertThat(tree(payment).get("method").asString()).isEqualTo("CARD");
        assertThat(tree(payment).get("amount").asDecimal()).isEqualByComparingTo(tree(response).get("amount").asDecimal());
        assertThat(getPath(API+"/"+id+"/payment",other).statusCode()).isEqualTo(404);assertThat(getPath(API+"/"+id+"/payment",driver).statusCode()).isEqualTo(403);
        assertThat(bookings.dispatchRead(UUID.fromString(id)).orElseThrow().paymentAuthorized()).isTrue();
        assertThat(runtime.queryForObject("SELECT payment_authorized FROM ("+eu.taxido.backend.bookings.application.BookingDispatchDiscovery.relationSql()+") b WHERE id=?",Boolean.class,UUID.fromString(id))).isTrue();
        assertThat(count("payment_record")).isEqualTo(1);assertThat(count("payment_event")).isEqualTo(2);
        assertThatThrownBy(()->runtime.execute("UPDATE taxido.payment_record SET amount=999")).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(()->migration.execute("UPDATE taxido.payment_event SET status='DEMO_SUCCEEDED'")).isInstanceOf(DataAccessException.class);
    }
    @Test void rejectedCardPersistsIntentWithoutBookingOrDispatchAndReplaysWithoutAuthorization() throws Exception {
        providerState=eu.taxido.backend.payments.infrastructure.GoPayPaymentGateway.State.CANCELED;
        String id=key(),key=key();var response=processedIntent(id,key,customer);assertThat(response.statusCode()).isEqualTo(200);
        assertThat(tree(response).get("status").asString()).isEqualTo("REJECTED");assertThat(tree(response).get("bookingId").isNull()).isTrue();
        assertCounts(0,0,0,0);assertThat(count("payment_intent")).isEqualTo(1);assertThat(count("payment_intent_event")).isEqualTo(3);
        assertThat(processedIntent(id,key,customer).body()).isEqualTo(response.body());
        assertThat(runtime.queryForObject("SELECT count(*) FROM ("+eu.taxido.backend.bookings.application.BookingDispatchDiscovery.relationSql()+") b",Integer.class)).isZero();
        org.mockito.Mockito.verify(provider,org.mockito.Mockito.times(1)).create(any(),org.mockito.ArgumentMatchers.anyLong(),org.mockito.ArgumentMatchers.anyString());
    }
    @Test void unknownAuthorizationRequiresReconciliationAndNeverExecutesAnotherAuthorization() throws Exception {
        providerState=eu.taxido.backend.payments.infrastructure.GoPayPaymentGateway.State.CREATED;
        String id=key(),original=key();var response=processedIntent(id,original,customer);assertThat(response.statusCode()).isEqualTo(200);
        assertThat(tree(response).get("status").asString()).isEqualTo("UNKNOWN");assertCounts(0,0,0,0);
        assertThat(processedIntent(id,original,customer).body()).isEqualTo(response.body());
        String path="/api/v1/payment-intents/"+id+"/reconcile",key=key();
        assertThat(post(path,Map.of(),other,key).statusCode()).isEqualTo(404);assertThat(post(path,Map.of(),driver,key).statusCode()).isEqualTo(403);
        var queued=post(path,Map.of(),customer,key);assertThat(queued.statusCode()).isEqualTo(200);providerState=eu.taxido.backend.payments.infrastructure.GoPayPaymentGateway.State.AUTHORIZED;org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(15)).until(()->{goPayWorker.runBatch();return runtime.queryForObject("SELECT status FROM taxido.payment_intent",String.class).equals("BOOKING_CREATED");});var result=getPath("/api/v1/payment-intents/"+id,customer);assertThat(tree(result).get("status").asString()).isEqualTo("BOOKING_CREATED");
        assertThat(post(path,Map.of(),customer,key).body()).isEqualTo(result.body());assertCounts(1,2,1,1);
        org.mockito.Mockito.verify(provider,org.mockito.Mockito.times(1)).create(any(),org.mockito.ArgumentMatchers.anyLong(),org.mockito.ArgumentMatchers.anyString());
    }
    @Test void retiredDemoApiCannotSettleVerifiedCardOrAdvertiseCash() throws Exception {
        String id=tree(create(quote,key(),customer)).get("bookingId").asString();
        var methods=tree(getPath("/api/v1/payments/methods",customer));assertThat(methods.get("cash").asBoolean()).isFalse();assertThat(methods.get("card").asBoolean()).isTrue();
        assertThat(post("/api/v1/admin/demo-payments/"+id+"/settle",Map.of(),admin,key()).statusCode()).isEqualTo(404);
        assertThat(count("payment_record")).isEqualTo(1);assertThat(tree(getPath(API+"/"+id+"/payment",customer)).get("status").asString()).isEqualTo("AUTHORIZED");
    }
    @Test void productionProfileRejectsDemoSettlementEvenWhenPrivateFlagIsTrue() throws Exception {
        String id=tree(create(quote,key(),customer)).get("bookingId").asString();
        try(var production=new org.springframework.boot.builder.SpringApplicationBuilder(eu.taxido.backend.TaxidoApplication.class).profiles("prod").run(
            "--server.port=0","--server.address=127.0.0.1","--spring.datasource.url="+POSTGRES.getJdbcUrl(),"--spring.datasource.password="+APP_PASSWORD,
            "--taxido.payments.demo.enabled=true","--taxido.identity.delivery-enabled=false","--taxido.identity.web.development-http=false")) {
            int productionPort=((org.springframework.boot.web.server.context.WebServerApplicationContext)production).getWebServer().getPort();
            var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+productionPort+"/api/v1/admin/demo-payments/"+id+"/settle"))
                .header("Authorization","Bearer "+admin.token()).header("Idempotency-Key",key()).header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString("{}"));
            try(var client=HttpClient.newHttpClient()){
                assertThat(client.send(request.build(),HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(404);
                var intent=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+productionPort+"/api/v1/payment-intents")).header("Authorization","Bearer "+customer.token()).header("Idempotency-Key",key()).header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(Map.of("intentId",key(),"quoteId",quote))));
                assertThat(client.send(intent.build(),HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(503);assertThat(count("payment_intent")).isEqualTo(1);
            }
            assertThat(count("payment_record")).isEqualTo(1);
        }
    }

    @Test void retiredDemoMutationRemainsAbsentAndCookieCsrfIsUnchanged() throws Exception {
        String id=tree(create(quote,key(),customer)).get("bookingId").asString();String path="/api/v1/admin/demo-payments/"+id+"/settle";
        for(var body:List.of(Map.of("amount",0),Map.of("success",true),Map.of()))assertThat(post(path,body,admin,key()).statusCode()).isEqualTo(404);
        csrf();assertThat(request("POST","/api/v1/web/auth/login",Map.of("email",admin.email(),"password",PASSWORD),null,null,jar.get(cookies.csrfCookieName()),jar).statusCode()).isEqualTo(204);
        assertThat(request("POST",path,Map.of(),null,key(),null,jar).statusCode()).isEqualTo(403);
        assertThat(count("payment_record")).isEqualTo(1);assertThat(count("payment_event")).isEqualTo(2);
    }
    @Test void boundedGoPayAdmissionReturns429WithoutCreatingBookingOrPayment() throws Exception {
        doReturn(30).when(intents).recent(any(),any());
        assertThat(create(quote,key(),customer).statusCode()).isEqualTo(429);assertThat(count("booking")).isZero();assertThat(count("payment_record")).isZero();
    }
    @Test void providerOutageCommitsUnknownWithoutDispatchOrAReplacementBooking() throws Exception {
        createTimeout=true;String id=key();var response=processedIntent(id,key(),customer);assertThat(response.statusCode()).isEqualTo(200);
        assertThat(tree(response).get("status").asString()).isEqualTo("UNKNOWN");assertThat(tree(response).get("bookingId").isNull()).isTrue();assertCounts(0,0,0,0);
        assertThat(runtime.queryForObject("SELECT disposition FROM taxido.gopay_payment",String.class)).isEqualTo("REVIEW");
    }
    @Test void authorizationRunsOutsideTransactionAfterIntentIsDurableAndBindingFailureRecovers() throws Exception {
        org.mockito.Mockito.doThrow(failure()).when(repository).insert(any(),any());String id=key(),key=key();
        assertThat(intent(id,key,customer).statusCode()).isEqualTo(200);goPayWorker.runBatch();
        assertThatThrownBy(()->goPayWorker.runBatch()).isInstanceOf(DataAccessResourceFailureException.class);
        assertThat(tree(getPath("/api/v1/payment-intents/"+id,customer)).get("status").asString()).isEqualTo("AUTHORIZED");assertCounts(0,0,0,0);
        org.mockito.Mockito.doCallRealMethod().when(repository).insert(any(),any());var replay=processedIntent(id,key,customer);
        assertThat(tree(replay).get("status").asString()).isEqualTo("BOOKING_CREATED");assertCounts(1,2,1,1);org.mockito.Mockito.verify(provider,org.mockito.Mockito.times(1)).create(any(),org.mockito.ArgumentMatchers.anyLong(),org.mockito.ArgumentMatchers.anyString());
    }
    @Test void parallelLostResponseReplayCreatesExactlyOneBinding() throws Exception {
        String id=key(),key=key();
        for(var r:race(()->intent(id,key,customer),()->intent(id,key,customer)))assertThat(r.statusCode()).isEqualTo(200);
        goPayWorker.runBatch();goPayWorker.runBatch();var recovery=getPath("/api/v1/payment-intents/"+id,customer);assertThat(tree(recovery).get("status").asString()).isEqualTo("BOOKING_CREATED");
        assertThat(intent(id,key,customer).body()).isEqualTo(recovery.body());assertCounts(1,2,1,1);org.mockito.Mockito.verify(provider,org.mockito.Mockito.times(1)).create(any(),org.mockito.ArgumentMatchers.anyLong(),org.mockito.ArgumentMatchers.anyString());
    }
    @Test void quoteExpiryAfterAuthorizationPreservesProofWithoutBooking() throws Exception {
        Instant expiry=Instant.parse(tree(getPath("/api/v1/quotes/"+quote,customer)).get("expiresAt").asString());beforeStatus=()->clock.now=expiry;
        String id=key(),key=key();var r=processedIntent(id,key,customer);assertThat(r.statusCode()).isEqualTo(200);assertThat(tree(r).get("status").asString()).isEqualTo("EXPIRED");
        assertThat(runtime.queryForObject("SELECT authorized_at IS NOT NULL AND disposition='VOID_REQUIRED' FROM taxido.gopay_payment",Boolean.class)).isTrue();
        assertCounts(0,0,0,0);goPayWorker.runBatch();assertThat(runtime.queryForObject("SELECT voided_at IS NOT NULL FROM taxido.gopay_payment",Boolean.class)).isTrue();
    }
    @Test void intentOwnershipClientAuthorityAndImmutabilityAreEnforced() throws Exception {
        String id=key(),key=key();
        assertThat(processedIntent(id,key,other).statusCode()).isEqualTo(404);assertThat(processedIntent(id,key,driver).statusCode()).isEqualTo(403);
        assertThat(post("/api/v1/payment-intents",Map.of("intentId",id,"quoteId",quote,"amount",0),customer,key).statusCode()).isEqualTo(400);
        assertThat(processedIntent(id,key,customer).statusCode()).isEqualTo(200);assertThat(getPath("/api/v1/payment-intents/"+id,other).statusCode()).isEqualTo(404);
        assertThat(processedIntent(key(),key,customer).statusCode()).isEqualTo(409);
        for(String sql:List.of("UPDATE taxido.payment_intent SET amount=999","DELETE FROM taxido.payment_intent","UPDATE taxido.payment_intent_event SET outcome='SUCCESS'","DELETE FROM taxido.payment_intent_event"))assertThatThrownBy(()->runtime.execute(sql)).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(()->migration.execute("UPDATE taxido.payment_intent_event SET outcome='SUCCESS'")).isInstanceOf(DataAccessException.class);
        assertCounts(1,2,1,1);
    }
    @Test void newCardCannotBypassIntentAndUncertainQuoteCannotBecomeCash() throws Exception {
        assertThat(post(API,Map.of("quoteId",quote,"paymentMethod","CARD"),customer,key()).statusCode()).isEqualTo(409);
        providerState=eu.taxido.backend.payments.infrastructure.GoPayPaymentGateway.State.CREATED;processedIntent(key(),key(),customer);
        assertThat(create(quote,key(),customer).statusCode()).isEqualTo(409);assertCounts(0,0,0,0);
    }
    @Test void retiredRetentionCannotDeleteGoPayAttemptsEvenWithLegacyPolicyEnabled() throws Exception {
        providerState=eu.taxido.backend.payments.infrastructure.GoPayPaymentGateway.State.CANCELED;String id=key();processedIntent(id,key(),customer);
        assertThat(runtime.queryForObject("SELECT enabled FROM taxido.payment_intent_retention_policy WHERE id=1",Boolean.class)).isFalse();
        assertThatThrownBy(()->runtime.execute("UPDATE taxido.payment_intent_retention_policy SET enabled=true,approval_reference='UNAPPROVED'")).isInstanceOf(DataAccessException.class);
        migration.execute("UPDATE taxido.payment_intent_retention_policy SET enabled=true,approval_reference='ISOLATED_TEST_ONLY',batch_size=2");
        assertNoCleanupCandidates();assertThat(count("payment_intent")).isEqualTo(1);
        assertThatThrownBy(()->runtime.execute("DELETE FROM taxido.payment_intent")).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(()->migration.execute("DELETE FROM taxido.gopay_audit")).isInstanceOf(DataAccessException.class);
    }
    @Test void retentionPreservesExpiredAuthorizedAttempts() throws Exception {
        Instant expiry=Instant.parse(tree(getPath("/api/v1/quotes/"+quote,customer)).get("expiresAt").asString());beforeStatus=()->clock.now=expiry;
        String id=key();processedIntent(id,key(),customer);migration.execute("UPDATE taxido.payment_intent_retention_policy SET enabled=true,approval_reference='ISOLATED_TEST_ONLY'");
        assertNoCleanupCandidates();
        assertThat(runtime.queryForObject("SELECT status FROM taxido.payment_intent",String.class)).isEqualTo("EXPIRED");assertThat(count("gopay_observation")).isEqualTo(2);
    }
    @Test void recentRejectedIntentKeepsRetryIdentityInsideMinimumRetentionWindow() throws Exception {
        providerState=eu.taxido.backend.payments.infrastructure.GoPayPaymentGateway.State.CANCELED;String id=key(),key=key();var first=processedIntent(id,key,customer);
        migration.execute("UPDATE taxido.payment_intent_retention_policy SET enabled=true,approval_reference='ISOLATED_TEST_ONLY'");
        assertNoCleanupCandidates();assertThat(intent(id,key,customer).body()).isEqualTo(first.body());
        org.mockito.Mockito.verify(provider,org.mockito.Mockito.times(1)).create(any(),org.mockito.ArgumentMatchers.anyLong(),org.mockito.ArgumentMatchers.anyString());
    }
    @Test void pendingIntentExpiresBeforeWorkerWithoutCallingProvider() throws Exception {
        String id=key(),key=key();assertThat(intent(id,key,customer).statusCode()).isEqualTo(200);assertThat(count("payment_intent")).isEqualTo(1);assertCounts(0,0,0,0);
        clock.now=Instant.parse(tree(getPath("/api/v1/quotes/"+quote,customer)).get("expiresAt").asString());goPayWorker.runBatch();
        assertThat(tree(intent(id,key,customer)).get("status").asString()).isEqualTo("EXPIRED");org.mockito.Mockito.verify(provider,org.mockito.Mockito.never()).create(any(),org.mockito.ArgumentMatchers.anyLong(),org.mockito.ArgumentMatchers.anyString());assertCounts(0,0,0,0);
    }
    @Test void logoutPreservesDurableIntentForFreshSessionStatusRecovery() throws Exception {
        providerState=eu.taxido.backend.payments.infrastructure.GoPayPaymentGateway.State.CREATED;String id=key(),key=key();processedIntent(id,key,customer);
        migration.update("UPDATE taxido.identity_session SET revoked_at=now() WHERE account_id=?",customer.id());assertThat(getPath("/api/v1/payment-intents/"+id,customer).statusCode()).isEqualTo(401);assertCounts(0,0,0,0);
        String token=tokens.generate();migration.update("INSERT INTO taxido.identity_session(id,account_id,token_hash,created_at,expires_at) VALUES (?,?,?,now(),now()+interval '15 minutes')",UUID.randomUUID(),customer.id(),tokens.hash(token));customer=new Actor(customer.id(),customer.email(),token);
        providerState=eu.taxido.backend.payments.infrastructure.GoPayPaymentGateway.State.AUTHORIZED;
        assertThat(post("/api/v1/payment-intents/"+id+"/reconcile",Map.of(),customer,key()).statusCode()).isEqualTo(200);
        // The pre-existing safe status read remains due; no new authorization POST is issued.
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(15)).until(()->{goPayWorker.runBatch();return runtime.queryForObject("SELECT status FROM taxido.payment_intent",String.class).equals("BOOKING_CREATED");});
        assertThat(tree(getPath("/api/v1/payment-intents/"+id,customer)).get("status").asString()).isEqualTo("BOOKING_CREATED");org.mockito.Mockito.verify(provider,org.mockito.Mockito.times(1)).create(any(),org.mockito.ArgumentMatchers.anyLong(),org.mockito.ArgumentMatchers.anyString());
    }
    @Test void intentMutationsRequireCsrfAndServerControlledPriceOutcomeAndRateAdmission() throws Exception {
        String id=key();
        for(String field:List.of("ownerAccountId","amount","currency","status","success","paymentMethod"))assertThat(post("/api/v1/payment-intents",Map.of("intentId",id,"quoteId",quote,field,"untrusted"),customer,key()).statusCode()).isEqualTo(400);
        csrf();assertThat(request("POST","/api/v1/web/auth/login",Map.of("email",customer.email(),"password",PASSWORD),null,null,jar.get(cookies.csrfCookieName()),jar).statusCode()).isEqualTo(204);
        assertThat(request("POST","/api/v1/payment-intents",Map.of("intentId",id,"quoteId",quote),null,key(),null,jar).statusCode()).isEqualTo(403);
        doReturn(30).when(intents).recent(any(),any());assertThat(processedIntent(id,key(),customer).statusCode()).isEqualTo(429);assertThat(count("payment_intent")).isZero();assertCounts(0,0,0,0);
    }
    private void assertNoCleanupCandidates() throws Exception {
        var response=post("/api/v1/admin/payment-intents/cleanup",Map.of(),admin,key());
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(tree(response).get("removed").asInt()).isZero();
    }
    private HttpResponse<String> processedIntent(String id,String key,Actor actor) throws Exception {
        var response=intent(id,key,actor);if(response.statusCode()!=200)return response;
        goPayWorker.runBatch();goPayWorker.runBatch();return getPath("/api/v1/payment-intents/"+id,actor);
    }
    private HttpResponse<String> intent(String id,String key,Actor actor) throws Exception {return post("/api/v1/payment-intents",Map.of("intentId",id,"quoteId",quote),actor,key);}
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
