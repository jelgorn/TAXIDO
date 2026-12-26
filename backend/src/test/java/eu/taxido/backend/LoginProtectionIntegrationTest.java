package eu.taxido.backend;

import java.net.HttpCookie;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import eu.taxido.backend.identity.infrastructure.TokenSecrets;
import eu.taxido.backend.identity.infrastructure.WebCookiePolicy;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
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

/** Nobody may be locked out by a stranger who knows the e-mail, and guessing still has to be slow. */
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles("test")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class LoginProtectionIntegrationTest {

    private static final String EMAIL = "victim@example.test";
    private static final String PASSWORD = "Correct-protection-password";
    private static final String WRONG = "Wrong-protection-password";
    private static final String OWNER = "127.0.0.1";
    private static final String ATTACKER = "127.0.0.66";
    private static final String DEVICE = "X-Device-Token";
    private static final String ATTEMPT = "X-Refresh-Attempt";
    private static final String APP_PASSWORD = UUID.randomUUID().toString();
    private static final String MIGRATION_PASSWORD = UUID.randomUUID().toString();

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgisTestContainer()
            .withDatabaseName("taxido_login_test").withUsername("test_bootstrap")
            .withPassword(UUID.randomUUID().toString())
            .withEnv("TAXIDO_DB_APP_PASSWORD", APP_PASSWORD)
            .withEnv("TAXIDO_DB_MIGRATION_PASSWORD", MIGRATION_PASSWORD)
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/00-bootstrap.sh").toAbsolutePath()),
                    "/docker-entrypoint-initdb.d/00-bootstrap.sh")
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/bootstrap.sql").toAbsolutePath()),
                    "/opt/taxido/bootstrap.sql");

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), "taxido_migration", MIGRATION_PASSWORD)
                .defaultSchema("taxido").createSchemas(false).load().migrate();
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.password", () -> APP_PASSWORD);
        registry.add("taxido.identity.delivery-enabled", () -> false);
    }

    @Autowired private PasswordEncoder passwords;
    @Autowired private TokenSecrets tokens;
    @Autowired private ObjectMapper mapper;
    @Autowired private WebCookiePolicy policy;
    @LocalServerPort private int port;
    private JdbcTemplate owner;
    private UUID account;

    @BeforeEach
    void fixture() {
        owner = new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(), "taxido_migration", MIGRATION_PASSWORD));
        owner.execute("TRUNCATE taxido.identity_account CASCADE");
        owner.execute("TRUNCATE taxido.identity_rate_limit");
        account = seed(EMAIL);
    }

    @Test
    void repeatedCorrectLoginsAreNeverCountedAsFailures() throws Exception {
        for (int i = 0; i < 20; i++) assertThat(login(OWNER, EMAIL, PASSWORD).statusCode()).isEqualTo(200);
        assertThat(attempts("LOGIN_FAILED_SOURCE")).isZero();
        assertThat(attempts("LOGIN_FAILED_ACCOUNT")).isZero();
        assertThat(attempts("LOGIN_IP")).isEqualTo(20);
    }

    @Test
    void strangerWhoKnowsTheEmailCannotLockTheOwnerOut() throws Exception {
        for (int i = 0; i < 5; i++) assertThat(login(ATTACKER, EMAIL, WRONG).statusCode()).isEqualTo(401);
        // Even the right password is refused to the guessing source, otherwise the limit would protect nothing.
        assertThat(login(ATTACKER, EMAIL, PASSWORD).statusCode()).isEqualTo(429);
        assertThat(login(OWNER, EMAIL, PASSWORD).statusCode()).isEqualTo(200);
        assertThat(login(ATTACKER, EMAIL, PASSWORD).statusCode()).isEqualTo(429);
    }

    @Test
    void refusedRequestsNeitherProlongTheDelayNorUseUpTheSharedAddress() throws Exception {
        for (int i = 0; i < 5; i++) login(ATTACKER, EMAIL, WRONG);
        var until = retryAt("LOGIN_FAILED_SOURCE");
        for (int i = 0; i < 40; i++) assertThat(login(ATTACKER, EMAIL, WRONG).statusCode()).isEqualTo(429);
        assertThat(retryAt("LOGIN_FAILED_SOURCE")).isEqualTo(until);
        assertThat(attempts("LOGIN_IP")).isEqualTo(5);
        seed("neighbour@example.test");
        assertThat(login(ATTACKER, "neighbour@example.test", PASSWORD).statusCode()).isEqualTo(200);
    }

    @Test
    void delayGrowsWithEveryFurtherFailureAndASuccessForgetsIt() throws Exception {
        for (int i = 0; i < 5; i++) login(OWNER, EMAIL, WRONG);
        for (int minutes : new int[] {1, 2, 4, 8, 16, 32, 60, 60}) {
            long retryAfter = Long.parseLong(login(OWNER, EMAIL, PASSWORD).headers().firstValue("retry-after").orElseThrow());
            assertThat(retryAfter).isBetween(minutes * 60L - 10, minutes * 60L + 1);
            elapse();
            owner.update("DELETE FROM taxido.identity_rate_limit WHERE scope='LOGIN_FAILED_ACCOUNT'");
            assertThat(login(OWNER, EMAIL, WRONG).statusCode()).isEqualTo(401);
        }
        elapse();
        assertThat(login(OWNER, EMAIL, PASSWORD).statusCode()).isEqualTo(200);
        for (int i = 0; i < 4; i++) assertThat(login(OWNER, EMAIL, WRONG).statusCode()).isEqualTo(401);
        assertThat(login(OWNER, EMAIL, PASSWORD).statusCode()).isEqualTo(200);
    }

    @Test
    void distributedAttackIsSlowedWhileAKnownDeviceStillSignsIn() throws Exception {
        String device = login(OWNER, EMAIL, PASSWORD).headers().firstValue(DEVICE).orElseThrow();
        for (int i = 0; i < 10; i++) assertThat(login("127.0.1." + (i + 1), EMAIL, WRONG).statusCode()).isEqualTo(401);
        assertThat(login("127.0.1.99", EMAIL, PASSWORD).statusCode()).isEqualTo(429);
        // The owner has moved to another network: only the device token tells them from the attackers.
        assertThat(login("127.0.2.1", EMAIL, PASSWORD).statusCode()).isEqualTo(429);
        var signedIn = login("127.0.2.1", EMAIL, PASSWORD, Map.of(DEVICE, device));
        assertThat(signedIn.statusCode()).isEqualTo(200);
        assertThat(signedIn.headers().firstValue(DEVICE)).contains(device);
    }

    @Test
    void deviceTokenIsBoundToItsAccountHasItsOwnBudgetAndNeverSignsIn() throws Exception {
        String device = login(OWNER, EMAIL, PASSWORD).headers().firstValue(DEVICE).orElseThrow();
        assertThat(owner.queryForObject("SELECT count(*) FROM taxido.identity_known_device WHERE token_hash=?", Integer.class,
                (Object) tokens.hash("device:" + device))).isOne();
        assertThat(send(OWNER, "GET", "/api/v1/auth/me", null, Map.of("Authorization", "Bearer " + device)).statusCode()).isEqualTo(401);
        for (int i = 0; i < 5; i++) assertThat(login("127.0.3." + i, EMAIL, WRONG, Map.of(DEVICE, device)).statusCode()).isEqualTo(401);
        // Changing the address does not give a stolen device token more guesses.
        assertThat(login("127.0.3.9", EMAIL, PASSWORD, Map.of(DEVICE, device)).statusCode()).isEqualTo(429);
        assertThat(attempts("LOGIN_FAILED_ACCOUNT")).isZero();
        seed("other@example.test");
        for (int i = 0; i < 5; i++) assertThat(login("127.0.3.10", "other@example.test", WRONG, Map.of(DEVICE, device)).statusCode()).isEqualTo(401);
        assertThat(attempts("LOGIN_FAILED_SOURCE")).isEqualTo(5);
    }

    @Test
    void peopleBehindOneAddressDoNotLimitEachOther() throws Exception {
        for (int i = 0; i < 40; i++) seedLike(EMAIL, "office" + i + "@example.test");
        for (int i = 0; i < 40; i++) assertThat(login(OWNER, "office" + i + "@example.test", PASSWORD).statusCode()).isEqualTo(200);
    }

    @Test
    void credentialStuffingFromOneAddressStopsButKnownDevicesBehindItDoNot() throws Exception {
        String device = login(ATTACKER, EMAIL, PASSWORD).headers().firstValue(DEVICE).orElseThrow();
        for (int i = 0; i < 30; i++) assertThat(login(ATTACKER, "stuffed" + i + "@example.test", WRONG).statusCode()).isEqualTo(401);
        assertThat(login(ATTACKER, "stuffed30@example.test", WRONG).statusCode()).isEqualTo(429);
        assertThat(login(ATTACKER, EMAIL, PASSWORD).statusCode()).isEqualTo(429);
        assertThat(login(ATTACKER, EMAIL, PASSWORD, Map.of(DEVICE, device)).statusCode()).isEqualTo(200);
        assertThat(login(OWNER, EMAIL, PASSWORD).statusCode()).isEqualTo(200);
    }

    @Test
    void parallelGuessesCannotExceedTheBudgetAndParallelCorrectLoginsAllSucceed() throws Exception {
        assertThat(parallel(20, () -> login(ATTACKER, EMAIL, WRONG).statusCode()).stream().filter(code -> code == 401)).hasSize(5);
        assertThat(parallel(10, () -> login(OWNER, EMAIL, PASSWORD).statusCode())).containsOnly(200);
        assertThat(parallel(20, () -> login(ATTACKER, "nobody@example.test", WRONG).statusCode()).stream().filter(code -> code == 401)).hasSize(5);
    }

    @Test
    void forwardedHeadersCannotChangeTheSource() throws Exception {
        for (int i = 0; i < 6; i++) {
            var spoofed = Map.of("X-Forwarded-For", "203.0.113." + i, "X-Real-IP", "203.0.113." + i, "Forwarded", "for=203.0.113." + i);
            assertThat(login(ATTACKER, EMAIL, WRONG, spoofed).statusCode()).isEqualTo(i < 5 ? 401 : 429);
        }
        assertThat(login(OWNER, EMAIL, PASSWORD, Map.of("X-Forwarded-For", ATTACKER)).statusCode()).isEqualTo(200);
    }

    @Test
    void unknownPendingAndDisabledAccountsAnswerLikeAnExistingOne() throws Exception {
        UUID pending = seed("pending@example.test"), disabled = seed("disabled@example.test");
        owner.update("UPDATE taxido.identity_account SET state='PENDING_VERIFICATION', email_verified_at=NULL WHERE id=?", pending);
        owner.update("UPDATE taxido.identity_account SET state='DISABLED' WHERE id=?", disabled);
        for (var guess : List.of(List.of(EMAIL, WRONG), List.of("unknown@example.test", WRONG),
                List.of("pending@example.test", PASSWORD), List.of("disabled@example.test", PASSWORD))) {
            String rejected = null;
            for (int i = 0; i < 5; i++) {
                var response = login(ATTACKER, guess.get(0), guess.get(1));
                assertThat(response.statusCode()).isEqualTo(401);
                assertThat(response.headers().firstValue(DEVICE)).isEmpty();
                rejected = response.body();
            }
            assertThat(rejected).contains("INVALID_CREDENTIALS");
            var limited = login(ATTACKER, guess.get(0), guess.get(1));
            assertThat(limited.statusCode()).isEqualTo(429);
            assertThat(limited.headers().firstValue("retry-after").map(Long::parseLong).orElseThrow()).isBetween(50L, 61L);
        }
    }

    @Test
    void webBrowserIsRecognisedByAnHttpOnlyCookie() throws Exception {
        var jar = new LinkedHashMap<String, String>();
        var first = webLogin(OWNER, PASSWORD, jar);
        assertThat(first.statusCode()).isEqualTo(204);
        assertThat(first.headers().allValues("set-cookie")).anyMatch(value -> value.startsWith(policy.deviceCookieName() + "=")
                && value.contains("HttpOnly") && value.contains("Secure") && value.contains("SameSite=Lax") && value.contains("Path=/;"));
        for (int i = 0; i < 10; i++) login("127.0.4." + (i + 1), EMAIL, WRONG);
        assertThat(webLogin("127.0.5.1", PASSWORD, new LinkedHashMap<>()).statusCode()).isEqualTo(429);
        var browser = new LinkedHashMap<>(Map.of(policy.deviceCookieName(), jar.get(policy.deviceCookieName())));
        assertThat(webLogin("127.0.5.1", PASSWORD, browser).statusCode()).isEqualTo(204);
    }

    @Test
    void passwordResetIsAWayBackDuringAnAttackAndForgetsOldDevices() throws Exception {
        String stolen = login(ATTACKER, EMAIL, PASSWORD).headers().firstValue(DEVICE).orElseThrow();
        for (int i = 0; i < 5; i++) login(OWNER, EMAIL, WRONG);
        assertThat(login(OWNER, EMAIL, PASSWORD).statusCode()).isEqualTo(429);
        String token = tokens.generate(), changed = "Changed-protection-password";
        owner.update("INSERT INTO taxido.identity_password_reset(id,account_id,token_hash,created_at,expires_at,last_requested_at) "
                + "VALUES (?,?,?,now(),now()+interval '15 minutes',now())", UUID.randomUUID(), account, tokens.hash(token));
        var confirmed = send(OWNER, "POST", "/api/v1/auth/password-reset/confirm", Map.of("token", token, "newPassword", changed), Map.of());
        assertThat(confirmed.statusCode()).isEqualTo(204);
        assertThat(login(OWNER, EMAIL, changed).statusCode()).isEqualTo(200);
        for (int i = 0; i < 10; i++) login("127.0.6." + (i + 1), EMAIL, WRONG);
        assertThat(login("127.0.6.99", EMAIL, changed, Map.of(DEVICE, stolen)).statusCode()).isEqualTo(429);
        String fresh = confirmed.headers().firstValue(DEVICE).orElseThrow();
        assertThat(login("127.0.6.99", EMAIL, changed, Map.of(DEVICE, fresh)).statusCode()).isEqualTo(200);
    }

    @Test
    void strangerCannotUseUpTheOwnersRegistrationVerificationOrRecovery() throws Exception {
        var register = Map.of("email", "new@example.test", "password", PASSWORD);
        for (int i = 0; i < 4; i++) assertThat(post(ATTACKER, "/register", register).statusCode()).isEqualTo(i < 3 ? 202 : 429);
        assertThat(post(OWNER, "/register", register).statusCode()).isEqualTo(202);
        assertThat(post(OWNER, "/verification/resend", Map.of("email", "new@example.test")).statusCode()).isEqualTo(202);
        // However many sources ask, at most three messages an hour leave for one address.
        assertThat(owner.queryForObject("SELECT count(*) FROM taxido.identity_email_verification", Integer.class)).isOne();

        // An issued code no real code can match; failures count as for any other.
        owner.update("UPDATE taxido.identity_email_verification SET issued_at=now(),expires_at=now()+interval '600 seconds'");
        var guess = Map.of("email", "new@example.test", "code", "000000");
        for (int i = 0; i < 6; i++) assertThat(post(ATTACKER, "/verify-email", guess).statusCode()).isEqualTo(i < 5 ? 400 : 429);
        assertThat(owner.queryForObject("SELECT failed_attempts FROM taxido.identity_email_verification", Integer.class)).isEqualTo(5);
        assertThat(post(OWNER, "/verify-email", guess).statusCode()).isEqualTo(400);
        assertThat(owner.queryForObject("SELECT failed_attempts FROM taxido.identity_email_verification", Integer.class)).isEqualTo(6);
        for (int i = 0; i < 10; i++) post("127.0.7." + (i + 1), "/verify-email", guess);
        assertThat(owner.queryForObject("SELECT failed_attempts FROM taxido.identity_email_verification", Integer.class)).isEqualTo(10);

        for (int i = 0; i < 4; i++)
            assertThat(post(ATTACKER, "/password-reset/request", Map.of("email", EMAIL)).statusCode()).isEqualTo(i < 3 ? 202 : 429);
        assertThat(post(OWNER, "/password-reset/request", Map.of("email", EMAIL)).statusCode()).isEqualTo(202);
    }

    @Test
    void repeatedRefreshAfterALostResponseContinuesTheSession() throws Exception {
        String first = refreshToken(login(OWNER, EMAIL, PASSWORD)), attempt = tokens.generate();
        var lost = tree(refresh(first, attempt));
        var repeated = refresh(first, attempt);
        assertThat(repeated.statusCode()).isEqualTo(200);
        assertThat(me(lost).statusCode()).isEqualTo(401);
        assertThat(me(tree(repeated)).statusCode()).isEqualTo(200);
        // Lost more than once, for example on the edge of the signal.
        repeated = refresh(first, attempt);
        assertThat(repeated.statusCode()).isEqualTo(200);
        assertThat(owner.queryForObject("SELECT count(*) FROM taxido.identity_refresh_credential WHERE consumed_at IS NULL", Integer.class)).isOne();
        assertThat(refresh(refreshToken(repeated), tokens.generate()).statusCode()).isEqualTo(200);
    }

    @Test
    void stolenRefreshTokenCannotBeReplayedWithoutTheClientsSecret(CapturedOutput output) throws Exception {
        for (String thief : new String[] {null, tokens.generate(), "malformed"}) {
            String first = refreshToken(login(OWNER, EMAIL, PASSWORD));
            var current = tree(refresh(first, tokens.generate()));
            assertThat(refresh(first, thief).statusCode()).isEqualTo(401);
            assertThat(me(current).statusCode()).isEqualTo(401);
            assertThat(refresh(current.get("refreshToken").asString(), tokens.generate()).statusCode()).isEqualTo(401);
        }
        assertThat(output.getAll()).contains("Security event REFRESH_REUSED account=" + account);
    }

    @Test
    void repeatAfterTheSuccessorWasUsedOrReplacedEndsTheSession() throws Exception {
        String first = refreshToken(login(OWNER, EMAIL, PASSWORD)), attempt = tokens.generate();
        var second = tree(refresh(first, attempt));
        var third = tree(refresh(second.get("refreshToken").asString(), tokens.generate()));
        assertThat(refresh(first, attempt).statusCode()).isEqualTo(401);
        assertThat(me(third).statusCode()).isEqualTo(401);

        first = refreshToken(login(OWNER, EMAIL, PASSWORD));
        var undelivered = tree(refresh(first, attempt));
        var delivered = tree(refresh(first, attempt));
        assertThat(refresh(undelivered.get("refreshToken").asString(), tokens.generate()).statusCode()).isEqualTo(401);
        assertThat(me(delivered).statusCode()).isEqualTo(401);
    }

    @Test
    void parallelRepeatsOfOneAttemptLeaveOneUsableSession() throws Exception {
        String first = refreshToken(login(OWNER, EMAIL, PASSWORD)), attempt = tokens.generate();
        var answers = parallel(6, () -> refresh(first, attempt));
        assertThat(answers).allMatch(response -> response.statusCode() == 200);
        int usable = 0;
        for (var response : answers) if (me(tree(response)).statusCode() == 200) usable++;
        assertThat(usable).isOne();
    }

    @Test
    void lostResponseCannotOutliveLogoutOrTheTokenItself() throws Exception {
        String first = refreshToken(login(OWNER, EMAIL, PASSWORD)), attempt = tokens.generate();
        refresh(first, attempt);
        owner.update("UPDATE taxido.identity_refresh_credential SET created_at=now()-interval '8 days',expires_at=now()-interval '1 second' WHERE consumed_at IS NOT NULL");
        assertThat(refresh(first, attempt).statusCode()).isEqualTo(401);

        first = refreshToken(login(OWNER, EMAIL, PASSWORD));
        refresh(first, attempt);
        assertThat(post(OWNER, "/logout", Map.of("refreshToken", first)).statusCode()).isEqualTo(204);
        assertThat(refresh(first, attempt).statusCode()).isEqualTo(401);
    }

    @Test
    void webRefreshCanBeRepeatedWithTheSameCookieAndAttempt() throws Exception {
        var jar = new LinkedHashMap<String, String>();
        webLogin(OWNER, PASSWORD, jar);
        String attempt = tokens.generate();
        var before = new LinkedHashMap<>(jar);
        assertThat(webRefresh(before, attempt).statusCode()).isEqualTo(204);
        assertThat(webRefresh(jar, attempt).statusCode()).isEqualTo(204);
        assertThat(sendWithCookies(OWNER, "GET", "/api/v1/web/auth/me", null, Map.of(), jar).statusCode()).isEqualTo(200);
    }

    @Test
    void validRefreshesFromOneAddressAreNotLimitedTogether() throws Exception {
        String token = refreshToken(login(OWNER, EMAIL, PASSWORD));
        for (int i = 0; i < 70; i++) {
            var response = refresh(token, tokens.generate());
            assertThat(response.statusCode()).isEqualTo(200);
            token = refreshToken(response);
        }
        for (int i = 0; i < 60; i++) assertThat(refresh(tokens.generate(), null).statusCode()).isEqualTo(401);
        // A limited refresh does not consume the token.
        assertThat(refresh(token, null).statusCode()).isEqualTo(429);
        owner.execute("TRUNCATE taxido.identity_rate_limit");
        assertThat(refresh(token, null).statusCode()).isEqualTo(200);
    }

    @Test
    void onlyAnAdministratorReachesOperationsAndSecurityEventsHoldNoSecrets(CapturedOutput output) throws Exception {
        String customer = tree(login(OWNER, EMAIL, PASSWORD)).get("accessToken").asString();
        UUID driver = seed("driver@example.test"), admin = seed("admin@example.test");
        owner.update("INSERT INTO taxido.identity_account_role VALUES (?,'DRIVER')", driver);
        owner.update("INSERT INTO taxido.identity_account_role VALUES (?,'ADMIN')", admin);
        String driverToken = tree(login(OWNER, "driver@example.test", PASSWORD)).get("accessToken").asString();
        for (String path : List.of("/api/v1/admin/operations/overview", "/api/v1/admin/drivers", "/api/v1/admin/anything")) {
            assertThat(send(OWNER, "GET", path, null, Map.of()).statusCode()).isEqualTo(401);
            for (String token : List.of(customer, driverToken))
                assertThat(send(OWNER, "GET", path, null, Map.of("Authorization", "Bearer " + token)).statusCode()).isEqualTo(403);
        }
        assertThat(login(OWNER, "admin@example.test", WRONG).statusCode()).isEqualTo(401);
        assertThat(login(OWNER, "admin@example.test", PASSWORD).statusCode()).isEqualTo(200);
        for (int i = 0; i < 5; i++) login(ATTACKER, "admin@example.test", WRONG);
        assertThat(output.getAll()).contains("ADMIN_ACCESS_DENIED account=" + account, "ADMIN_ACCESS_DENIED account=" + driver,
                "ADMIN_LOGIN_FAILED account=" + admin, "ADMIN_LOGIN account=" + admin, "LOGIN_DELAYED counter=LOGIN_FAILED_SOURCE account=" + admin)
                .doesNotContain(PASSWORD, WRONG, customer, driverToken, "admin@example.test", ATTACKER);
    }

    @Test
    void attemptSecretsAndDeviceTokensAreStoredOnlyAsHashes(CapturedOutput output) throws Exception {
        var session = login(OWNER, EMAIL, PASSWORD);
        String device = session.headers().firstValue(DEVICE).orElseThrow(), attempt = tokens.generate();
        assertThat(refresh(refreshToken(session), attempt).statusCode()).isEqualTo(200);
        String stored = owner.queryForObject("SELECT string_agg(encode(attempt_hash,'hex'),',') FROM taxido.identity_refresh_credential", String.class);
        assertThat(stored).isEqualTo(java.util.HexFormat.of().formatHex(tokens.hash("attempt:" + attempt)));
        assertThat(output.getAll()).doesNotContain(device, attempt);
        assertThat(session.body()).doesNotContain(device);
    }

    private UUID seed(String email) { return insert(email, passwords.encode(PASSWORD)); }

    private void seedLike(String original, String email) {
        insert(email, owner.queryForObject("SELECT c.password_hash FROM taxido.identity_credentials c JOIN taxido.identity_account a "
                + "ON a.id=c.account_id WHERE a.email_normalized=?", String.class, original));
    }

    private UUID insert(String email, String hash) {
        UUID id = UUID.randomUUID();
        owner.update("INSERT INTO taxido.identity_account VALUES (?, ?, 'ACTIVE', now(), now())", id, email);
        owner.update("INSERT INTO taxido.identity_credentials VALUES (?, ?)", id, hash);
        owner.update("INSERT INTO taxido.identity_account_role VALUES (?, 'CUSTOMER')", id);
        return id;
    }

    private int attempts(String scope) {
        return owner.queryForObject("SELECT coalesce(max(attempts),0) FROM taxido.identity_rate_limit WHERE scope=?", Integer.class, scope);
    }

    private java.sql.Timestamp retryAt(String scope) {
        return owner.queryForObject("SELECT retry_at FROM taxido.identity_rate_limit WHERE scope=?", java.sql.Timestamp.class, scope);
    }

    private void elapse() { owner.update("UPDATE taxido.identity_rate_limit SET retry_at=now()-interval '1 second'"); }

    private <T> List<T> parallel(int count, Callable<T> call) throws Exception {
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(count)) {
            var futures = new ArrayList<java.util.concurrent.Future<T>>();
            for (int i = 0; i < count; i++) futures.add(executor.submit(() -> { start.await(); return call.call(); }));
            start.countDown();
            var results = new ArrayList<T>();
            for (var future : futures) results.add(future.get(60, TimeUnit.SECONDS));
            return results;
        }
    }

    private HttpResponse<String> login(String from, String email, String password) throws Exception {
        return login(from, email, password, Map.of());
    }

    private HttpResponse<String> login(String from, String email, String password, Map<String, String> headers) throws Exception {
        return send(from, "POST", "/api/v1/auth/login", Map.of("email", email, "password", password), headers);
    }

    private HttpResponse<String> post(String from, String path, Object body) throws Exception {
        return send(from, "POST", "/api/v1/auth" + path, body, Map.of());
    }

    private HttpResponse<String> refresh(String token, String attempt) throws Exception {
        return send(OWNER, "POST", "/api/v1/auth/refresh", Map.of("refreshToken", token), attempt == null ? Map.of() : Map.of(ATTEMPT, attempt));
    }

    private HttpResponse<String> me(JsonNode session) throws Exception {
        return send(OWNER, "GET", "/api/v1/auth/me", null, Map.of("Authorization", "Bearer " + session.get("accessToken").asString()));
    }

    private HttpResponse<String> webLogin(String from, String password, Map<String, String> jar) throws Exception {
        return webPost(from, "/login", Map.of("email", EMAIL, "password", password), Map.of(), jar);
    }

    private HttpResponse<String> webRefresh(Map<String, String> jar, String attempt) throws Exception {
        return webPost(OWNER, "/refresh", null, Map.of(ATTEMPT, attempt), jar);
    }

    private HttpResponse<String> webPost(String from, String path, Object body, Map<String, String> headers, Map<String, String> jar) throws Exception {
        assertThat(sendWithCookies(from, "GET", "/api/v1/web/auth/csrf", null, Map.of(), jar).statusCode()).isEqualTo(200);
        var all = new LinkedHashMap<>(headers);
        all.put("X-XSRF-TOKEN", jar.get(policy.csrfCookieName()));
        return sendWithCookies(from, "POST", "/api/v1/web/auth" + path, body, all, jar);
    }

    private String refreshToken(HttpResponse<String> response) { return tree(response).get("refreshToken").asString(); }

    private JsonNode tree(HttpResponse<String> response) { return mapper.readTree(response.body()); }

    private HttpResponse<String> send(String from, String method, String path, Object body, Map<String, String> headers) throws Exception {
        return sendWithCookies(from, method, path, body, headers, new LinkedHashMap<>());
    }

    /** Every 127/8 address is local, so each caller really has its own peer address. */
    private HttpResponse<String> sendWithCookies(String from, String method, String path, Object body, Map<String, String> headers,
            Map<String, String> jar) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(60));
        headers.forEach(builder::header);
        if (!jar.isEmpty()) builder.header("Cookie", jar.entrySet().stream().map(entry -> entry.getKey() + "=" + entry.getValue())
                .collect(java.util.stream.Collectors.joining("; ")));
        if (body != null) builder.header("Content-Type", "application/json");
        builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)));
        try (var client = HttpClient.newBuilder().localAddress(InetAddress.getByName(from)).build()) {
            var response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            for (String header : response.headers().allValues("set-cookie")) {
                var cookie = HttpCookie.parse(header).getFirst();
                if (cookie.getMaxAge() == 0) jar.remove(cookie.getName());
                else jar.put(cookie.getName(), cookie.getValue());
            }
            return response;
        }
    }
}
