package eu.taxido.backend;

import java.net.HttpCookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import eu.taxido.backend.identity.application.RefreshSessionService;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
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
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RefreshSessionIntegrationTest {

    private static final String EMAIL = "refresh@example.test";
    private static final String PASSWORD = "Refresh-integration-test-password";
    private static final String APP_PASSWORD = UUID.randomUUID().toString();
    private static final String MIGRATION_PASSWORD = UUID.randomUUID().toString();

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgisTestContainer()
            .withDatabaseName("taxido_refresh_test").withUsername("test_bootstrap")
            .withPassword(UUID.randomUUID().toString())
            .withEnv("TAXIDO_DB_APP_PASSWORD", APP_PASSWORD)
            .withEnv("TAXIDO_DB_MIGRATION_PASSWORD", MIGRATION_PASSWORD)
            .withCopyFileToContainer(MountableFile.forHostPath(
                    Path.of("docker/postgres/00-bootstrap.sh").toAbsolutePath()),
                    "/docker-entrypoint-initdb.d/00-bootstrap.sh")
            .withCopyFileToContainer(MountableFile.forHostPath(
                    Path.of("docker/postgres/bootstrap.sql").toAbsolutePath()), "/opt/taxido/bootstrap.sql");

    private static Flyway flyway;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        // Also exercise upgrading an existing V2 database rather than only a clean V3 install.
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), "taxido_migration", MIGRATION_PASSWORD)
                .defaultSchema("taxido").createSchemas(false).target("2").load().migrate();
        flyway = Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), "taxido_migration", MIGRATION_PASSWORD)
                .defaultSchema("taxido").createSchemas(false).cleanDisabled(true).load();
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(MigrationCatalog.countAfter(2));
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.password", () -> APP_PASSWORD);
    }

    @Autowired private JdbcTemplate runtime;
    @Autowired private PasswordEncoder passwords;
    @Autowired private TokenSecrets tokens;
    @Autowired private WebCookiePolicy policy;
    @Autowired private RefreshSessionService refreshService;
    @Autowired private ObjectMapper mapper;
    @LocalServerPort private int port;

    private JdbcTemplate migration;
    private UUID account;
    private final Map<String, String> jar = new LinkedHashMap<>();

    @BeforeEach
    void fixture() {
        migration = new JdbcTemplate(new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(), "taxido_migration", MIGRATION_PASSWORD));
        migration.execute("TRUNCATE taxido.identity_account CASCADE");
        migration.execute("TRUNCATE taxido.identity_rate_limit");
        account = seed(EMAIL);
    }

    @Test
    void mobileRefreshRotatesBothCredentialsAndKeepsFifteenMinuteAccess() throws Exception {
        var first = mobileLogin(EMAIL);
        var response = mobileRefresh(first.get("refreshToken").asString());
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().allValues("set-cookie")).isEmpty();
        assertThat(response.headers().firstValue("cache-control")).contains("no-store");
        var next = tree(response);
        assertThat(next.get("accessToken").asString()).isNotEqualTo(first.get("accessToken").asString());
        assertThat(next.get("refreshToken").asString()).isNotEqualTo(first.get("refreshToken").asString());
        assertThat(me(next).statusCode()).isEqualTo(200);
        assertThat(me(first).statusCode()).isEqualTo(401);
        assertThat(migration.queryForObject("SELECT max(extract(epoch FROM expires_at-created_at))::integer "
                + "FROM taxido.identity_session", Integer.class)).isEqualTo(900);
        assertThat(migration.queryForObject("SELECT count(*) FROM taxido.identity_refresh_credential "
                + "WHERE consumed_at IS NULL", Integer.class)).isEqualTo(1);
    }

    @Test
    void refreshVerifierIsHashedAndExpirationIsSeparateFromAccess() throws Exception {
        var first = mobileLogin(EMAIL);
        assertThat(runtime.queryForObject("SELECT token_hash FROM taxido.identity_refresh_credential", byte[].class))
                .isEqualTo(tokens.hash(first.get("refreshToken").asString()));
        assertThat(Duration.between(Instant.now(), Instant.parse(first.get("refreshExpiresAt").asString())).toDays())
                .isBetween(6L, 7L);
        assertThat(first.get("refreshToken").asString()).matches("[A-Za-z0-9_-]{43}");
        assertThat(first.get("refreshToken").asString()).isNotEqualTo(first.get("accessToken").asString());
    }

    @Test
    void webRefreshUsesOnlyHttpOnlyCookiesAndRenewsCsrf() throws Exception {
        webLogin();
        String oldAccess = jar.get(policy.sessionCookieName());
        String oldRefresh = jar.get(policy.refreshCookieName());
        csrf();
        String oldCsrf = jar.get(policy.csrfCookieName());
        var response = webRefresh(oldCsrf);
        assertThat(response.statusCode()).isEqualTo(204);
        assertThat(response.body()).isEmpty();
        assertThat(jar.get(policy.sessionCookieName())).isNotEqualTo(oldAccess);
        assertThat(jar.get(policy.refreshCookieName())).isNotEqualTo(oldRefresh);
        assertThat(jar.containsKey(policy.csrfCookieName())).isFalse();
        for (String name : new String[] {policy.sessionCookieName(), policy.refreshCookieName()}) {
            String header = response.headers().allValues("set-cookie").stream()
                    .filter(value -> value.startsWith(name + "=")).findFirst().orElseThrow();
            var cookie = HttpCookie.parse(header).getFirst();
            assertThat(cookie.isHttpOnly()).isTrue();
            assertThat(cookie.getSecure()).isTrue();
            assertThat(cookie.getPath()).isEqualTo("/");
            assertThat(cookie.getDomain()).isNull();
            assertThat(header).contains("SameSite=Lax");
            assertThat(cookie.getMaxAge()).isPositive();
        }
        assertThat(response.headers().allValues("set-cookie").toString()).doesNotContain("Domain=");
        csrf();
        assertThat(jar.get(policy.csrfCookieName())).isNotEqualTo(oldCsrf);
        assertThat(webRefresh(oldCsrf).statusCode()).isEqualTo(403);
        assertThat(send("GET", "/api/v1/web/auth/me", null, null, null, jar).statusCode()).isEqualTo(200);
        assertThat(send("POST", "/api/v1/web/auth/logout", null, jar.get(policy.csrfCookieName()), null, jar)
                .statusCode()).isEqualTo(204);
        assertThat(jar.containsKey(policy.refreshCookieName())).isFalse();
        assertThat(jar.containsKey(policy.sessionCookieName())).isFalse();
    }

    @Test
    void csrfBootstrapAndRefreshWorkAfterAccessExpires() throws Exception {
        webLogin();
        expireAccess();
        assertThat(send("GET", "/api/v1/web/auth/me", null, null, null, jar).statusCode()).isEqualTo(401);
        csrf();
        assertThat(jar.containsKey(policy.sessionCookieName())).isFalse();
        assertThat(jar.containsKey(policy.refreshCookieName())).isTrue();
        assertThat(webRefresh(jar.get(policy.csrfCookieName())).statusCode()).isEqualTo(204);
        assertThat(send("GET", "/api/v1/web/auth/me", null, null, null, jar).statusCode()).isEqualTo(200);
    }

    @Test
    void expiredAccessCookieDoesNotBlockDirectWebRefresh() throws Exception {
        webLogin();
        csrf();
        expireAccess();
        assertThat(webRefresh(jar.get(policy.csrfCookieName())).statusCode()).isEqualTo(204);
        assertThat(send("GET", "/api/v1/web/auth/me", null, null, null, jar).statusCode()).isEqualTo(200);
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "incorrect"})
    void webRefreshRequiresMatchingCsrf(String mode) throws Exception {
        webLogin();
        csrf();
        assertThat(webRefresh(mode.equals("missing") ? null : "incorrect").statusCode()).isEqualTo(403);
        assertThat(migration.queryForObject("SELECT count(*) FROM taxido.identity_refresh_credential "
                + "WHERE consumed_at IS NOT NULL", Integer.class)).isZero();
    }

    @Test
    void consumedTokenReplayRevokesSuccessorAndAllFamilyAccess() throws Exception {
        var first = mobileLogin(EMAIL);
        var next = tree(mobileRefresh(first.get("refreshToken").asString()));
        assertThat(mobileRefresh(first.get("refreshToken").asString()).statusCode()).isEqualTo(401);
        assertThat(mobileRefresh(next.get("refreshToken").asString()).statusCode()).isEqualTo(401);
        assertThat(me(next).statusCode()).isEqualTo(401);
        assertThat(migration.queryForObject("SELECT revoked_at IS NOT NULL FROM taxido.identity_refresh_family", Boolean.class))
                .isTrue();
    }

    @Test
    void expiredRefreshCredentialIsRejected() throws Exception {
        var first = mobileLogin(EMAIL);
        migration.update("UPDATE taxido.identity_refresh_credential SET created_at=now()-interval '8 days', "
                + "expires_at=now()-interval '1 second'");
        assertThat(mobileRefresh(first.get("refreshToken").asString()).statusCode()).isEqualTo(401);
    }

    @Test
    void absoluteFamilyExpirationCannotBeExtendedByRotation() throws Exception {
        var first = mobileLogin(EMAIL);
        migration.update("UPDATE taxido.identity_refresh_family SET expires_at=now()+interval '1 hour'");
        Instant absolute = migration.queryForObject("SELECT expires_at FROM taxido.identity_refresh_family",
                java.sql.Timestamp.class).toInstant();
        var next = tree(mobileRefresh(first.get("refreshToken").asString()));
        assertThat(Instant.parse(next.get("refreshExpiresAt").asString())).isEqualTo(absolute);
        migration.update("UPDATE taxido.identity_refresh_family SET created_at=now()-interval '2 days', "
                + "expires_at=now()-interval '1 second'");
        assertThat(mobileRefresh(next.get("refreshToken").asString()).statusCode()).isEqualTo(401);
        assertThat(me(next).statusCode()).isEqualTo(401);
    }

    @Test
    void mobileLogoutRevokesOnlyItsOwnDeviceFamily() throws Exception {
        var first = mobileLogin(EMAIL);
        var otherDevice = mobileLogin(EMAIL);
        assertThat(send("POST", "/api/v1/auth/logout", null, null, first.get("accessToken").asString(), Map.of())
                .statusCode()).isEqualTo(204);
        assertThat(mobileRefresh(first.get("refreshToken").asString()).statusCode()).isEqualTo(401);
        assertThat(me(otherDevice).statusCode()).isEqualTo(200);
        assertThat(mobileRefresh(otherDevice.get("refreshToken").asString()).statusCode()).isEqualTo(200);
    }

    @Test
    void mobileCanLogoutUsingOnlyRefreshAfterAccessExpires() throws Exception {
        var first = mobileLogin(EMAIL);
        expireAccess();
        assertThat(send("POST", "/api/v1/auth/logout", refreshBody(first.get("refreshToken").asString()),
                null, null, Map.of()).statusCode()).isEqualTo(204);
        assertThat(mobileRefresh(first.get("refreshToken").asString()).statusCode()).isEqualTo(401);
        assertThat(send("POST", "/api/v1/auth/logout", null, null, null, Map.of()).statusCode()).isEqualTo(401);
    }

    @Test
    void replayDoesNotRevokeAnotherDeviceOrAccount() throws Exception {
        var first = mobileLogin(EMAIL);
        var device = mobileLogin(EMAIL);
        seed("replay-other@example.test");
        var other = mobileLogin("replay-other@example.test");
        assertThat(mobileRefresh(first.get("refreshToken").asString()).statusCode()).isEqualTo(200);
        assertThat(mobileRefresh(first.get("refreshToken").asString()).statusCode()).isEqualTo(401);
        assertThat(me(device).statusCode()).isEqualTo(200);
        assertThat(me(other).statusCode()).isEqualTo(200);
    }

    @Test
    void cleanupRetainsConsumedVerifierWhileFamilyCanStillBeUsed() throws Exception {
        var first = mobileLogin(EMAIL);
        assertThat(mobileRefresh(first.get("refreshToken").asString()).statusCode()).isEqualTo(200);
        migration.update("UPDATE taxido.identity_refresh_credential SET created_at=now()-interval '20 days', "
                + "expires_at=now()-interval '10 days', consumed_at=now()-interval '11 days' WHERE consumed_at IS NOT NULL");
        // Call the existing scheduled cleanup repository with runtime permissions.
        new eu.taxido.backend.identity.repository.IdentityRepository(runtime).cleanup(Instant.now());
        assertThat(migration.queryForObject("SELECT count(*) FROM taxido.identity_refresh_credential", Integer.class))
                .isEqualTo(2);
        assertThat(mobileRefresh(first.get("refreshToken").asString()).statusCode()).isEqualTo(401);
        migration.update("UPDATE taxido.identity_refresh_family SET created_at=now()-interval '40 days', "
                + "expires_at=now()-interval '8 days'");
        new eu.taxido.backend.identity.repository.IdentityRepository(runtime).cleanup(Instant.now());
        assertThat(migration.queryForObject("SELECT count(*) FROM taxido.identity_refresh_credential", Integer.class)).isZero();
    }

    @Test
    void logoutSupportsAnAccessOnlySessionCreatedBeforeV3() throws Exception {
        String token = tokens.generate();
        migration.update("INSERT INTO taxido.identity_session(id, account_id, token_hash, created_at, expires_at) "
                + "VALUES (?, ?, ?, now(), now()+interval '15 minutes')", UUID.randomUUID(), account, tokens.hash(token));
        assertThat(send("POST", "/api/v1/auth/logout", null, null, token, Map.of()).statusCode()).isEqualTo(204);
        assertThat(send("GET", "/api/v1/auth/me", null, null, token, Map.of()).statusCode()).isEqualTo(401);
    }

    @Test
    void webLogoutWithoutAccessStillRevokesRefreshAndClearsCookies() throws Exception {
        webLogin();
        String original = jar.get(policy.refreshCookieName());
        expireAccess();
        csrf();
        assertThat(send("POST", "/api/v1/web/auth/logout", null, jar.get(policy.csrfCookieName()), null, jar)
                .statusCode()).isEqualTo(204);
        csrf();
        jar.put(policy.refreshCookieName(), original);
        assertThat(webRefresh(jar.get(policy.csrfCookieName())).statusCode()).isEqualTo(401);
    }

    @Test
    void disabledAccountCannotRefreshAndFamilyIsRevoked() throws Exception {
        var first = mobileLogin(EMAIL);
        migration.update("UPDATE taxido.identity_account SET state='DISABLED'");
        assertThat(mobileRefresh(first.get("refreshToken").asString()).statusCode()).isEqualTo(401);
        migration.update("UPDATE taxido.identity_account SET state='ACTIVE'");
        assertThat(mobileRefresh(first.get("refreshToken").asString()).statusCode()).isEqualTo(401);
    }

    @Test
    void internalAccountRevocationStopsEveryDeviceWithoutPublicResetEndpoint() throws Exception {
        var first = mobileLogin(EMAIL);
        var second = mobileLogin(EMAIL);
        refreshService.revokeAllForAccount(account);
        assertThat(me(first).statusCode()).isEqualTo(401);
        assertThat(me(second).statusCode()).isEqualTo(401);
        assertThat(mobileRefresh(first.get("refreshToken").asString()).statusCode()).isEqualTo(401);
        assertThat(mobileRefresh(second.get("refreshToken").asString()).statusCode()).isEqualTo(401);
    }

    @Test
    void refreshUsesCredentialOwnerAndCurrentServerRoles() throws Exception {
        seed("another@example.test");
        var owner = mobileLogin(EMAIL);
        var other = mobileLogin("another@example.test");
        var next = tree(mobileRefresh(other.get("refreshToken").asString()));
        assertThat(tree(me(next)).get("email").asString()).isEqualTo("another@example.test");
        assertThat(tree(me(next)).get("roles").toString()).isEqualTo("[\"CUSTOMER\"]");
        assertThat(me(owner).statusCode()).isEqualTo(200);
        String forged = mapper.writeValueAsString(Map.of("refreshToken", owner.get("refreshToken").asString(),
                "accountId", UUID.randomUUID(), "roles", new String[] {"ADMIN"}));
        assertThat(send("POST", "/api/v1/auth/refresh", forged, null, null, Map.of()).statusCode()).isEqualTo(400);
        migration.update("INSERT INTO taxido.identity_account_role VALUES (?, 'ADMIN')", account);
        migration.update("DELETE FROM taxido.identity_account_role WHERE account_id=? AND role='ADMIN'", account);
        var ownNext = tree(mobileRefresh(owner.get("refreshToken").asString()));
        assertThat(tree(me(ownNext)).get("roles").toString()).isEqualTo("[\"CUSTOMER\"]");
    }

    @Test
    void refreshCredentialsAreBoundToTheirOriginalTransport() throws Exception {
        var mobile = mobileLogin(EMAIL);
        csrf();
        jar.put(policy.refreshCookieName(), mobile.get("refreshToken").asString());
        assertThat(webRefresh(jar.get(policy.csrfCookieName())).statusCode()).isEqualTo(401);
        jar.clear();
        webLogin();
        assertThat(mobileRefresh(jar.get(policy.refreshCookieName())).statusCode()).isEqualTo(401);
        assertThat(mobileRefresh(mobile.get("refreshToken").asString()).statusCode()).isEqualTo(200);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/v1/auth/refresh", "/api/v1/web/auth/refresh"})
    void refreshCookieAndBearerCannotMixEvenWithoutAccessCookie(String path) throws Exception {
        webLogin();
        jar.remove(policy.sessionCookieName());
        var mobile = mobileLogin(EMAIL);
        assertThat(send("POST", path, null, null, mobile.get("accessToken").asString(), jar).statusCode()).isEqualTo(400);
    }

    @Test
    void mobileRefreshRejectsAuthorizationAndCookies() throws Exception {
        var mobile = mobileLogin(EMAIL);
        String body = refreshBody(mobile.get("refreshToken").asString());
        assertThat(send("POST", "/api/v1/auth/refresh", body, null, mobile.get("accessToken").asString(), Map.of())
                .statusCode()).isEqualTo(400);
        webLogin();
        assertThat(send("POST", "/api/v1/auth/refresh", body, null, null, jar).statusCode()).isEqualTo(401);
    }

    @Test
    void duplicateOrDevelopmentRefreshCookiesAreRejectedInProductionPolicy() throws Exception {
        webLogin();
        csrf();
        jar.put("TAXIDO_DEV_REFRESH", jar.get(policy.refreshCookieName()));
        assertThat(webRefresh(jar.get(policy.csrfCookieName())).statusCode()).isEqualTo(400);
        jar.remove(policy.refreshCookieName());
        assertThat(webRefresh(jar.get(policy.csrfCookieName())).statusCode()).isEqualTo(401);
    }

    @Test
    void twoParallelRefreshesCannotLeaveTwoValidSuccessors() throws Exception {
        var first = mobileLogin(EMAIL);
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var one = executor.submit(() -> { start.await(); return mobileRefresh(first.get("refreshToken").asString()); });
            var two = executor.submit(() -> { start.await(); return mobileRefresh(first.get("refreshToken").asString()); });
            start.countDown();
            var a = one.get(20, TimeUnit.SECONDS);
            var b = two.get(20, TimeUnit.SECONDS);
            assertThat(new int[] {a.statusCode(), b.statusCode()}).containsExactlyInAnyOrder(200, 401);
            var winner = tree(a.statusCode() == 200 ? a : b);
            assertThat(me(winner).statusCode()).isEqualTo(401);
            assertThat(mobileRefresh(winner.get("refreshToken").asString()).statusCode()).isEqualTo(401);
            assertThat(migration.queryForObject("SELECT count(*) FROM taxido.identity_refresh_credential", Integer.class))
                    .isEqualTo(2);
        }
    }

    @Test
    void concurrentLogoutAndRefreshCannotLeaveAnActiveFamily() throws Exception {
        var first = mobileLogin(EMAIL);
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var rotation = executor.submit(() -> { start.await(); return mobileRefresh(first.get("refreshToken").asString()); });
            var logout = executor.submit(() -> {
                start.await();
                // Refresh credential logout remains possible even when rotation already revoked access.
                return send("POST", "/api/v1/auth/logout", refreshBody(first.get("refreshToken").asString()),
                        null, null, Map.of());
            });
            start.countDown();
            assertThat(logout.get(20, TimeUnit.SECONDS).statusCode()).isEqualTo(204);
            var response = rotation.get(20, TimeUnit.SECONDS);
            assertThat(response.statusCode()).isIn(200, 401);
            assertThat(migration.queryForObject("SELECT count(*) FROM taxido.identity_session WHERE revoked_at IS NULL",
                    Integer.class)).isZero();
            if (response.statusCode() == 200) assertThat(me(tree(response)).statusCode()).isEqualTo(401);
        }
    }

    @Test
    void lostSuccessfulResponseRequiresNewLoginOnRetry() throws Exception {
        var first = mobileLogin(EMAIL);
        assertThat(mobileRefresh(first.get("refreshToken").asString()).statusCode()).isEqualTo(200);
        assertThat(mobileRefresh(first.get("refreshToken").asString()).statusCode()).isEqualTo(401);
        assertThat(migration.queryForObject("SELECT count(*) FROM taxido.identity_session WHERE revoked_at IS NULL",
                Integer.class)).isZero();
        assertThat(me(mobileLogin(EMAIL)).statusCode()).isEqualTo(200);
    }

    @Test
    void unknownAndMalformedTokensAreGenericAndCannotAuthenticateAsAccess() throws Exception {
        assertThat(mobileRefresh(tokens.generate()).statusCode()).isEqualTo(401);
        assertThat(mobileRefresh("invalid").statusCode()).isEqualTo(400);
        var mobile = mobileLogin(EMAIL);
        assertThat(send("GET", "/api/v1/auth/me", null, null, mobile.get("refreshToken").asString(), Map.of())
                .statusCode()).isEqualTo(401);
        assertThat(mobileRefresh(mobile.get("accessToken").asString()).statusCode()).isEqualTo(401);
    }

    @Test
    void refreshRateLimitPersistsAndCannotBeBypassedWithUnknownTokens() throws Exception {
        String token = tokens.generate();
        for (int i = 0; i < 60; i++) assertThat(mobileRefresh(token).statusCode()).isEqualTo(401);
        var response = mobileRefresh(token);
        assertThat(response.statusCode()).isEqualTo(429);
        assertThat(response.headers().firstValue("retry-after")).isPresent();
    }

    @Test
    void v3RepeatValidateConstraintsAndRuntimePrivileges() throws Exception {
        var first = mobileLogin(EMAIL);
        assertThat(flyway.migrate().migrationsExecuted).isZero();
        assertThat(flyway.validateWithResult().validationSuccessful).isTrue();
        assertThat(flyway.info().current().getVersion().toString()).isEqualTo(MigrationCatalog.latest());
        for (String sql : new String[] {
                "CREATE TABLE taxido.bad_refresh(id integer)",
                "ALTER TABLE taxido.identity_refresh_family ADD bad integer",
                "DROP TABLE taxido.identity_refresh_credential",
                "TRUNCATE taxido.identity_refresh_family",
                "SELECT * FROM taxido.flyway_schema_history",
                "DELETE FROM taxido.identity_refresh_credential"}) {
            assertThatThrownBy(() -> runtime.execute(sql)).isInstanceOf(DataAccessException.class);
        }
        UUID family = migration.queryForObject("SELECT id FROM taxido.identity_refresh_family", UUID.class);
        assertThatThrownBy(() -> runtime.update("INSERT INTO taxido.identity_refresh_credential "
                + "VALUES (?, ?, ?, now(), now()+interval '1 day', NULL)", UUID.randomUUID(), family, tokens.hash(tokens.generate())))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> runtime.update("UPDATE taxido.identity_refresh_credential SET token_hash=?",
                new byte[] {1})).isInstanceOf(DataAccessException.class);
        UUID other = seed("fk@example.test");
        assertThatThrownBy(() -> runtime.update("UPDATE taxido.identity_session SET account_id=?", other))
                .isInstanceOf(DataAccessException.class);
        assertThat(me(first).statusCode()).isEqualTo(200);
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void refreshSecretsAreNotLoggedOrReturnedByWeb(CapturedOutput output) throws Exception {
        var mobile = mobileLogin(EMAIL);
        var next = tree(mobileRefresh(mobile.get("refreshToken").asString()));
        webLogin();
        String rawWeb = jar.get(policy.refreshCookieName());
        csrf();
        var response = webRefresh(jar.get(policy.csrfCookieName()));
        assertThat(response.body()).doesNotContain(rawWeb);
        assertThat(output.getAll()).doesNotContain(PASSWORD, rawWeb,
                mobile.get("refreshToken").asString(), next.get("refreshToken").asString());
    }

    private UUID seed(String email) {
        UUID id = UUID.randomUUID();
        migration.update("INSERT INTO taxido.identity_account VALUES (?, ?, 'ACTIVE', now(), now())", id, email);
        migration.update("INSERT INTO taxido.identity_credentials VALUES (?, ?)", id, passwords.encode(PASSWORD));
        migration.update("INSERT INTO taxido.identity_account_role VALUES (?, 'CUSTOMER')", id);
        return id;
    }

    private void expireAccess() {
        migration.update("UPDATE taxido.identity_session SET created_at=now()-interval '2 hours', "
                + "expires_at=now()-interval '1 hour'");
    }

    private JsonNode mobileLogin(String email) throws Exception {
        var response = send("POST", "/api/v1/auth/login", mapper.writeValueAsString(Map.of("email", email, "password", PASSWORD)),
                null, null, Map.of());
        assertThat(response.statusCode()).isEqualTo(200);
        return tree(response);
    }

    private void webLogin() throws Exception {
        csrf();
        var response = send("POST", "/api/v1/web/auth/login", mapper.writeValueAsString(Map.of("email", EMAIL, "password", PASSWORD)),
                jar.get(policy.csrfCookieName()), null, jar);
        assertThat(response.statusCode()).isEqualTo(204);
    }

    private void csrf() throws Exception {
        assertThat(send("GET", "/api/v1/web/auth/csrf", null, null, null, jar).statusCode()).isEqualTo(200);
    }

    private HttpResponse<String> webRefresh(String csrf) throws Exception {
        return send("POST", "/api/v1/web/auth/refresh", null, csrf, null, jar);
    }

    private String refreshBody(String token) {
        return mapper.writeValueAsString(Map.of("refreshToken", token));
    }

    private HttpResponse<String> mobileRefresh(String token) throws Exception {
        return send("POST", "/api/v1/auth/refresh", refreshBody(token), null, null, Map.of());
    }

    private HttpResponse<String> me(JsonNode session) throws Exception {
        return send("GET", "/api/v1/auth/me", null, null, session.get("accessToken").asString(), Map.of());
    }

    private JsonNode tree(HttpResponse<String> response) {
        return mapper.readTree(response.body());
    }

    private HttpResponse<String> send(String method, String path, String body, String csrf, String bearer,
                                       Map<String, String> cookies) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(15));
        if (!cookies.isEmpty()) builder.header("Cookie", cookies.entrySet().stream()
                .map(entry -> entry.getKey() + "=" + entry.getValue()).collect(java.util.stream.Collectors.joining("; ")));
        if (csrf != null) builder.header("X-XSRF-TOKEN", csrf);
        if (bearer != null) builder.header("Authorization", "Bearer " + bearer);
        if (body != null) builder.header("Content-Type", "application/json");
        builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        try (var client = HttpClient.newHttpClient()) {
            var response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            for (String header : response.headers().allValues("set-cookie")) {
                var cookie = HttpCookie.parse(header).getFirst();
                if (cookie.getMaxAge() == 0) cookies.remove(cookie.getName());
                else cookies.put(cookie.getName(), cookie.getValue());
            }
            return response;
        }
    }
}
