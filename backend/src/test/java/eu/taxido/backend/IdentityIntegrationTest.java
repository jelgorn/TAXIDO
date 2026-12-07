package eu.taxido.backend;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

import eu.taxido.backend.identity.infrastructure.IdentityEmailDispatcher;
import eu.taxido.backend.identity.infrastructure.TokenSecrets;
import eu.taxido.backend.identity.infrastructure.VerificationCodes;
import jakarta.mail.internet.MimeMessage;
import eu.taxido.backend.identity.repository.IdentityRepository;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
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
import static org.mockito.Mockito.doReturn;

@Testcontainers
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles("test")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class IdentityIntegrationTest {

    private static final String PASSWORD = "Stage2A-test-password-with-length";
    private static final String APP_PASSWORD = UUID.randomUUID().toString();
    private static final String MIGRATION_PASSWORD = UUID.randomUUID().toString();

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgisTestContainer()
            .withDatabaseName("taxido_identity_test").withUsername("test_bootstrap")
            .withPassword(UUID.randomUUID().toString())
            .withEnv("TAXIDO_DB_APP_PASSWORD", APP_PASSWORD)
            .withEnv("TAXIDO_DB_MIGRATION_PASSWORD", MIGRATION_PASSWORD)
            .withCopyFileToContainer(MountableFile.forHostPath(
                    Path.of("docker/postgres/00-bootstrap.sh").toAbsolutePath()),
                    "/docker-entrypoint-initdb.d/00-bootstrap.sh")
            .withCopyFileToContainer(MountableFile.forHostPath(
                    Path.of("docker/postgres/bootstrap.sql").toAbsolutePath()), "/opt/taxido/bootstrap.sql");

    @Container
    static final GenericContainer<?> MAILPIT = new GenericContainer<>("axllent/mailpit:v1.32.0")
            .withExposedPorts(1025, 8025).waitingFor(Wait.forHttp("/readyz").forPort(8025));

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), "taxido_migration", MIGRATION_PASSWORD)
                .defaultSchema("taxido").schemas("taxido").createSchemas(false).cleanDisabled(true)
                .load().migrate();
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.password", () -> APP_PASSWORD);
        registry.add("spring.mail.host", MAILPIT::getHost);
        registry.add("spring.mail.port", () -> MAILPIT.getMappedPort(1025));
        registry.add("taxido.identity.delivery-enabled", () -> false);
    }

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PasswordEncoder passwords;
    @Autowired
    private TokenSecrets tokens;
    @Autowired
    private IdentityEmailDispatcher dispatcher;
    @Autowired
    private ObjectMapper mapper;
    @MockitoSpyBean
    private JavaMailSender mail;
    @MockitoSpyBean
    private IdentityRepository repository;
    @MockitoSpyBean private VerificationCodes codes;
    @Autowired private org.springframework.transaction.support.TransactionTemplate transactions;
    @LocalServerPort
    private int port;

    private JdbcTemplate migrationJdbc;

    @BeforeEach
    void resetIsolatedDatabaseAndMailbox() throws Exception {
        migrationJdbc = new JdbcTemplate(new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(), "taxido_migration", MIGRATION_PASSWORD));
        migrationJdbc.execute("TRUNCATE taxido.identity_account CASCADE");
        migrationJdbc.execute("TRUNCATE taxido.identity_rate_limit");
        assertThat(mailRequest("DELETE", "/api/v1/messages").statusCode()).isEqualTo(200);
    }

    @Test
    void registrationNormalizesIdentityAndHashesPasswordWithoutLeakingSecrets() throws Exception {
        var response = register("  Customer@Example.test  ");
        assertThat(response.statusCode()).isEqualTo(202);
        assertThat(response.body()).doesNotContain(PASSWORD, "token", "accountId", "hash");
        assertThat(jdbc.queryForObject("SELECT email_normalized FROM taxido.identity_account", String.class))
                .isEqualTo("customer@example.test");
        String hash = jdbc.queryForObject("SELECT password_hash FROM taxido.identity_credentials", String.class);
        assertThat(hash).startsWith("{pbkdf2@SpringSecurity_v5_8}").isNotEqualTo(PASSWORD);
        assertThat(passwords.matches(PASSWORD, hash)).isTrue();
        assertThat(jdbc.queryForObject("SELECT role FROM taxido.identity_account_role", String.class))
                .isEqualTo("CUSTOMER");
    }

    @Test
    void duplicateRegistrationHasSameResponseAndNeverReplacesCredentials() throws Exception {
        var first = register("duplicate@example.test");
        var duplicate = post("/register", Map.of("email", "DUPLICATE@example.test",
                "password", "Another-long-test-password"), null);
        assertThat(duplicate.statusCode()).isEqualTo(202);
        assertThat(duplicate.body()).isEqualTo(first.body());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM taxido.identity_account", Integer.class)).isEqualTo(1);
        assertThat(passwords.matches(PASSWORD, jdbc.queryForObject(
                "SELECT password_hash FROM taxido.identity_credentials", String.class))).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "{\"email\":\"invalid\",\"password\":\"long-enough-password\"}",
            "{\"email\":\"valid@example.test\",\"password\":\"short\"}",
            "{\"password\":\"long-enough-password\"}",
            "{\"email\":\"valid@example.test\"}",
            "{\"email\":\"valid@example.test\",\"password\":\"long-enough-password\",\"role\":\"ADMIN\"}",
            "{\"email\":\"valid@example.test\",\"password\":\"long-enough-password\",\"roles\":[\"DRIVER\"]}",
            "{not-json}"
    })
    void invalidInputAndClientRolesAreRejected(String json) throws Exception {
        var response = request("POST", "/api/v1/auth/register", json, null);
        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(tree(response).get("code").asString()).isEqualTo("INVALID_REQUEST");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM taxido.identity_account", Integer.class)).isZero();
        assertThat(response.body()).doesNotContain("password_hash", "SQLException", "long-enough-password");
    }

    @Test
    void passwordsAreSaltedAndLongUnicodePasswordsAreNotTruncated() throws Exception {
        String longPassword = "ž".repeat(60);
        assertThat(post("/register", Map.of("email", "unicode@example.test", "password", longPassword), null)
                .statusCode()).isEqualTo(202);
        String token = deliverToken();
        assertThat(verify("unicode@example.test", token).statusCode()).isEqualTo(204);
        assertThat(post("/login", Map.of("email", "unicode@example.test", "password", longPassword), null)
                .statusCode()).isEqualTo(200);
        assertThat(post("/login", Map.of("email", "unicode@example.test", "password", "ž".repeat(59) + "x"), null)
                .statusCode()).isEqualTo(401);
        register("second@example.test");
        register("third@example.test");
        var hashes = jdbc.queryForList("SELECT password_hash FROM taxido.identity_credentials "
                + "WHERE account_id IN (SELECT id FROM taxido.identity_account WHERE email_normalized "
                + "IN ('second@example.test', 'third@example.test'))", String.class);
        assertThat(hashes).hasSize(2).doesNotHaveDuplicates();
    }

    @Test
    void unknownUnverifiedAndWrongPasswordUseSameLoginError() throws Exception {
        register("pending@example.test");
        var pending = login("pending@example.test", PASSWORD);
        var unknown = login("unknown@example.test", PASSWORD);
        var wrong = login("pending@example.test", "Wrong-but-long-password");
        assertThat(List.of(pending.statusCode(), unknown.statusCode(), wrong.statusCode())).containsOnly(401);
        assertThat(pending.body()).isEqualTo(unknown.body()).isEqualTo(wrong.body());
    }

    @Test
    void emailIsDeliveredOnlyToMailpitAndTokenIsHashedAndSingleUse() throws Exception {
        register("verify@example.test");
        String token = deliverToken();
        byte[] hash = jdbc.queryForObject("SELECT token_hash FROM taxido.identity_email_verification", byte[].class);
        UUID account=jdbc.queryForObject("SELECT id FROM taxido.identity_account",UUID.class);
        UUID challenge=jdbc.queryForObject("SELECT id FROM taxido.identity_email_verification",UUID.class);
        assertThat(hash).isEqualTo(codes.hash(account,challenge,token)).isNotEqualTo(tokens.hash(token));
        assertThat(jdbc.queryForObject("SELECT extract(epoch FROM expires_at-issued_at)::integer FROM taxido.identity_email_verification",Integer.class)).isEqualTo(600);
        assertThat(verify("verify@example.test", token).statusCode()).isEqualTo(204);
        assertThat(verify("verify@example.test", token).statusCode()).isEqualTo(400);
        assertThat(jdbc.queryForObject("SELECT consumed_at IS NOT NULL FROM taxido.identity_email_verification",
                Boolean.class)).isTrue();
        assertThat(jdbc.queryForObject("SELECT state FROM taxido.identity_account", String.class)).isEqualTo("ACTIVE");
    }

    @Test
    void expiredVerificationIsRejectedAndRegistrationCanQueueANewChallenge() throws Exception {
        register("expired@example.test");
        String oldToken = deliverToken();
        migrationJdbc.update("UPDATE taxido.identity_email_verification SET created_at=now()-interval '2 hours',issued_at=now()-interval '70 minutes', "
                + "expires_at=now()-interval '1 hour',window_expires_at=now()-interval '1 minute'");
        assertThat(verify("expired@example.test", oldToken).statusCode()).isEqualTo(400);
        assertThat(register("expired@example.test").statusCode()).isEqualTo(202);
        String newToken = deliverToken();
        assertThat(newToken).isNotEqualTo(oldToken);
        assertThat(verify("expired@example.test", oldToken).statusCode()).isEqualTo(400);
        assertThat(verify("expired@example.test", newToken).statusCode()).isEqualTo(204);
    }

    @Test
    void verificationAttemptsPersistAndCannotBeResetByReregistration() throws Exception {
        register("attempts@example.test");
        String token = deliverToken();
        for (int attempt = 0; attempt < 5; attempt++) {
            assertThat(verify("attempts@example.test", token.equals("000000") ? "999999" : "000000").statusCode()).isEqualTo(400);
        }
        register("attempts@example.test");
        assertThat(verify("attempts@example.test", token).statusCode()).isEqualTo(429);
        assertThat(jdbc.queryForObject("SELECT failed_attempts FROM taxido.identity_email_verification", Integer.class))
                .isEqualTo(5);
        assertThat(dispatcher.deliverNext()).isFalse();
    }

    @Test
    void resendHasCooldownAndRotatesTheToken() throws Exception {
        register("resend@example.test");
        String first = deliverToken();
        register("resend@example.test");
        assertThat(dispatcher.deliverNext()).isFalse();
        migrationJdbc.update("UPDATE taxido.identity_email_verification SET last_requested_at=now()-interval '61 seconds',issued_at=now()-interval '61 seconds',expires_at=now()+interval '539 seconds'");
        assertThat(post("/verification/resend",Map.of("email","resend@example.test"),null).statusCode()).isEqualTo(202);
        String second = deliverToken();
        assertThat(verify("resend@example.test", first).statusCode()).isEqualTo(400);
        assertThat(verify("resend@example.test", second).statusCode()).isEqualTo(204);
    }

    @Test
    void failedMailIsRetriedOnlyThreeTimesAndNeverStoresPlaintext() throws Exception {
        register("mail-failure@example.test");
        doThrow(new MailSendException("simulated SMTP outage")).when(mail).send(any(MimeMessage.class));
        for (int attempt = 0; attempt < 3; attempt++) {
            assertThat(dispatcher.deliverNext()).isTrue();
            migrationJdbc.update("UPDATE taxido.identity_email_verification SET next_attempt_at = now() - interval '1 second'");
        }
        assertThat(dispatcher.deliverNext()).isFalse();
        assertThat(jdbc.queryForObject("SELECT send_attempts FROM taxido.identity_email_verification", Integer.class))
                .isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT octet_length(token_hash) FROM taxido.identity_email_verification", Integer.class))
                .isEqualTo(32);
    }

    @Test
    void verifiedDuplicateDoesNotSendMoreMail() throws Exception {
        verifiedAccount("active@example.test");
        var duplicate = register("active@example.test");
        assertThat(duplicate.statusCode()).isEqualTo(202);
        assertThat(dispatcher.deliverNext()).isFalse();
    }

    @Test
    void loginCreatesHashedShortSessionAndMeShowsOnlyOwnIdentity() throws Exception {
        verifiedAccount("me@example.test");
        var response = login("ME@example.test", PASSWORD);
        assertThat(response.statusCode()).isEqualTo(200);
        String token = tree(response).get("accessToken").asString();
        assertThat(token).matches("[A-Za-z0-9_-]{43}");
        assertThat(response.headers().firstValue("cache-control")).contains("no-store");
        assertThat(response.headers().allValues("set-cookie")).isEmpty();
        assertThat(jdbc.queryForObject("SELECT token_hash FROM taxido.identity_session", byte[].class))
                .isEqualTo(tokens.hash(token));
        assertThat(jdbc.queryForObject("SELECT extract(epoch FROM expires_at - created_at)::integer "
                + "FROM taxido.identity_session", Integer.class)).isEqualTo(900);
        var me = request("GET", "/api/v1/auth/me?accountId=" + UUID.randomUUID(), null, token);
        assertThat(me.statusCode()).isEqualTo(200);
        assertThat(tree(me).get("email").asString()).isEqualTo("me@example.test");
        assertThat(tree(me).get("roles").get(0).asString()).isEqualTo("CUSTOMER");
        assertThat(me.body()).doesNotContain(token, "password", "hash", "sessionId");
    }

    @Test
    void everyLoginIssuesNewSessionAndLogoutRevokesOnlyTheCurrentOne() throws Exception {
        verifiedAccount("logout@example.test");
        String first = accessToken("logout@example.test");
        String second = accessToken("logout@example.test");
        assertThat(first).isNotEqualTo(second);
        assertThat(post("/logout", null, first).statusCode()).isEqualTo(204);
        assertThat(request("GET", "/api/v1/auth/me", null, first).statusCode()).isEqualTo(401);
        assertThat(request("GET", "/api/v1/auth/me", null, second).statusCode()).isEqualTo(200);
    }

    @Test
    void expiredSessionIsRejected() throws Exception {
        verifiedAccount("expired-session@example.test");
        String token = accessToken("expired-session@example.test");
        migrationJdbc.update("UPDATE taxido.identity_session SET created_at = now() - interval '2 hours', "
                + "expires_at = now() - interval '1 hour'");
        assertThat(request("GET", "/api/v1/auth/me", null, token).statusCode()).isEqualTo(401);
    }

    @Test
    void disabledAccountCannotLoginOrContinueAnExistingSession() throws Exception {
        verifiedAccount("disabled@example.test");
        String token = accessToken("disabled@example.test");
        migrationJdbc.update("UPDATE taxido.identity_account SET state = 'DISABLED'");
        assertThat(login("disabled@example.test", PASSWORD).statusCode()).isEqualTo(401);
        assertThat(request("GET", "/api/v1/auth/me", null, token).statusCode()).isEqualTo(401);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "not-a-token", "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"})
    void missingMalformedAndUnknownSessionsAreRejected(String token) throws Exception {
        var response = request("GET", "/api/v1/auth/me", null, token.isEmpty() ? null : token);
        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(tree(response).get("code").asString()).isEqualTo("UNAUTHENTICATED");
        assertThat(response.headers().allValues("set-cookie")).isEmpty();
    }

    @Test
    void cookiesAndQueryParametersCannotAuthenticateOrFixSessions() throws Exception {
        verifiedAccount("cookie@example.test");
        String token = accessToken("cookie@example.test");
        try (var client = HttpClient.newHttpClient()) {
            var response = client.send(HttpRequest.newBuilder(URI.create(base() + "/api/v1/auth/me?access_token=" + token))
                    .header("Cookie", "JSESSIONID=" + token + "; TAXIDO_SESSION=" + token).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(401);
            assertThat(response.headers().allValues("set-cookie")).isEmpty();
        }
    }

    @Test
    void ambiguousAuthorizationHeadersAreRejected() throws Exception {
        verifiedAccount("headers@example.test");
        String token = accessToken("headers@example.test");
        try (var client = HttpClient.newHttpClient()) {
            var response = client.send(HttpRequest.newBuilder(URI.create(base() + "/api/v1/auth/me"))
                    .header("Authorization", "Bearer " + token).header("Authorization", "Bearer " + token)
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(401);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/v1/admin/accounts", "/api/v1/driver/me", "/api/v1/bookings", "/actuator/env"})
    void customerApiAccessMatchesRoleAndImplementedEndpoints(String path) throws Exception {
        verifiedAccount("rbac@example.test");
        var response = request("GET", path, null, accessToken("rbac@example.test"));
        if (path.equals("/api/v1/bookings")) {
            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(response.headers().firstValue("cache-control")).contains("no-store");
            assertThat(tree(response).get("items").isArray()).isTrue();
            assertThat(tree(response).get("items").size()).isZero();
            assertThat(tree(response).get("nextCursor").isNull()).isTrue();
        } else {
            assertThat(response.statusCode()).isEqualTo(403);
        }
    }

    @Test
    void rolesAreLoadedFromServerForEveryRequest() throws Exception {
        verifiedAccount("roles@example.test");
        String token = accessToken("roles@example.test");
        migrationJdbc.update("INSERT INTO taxido.identity_account_role "
                + "SELECT id, 'ADMIN' FROM taxido.identity_account");
        var me = request("GET", "/api/v1/auth/me", null, token);
        assertThat(me.statusCode()).isEqualTo(200);
        assertThat(me.body()).contains("ADMIN", "CUSTOMER");
        // No admin controller exists; passing RBAC reaches the normal 404 instead of 403.
        assertThat(request("GET", "/api/v1/admin/accounts", null, token).statusCode()).isEqualTo(404);
        migrationJdbc.update("DELETE FROM taxido.identity_account_role WHERE role = 'ADMIN'");
        assertThat(request("GET", "/api/v1/admin/accounts", null, token).statusCode()).isEqualTo(403);
    }

    @Test
    void loginBruteForceLimitAlsoAppliesToNonexistentAccounts() throws Exception {
        for (int i = 0; i < 5; i++) {
            assertThat(login("missing@example.test", PASSWORD).statusCode()).isEqualTo(401);
        }
        var limited = login("missing@example.test", PASSWORD);
        assertThat(limited.statusCode()).isEqualTo(429);
        assertThat(tree(limited).get("code").asString()).isEqualTo("RATE_LIMITED");
        assertThat(limited.headers().firstValue("retry-after")).isPresent();
    }

    @Test
    void registrationCannotBeRepeatedWithoutBound() throws Exception {
        for (int i = 0; i < 3; i++) {
            assertThat(register("limited@example.test").statusCode()).isEqualTo(202);
        }
        assertThat(register("limited@example.test").statusCode()).isEqualTo(429);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM taxido.identity_account", Integer.class)).isEqualTo(1);
    }

    @Test
    void ipLimitCannotBeBypassedBySpoofingForwardedHeaders() throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            for (int i = 0; i < 31; i++) {
                var request = HttpRequest.newBuilder(URI.create(base() + "/api/v1/auth/login"))
                        .header("Content-Type", "application/json")
                        .header("X-Forwarded-For", "203.0.113." + (i + 1))
                        .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(
                                Map.of("email", "missing" + i + "@example.test", "password", PASSWORD)))).build();
                var response = client.send(request, HttpResponse.BodyHandlers.ofString());
                assertThat(response.statusCode()).isEqualTo(i < 30 ? 401 : 429);
            }
        }
    }

    @Test
    void concurrentVerificationConsumesTokenExactlyOnce() throws Exception {
        register("race@example.test");
        String token = deliverToken();
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> { start.await(); return verify("race@example.test", token).statusCode(); });
            var second = executor.submit(() -> { start.await(); return verify("race@example.test", token).statusCode(); });
            start.countDown();
            assertThat(List.of(first.get(), second.get())).containsExactlyInAnyOrder(204, 400);
        }
    }

    @Test
    void concurrentRegistrationCreatesOnlyOneIdentity() throws Exception {
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> { start.await(); return register("race-register@example.test").statusCode(); });
            var second = executor.submit(() -> { start.await(); return register("race-register@example.test").statusCode(); });
            start.countDown();
            assertThat(List.of(first.get(), second.get())).containsOnly(202);
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM taxido.identity_account", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM taxido.identity_email_verification", Integer.class)).isEqualTo(1);
    }

    @Test
    void runtimeHasOnlyRequiredIdentityDmlAndNoDdl() {
        assertThatThrownBy(() -> jdbc.update("UPDATE taxido.identity_account_role SET role = 'ADMIN'"))
                .hasRootCauseInstanceOf(java.sql.SQLException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE taxido.identity_credentials SET account_id = account_id"))
                .hasRootCauseInstanceOf(java.sql.SQLException.class);
        assertThatThrownBy(() -> jdbc.execute("ALTER TABLE taxido.identity_account ADD COLUMN forbidden integer"))
                .hasRootCauseInstanceOf(java.sql.SQLException.class);
        assertThatThrownBy(() -> jdbc.execute("DROP TABLE taxido.identity_session"))
                .hasRootCauseInstanceOf(java.sql.SQLException.class);
    }

    @Test
    void identityStoreFailureIsClosedAndUsesSafeUniformError() throws Exception {
        doThrow(new DataAccessResourceFailureException("sensitive technical details"))
                .when(repository).authenticate(any(byte[].class), any(java.time.Instant.class));
        String token = tokens.generate();
        var response = request("GET", "/api/v1/auth/me", null, token);
        assertThat(response.statusCode()).isEqualTo(503);
        assertThat(tree(response).get("code").asString()).isEqualTo("IDENTITY_UNAVAILABLE");
        assertThat(response.body()).doesNotContain(token, "sensitive", "SQLException");
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void passwordsAndVerificationAndSessionTokensAreNotLogged(CapturedOutput output) throws Exception {
        register("logs@example.test");
        String verification = deliverToken();
        assertThat(verify("logs@example.test", verification).statusCode()).isEqualTo(204);
        String session = accessToken("logs@example.test");
        assertThat(post("/logout", null, session).statusCode()).isEqualTo(204);
        assertThat(output.getAll()).doesNotContain(PASSWORD, verification, session);
    }

    private void verifiedAccount(String email) throws Exception {
        assertThat(register(email).statusCode()).isEqualTo(202);
        assertThat(verify(email, deliverToken()).statusCode()).isEqualTo(204);
    }

    @Test void leadingZerosArePreservedAndVerificationDoesNotIssueAnySession() throws Exception {
        doReturn("004281").when(codes).generate();
        register("zeros@example.test");
        assertThat(deliverToken()).isEqualTo("004281");
        var response=verify("zeros@example.test","004281");
        assertThat(response.statusCode()).isEqualTo(204);
        assertThat(response.headers().allValues("set-cookie")).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM taxido.identity_session",Integer.class)).isZero();
        assertThat(jdbc.queryForList("SELECT role FROM taxido.identity_account_role",String.class)).containsExactly("CUSTOMER");
    }

    @Test void resendAndRegistrationShareBudgetsAndDoNotResetWrongAttemptsOrPassword() throws Exception {
        register("shared@example.test"); String first=deliverToken();
        String wrong=first.equals("000000") ? "999999" : "000000";
        assertThat(verify("shared@example.test",wrong).statusCode()).isEqualTo(400);
        migrationJdbc.update("UPDATE taxido.identity_email_verification SET last_requested_at=now()-interval '61 seconds',issued_at=now()-interval '61 seconds',expires_at=now()+interval '539 seconds'");
        assertThat(post("/verification/resend",Map.of("email","shared@example.test"),null).statusCode()).isEqualTo(202);
        // Resend immediately invalidates the old proof before a worker sends the replacement.
        assertThat(verify("shared@example.test",first).statusCode()).isEqualTo(400);
        String second=deliverToken(); assertThat(second).isNotEqualTo(first);
        assertThat(jdbc.queryForObject("SELECT failed_attempts FROM taxido.identity_email_verification",Integer.class)).isEqualTo(1);
        assertThat(post("/register",Map.of("email","shared@example.test","password","a-different-long-password"),null).statusCode()).isEqualTo(202);
        assertThat(post("/verification/resend",Map.of("email","shared@example.test"),null).statusCode()).isEqualTo(429);
        assertThat(passwords.matches(PASSWORD,jdbc.queryForObject("SELECT password_hash FROM taxido.identity_credentials",String.class))).isTrue();
        assertThat(verify("shared@example.test",second).statusCode()).isEqualTo(204);
    }

    @Test void staleSmtpAcknowledgementCannotCancelQueuedResendOrExtendItsCode() throws Exception {
        register("stale-mail@example.test");
        var old=transactions.execute(status -> repository.claimDelivery(codes,java.time.Instant.now()).orElseThrow());
        migrationJdbc.update("UPDATE taxido.identity_email_verification SET last_requested_at=now()-interval '61 seconds',issued_at=now()-interval '61 seconds',expires_at=now()+interval '539 seconds'");
        post("/verification/resend",Map.of("email","stale-mail@example.test"),null);
        repository.confirmDelivery(old.challengeId(),old.hash(),java.time.Instant.now());
        assertThat(jdbc.queryForObject("SELECT next_attempt_at IS NOT NULL AND issued_at IS NULL FROM taxido.identity_email_verification",Boolean.class)).isTrue();
        String fresh=deliverToken();
        assertThat(verify("stale-mail@example.test",old.code()).statusCode()).isEqualTo(400);
        assertThat(verify("stale-mail@example.test",fresh).statusCode()).isEqualTo(204);
    }

    @Test void disabledPendingAccountAndLegacyTokenRequestCannotActivateOrSendMail() throws Exception {
        register("disabled-pending@example.test"); String code=deliverToken();
        migrationJdbc.update("UPDATE taxido.identity_account SET state='DISABLED'");
        assertThat(verify("disabled-pending@example.test",code).statusCode()).isEqualTo(400);
        assertThat(post("/verify-email",Map.of("email","disabled-pending@example.test","token",tokens.generate()),null).statusCode()).isEqualTo(400);
        var unknown=post("/verification/resend",Map.of("email","unknown@example.test"),null);
        var disabled=post("/verification/resend",Map.of("email","disabled-pending@example.test"),null);
        assertThat(disabled.statusCode()).isEqualTo(202); assertThat(disabled.body()).isEqualTo(unknown.body());
        assertThat(dispatcher.deliverNext()).isFalse();
        assertThat(jdbc.queryForObject("SELECT state FROM taxido.identity_account",String.class)).isEqualTo("DISABLED");
    }

    @Test void v21UpgradeInvalidatesLegacyChallengesWithoutChangingAccountsPasswordsOrRoles() {
        try(var db=new PostgisTestContainer().withDatabaseName("taxido_otp_upgrade_test").withUsername("test_bootstrap")
                .withPassword(UUID.randomUUID().toString()).withEnv("TAXIDO_DB_APP_PASSWORD",APP_PASSWORD).withEnv("TAXIDO_DB_MIGRATION_PASSWORD",MIGRATION_PASSWORD)
                .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/00-bootstrap.sh").toAbsolutePath()),"/docker-entrypoint-initdb.d/00-bootstrap.sh")
                .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/bootstrap.sql").toAbsolutePath()),"/opt/taxido/bootstrap.sql")) {
            db.start();
            Flyway.configure().dataSource(db.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD).defaultSchema("taxido").createSchemas(false).target("21").load().migrate();
            var owner=new JdbcTemplate(new DriverManagerDataSource(db.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD));
            UUID id=UUID.randomUUID(); String hash=passwords.encode(PASSWORD);
            owner.update("INSERT INTO taxido.identity_account(id,email_normalized,state,created_at) VALUES (?,?,'PENDING_VERIFICATION',now())",id,"upgrade-otp@example.test");
            owner.update("INSERT INTO taxido.identity_credentials VALUES (?,?)",id,hash);
            owner.update("INSERT INTO taxido.identity_account_role VALUES (?,'CUSTOMER')",id);
            owner.update("INSERT INTO taxido.identity_email_verification(id,account_id,token_hash,created_at,expires_at,next_attempt_at) VALUES (?,?,?,now(),now()+interval '15 minutes',now())",UUID.randomUUID(),id,tokens.hash(tokens.generate()));
            var latest=Flyway.configure().dataSource(db.getJdbcUrl(),"taxido_migration",MIGRATION_PASSWORD).defaultSchema("taxido").createSchemas(false).load();
            assertThat(latest.migrate().migrationsExecuted).isEqualTo(39); assertThat(latest.migrate().migrationsExecuted).isZero(); latest.validate();
            assertThat(owner.queryForObject("SELECT count(*) FROM taxido.identity_email_verification",Integer.class)).isZero();
            assertThat(owner.queryForObject("SELECT password_hash FROM taxido.identity_credentials",String.class)).isEqualTo(hash);
            assertThat(owner.queryForObject("SELECT role FROM taxido.identity_account_role",String.class)).isEqualTo("CUSTOMER");
            var app=new JdbcTemplate(new DriverManagerDataSource(db.getJdbcUrl(),"taxido_app",APP_PASSWORD));
            assertThatThrownBy(()->app.update("UPDATE taxido.identity_email_verification SET account_id=account_id")).isInstanceOf(org.springframework.dao.DataAccessException.class);
            assertThatThrownBy(()->app.update("INSERT INTO taxido.identity_account_role VALUES (?,'ADMIN')",id)).isInstanceOf(org.springframework.dao.DataAccessException.class);
        }
    }

    private String deliverToken() throws Exception {
        assertThat(dispatcher.deliverNext()).isTrue();
        var response = mailRequest("GET", "/api/v1/message/latest");
        assertThat(response.statusCode()).isEqualTo(200);
        String text = tree(response).get("Text").asString();
        var match = Pattern.compile("(?m)^([0-9]{6})\\r?$").matcher(text);
        assertThat(match.find()).isTrue();
        return match.group(1);
    }

    private HttpResponse<String> register(String email) throws Exception {
        return post("/register", Map.of("email", email, "password", PASSWORD), null);
    }

    private HttpResponse<String> verify(String email, String token) throws Exception {
        return post("/verify-email", Map.of("email", email, "code", token), null);
    }

    @Test
    void customerCanResumeVerificationOnlyAfterPasswordProofWithoutCreatingSession() throws Exception {
        post("/register", Map.of("email", "pending-resume@example.test", "password", PASSWORD), null);
        var body = Map.of("email", "pending-resume@example.test", "password", PASSWORD, "resumeVerification", true);
        var response = post("/login", body, null);
        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(response.body()).contains("EMAIL_VERIFICATION_REQUIRED").doesNotContain(PASSWORD, "accessToken", "refreshToken");
        assertThat(login("pending-resume@example.test", PASSWORD).statusCode()).isEqualTo(401);
        assertThat(post("/login", Map.of("email", "pending-resume@example.test", "password", "Wrong-test-password", "resumeVerification", true), null).statusCode()).isEqualTo(401);
        assertThat(post("/login", Map.of("email", "unknown@example.test", "password", PASSWORD, "resumeVerification", true), null).statusCode()).isEqualTo(401);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM taxido.identity_session", Integer.class)).isZero();
    }

    @Test
    void emailCorrectionKeepsAccountAndBudgetAndInvalidatesTheOriginalCode() throws Exception {
        String original="typo@example.test", replacement="corrected@example.test";
        post("/register", Map.of("email", original, "password", PASSWORD), null);
        String oldCode = deliverToken();
        var id = jdbc.queryForObject("SELECT id FROM taxido.identity_account WHERE email_normalized=?", UUID.class, original);
        var request = Map.of("email", original, "password", PASSWORD, "newEmail", replacement);
        assertThat(post("/verification/change-email", Map.of("email", original, "password", "Wrong-test-password", "newEmail", replacement), null).statusCode()).isEqualTo(202);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM taxido.identity_account WHERE email_normalized=?", Integer.class, original)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM taxido.identity_account WHERE email_normalized=?", Integer.class, replacement)).isZero();
        assertThat(post("/verification/change-email", request, null).statusCode()).isEqualTo(202);
        assertThat(jdbc.queryForObject("SELECT id FROM taxido.identity_account WHERE email_normalized=?", UUID.class, replacement)).isEqualTo(id);
        assertThat(jdbc.queryForObject("SELECT send_attempts FROM taxido.identity_email_verification WHERE account_id=?", Integer.class, id)).isEqualTo(1);
        assertThat(post("/verify-email", Map.of("email", replacement, "code", oldCode), null).statusCode()).isEqualTo(400);
        assertThat(dispatcher.deliverNext()).isFalse();
        migrationJdbc.update("UPDATE taxido.identity_email_verification SET next_attempt_at=now()-interval '1 second' WHERE account_id=?", id);
        String newCode=deliverToken();
        assertThat(newCode).isNotEqualTo(oldCode);
        assertThat(post("/verify-email", Map.of("email", replacement, "code", newCode), null).statusCode()).isEqualTo(204);
        assertThat(login(replacement,PASSWORD).statusCode()).isEqualTo(200);
        assertThat(post("/verification/change-email", Map.of("email", replacement,"password",PASSWORD,"newEmail",original), null).statusCode()).isEqualTo(202);
        assertThat(jdbc.queryForObject("SELECT email_normalized FROM taxido.identity_account WHERE id=?", String.class, id)).isEqualTo(replacement);
    }

    private HttpResponse<String> login(String email, String password) throws Exception {
        return post("/login", Map.of("email", email, "password", password), null);
    }

    private String accessToken(String email) throws Exception {
        var response = login(email, PASSWORD);
        assertThat(response.statusCode()).isEqualTo(200);
        return tree(response).get("accessToken").asString();
    }

    private HttpResponse<String> post(String path, Object body, String token) throws Exception {
        return request("POST", "/api/v1/auth" + path,
                body == null ? null : mapper.writeValueAsString(body), token);
    }

    private HttpResponse<String> request(String method, String path, String json, String token) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create(base() + path)).timeout(Duration.ofSeconds(30));
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        if (json != null) {
            builder.header("Content-Type", "application/json");
        }
        builder.method(method, json == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(json));
        try (var client = HttpClient.newHttpClient()) {
            return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        }
    }

    private HttpResponse<String> mailRequest(String method, String path) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://" + MAILPIT.getHost() + ":"
                + MAILPIT.getMappedPort(8025) + path)).method(method, HttpRequest.BodyPublishers.noBody());
        try (var client = HttpClient.newHttpClient()) {
            return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        }
    }

    private JsonNode tree(HttpResponse<String> response) {
        return mapper.readTree(response.body());
    }

    private String base() {
        return "http://127.0.0.1:" + port;
    }
}
