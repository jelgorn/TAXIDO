package eu.taxido.backend;

import java.net.HttpCookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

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
import org.springframework.context.annotation.Import;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles("test")
@Import(WebAuthenticationIntegrationTest.SecurityProbe.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class WebAuthenticationIntegrationTest {

    private static final String EMAIL = "web@example.test";
    private static final String PASSWORD = "Web-integration-test-password";
    private static final String APP_PASSWORD = UUID.randomUUID().toString();
    private static final String MIGRATION_PASSWORD = UUID.randomUUID().toString();
    private static final String PROBE = "/api/v1/admin/security-test";

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17.11-alpine")
            .withDatabaseName("taxido_web_test").withUsername("test_bootstrap")
            .withPassword(UUID.randomUUID().toString())
            .withEnv("TAXIDO_DB_APP_PASSWORD", APP_PASSWORD)
            .withEnv("TAXIDO_DB_MIGRATION_PASSWORD", MIGRATION_PASSWORD)
            .withCopyFileToContainer(MountableFile.forHostPath(
                    Path.of("docker/postgres/00-bootstrap.sh").toAbsolutePath()),
                    "/docker-entrypoint-initdb.d/00-bootstrap.sh")
            .withCopyFileToContainer(MountableFile.forHostPath(
                    Path.of("docker/postgres/bootstrap.sql").toAbsolutePath()), "/opt/taxido/bootstrap.sql");

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), "taxido_migration", MIGRATION_PASSWORD)
                .defaultSchema("taxido").schemas("taxido").createSchemas(false).cleanDisabled(true)
                .load().migrate();
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.password", () -> APP_PASSWORD);
    }

    @Autowired
    private PasswordEncoder passwords;
    @Autowired
    private WebCookiePolicy policy;
    @Autowired
    private ObjectMapper mapper;
    @LocalServerPort
    private int port;

    private JdbcTemplate migrationJdbc;
    private final Map<String, String> jar = new LinkedHashMap<>();

    @BeforeEach
    void activeAccountFixtureInIsolatedDatabase() {
        migrationJdbc = new JdbcTemplate(new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(), "taxido_migration", MIGRATION_PASSWORD));
        migrationJdbc.execute("TRUNCATE taxido.identity_account CASCADE");
        migrationJdbc.execute("TRUNCATE taxido.identity_rate_limit");
        UUID id = UUID.randomUUID();
        migrationJdbc.update("INSERT INTO taxido.identity_account VALUES (?, ?, 'ACTIVE', now(), now())", id, EMAIL);
        migrationJdbc.update("INSERT INTO taxido.identity_credentials VALUES (?, ?)", id, passwords.encode(PASSWORD));
        migrationJdbc.update("INSERT INTO taxido.identity_account_role VALUES (?, 'CUSTOMER')", id);
        jar.clear();
    }

    @Test
    void csrfBootstrapIsPublicAndCookieIsReadableOnlyForCsrf() throws Exception {
        var response = csrf();
        assertThat(response.statusCode()).isEqualTo(200);
        var metadata = mapper.readTree(response.body());
        assertThat(metadata.get("headerName").asString()).isEqualTo("X-XSRF-TOKEN");
        assertThat(metadata.get("cookieName").asString()).isEqualTo(policy.csrfCookieName());
        assertThat(jar.containsKey(policy.csrfCookieName())).isTrue();
        assertThat(jar.containsKey(policy.sessionCookieName())).isFalse();
        assertThat(response.headers().firstValue("cache-control")).contains("no-store");
        assertThat(response.headers().allValues("set-cookie").stream().anyMatch(value -> value.contains("HttpOnly")))
                .isFalse();
    }

    @Test
    void loginSetsSecureHostOnlyCookieWithoutReturningSessionCredentials() throws Exception {
        csrf();
        var response = webLogin(csrfValue());
        assertThat(response.statusCode()).isEqualTo(204);
        assertThat(response.body()).isEmpty();
        var header = response.headers().allValues("set-cookie").stream()
                .filter(value -> value.startsWith(policy.sessionCookieName() + "=")).findFirst().orElseThrow();
        var cookie = HttpCookie.parse(header).getFirst();
        assertThat(cookie.isHttpOnly()).isTrue();
        assertThat(cookie.getSecure()).isTrue();
        assertThat(cookie.getName()).isEqualTo("__Host-TAXIDO_SESSION");
        assertThat(cookie.getPath()).isEqualTo("/");
        assertThat(cookie.getDomain()).isNull();
        assertThat(header.contains("SameSite=Lax")).isTrue();
        assertThat(cookie.getMaxAge()).isBetween(1L, 900L);
        var remaining = migrationJdbc.queryForObject("SELECT extract(epoch FROM expires_at - now())::integer "
                + "FROM taxido.identity_session", Integer.class);
        assertThat(cookie.getMaxAge()).isLessThanOrEqualTo(remaining.longValue());
        assertThat(response.headers().allValues("set-cookie").stream().anyMatch(value -> value.startsWith("JSESSIONID=")))
                .isFalse();
    }

    @Test
    void loginWithoutCsrfIsRejectedWithoutCreatingSession() throws Exception {
        var response = webLogin(null);
        assertCsrfRejected(response);
        assertThat(migrationJdbc.queryForObject("SELECT count(*) FROM taxido.identity_session", Integer.class)).isZero();
    }

    @Test
    void loginWithCookieButWithoutMatchingHeaderIsRejected() throws Exception {
        csrf();
        assertCsrfRejected(webLogin(null));
    }

    @Test
    void invalidCsrfHeaderIsRejected() throws Exception {
        csrf();
        assertCsrfRejected(webLogin("invalid"));
    }

    @Test
    void wrongPasswordIsGenericAndDoesNotSetSessionCookie() throws Exception {
        csrf();
        var response = send("POST", "/api/v1/web/auth/login", mapper.writeValueAsString(
                Map.of("email", EMAIL, "password", "wrong-password")), csrfValue(), null, jar);
        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(jar.containsKey(policy.sessionCookieName())).isFalse();
        assertThat(mapper.readTree(response.body()).get("code").asString()).isEqualTo("INVALID_CREDENTIALS");
    }

    @Test
    void cookieMeReturnsOnlyOwnIdentity() throws Exception {
        loggedIn();
        var response = send("GET", "/api/v1/web/auth/me?accountId=" + UUID.randomUUID(), null, null, null, jar);
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(mapper.readTree(response.body()).get("email").asString()).isEqualTo(EMAIL);
        assertThat(response.body().contains("CUSTOMER")).isTrue();
        assertThat(response.body().contains("token")).isFalse();
        assertThat(response.body().contains("hash")).isFalse();
    }

    @Test
    void anonymousMeIs401WithoutHtmlRedirect() throws Exception {
        var response = send("GET", "/api/v1/web/auth/me", null, null, null, jar);
        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.headers().allValues("location")).isEmpty();
    }

    @Test
    void expiredCookieSessionIsRejectedAndCanRecoverThroughCsrfBootstrap() throws Exception {
        loggedIn();
        migrationJdbc.update("UPDATE taxido.identity_session SET created_at=now()-interval '2 hours', "
                + "expires_at=now()-interval '1 hour'");
        assertThat(send("GET", "/api/v1/web/auth/me", null, null, null, jar).statusCode()).isEqualTo(401);
        assertThat(csrf().statusCode()).isEqualTo(200);
        assertThat(jar.containsKey(policy.sessionCookieName())).isFalse();
        assertThat(webLogin(csrfValue()).statusCode()).isEqualTo(204);
    }

    @Test
    void disabledAccountCannotContinueCookieSession() throws Exception {
        loggedIn();
        migrationJdbc.update("UPDATE taxido.identity_account SET state='DISABLED'");
        assertThat(send("GET", "/api/v1/web/auth/me", null, null, null, jar).statusCode()).isEqualTo(401);
    }

    @Test
    void logoutWithoutCsrfDoesNotRevokeSession() throws Exception {
        loggedIn();
        assertCsrfRejected(send("POST", "/api/v1/web/auth/logout", null, null, null, jar));
        assertThat(send("GET", "/api/v1/web/auth/me", null, null, null, jar).statusCode()).isEqualTo(200);
    }

    @Test
    void logoutRevokesDatabaseSessionAndExpiresBrowserCookie() throws Exception {
        loggedIn();
        csrf();
        String oldSession = jar.get(policy.sessionCookieName());
        var response = send("POST", "/api/v1/web/auth/logout", null, csrfValue(), null, jar);
        assertThat(response.statusCode()).isEqualTo(204);
        assertThat(jar.containsKey(policy.sessionCookieName())).isFalse();
        assertThat(jar.containsKey(policy.csrfCookieName())).isFalse();
        assertThat(migrationJdbc.queryForObject("SELECT revoked_at IS NOT NULL FROM taxido.identity_session", Boolean.class))
                .isTrue();
        var replay = new LinkedHashMap<String, String>();
        replay.put(policy.sessionCookieName(), oldSession);
        assertThat(send("GET", "/api/v1/web/auth/me", null, null, null, replay).statusCode()).isEqualTo(401);
    }

    @Test
    void csrfIsRefreshedAfterLoginAndLogoutAndOldHeadersFail() throws Exception {
        csrf();
        String beforeLogin = csrfValue();
        assertThat(webLogin(beforeLogin).statusCode()).isEqualTo(204);
        assertThat(jar.containsKey(policy.csrfCookieName())).isFalse();
        csrf();
        String afterLogin = csrfValue();
        assertThat(beforeLogin.equals(afterLogin)).isFalse();
        assertCsrfRejected(send("POST", "/api/v1/web/auth/logout", null, beforeLogin, null, jar));
        assertThat(send("POST", "/api/v1/web/auth/logout", null, afterLogin, null, jar).statusCode()).isEqualTo(204);
        csrf();
        assertThat(afterLogin.equals(csrfValue())).isFalse();
        assertCsrfRejected(webLogin(afterLogin));
    }

    @Test
    void successfulLoginAlwaysReplacesTheBrowserSessionToken() throws Exception {
        loggedIn();
        String first = jar.get(policy.sessionCookieName());
        csrf();
        assertThat(webLogin(csrfValue()).statusCode()).isEqualTo(204);
        assertThat(first.equals(jar.get(policy.sessionCookieName()))).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/v1/web/auth/login", "/api/v1/web/auth/logout", "/api/v1/auth/logout", PROBE})
    void mixedBearerAndCookieNeverBypassesCsrf(String path) throws Exception {
        loggedIn();
        String bearer = bearerLogin();
        var response = send("POST", path, path.endsWith("login") ? credentials() : null, null, bearer, jar);
        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(mapper.readTree(response.body()).get("code").asString()).isEqualTo("AMBIGUOUS_CREDENTIALS");
        assertThat(migrationJdbc.queryForObject("SELECT count(*) FROM taxido.identity_session WHERE revoked_at IS NOT NULL",
                Integer.class)).isZero();
    }

    @Test
    void cookieCannotUseMobileMeOrMobileLogoutCsrfExemption() throws Exception {
        loggedIn();
        assertThat(send("GET", "/api/v1/auth/me", null, null, null, jar).statusCode()).isEqualTo(401);
        assertThat(send("POST", "/api/v1/auth/logout", null, null, null, jar).statusCode()).isEqualTo(401);
        assertThat(send("GET", "/api/v1/web/auth/me", null, null, null, jar).statusCode()).isEqualTo(200);
    }

    @Test
    void bearerCannotAuthenticateWebEndpoints() throws Exception {
        String token = bearerLogin();
        assertThat(send("GET", "/api/v1/web/auth/me", null, null, token, jar).statusCode()).isEqualTo(401);
        assertThat(send("POST", "/api/v1/web/auth/logout", null, null, token, jar).statusCode()).isEqualTo(401);
    }

    @Test
    void mobileBearerFlowStillNeedsNoCsrfOrCookies() throws Exception {
        String token = bearerLogin();
        var me = send("GET", "/api/v1/auth/me", null, null, token, jar);
        assertThat(me.statusCode()).isEqualTo(200);
        assertThat(me.headers().allValues("set-cookie")).isEmpty();
        assertThat(send("POST", "/api/v1/auth/logout", null, null, token, jar).statusCode()).isEqualTo(204);
        assertThat(send("GET", "/api/v1/auth/me", null, null, token, jar).statusCode()).isEqualTo(401);
    }

    @Test
    void sharedApiRequiresCsrfForCookieButNotForVerifiedBearer() throws Exception {
        adminRole();
        loggedIn();
        csrf();
        assertCsrfRejected(send("POST", PROBE, null, null, null, jar));
        assertCsrfRejected(send("POST", PROBE, null, "invalid", null, jar));
        assertThat(send("POST", PROBE, null, csrfValue(), null, jar).statusCode()).isEqualTo(204);
        assertThat(send("POST", PROBE, null, null, bearerLogin(), new LinkedHashMap<>()).statusCode()).isEqualTo(204);
    }

    @Test
    void addingAnInvalidAuthorizationHeaderDoesNotGrantCsrfExemption() throws Exception {
        adminRole();
        loggedIn();
        assertThat(send("POST", PROBE, null, null, "invalid", jar).statusCode()).isEqualTo(400);
        assertThat(send("POST", PROBE, null, null, "invalid", new LinkedHashMap<>()).statusCode()).isEqualTo(401);
    }

    @Test
    void cookieCustomerStillCannotReachAdminApiEvenWithCorrectCsrf() throws Exception {
        loggedIn();
        csrf();
        var response = send("POST", PROBE, null, csrfValue(), null, jar);
        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(mapper.readTree(response.body()).get("code").asString()).isEqualTo("FORBIDDEN");
    }

    @Test
    void duplicateSessionCookiesAreRejectedRatherThanChoosingAnIdentity() throws Exception {
        loggedIn();
        String cookie = policy.sessionCookieName() + "=" + jar.get(policy.sessionCookieName());
        try (var client = HttpClient.newHttpClient()) {
            var response = client.send(HttpRequest.newBuilder(URI.create(base() + "/api/v1/web/auth/me"))
                    .header("Cookie", cookie + "; " + cookie).GET().build(), HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(400);
        }
    }

    @Test
    void productionDoesNotAcceptDevelopmentCookieName() throws Exception {
        loggedIn();
        String token = jar.remove(policy.sessionCookieName());
        jar.put("TAXIDO_DEV_SESSION", token);
        assertThat(send("GET", "/api/v1/web/auth/me", null, null, null, jar).statusCode()).isEqualTo(401);
    }

    @Test
    void csrfCookieIsNotAnAuthenticationCookieOrAmbiguousCredential() throws Exception {
        csrf();
        String token = bearerLogin();
        assertThat(send("GET", "/api/v1/auth/me", null, null, token, jar).statusCode()).isEqualTo(200);
        assertThat(send("GET", "/api/v1/web/auth/me", null, null, null, jar).statusCode()).isEqualTo(401);
    }

    @Test
    void publicHealthRemainsPublicAndDoesNotMintCookies() throws Exception {
        loggedIn();
        var response = send("GET", "/actuator/health", null, null, null, jar);
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo("{\"status\":\"UP\"}");
        assertThat(response.headers().allValues("set-cookie")).isEmpty();
    }

    @Test
    void credentialedCorsIsNotOpenedToForeignOrigins() throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            var response = client.send(HttpRequest.newBuilder(URI.create(base() + "/api/v1/web/auth/login"))
                    .header("Origin", "https://untrusted.example")
                    .header("Access-Control-Request-Method", "POST")
                    .method("OPTIONS", HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isBetween(400, 499);
            assertThat(response.headers().allValues("access-control-allow-origin")).isEmpty();
            assertThat(response.headers().allValues("access-control-allow-credentials")).isEmpty();
        }
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void webSessionTokenAndPasswordAreNotReturnedOrLogged(CapturedOutput output) throws Exception {
        loggedIn();
        String token = jar.get(policy.sessionCookieName());
        var me = send("GET", "/api/v1/web/auth/me", null, null, null, jar);
        assertThat(me.body().contains(token)).isFalse();
        assertThat(output.getAll().contains(token)).isFalse();
        assertThat(output.getAll().contains(PASSWORD)).isFalse();
    }

    private void adminRole() {
        migrationJdbc.update("INSERT INTO taxido.identity_account_role SELECT id, 'ADMIN' FROM taxido.identity_account");
    }

    private void loggedIn() throws Exception {
        csrf();
        assertThat(webLogin(csrfValue()).statusCode()).isEqualTo(204);
    }

    private HttpResponse<String> csrf() throws Exception {
        return send("GET", "/api/v1/web/auth/csrf", null, null, null, jar);
    }

    private String csrfValue() {
        return jar.get(policy.csrfCookieName());
    }

    private HttpResponse<String> webLogin(String csrf) throws Exception {
        return send("POST", "/api/v1/web/auth/login", credentials(), csrf, null, jar);
    }

    private String bearerLogin() throws Exception {
        var response = send("POST", "/api/v1/auth/login", credentials(), null, null, new LinkedHashMap<>());
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().allValues("set-cookie")).isEmpty();
        return mapper.readTree(response.body()).get("accessToken").asString();
    }

    private String credentials() {
        return mapper.writeValueAsString(Map.of("email", EMAIL, "password", PASSWORD));
    }

    private void assertCsrfRejected(HttpResponse<String> response) {
        assertThat(response.statusCode()).isEqualTo(403);
        assertThat(mapper.readTree(response.body()).get("code").asString()).isEqualTo("CSRF_INVALID");
    }

    private HttpResponse<String> send(String method, String path, String body, String csrf, String bearer,
                                       Map<String, String> cookies) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create(base() + path));
        if (!cookies.isEmpty()) {
            builder.header("Cookie", cookies.entrySet().stream().map(entry -> entry.getKey() + "=" + entry.getValue())
                    .collect(java.util.stream.Collectors.joining("; ")));
        }
        if (csrf != null) {
            builder.header("X-XSRF-TOKEN", csrf);
        }
        if (bearer != null) {
            builder.header("Authorization", "Bearer " + bearer);
        }
        if (body != null) {
            builder.header("Content-Type", "application/json");
        }
        builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        try (var client = HttpClient.newHttpClient()) {
            var response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            for (String header : response.headers().allValues("set-cookie")) {
                var cookie = HttpCookie.parse(header).getFirst();
                if (cookie.getMaxAge() == 0) {
                    cookies.remove(cookie.getName());
                } else {
                    cookies.put(cookie.getName(), cookie.getValue());
                }
            }
            return response;
        }
    }

    private String base() {
        return "http://127.0.0.1:" + port;
    }

    // Test-only endpoint, absent from the application JAR, verifies both transports on one shared API.
    @RestController
    static class SecurityProbe {
        @PostMapping(PROBE)
        ResponseEntity<Void> mutate() {
            return ResponseEntity.noContent().build();
        }
    }
}
