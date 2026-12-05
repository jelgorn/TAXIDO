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
import java.util.regex.Pattern;

import eu.taxido.backend.identity.infrastructure.IdentityEmailDispatcher;
import eu.taxido.backend.identity.infrastructure.TokenSecrets;
import eu.taxido.backend.identity.infrastructure.WebCookiePolicy;
import eu.taxido.backend.identity.repository.PasswordResetRepository;
import eu.taxido.backend.identity.repository.RefreshSessionRepository;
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
import org.springframework.mail.MailSendException;
import jakarta.mail.internet.MimeMessage;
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
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

@Testcontainers
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles("test")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PasswordResetIntegrationTest {

    private static final String EMAIL = "recovery@example.test";
    private static final String PASSWORD = "Original-recovery-test-password";
    private static final String NEW_PASSWORD = "Changed-recovery-test-password";
    private static final String APP_PASSWORD = UUID.randomUUID().toString();
    private static final String MIGRATION_PASSWORD = UUID.randomUUID().toString();

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgisTestContainer()
            .withDatabaseName("taxido_reset_test").withUsername("test_bootstrap")
            .withPassword(UUID.randomUUID().toString())
            .withEnv("TAXIDO_DB_APP_PASSWORD", APP_PASSWORD)
            .withEnv("TAXIDO_DB_MIGRATION_PASSWORD", MIGRATION_PASSWORD)
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/00-bootstrap.sh").toAbsolutePath()),
                    "/docker-entrypoint-initdb.d/00-bootstrap.sh")
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/bootstrap.sql").toAbsolutePath()),
                    "/opt/taxido/bootstrap.sql");

    @Container
    static final GenericContainer<?> MAILPIT = new GenericContainer<>("axllent/mailpit:v1.32.0")
            .withExposedPorts(1025, 8025).waitingFor(Wait.forHttp("/readyz").forPort(8025));

    private static Flyway flyway;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), "taxido_migration", MIGRATION_PASSWORD)
                .defaultSchema("taxido").createSchemas(false).target("3").load().migrate();
        flyway = Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), "taxido_migration", MIGRATION_PASSWORD)
                .defaultSchema("taxido").createSchemas(false).cleanDisabled(true).load();
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(55);
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.password", () -> APP_PASSWORD);
        registry.add("spring.mail.host", MAILPIT::getHost);
        registry.add("spring.mail.port", () -> MAILPIT.getMappedPort(1025));
        registry.add("taxido.identity.delivery-enabled", () -> false);
    }

    @Autowired private JdbcTemplate runtime;
    @Autowired private IdentityEmailDispatcher dispatcher;
    @Autowired private TokenSecrets tokens;
    @Autowired private ObjectMapper mapper;
    @Autowired private WebCookiePolicy policy;
    @MockitoSpyBean private PasswordEncoder passwords;
    @MockitoSpyBean private JavaMailSender mail;
    @MockitoSpyBean private PasswordResetRepository resets;
    @MockitoSpyBean private RefreshSessionRepository refresh;
    @LocalServerPort private int port;

    private JdbcTemplate migration;
    private UUID account;
    private final Map<String, String> jar = new LinkedHashMap<>();

    @BeforeEach
    void fixture() throws Exception {
        migration = new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(), "taxido_migration", MIGRATION_PASSWORD));
        // Match cleanup_mobile_push(): acquire push_event before device registrations.
        migration.execute("TRUNCATE taxido.push_event, taxido.identity_account CASCADE");
        migration.execute("TRUNCATE taxido.identity_rate_limit");
        assertThat(mailRequest("DELETE", "/api/v1/messages").statusCode()).isEqualTo(200);
        account = seed(EMAIL, "ACTIVE");
    }

    @Test
    void existingAndUnknownAccountsHaveIdenticalPublicResponse() throws Exception {
        var existing = requestReset(EMAIL);
        var unknown = requestReset("unknown@example.test");
        assertThat(existing.statusCode()).isEqualTo(202);
        assertThat(unknown.statusCode()).isEqualTo(existing.statusCode());
        assertThat(unknown.body()).isEqualTo(existing.body());
        assertThat(existing.headers().firstValue("cache-control")).contains("no-store");
        assertThat(existing.body()).doesNotContain(EMAIL, "token", "accountId");
        assertThat(count("identity_password_reset")).isEqualTo(1);
        assertThat(mailRequest("GET", "/api/v1/message/latest").statusCode()).isEqualTo(404);
    }

    @Test
    void pendingDisabledAndUnknownAccountsDoNotReceiveRecoveryMail() throws Exception {
        seed("pending@example.test", "PENDING_VERIFICATION");
        seed("disabled@example.test", "DISABLED");
        for (String email : List.of("pending@example.test", "disabled@example.test", "unknown@example.test")) {
            assertThat(requestReset(email).statusCode()).isEqualTo(202);
        }
        assertThat(count("identity_password_reset")).isZero();
        assertThat(dispatcher.deliverPasswordReset()).isFalse();
    }

    @Test
    void accountDisabledAfterIssuingTokenCannotBeRecovered() throws Exception {
        String token = deliveredToken();
        migration.update("UPDATE taxido.identity_account SET state='DISABLED' WHERE id=?", account);
        assertThat(confirm(token, NEW_PASSWORD).statusCode()).isEqualTo(400);
        assertThat(passwords.matches(PASSWORD, passwordHash())).isTrue();
        assertThat(count("identity_password_reset_notice")).isZero();
    }

    @Test
    void everyValidRequestPerformsTheSameDummyPasswordWork() throws Exception {
        seed("pending@example.test", "PENDING_VERIFICATION");
        seed("disabled@example.test", "DISABLED");
        for (String email : List.of(EMAIL, "pending@example.test", "disabled@example.test", "unknown@example.test")) {
            requestReset(email);
        }
        verify(passwords, times(4)).matches(anyString(), anyString());
    }

    @Test
    void tokenArrivesOnlyInMailpitAndDatabaseContainsVerifierAndPurpose() throws Exception {
        String token = deliveredToken();
        assertThat(token).matches("[A-Za-z0-9_-]{43}");
        assertThat(runtime.queryForObject("SELECT token_hash FROM taxido.identity_password_reset", byte[].class))
                .isEqualTo(tokens.hash(token));
        assertThat(runtime.queryForObject("SELECT purpose FROM taxido.identity_password_reset", String.class))
                .isEqualTo("PASSWORD_RESET");
        assertThat(runtime.queryForObject("SELECT extract(epoch FROM expires_at-created_at)::integer "
                + "FROM taxido.identity_password_reset", Integer.class)).isEqualTo(900);
        String body = tree(mailRequest("GET", "/api/v1/message/latest")).get("Text").asString();
        assertThat(body).contains("https://sandbox.taxido.eu/nove-heslo#token=").doesNotContain("http://", PASSWORD);
    }

    @Test
    void successfulResetChangesHashAndRequiresFreshLoginWithoutIssuingSession() throws Exception {
        String token = deliveredToken();
        String before = passwordHash();
        var result = confirm(token, NEW_PASSWORD);
        assertThat(result.statusCode()).isEqualTo(204);
        assertThat(result.body()).isEmpty();
        assertThat(result.headers().allValues("set-cookie")).isEmpty();
        assertThat(passwordHash()).startsWith("{pbkdf2@SpringSecurity_v5_8}").isNotEqualTo(before);
        assertThat(passwords.matches(NEW_PASSWORD, passwordHash())).isTrue();
        assertThat(count("identity_session")).isZero();
        assertThat(login(EMAIL, PASSWORD).statusCode()).isEqualTo(401);
        assertThat(login(EMAIL, NEW_PASSWORD).statusCode()).isEqualTo(200);
    }

    @Test
    void confirmationCreatesDurableSafeSecurityNotice() throws Exception {
        String token = deliveredToken();
        assertThat(confirm(token, NEW_PASSWORD).statusCode()).isEqualTo(204);
        assertThat(count("identity_password_reset_notice")).isEqualTo(1);
        assertThat(dispatcher.deliverPasswordChangeNotice()).isTrue();
        var message = tree(mailRequest("GET", "/api/v1/message/latest"));
        assertThat(message.get("Subject").asString()).isEqualTo("TAXIDO – Heslo bolo zmenené");
        assertThat(message.get("Text").asString()).doesNotContain(token, PASSWORD, NEW_PASSWORD, passwordHash());
        assertThat(migration.queryForObject("SELECT delivered_at IS NOT NULL FROM taxido.identity_password_reset_notice",
                Boolean.class)).isTrue();
        assertThat(dispatcher.deliverPasswordChangeNotice()).isFalse();
    }

    @Test
    void expiredTokenFailsWithoutChangingPasswordOrSession() throws Exception {
        var session = tree(login(EMAIL, PASSWORD));
        String token = deliveredToken();
        migration.update("UPDATE taxido.identity_password_reset SET created_at=now()-interval '1 hour', "
                + "expires_at=now()-interval '1 second'");
        String before = passwordHash();
        assertThat(confirm(token, NEW_PASSWORD).statusCode()).isEqualTo(400);
        assertThat(passwordHash()).isEqualTo(before);
        assertThat(me(session).statusCode()).isEqualTo(200);
    }

    @Test
    void unknownTokenAndTokenFromAnotherPurposeAreRejected() throws Exception {
        assertThat(confirm(tokens.generate(), NEW_PASSWORD).statusCode()).isEqualTo(400);
        var session = tree(login(EMAIL, PASSWORD));
        assertThat(confirm(session.get("accessToken").asString(), NEW_PASSWORD).statusCode()).isEqualTo(400);
        assertThat(confirm(session.get("refreshToken").asString(), NEW_PASSWORD).statusCode()).isEqualTo(400);
        assertThat(passwords.matches(PASSWORD, passwordHash())).isTrue();
    }

    @Test
    void tokenIsSingleUseAndReplayCannotChangePasswordAgain() throws Exception {
        String token = deliveredToken();
        assertThat(confirm(token, NEW_PASSWORD).statusCode()).isEqualTo(204);
        assertThat(confirm(token, "Another-valid-test-password").statusCode()).isEqualTo(400);
        assertThat(passwords.matches(NEW_PASSWORD, passwordHash())).isTrue();
        assertThat(count("identity_password_reset_notice")).isEqualTo(1);
    }

    @Test
    void repeatRequestKeepsCurrentTokenExpiryAndDoesNotFloodMailbox() throws Exception {
        String token = deliveredToken();
        var before = migration.queryForMap("SELECT id, expires_at, token_hash FROM taxido.identity_password_reset");
        assertThat(requestReset(EMAIL).statusCode()).isEqualTo(202);
        assertThat(dispatcher.deliverPasswordReset()).isFalse();
        var after = migration.queryForMap("SELECT id, expires_at, token_hash FROM taxido.identity_password_reset");
        assertThat(after.get("id")).isEqualTo(before.get("id"));
        assertThat(after.get("expires_at")).isEqualTo(before.get("expires_at"));
        assertThat((byte[]) after.get("token_hash")).isEqualTo((byte[]) before.get("token_hash"));
        assertThat(confirm(token, NEW_PASSWORD).statusCode()).isEqualTo(204);
    }

    @Test
    void expiredChallengeCanBeReplacedButOldTokenCannotBeUsed() throws Exception {
        String old = deliveredToken();
        migration.update("UPDATE taxido.identity_password_reset SET created_at=now()-interval '1 hour', "
                + "expires_at=now()-interval '1 second'");
        assertThat(requestReset(EMAIL).statusCode()).isEqualTo(202);
        assertThat(dispatcher.deliverPasswordReset()).isTrue();
        String next = latestToken();
        assertThat(next).isNotEqualTo(old);
        assertThat(confirm(old, NEW_PASSWORD).statusCode()).isEqualTo(400);
        assertThat(confirm(next, NEW_PASSWORD).statusCode()).isEqualTo(204);
    }

    @Test
    void samePasswordIsRejectedAndDoesNotConsumeResetOrRevokeSessions() throws Exception {
        var session = tree(login(EMAIL, PASSWORD));
        String token = deliveredToken();
        assertThat(confirm(token, PASSWORD).statusCode()).isEqualTo(400);
        assertThat(migration.queryForObject("SELECT consumed_at IS NULL FROM taxido.identity_password_reset", Boolean.class))
                .isTrue();
        assertThat(me(session).statusCode()).isEqualTo(200);
        assertThat(confirm(token, NEW_PASSWORD).statusCode()).isEqualTo(204);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "short", "           "})
    void invalidPasswordsAreRejectedBySameRegistrationPolicy(String password) throws Exception {
        String token = deliveredToken();
        assertThat(confirm(token, password).statusCode()).isEqualTo(400);
        assertThat(passwords.matches(PASSWORD, passwordHash())).isTrue();
        assertThat(count("identity_password_reset_notice")).isZero();
    }

    @Test
    void tooLongMissingAndUnknownInputsNeverExposeSecrets() throws Exception {
        String token = deliveredToken();
        assertThat(confirm(token, "x".repeat(129)).statusCode()).isEqualTo(400);
        for (Object body : List.of(Map.of("token", token), Map.of("newPassword", NEW_PASSWORD),
                Map.of("token", token, "newPassword", NEW_PASSWORD, "roles", List.of("ADMIN")))) {
            var response = post("/api/v1/auth/password-reset/confirm", body);
            assertThat(response.statusCode()).isEqualTo(400);
            assertThat(response.body()).doesNotContain(token, NEW_PASSWORD, "SQLException", "password_hash");
        }
        assertThat(post("/api/v1/auth/password-reset/request", Map.of("email", "invalid")).statusCode()).isEqualTo(400);
    }

    @Test
    void resetRevokesAllMobileWebAndLegacyAccessAndRefreshFamilies() throws Exception {
        var mobile = tree(login(EMAIL, PASSWORD));
        var second = tree(login(EMAIL, PASSWORD));
        webLogin();
        var previousCookies = new LinkedHashMap<>(jar);
        String oldAccess = tokens.generate();
        migration.update("INSERT INTO taxido.identity_session(id, account_id, token_hash, created_at, expires_at) "
                + "VALUES (?, ?, ?, now(), now()+interval '15 minutes')", UUID.randomUUID(), account, tokens.hash(oldAccess));
        String token = deliveredToken();
        assertThat(confirm(token, NEW_PASSWORD).statusCode()).isEqualTo(204);
        assertThat(migration.queryForObject("SELECT count(*) FROM taxido.identity_session WHERE revoked_at IS NULL", Integer.class))
                .isZero();
        assertThat(migration.queryForObject("SELECT count(*) FROM taxido.identity_refresh_family WHERE revoked_at IS NULL", Integer.class))
                .isZero();
        assertThat(me(mobile).statusCode()).isEqualTo(401);
        assertThat(me(second).statusCode()).isEqualTo(401);
        assertThat(send("GET", "/api/v1/auth/me", null, null, oldAccess, Map.of()).statusCode()).isEqualTo(401);
        assertThat(post("/api/v1/auth/refresh", Map.of("refreshToken", mobile.get("refreshToken").asString())).statusCode())
                .isEqualTo(401);
        csrf();
        assertThat(send("POST", "/api/v1/web/auth/refresh", null, jar.get(policy.csrfCookieName()), null, jar).statusCode())
                .isEqualTo(401);
        assertThat(send("GET", "/api/v1/web/auth/me", null, null, null, previousCookies).statusCode()).isEqualTo(401);
    }

    @Test
    void resetAffectsOnlyTheTokenOwnerNotAnotherAccount() throws Exception {
        seed("other@example.test", "ACTIVE");
        var other = tree(login("other@example.test", PASSWORD));
        String token = deliveredToken();
        assertThat(confirm(token, NEW_PASSWORD).statusCode()).isEqualTo(204);
        assertThat(me(other).statusCode()).isEqualTo(200);
        assertThat(post("/api/v1/auth/refresh", Map.of("refreshToken", other.get("refreshToken").asString())).statusCode())
                .isEqualTo(200);
    }

    @Test
    void emailRateLimitIsTheSameForExistingAndUnknownAccounts() throws Exception {
        for (String email : List.of(EMAIL, "unknown@example.test")) {
            for (int i=0; i<3; i++) assertThat(requestReset(email).statusCode()).isEqualTo(202);
            assertThat(requestReset(email).statusCode()).isEqualTo(429);
        }
        assertThat(count("identity_password_reset")).isEqualTo(1);
        assertThat(migration.queryForObject("SELECT state FROM taxido.identity_account", String.class)).isEqualTo("ACTIVE");
    }

    @Test
    void ipRateLimitBoundsEmailFloodingEvenForDifferentAddresses() throws Exception {
        for (int i=0; i<20; i++) assertThat(requestReset("unknown"+i+"@example.test").statusCode()).isEqualTo(202);
        assertThat(requestReset("overflow@example.test").statusCode()).isEqualTo(429);
        assertThat(count("identity_password_reset")).isZero();
    }

    @Test
    void confirmGuessingIsRateLimitedWithoutLockingTheAccount() throws Exception {
        for (int i=0; i<30; i++) assertThat(confirm(tokens.generate(), NEW_PASSWORD).statusCode()).isEqualTo(400);
        assertThat(confirm(tokens.generate(), NEW_PASSWORD).statusCode()).isEqualTo(429);
        assertThat(login(EMAIL, PASSWORD).statusCode()).isEqualTo(200);
    }

    @Test
    void repeatedSamePasswordExhaustsOnlyTheChallenge() throws Exception {
        String token = deliveredToken();
        for (int i=0; i<5; i++) assertThat(confirm(token, PASSWORD).statusCode()).isEqualTo(400);
        assertThat(confirm(token, NEW_PASSWORD).statusCode()).isEqualTo(400);
        assertThat(migration.queryForObject("SELECT failed_attempts FROM taxido.identity_password_reset", Integer.class)).isEqualTo(5);
        assertThat(login(EMAIL, PASSWORD).statusCode()).isEqualTo(200);
    }

    @Test
    void webResetRequiresCsrfOnRequestAndConfirmationEvenWhenAnonymous() throws Exception {
        assertThat(send("POST", "/api/v1/web/auth/password-reset/request", Map.of("email", EMAIL), null, null, jar).statusCode())
                .isEqualTo(403);
        csrf();
        assertThat(send("POST", "/api/v1/web/auth/password-reset/request", Map.of("email", EMAIL), jar.get(policy.csrfCookieName()), null, jar)
                .statusCode()).isEqualTo(202);
        assertThat(dispatcher.deliverPasswordReset()).isTrue();
        String token = latestToken();
        var body = Map.of("token", token, "newPassword", NEW_PASSWORD);
        assertThat(send("POST", "/api/v1/web/auth/password-reset/confirm", body, null, null, jar).statusCode()).isEqualTo(403);
        assertThat(send("POST", "/api/v1/web/auth/password-reset/confirm", body, "invalid", null, jar).statusCode()).isEqualTo(403);
        assertThat(send("POST", "/api/v1/web/auth/password-reset/confirm", body, jar.get(policy.csrfCookieName()), null, jar).statusCode())
                .isEqualTo(204);
        assertThat(jar.containsKey(policy.csrfCookieName())).isFalse();
        assertThat(jar.containsKey(policy.sessionCookieName())).isFalse();
        assertThat(jar.containsKey(policy.refreshCookieName())).isFalse();
    }

    @Test
    void expiredAccessCookieDoesNotPreventAnonymousWebRecovery() throws Exception {
        webLogin();
        csrf();
        migration.update("UPDATE taxido.identity_session SET created_at=now()-interval '1 hour', expires_at=now()-interval '1 second'");
        assertThat(send("POST", "/api/v1/web/auth/password-reset/request", Map.of("email", EMAIL), jar.get(policy.csrfCookieName()), null, jar)
                .statusCode()).isEqualTo(202);
        assertThat(dispatcher.deliverPasswordReset()).isTrue();
        assertThat(send("POST", "/api/v1/web/auth/password-reset/confirm", Map.of("token", latestToken(), "newPassword", NEW_PASSWORD),
                jar.get(policy.csrfCookieName()), null, jar).statusCode()).isEqualTo(204);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/v1/auth/password-reset/request", "/api/v1/web/auth/password-reset/request"})
    void mixedCookieAndBearerNeverBypassResetCsrf(String path) throws Exception {
        var mobile = tree(login(EMAIL, PASSWORD));
        webLogin();
        assertThat(send("POST", path, Map.of("email", EMAIL), null, mobile.get("accessToken").asString(), jar).statusCode())
                .isEqualTo(400);
        assertThat(count("identity_password_reset")).isZero();
    }

    @Test
    void cookieCannotUseMobileResetCsrfExemption() throws Exception {
        webLogin();
        assertThat(send("POST", "/api/v1/auth/password-reset/request", Map.of("email", EMAIL), null, null, jar).statusCode())
                .isEqualTo(401);
    }

    @Test
    void smtpFailureDuringTokenDeliveryLeavesPasswordAndSessionsUnchangedAndRetryIsBounded() throws Exception {
        var session = tree(login(EMAIL, PASSWORD));
        assertThat(requestReset(EMAIL).statusCode()).isEqualTo(202);
        doThrow(new MailSendException("sensitive SMTP diagnostic")).when(mail).send(any(MimeMessage.class));
        assertThat(dispatcher.deliverPasswordReset()).isTrue();
        assertThat(dispatcher.deliverPasswordReset()).isFalse();
        assertThat(passwords.matches(PASSWORD, passwordHash())).isTrue();
        assertThat(me(session).statusCode()).isEqualTo(200);
        byte[] firstHash = runtime.queryForObject("SELECT token_hash FROM taxido.identity_password_reset", byte[].class);
        doCallRealMethod().when(mail).send(any(MimeMessage.class));
        migration.update("UPDATE taxido.identity_password_reset SET next_attempt_at=now()-interval '1 second'");
        assertThat(dispatcher.deliverPasswordReset()).isTrue();
        String token = latestToken();
        assertThat(tokens.hash(token)).isNotEqualTo(firstHash);
        assertThat(confirm(token, NEW_PASSWORD).statusCode()).isEqualTo(204);
    }

    @Test
    void notificationFailureCannotRollBackConfirmedPasswordReset() throws Exception {
        String token = deliveredToken();
        assertThat(confirm(token, NEW_PASSWORD).statusCode()).isEqualTo(204);
        doThrow(new MailSendException("secret SMTP diagnostic")).when(mail).send(any(MimeMessage.class));
        assertThat(dispatcher.deliverPasswordChangeNotice()).isTrue();
        assertThat(passwords.matches(NEW_PASSWORD, passwordHash())).isTrue();
        assertThat(confirm(token, "Another-valid-test-password").statusCode()).isEqualTo(400);
        assertThat(migration.queryForObject("SELECT send_attempts FROM taxido.identity_password_reset_notice", Integer.class)).isEqualTo(1);
        doCallRealMethod().when(mail).send(any(MimeMessage.class));
        migration.update("UPDATE taxido.identity_password_reset_notice SET next_attempt_at=now()-interval '1 second'");
        assertThat(dispatcher.deliverPasswordChangeNotice()).isTrue();
        assertThat(migration.queryForObject("SELECT delivered_at IS NOT NULL FROM taxido.identity_password_reset_notice", Boolean.class)).isTrue();
    }

    @Test
    void tokenDeliveryStopsAfterThreeSmtpFailuresWithoutExtendingExpiry() throws Exception {
        requestReset(EMAIL);
        var expiry = migration.queryForObject("SELECT expires_at FROM taxido.identity_password_reset", java.sql.Timestamp.class);
        doThrow(new MailSendException("sensitive diagnostic")).when(mail).send(any(MimeMessage.class));
        for (int i=0; i<3; i++) {
            assertThat(dispatcher.deliverPasswordReset()).isTrue();
            migration.update("UPDATE taxido.identity_password_reset SET next_attempt_at=now()-interval '1 second'");
        }
        assertThat(dispatcher.deliverPasswordReset()).isFalse();
        assertThat(migration.queryForObject("SELECT expires_at FROM taxido.identity_password_reset", java.sql.Timestamp.class)).isEqualTo(expiry);
        assertThat(migration.queryForObject("SELECT send_attempts FROM taxido.identity_password_reset", Integer.class)).isEqualTo(3);
        assertThat(login(EMAIL, PASSWORD).statusCode()).isEqualTo(200);
    }

    @Test
    void securityNoticeRetryStopsAfterThreeFailuresAndResetRemainsCommitted() throws Exception {
        String token = deliveredToken();
        assertThat(confirm(token, NEW_PASSWORD).statusCode()).isEqualTo(204);
        doThrow(new MailSendException("sensitive diagnostic")).when(mail).send(any(MimeMessage.class));
        for (int i=0; i<3; i++) {
            assertThat(dispatcher.deliverPasswordChangeNotice()).isTrue();
            migration.update("UPDATE taxido.identity_password_reset_notice SET next_attempt_at=now()-interval '1 second'");
        }
        assertThat(dispatcher.deliverPasswordChangeNotice()).isFalse();
        assertThat(passwords.matches(NEW_PASSWORD, passwordHash())).isTrue();
        assertThat(migration.queryForObject("SELECT send_attempts FROM taxido.identity_password_reset_notice", Integer.class)).isEqualTo(3);
    }

    @Test
    void revocationFailureRollsBackPasswordChallengeAndNotificationTogether() throws Exception {
        var session = tree(login(EMAIL, PASSWORD));
        String token = deliveredToken();
        String before = passwordHash();
        doThrow(new DataAccessResourceFailureException("sensitive store failure")).when(refresh).revokeAll(any(), any());
        var response = confirm(token, NEW_PASSWORD);
        assertThat(response.statusCode()).isEqualTo(503);
        assertThat(response.body()).doesNotContain("sensitive", "SQLException", token, NEW_PASSWORD);
        assertThat(passwordHash()).isEqualTo(before);
        assertThat(count("identity_password_reset_notice")).isZero();
        assertThat(migration.queryForObject("SELECT consumed_at IS NULL FROM taxido.identity_password_reset", Boolean.class)).isTrue();
        assertThat(me(session).statusCode()).isEqualTo(200);
    }

    @Test
    void twoConcurrentConfirmationsCanSucceedOnlyOnce() throws Exception {
        String token = deliveredToken();
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var one = executor.submit(() -> { start.await(); return confirm(token, NEW_PASSWORD); });
            var two = executor.submit(() -> { start.await(); return confirm(token, "Another-valid-test-password"); });
            start.countDown();
            assertThat(List.of(one.get(20, TimeUnit.SECONDS).statusCode(), two.get(20, TimeUnit.SECONDS).statusCode()))
                    .containsExactlyInAnyOrder(204, 400);
        }
        assertThat(count("identity_password_reset_notice")).isEqualTo(1);
    }

    @Test
    void loginWaitingBehindResetReadsNewPasswordHashAfterAccountLock() throws Exception {
        assertResetWinsAgainstWaitingOperation(false);
    }

    @Test
    void refreshWaitingBehindResetCannotCreateAValidSuccessor() throws Exception {
        assertResetWinsAgainstWaitingOperation(true);
    }

    private void assertResetWinsAgainstWaitingOperation(boolean refreshOperation) throws Exception {
        var session = tree(login(EMAIL, PASSWORD));
        String token = deliveredToken();
        var changed = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(invocation -> {
            invocation.callRealMethod();
            changed.countDown();
            if (!release.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Test synchronization timed out");
            return null;
        }).when(resets).changePasswordAndConsume(any(), anyString(), any());
        try (var executor = Executors.newFixedThreadPool(2)) {
            var reset = executor.submit(() -> confirm(token, NEW_PASSWORD));
            assertThat(changed.await(10, TimeUnit.SECONDS)).isTrue();
            var waiting = executor.submit(() -> refreshOperation
                    ? post("/api/v1/auth/refresh", Map.of("refreshToken", session.get("refreshToken").asString()))
                    : login(EMAIL, PASSWORD));
            try {
                awaitDatabaseLockWait();
            } finally {
                release.countDown();
            }
            assertThat(reset.get(20, TimeUnit.SECONDS).statusCode()).isEqualTo(204);
            assertThat(waiting.get(20, TimeUnit.SECONDS).statusCode()).isEqualTo(401);
        } finally {
            release.countDown();
        }
        assertThat(migration.queryForObject("SELECT count(*) FROM taxido.identity_session WHERE revoked_at IS NULL", Integer.class)).isZero();
    }

    @Test
    void refreshFinishingBeforeResetHasItsNewSessionsRevoked() throws Exception {
        var session = tree(login(EMAIL, PASSWORD));
        String token = deliveredToken();
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var rotation = executor.submit(() -> { start.await(); return post("/api/v1/auth/refresh",
                    Map.of("refreshToken", session.get("refreshToken").asString())); });
            var reset = executor.submit(() -> { start.await(); return confirm(token, NEW_PASSWORD); });
            start.countDown();
            var response = rotation.get(20, TimeUnit.SECONDS);
            assertThat(reset.get(20, TimeUnit.SECONDS).statusCode()).isEqualTo(204);
            assertThat(response.statusCode()).isIn(200, 401);
            if (response.statusCode()==200) assertThat(me(tree(response)).statusCode()).isEqualTo(401);
        }
        assertThat(migration.queryForObject("SELECT count(*) FROM taxido.identity_session WHERE revoked_at IS NULL", Integer.class)).isZero();
    }

    @Test
    void v4RepeatValidateAndLeastPrivilegeConstraints() throws Exception {
        assertThat(flyway.migrate().migrationsExecuted).isZero();
        assertThat(flyway.validateWithResult().validationSuccessful).isTrue();
        assertThat(flyway.info().current().getVersion().toString()).isEqualTo("58");
        deliveredToken();
        for (String sql : List.of("ALTER TABLE taxido.identity_password_reset ADD bad integer",
                "DROP TABLE taxido.identity_password_reset", "TRUNCATE taxido.identity_password_reset",
                "CREATE TABLE taxido.bad_reset(id integer)", "SELECT * FROM taxido.flyway_schema_history",
                "UPDATE taxido.identity_credentials SET account_id=account_id",
                "UPDATE taxido.identity_credentials SET password_hash='invalid'",
                "UPDATE taxido.identity_password_reset SET purpose='VERIFY_EMAIL'")) {
            assertThatThrownBy(() -> runtime.execute(sql)).isInstanceOf(DataAccessException.class);
        }
        assertThatThrownBy(() -> runtime.update("UPDATE taxido.identity_password_reset SET token_hash=?", new byte[]{1}))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void resetTokensPasswordsAndMailDiagnosticsNeverReachLogsOrApi(CapturedOutput output) throws Exception {
        String token = deliveredToken();
        var response = confirm(token, NEW_PASSWORD);
        assertThat(response.body()).doesNotContain(token, PASSWORD, NEW_PASSWORD, passwordHash());
        doThrow(new MailSendException("sensitive provider message")).when(mail).send(any(MimeMessage.class));
        dispatcher.deliverPasswordChangeNotice();
        assertThat(output.getAll()).doesNotContain(token, PASSWORD, NEW_PASSWORD, passwordHash(), "sensitive provider message");
    }

    @Test
    void resendHonorsCooldownInvalidatesOldLinkAndKeepsExpiryAndAttemptBudget() throws Exception {
        String first = deliveredToken();
        var expiry = migration.queryForObject("SELECT expires_at FROM taxido.identity_password_reset", java.sql.Timestamp.class);
        assertThat(requestReset(EMAIL).statusCode()).isEqualTo(202);
        assertThat(dispatcher.deliverPasswordReset()).isFalse();
        migration.update("UPDATE taxido.identity_password_reset SET last_requested_at=now()-interval '61 seconds'");
        assertThat(requestReset(EMAIL).statusCode()).isEqualTo(202);
        assertThat(confirm(first, NEW_PASSWORD).statusCode()).isEqualTo(400);
        assertThat(dispatcher.deliverPasswordReset()).isTrue();
        String second = latestToken();
        assertThat(second).isNotEqualTo(first);
        assertThat(migration.queryForObject("SELECT expires_at FROM taxido.identity_password_reset", java.sql.Timestamp.class)).isEqualTo(expiry);
        assertThat(migration.queryForObject("SELECT send_attempts FROM taxido.identity_password_reset", Integer.class)).isEqualTo(2);
        assertThat(confirm(second, NEW_PASSWORD).statusCode()).isEqualTo(204);
    }

    private UUID seed(String email, String state) {
        UUID id = UUID.randomUUID();
        migration.update("INSERT INTO taxido.identity_account VALUES (?, ?, ?, now(), "
                + (state.equals("PENDING_VERIFICATION") ? "NULL" : "now()") + ")", id, email, state);
        migration.update("INSERT INTO taxido.identity_credentials VALUES (?, ?)", id, passwords.encode(PASSWORD));
        migration.update("INSERT INTO taxido.identity_account_role VALUES (?, 'CUSTOMER')", id);
        return id;
    }

    private String passwordHash() {
        return runtime.queryForObject("SELECT password_hash FROM taxido.identity_credentials WHERE account_id=?", String.class, account);
    }

    private int count(String table) { return runtime.queryForObject("SELECT count(*) FROM taxido."+table, Integer.class); }

    private HttpResponse<String> requestReset(String email) throws Exception {
        return post("/api/v1/auth/password-reset/request", Map.of("email", email));
    }

    private HttpResponse<String> confirm(String token, String password) throws Exception {
        return post("/api/v1/auth/password-reset/confirm", Map.of("token", token, "newPassword", password));
    }

    private String deliveredToken() throws Exception {
        assertThat(requestReset(EMAIL).statusCode()).isEqualTo(202);
        assertThat(dispatcher.deliverPasswordReset()).isTrue();
        return latestToken();
    }

    private String latestToken() throws Exception {
        var response = mailRequest("GET", "/api/v1/message/latest");
        assertThat(response.statusCode()).isEqualTo(200);
        var match = Pattern.compile("https://sandbox\\.taxido\\.eu/nove-heslo#token=([A-Za-z0-9_-]{43})").matcher(tree(response).get("Text").asString());
        assertThat(match.find()).isTrue();
        return match.group(1);
    }

    private HttpResponse<String> login(String email, String password) throws Exception {
        return post("/api/v1/auth/login", Map.of("email", email, "password", password));
    }

    private HttpResponse<String> me(JsonNode session) throws Exception {
        return send("GET", "/api/v1/auth/me", null, null, session.get("accessToken").asString(), Map.of());
    }

    private void webLogin() throws Exception {
        csrf();
        assertThat(send("POST", "/api/v1/web/auth/login", Map.of("email", EMAIL, "password", PASSWORD),
                jar.get(policy.csrfCookieName()), null, jar).statusCode()).isEqualTo(204);
    }

    private void csrf() throws Exception {
        assertThat(send("GET", "/api/v1/web/auth/csrf", null, null, null, jar).statusCode()).isEqualTo(200);
    }

    private HttpResponse<String> post(String path, Object body) throws Exception { return send("POST", path, body, null, null, Map.of()); }

    private HttpResponse<String> mailRequest(String method, String path) throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            return client.send(HttpRequest.newBuilder(URI.create("http://"+MAILPIT.getHost()+":"+MAILPIT.getMappedPort(8025)+path))
                    .method(method, HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
        }
    }

    private JsonNode tree(HttpResponse<String> response) { return mapper.readTree(response.body()); }

    private void awaitDatabaseLockWait() throws Exception {
        var monitor = new JdbcTemplate(new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
        long deadline = System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime()<deadline) {
            if (monitor.queryForObject("SELECT count(*) FROM pg_stat_activity WHERE datname=current_database() "
                    + "AND wait_event_type='Lock'", Integer.class)>0) return;
            Thread.sleep(20);
        }
        throw new AssertionError("Expected a real database lock wait");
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
