package eu.taxido.backend;

import java.net.HttpCookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import eu.taxido.backend.customers.application.CustomerException;
import eu.taxido.backend.customers.application.CustomerService;
import eu.taxido.backend.customers.repository.CustomerRepository;
import eu.taxido.backend.identity.application.IdentityException;
import eu.taxido.backend.identity.infrastructure.TokenSecrets;
import eu.taxido.backend.identity.infrastructure.WebCookiePolicy;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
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
import static org.mockito.Mockito.doThrow;

@Testcontainers
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles("test")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class CustomerIntegrationTest {

    private static final String EMAIL = "customer@example.test";
    private static final String PASSWORD = "Customer-integration-test-password";
    private static final String PHONE = "+421900123456";
    private static final String PATH = "/api/v1/customers/me";
    private static final String APP_PASSWORD = UUID.randomUUID().toString();
    private static final String MIGRATION_PASSWORD = UUID.randomUUID().toString();

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17.11-alpine")
            .withDatabaseName("taxido_customer_test").withUsername("test_bootstrap")
            .withPassword(UUID.randomUUID().toString())
            .withEnv("TAXIDO_DB_APP_PASSWORD", APP_PASSWORD)
            .withEnv("TAXIDO_DB_MIGRATION_PASSWORD", MIGRATION_PASSWORD)
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/00-bootstrap.sh").toAbsolutePath()),
                    "/docker-entrypoint-initdb.d/00-bootstrap.sh")
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/bootstrap.sql").toAbsolutePath()),
                    "/opt/taxido/bootstrap.sql");

    private static Flyway flyway;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), "taxido_migration", MIGRATION_PASSWORD)
                .defaultSchema("taxido").createSchemas(false).target("4").load().migrate();
        flyway = Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), "taxido_migration", MIGRATION_PASSWORD)
                .defaultSchema("taxido").createSchemas(false).cleanDisabled(true).load();
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(24);
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.password", () -> APP_PASSWORD);
    }

    @Autowired private PasswordEncoder passwords;
    @Autowired private TokenSecrets tokens;
    @Autowired private ObjectMapper mapper;
    @Autowired private JdbcTemplate runtime;
    @Autowired private CustomerService customers;
    @Autowired private WebCookiePolicy policy;
    @Autowired private TransactionTemplate transactions;
    @MockitoSpyBean private CustomerRepository repository;
    @LocalServerPort private int port;

    private JdbcTemplate migration;
    private UUID account;
    private final Map<String, String> jar = new LinkedHashMap<>();

    @BeforeEach
    void fixture() {
        migration = new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(), "taxido_migration", MIGRATION_PASSWORD));
        migration.execute("TRUNCATE taxido.identity_account CASCADE");
        migration.execute("TRUNCATE taxido.identity_rate_limit");
        account = seed(EMAIL, "CUSTOMER");
    }

    @Test
    void missingProfileReturns404WithoutGetSideEffects() throws Exception {
        String token = bearer(EMAIL);
        var response = call("GET", null, token);
        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(tree(response).get("code").asString()).isEqualTo("CUSTOMER_NOT_FOUND");
        assertThat(count()).isZero();
        assertThat(customers.exists(account)).isFalse();
        assertThat(customers.isActive(account)).isFalse();
    }

    @Test
    void createsOwnProfileAndGetReturnsDtoWithServerAssignedIdentityAndTimes() throws Exception {
        String token = bearer(EMAIL);
        var created = call("POST", profile(), token);
        assertThat(created.statusCode()).isEqualTo(201);
        assertThat(created.headers().firstValue("location")).contains(PATH);
        assertThat(created.headers().firstValue("cache-control")).contains("no-store");
        var body = tree(created);
        assertThat(UUID.fromString(body.get("customerId").asString())).isNotEqualTo(account);
        assertThat(body.get("accountId").asString()).isEqualTo(account.toString());
        assertThat(body.get("firstName").asString()).isEqualTo("Marek");
        assertThat(body.get("phoneNumber").asString()).isEqualTo(PHONE);
        assertThat(body.get("preferredLanguage").asString()).isEqualTo("en");
        assertThat(body.get("createdAt").asString()).isEqualTo(body.get("updatedAt").asString());
        assertThat(tree(call("GET", null, token))).isEqualTo(body);
        assertThat(created.body()).doesNotContain("password", "hash", "email", "roles", "session");
    }

    @Test
    void duplicatePostReturnsExistingWithoutOverwritingProfile() throws Exception {
        String token = bearer(EMAIL);
        var first = call("POST", profile(), token);
        var second = call("POST", Map.of("firstName", "Different", "lastName", "Name", "phoneNumber", "+421900999999"), token);
        assertThat(second.statusCode()).isEqualTo(200);
        assertThat(tree(second)).isEqualTo(tree(first));
        assertThat(count()).isEqualTo(1);
    }

    @Test
    void partialUpdateKeepsOtherFieldsIdentityAndCreatedAt() throws Exception {
        String token = bearer(EMAIL);
        var created = tree(call("POST", profile(), token));
        var response = call("PATCH", Map.of("firstName", "Ján", "preferredLanguage", "sk"), token);
        assertThat(response.statusCode()).isEqualTo(200);
        var changed = tree(response);
        assertThat(changed.get("firstName").asString()).isEqualTo("Ján");
        assertThat(changed.get("preferredLanguage").asString()).isEqualTo("sk");
        assertThat(changed.get("lastName")).isEqualTo(created.get("lastName"));
        assertThat(changed.get("phoneNumber")).isEqualTo(created.get("phoneNumber"));
        assertThat(changed.get("customerId")).isEqualTo(created.get("customerId"));
        assertThat(changed.get("accountId")).isEqualTo(created.get("accountId"));
        assertThat(changed.get("createdAt")).isEqualTo(created.get("createdAt"));
        assertThat(java.time.Instant.parse(changed.get("updatedAt").asString()))
                .isAfterOrEqualTo(java.time.Instant.parse(created.get("updatedAt").asString()));
    }

    @Test
    void emptyOrUnchangedPatchIsNoOpAndDoesNotMoveTimestamp() throws Exception {
        String token = bearer(EMAIL);
        var first = tree(call("POST", profile(), token));
        assertThat(tree(call("PATCH", Map.of(), token))).isEqualTo(first);
        assertThat(tree(call("PATCH", Map.of("firstName", "Marek"), token))).isEqualTo(first);
    }

    @Test
    void updateBeforeCreationReturns404WithoutCreatingProfile() throws Exception {
        var response = call("PATCH", Map.of("firstName", "Updated"), bearer(EMAIL));
        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(count()).isZero();
    }

    @Test
    void trimsContactFieldsAndPreservesUnicodeNames() throws Exception {
        var response = call("POST", Map.of("firstName", "  Ľubomír  ", "lastName", "  O’Connor-Novák  ",
                "phoneNumber", " "+PHONE+" ", "preferredLanguage", "sk"), bearer(EMAIL));
        assertThat(response.statusCode()).isEqualTo(201);
        assertThat(tree(response).get("firstName").asString()).isEqualTo("Ľubomír");
        assertThat(tree(response).get("lastName").asString()).isEqualTo("O’Connor-Novák");
        assertThat(tree(response).get("phoneNumber").asString()).isEqualTo(PHONE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"firstName", "lastName", "phoneNumber"})
    void requiredCreateFieldsCannotBeMissingOrBlank(String field) throws Exception {
        String token = bearer(EMAIL);
        var body = new LinkedHashMap<>(profile());
        body.remove(field);
        assertThat(call("POST", body, token).statusCode()).isEqualTo(400);
        body.put(field, "   ");
        assertThat(call("POST", body, token).statusCode()).isEqualTo(400);
        assertThat(count()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"0900123456", "+01234567", "+421 900 123 456", "+123", "+1234567890123456", "not-a-phone"})
    void invalidPhoneFormatsAreRejected(String phone) throws Exception {
        var body = new LinkedHashMap<>(profile());
        body.put("phoneNumber", phone);
        assertThat(call("POST", body, bearer(EMAIL)).statusCode()).isEqualTo(400);
        assertThat(count()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"de", "SK", "", "sk-SK"})
    void unsupportedLanguageIsRejected(String language) throws Exception {
        var body = new LinkedHashMap<>(profile());
        body.put("preferredLanguage", language);
        assertThat(call("POST", body, bearer(EMAIL)).statusCode()).isEqualTo(400);
    }

    @Test
    void oversizedNamesAndControlCharactersAreRejected() throws Exception {
        String token = bearer(EMAIL);
        for (String name : List.of("x".repeat(101), "Bad\nName", "Bad\tName", "Bad\u0000Name")) {
            var body = new LinkedHashMap<>(profile());
            body.put("firstName", name);
            assertThat(call("POST", body, token).statusCode()).isEqualTo(400);
        }
        assertThat(count()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"firstName", "lastName", "phoneNumber", "preferredLanguage"})
    void patchExplicitNullIsRejectedRatherThanSilentlyIgnoringOrDeleting(String field) throws Exception {
        String token = bearer(EMAIL);
        var created = tree(call("POST", profile(), token));
        var body = new LinkedHashMap<String, Object>();
        body.put(field, null);
        assertThat(call("PATCH", body, token).statusCode()).isEqualTo(400);
        assertThat(tree(call("GET", null, token))).isEqualTo(created);
    }

    @Test
    void invalidPatchIsAtomicAndDoesNotPartiallyChangeValidFields() throws Exception {
        String token = bearer(EMAIL);
        var created = tree(call("POST", profile(), token));
        assertThat(call("PATCH", Map.of("firstName", "Changed", "phoneNumber", "invalid"), token).statusCode()).isEqualTo(400);
        assertThat(tree(call("GET", null, token))).isEqualTo(created);
        assertThat(call("PATCH", Map.of("firstName", "   "), token).statusCode()).isEqualTo(400);
    }

    @ParameterizedTest
    @ValueSource(strings = {"accountId", "customerId", "id", "email", "password", "roles", "active", "createdAt", "updatedAt"})
    void unknownAndProtectedPropertiesRejectMassAssignmentOnCreateAndPatch(String field) throws Exception {
        String token = bearer(EMAIL);
        var body = new LinkedHashMap<>(profile());
        body.put(field, UUID.randomUUID().toString());
        assertThat(call("POST", body, token).statusCode()).isEqualTo(400);
        assertThat(count()).isZero();
        call("POST", profile(), token);
        assertThat(call("PATCH", Map.of(field, UUID.randomUUID().toString()), token).statusCode()).isEqualTo(400);
    }

    @Test
    void anonymousUserCannotReadOrCreateAProfile() throws Exception {
        assertThat(call("GET", null, null).statusCode()).isEqualTo(401);
        assertThat(call("POST", profile(), null).statusCode()).isIn(401, 403);
        assertThat(count()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"ADMIN", "DRIVER"})
    void otherRolesDoNotHaveAnImplicitCustomerPermission(String role) throws Exception {
        seed("role@example.test", role);
        String token = bearer("role@example.test");
        assertThat(call("GET", null, token).statusCode()).isEqualTo(403);
        assertThat(call("POST", profile(), token).statusCode()).isEqualTo(403);
        assertThat(call("PATCH", Map.of("firstName", "Changed"), token).statusCode()).isEqualTo(403);
        assertThat(count()).isZero();
    }

    @Test
    void roleRemovalAndAccountDisableAreEffectiveDuringExistingSession() throws Exception {
        String token = bearer(EMAIL);
        call("POST", profile(), token);
        migration.update("DELETE FROM taxido.identity_account_role WHERE account_id=?", account);
        assertThat(call("GET", null, token).statusCode()).isEqualTo(403);
        assertThat(customers.isActive(account)).isFalse();
        migration.update("INSERT INTO taxido.identity_account_role VALUES (?, 'CUSTOMER')", account);
        migration.update("UPDATE taxido.identity_account SET state='DISABLED' WHERE id=?", account);
        assertThat(call("GET", null, token).statusCode()).isEqualTo(401);
        assertThat(customers.exists(account)).isTrue();
        assertThat(customers.isActive(account)).isFalse();
        assertThatThrownBy(() -> customers.requireActiveCustomer(account)).isInstanceOf(IdentityException.class);
    }

    @Test
    void accountQueryAndArbitraryIdPathsCannotSelectAnotherCustomersProfile() throws Exception {
        String first = bearer(EMAIL);
        var own = tree(call("POST", profile(), first));
        UUID other = seed("other@example.test", "CUSTOMER");
        String second = bearer("other@example.test");
        call("POST", Map.of("firstName", "Other", "lastName", "Person", "phoneNumber", "+421900999999"), second);
        var query = send("PATCH", PATH+"?accountId="+other+"&customerId="+other, Map.of("firstName", "OwnOnly"), null, first, Map.of());
        assertThat(query.statusCode()).isEqualTo(200);
        assertThat(tree(query).get("customerId")).isEqualTo(own.get("customerId"));
        assertThat(tree(call("GET", null, second)).get("firstName").asString()).isEqualTo("Other");
        assertThat(send("PATCH", "/api/v1/customers/"+other, Map.of("firstName", "Attack"), null, first, Map.of()).statusCode())
                .isEqualTo(403);
    }

    @Test
    void customerEditsDoNotChangeIdentityCredentialsRolesOrEmail() throws Exception {
        String token = bearer(EMAIL);
        String hash = runtime.queryForObject("SELECT password_hash FROM taxido.identity_credentials", String.class);
        call("POST", profile(), token);
        call("PATCH", Map.of("phoneNumber", "+421900999999", "preferredLanguage", "sk"), token);
        assertThat(runtime.queryForObject("SELECT password_hash FROM taxido.identity_credentials", String.class)).isEqualTo(hash);
        assertThat(runtime.queryForObject("SELECT role FROM taxido.identity_account_role", String.class)).isEqualTo("CUSTOMER");
        assertThat(runtime.queryForObject("SELECT email_normalized FROM taxido.identity_account", String.class)).isEqualTo(EMAIL);
        assertThat(runtime.queryForObject("SELECT revoked_at IS NULL FROM taxido.identity_session", Boolean.class)).isTrue();
    }

    @Test
    void concurrentCreationCreatesExactlyOneProfileAndReturnsStableResult() throws Exception {
        String token = bearer(EMAIL);
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var one = executor.submit(() -> { start.await(); return call("POST", profile(), token); });
            var two = executor.submit(() -> { start.await(); return call("POST", profile(), token); });
            start.countDown();
            var a = one.get(20, TimeUnit.SECONDS);
            var b = two.get(20, TimeUnit.SECONDS);
            assertThat(List.of(a.statusCode(), b.statusCode())).containsExactlyInAnyOrder(201, 200);
            assertThat(tree(a)).isEqualTo(tree(b));
        }
        assertThat(count()).isEqualTo(1);
    }

    @Test
    void concurrentPatchesToDifferentFieldsAreBothPreserved() throws Exception {
        String token = bearer(EMAIL);
        call("POST", profile(), token);
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var one = executor.submit(() -> { start.await(); return call("PATCH", Map.of("firstName", "Changed"), token); });
            var two = executor.submit(() -> { start.await(); return call("PATCH", Map.of("phoneNumber", "+421900999999"), token); });
            start.countDown();
            assertThat(one.get(20, TimeUnit.SECONDS).statusCode()).isEqualTo(200);
            assertThat(two.get(20, TimeUnit.SECONDS).statusCode()).isEqualTo(200);
        }
        var current = tree(call("GET", null, token));
        assertThat(current.get("firstName").asString()).isEqualTo("Changed");
        assertThat(current.get("phoneNumber").asString()).isEqualTo("+421900999999");
    }

    @Test
    void webCookieGetAndMutationsUseSameCustomerApiAndRequireCsrf() throws Exception {
        webLogin();
        assertThat(send("GET", PATH, null, null, null, jar).statusCode()).isEqualTo(404);
        assertThat(send("POST", PATH, profile(), null, null, jar).statusCode()).isEqualTo(403);
        csrf();
        assertThat(send("POST", PATH, profile(), "incorrect", null, jar).statusCode()).isEqualTo(403);
        assertThat(send("POST", PATH, profile(), jar.get(policy.csrfCookieName()), null, jar).statusCode()).isEqualTo(201);
        assertThat(send("GET", PATH, null, null, null, jar).statusCode()).isEqualTo(200);
        assertThat(send("PATCH", PATH, Map.of("firstName", "Cookie"), null, null, jar).statusCode()).isEqualTo(403);
        assertThat(send("PATCH", PATH, Map.of("firstName", "Cookie"), jar.get(policy.csrfCookieName()), null, jar).statusCode()).isEqualTo(200);
        assertThat(tree(call("GET", null, bearer(EMAIL))).get("firstName").asString()).isEqualTo("Cookie");
    }

    @Test
    void mixedBearerAndCookieCannotBypassCustomerMutationCsrf() throws Exception {
        String token = bearer(EMAIL);
        webLogin();
        assertThat(send("POST", PATH, profile(), null, token, jar).statusCode()).isEqualTo(400);
        assertThat(count()).isZero();
        jar.remove(policy.sessionCookieName());
        assertThat(send("POST", PATH, profile(), null, token, jar).statusCode()).isEqualTo(400);
    }

    @Test
    void malformedAuthorizationCannotGrantCsrfExemption() throws Exception {
        assertThat(call("POST", profile(), "invalid").statusCode()).isEqualTo(401);
        assertThat(count()).isZero();
    }

    @Test
    void bookingBoundaryReturnsDetachedCurrentValuesAndChecksActiveStatus() throws Exception {
        assertThatThrownBy(() -> customers.requireActiveCustomer(account)).isInstanceOf(CustomerException.class);
        String token = bearer(EMAIL);
        call("POST", profile(), token);
        assertThat(customers.exists(account)).isTrue();
        assertThat(customers.isActive(account)).isTrue();
        var snapshot = customers.requireActiveCustomer(account);
        assertThat(snapshot.phoneNumber()).isEqualTo(PHONE);
        call("PATCH", Map.of("phoneNumber", "+421900999999"), token);
        assertThat(snapshot.phoneNumber()).isEqualTo(PHONE);
        assertThat(customers.requireActiveCustomer(account).phoneNumber()).isEqualTo("+421900999999");
    }

    @Test
    void accountAndJpaProfileChangesParticipateInTheSameRollback() {
        assertThatThrownBy(() -> transactions.executeWithoutResult(status -> {
            customers.create(account, "Marek", "Novák", PHONE, "en");
            runtime.update("UPDATE taxido.identity_account SET state='DISABLED' WHERE id=?", account);
            throw new IllegalStateException("Test rollback");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(count()).isZero();
        assertThat(runtime.queryForObject("SELECT state FROM taxido.identity_account", String.class)).isEqualTo("ACTIVE");
    }

    @Test
    void v5UpgradeRepeatValidateAndRuntimePrivileges() throws Exception {
        assertThat(flyway.migrate().migrationsExecuted).isZero();
        assertThat(flyway.validateWithResult().validationSuccessful).isTrue();
        assertThat(flyway.info().current().getVersion().toString()).isEqualTo("28");
        call("POST", profile(), bearer(EMAIL));
        for (String sql : List.of("CREATE TABLE taxido.bad_customer(id integer)",
                "ALTER TABLE taxido.customer_profile ADD bad integer", "DROP TABLE taxido.customer_profile",
                "TRUNCATE taxido.customer_profile", "DELETE FROM taxido.customer_profile",
                "UPDATE taxido.customer_profile SET account_id=account_id", "UPDATE taxido.customer_profile SET id=id",
                "UPDATE taxido.customer_profile SET created_at=created_at", "SELECT * FROM taxido.flyway_schema_history")) {
            assertThatThrownBy(() -> runtime.execute(sql)).isInstanceOf(DataAccessException.class);
        }
        assertThatThrownBy(() -> runtime.update("INSERT INTO taxido.customer_profile VALUES (?, ?, 'A', 'B', ?, 'en', now(), now())",
                UUID.randomUUID(), account, PHONE)).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> runtime.update("INSERT INTO taxido.customer_profile VALUES (?, ?, 'A', 'B', ?, 'en', now(), now())",
                UUID.randomUUID(), UUID.randomUUID(), PHONE)).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> runtime.update("UPDATE taxido.customer_profile SET phone_number='invalid'"))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> runtime.update("UPDATE taxido.customer_profile SET first_name=''"))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> runtime.update("UPDATE taxido.customer_profile SET preferred_language='de'"))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void customerStoreFailureUsesSafeJsonAndNoSensitiveDiagnostics() throws Exception {
        String token = bearer(EMAIL);
        doThrow(new DataAccessResourceFailureException("sensitive store diagnostic")).when(repository).findByAccountId(any());
        var response = call("GET", null, token);
        assertThat(response.statusCode()).isEqualTo(503);
        assertThat(tree(response).get("code").asString()).isEqualTo("CUSTOMERS_UNAVAILABLE");
        assertThat(response.body()).doesNotContain("sensitive", EMAIL, PHONE, token, "SQLException");
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void contactDataAndSessionSecretsAreNotLogged(CapturedOutput output) throws Exception {
        String token = bearer(EMAIL);
        call("POST", profile(), token);
        call("PATCH", Map.of("firstName", "PrivateCustomerName"), token);
        assertThat(output.getAll()).doesNotContain(EMAIL, PHONE, token, PASSWORD, "PrivateCustomerName");
    }

    private UUID seed(String email, String role) {
        UUID id = UUID.randomUUID();
        migration.update("INSERT INTO taxido.identity_account VALUES (?, ?, 'ACTIVE', now(), now())", id, email);
        migration.update("INSERT INTO taxido.identity_credentials VALUES (?, ?)", id, passwords.encode(PASSWORD));
        migration.update("INSERT INTO taxido.identity_account_role VALUES (?, ?)", id, role);
        return id;
    }

    private Map<String, String> profile() {
        return Map.of("firstName", "Marek", "lastName", "Novák", "phoneNumber", PHONE);
    }

    private int count() { return runtime.queryForObject("SELECT count(*) FROM taxido.customer_profile", Integer.class); }

    private String bearer(String email) throws Exception {
        var response = send("POST", "/api/v1/auth/login", Map.of("email", email, "password", PASSWORD), null, null, Map.of());
        assertThat(response.statusCode()).isEqualTo(200);
        return tree(response).get("accessToken").asString();
    }

    private void webLogin() throws Exception {
        csrf();
        assertThat(send("POST", "/api/v1/web/auth/login", Map.of("email", EMAIL, "password", PASSWORD),
                jar.get(policy.csrfCookieName()), null, jar).statusCode()).isEqualTo(204);
    }

    private void csrf() throws Exception {
        assertThat(send("GET", "/api/v1/web/auth/csrf", null, null, null, jar).statusCode()).isEqualTo(200);
    }

    private JsonNode tree(HttpResponse<String> response) { return mapper.readTree(response.body()); }

    private HttpResponse<String> call(String method, Object body, String bearer) throws Exception {
        return send(method, PATH, body, null, bearer, new LinkedHashMap<>());
    }

    private HttpResponse<String> send(String method, String path, Object body, String csrf, String bearer,
                                       Map<String, String> cookies) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).timeout(Duration.ofSeconds(20));
        if (!cookies.isEmpty()) builder.header("Cookie", cookies.entrySet().stream().map(entry -> entry.getKey()+"="+entry.getValue())
                .collect(java.util.stream.Collectors.joining("; ")));
        if (csrf!=null) builder.header("X-XSRF-TOKEN", csrf);
        if (bearer!=null) builder.header("Authorization", "Bearer "+bearer);
        if (body!=null) builder.header("Content-Type", "application/json");
        builder.method(method, body==null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)));
        try (var client = HttpClient.newHttpClient()) {
            var response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            for (String header : response.headers().allValues("set-cookie")) {
                var cookie = HttpCookie.parse(header).getFirst();
                if (cookie.getMaxAge()==0) cookies.remove(cookie.getName());
                else cookies.put(cookie.getName(), cookie.getValue());
            }
            return response;
        }
    }
}
