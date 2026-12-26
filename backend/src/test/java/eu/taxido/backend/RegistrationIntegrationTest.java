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
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import eu.taxido.backend.identity.infrastructure.IdentityEmailDispatcher;
import eu.taxido.backend.identity.infrastructure.TokenSecrets;
import eu.taxido.backend.identity.infrastructure.VerificationCodes;
import eu.taxido.backend.identity.infrastructure.WebCookiePolicy;
import jakarta.mail.internet.MimeMessage;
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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;

/** An account may exist only for a proved address, whatever a stranger does first, meanwhile or afterwards. */
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles("test")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RegistrationIntegrationTest {

    private static final String EMAIL = "customer@example.test";
    private static final String PASSWORD = "Registration-owner-password";
    private static final String STRANGER_PASSWORD = "Registration-stranger-password";
    private static final String OWNER = "127.0.0.1";
    private static final String ATTACKER = "127.0.0.66";
    private static final int MAILS_PER_HOUR = 30;
    private static final String APP_PASSWORD = UUID.randomUUID().toString();
    private static final String MIGRATION_PASSWORD = UUID.randomUUID().toString();

    @Container
    static final PostgreSQLContainer POSTGRES = database("taxido_registration_test");
    @Container
    static final GenericContainer<?> MAILPIT = new GenericContainer<>("axllent/mailpit:v1.32.0")
            .withExposedPorts(1025, 8025).waitingFor(Wait.forHttp("/readyz").forPort(8025));

    private static PostgreSQLContainer database(String name) {
        return new PostgisTestContainer().withDatabaseName(name).withUsername("test_bootstrap")
                .withPassword(UUID.randomUUID().toString())
                .withEnv("TAXIDO_DB_APP_PASSWORD", APP_PASSWORD)
                .withEnv("TAXIDO_DB_MIGRATION_PASSWORD", MIGRATION_PASSWORD)
                .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/00-bootstrap.sh").toAbsolutePath()),
                        "/docker-entrypoint-initdb.d/00-bootstrap.sh")
                .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/bootstrap.sql").toAbsolutePath()),
                        "/opt/taxido/bootstrap.sql");
    }

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), "taxido_migration", MIGRATION_PASSWORD)
                .defaultSchema("taxido").createSchemas(false).load().migrate();
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.password", () -> APP_PASSWORD);
        registry.add("spring.mail.host", MAILPIT::getHost);
        registry.add("spring.mail.port", () -> MAILPIT.getMappedPort(1025));
        registry.add("taxido.identity.delivery-enabled", () -> false);
        registry.add("taxido.identity.mails-per-hour", () -> MAILS_PER_HOUR);
        registry.add("taxido.identity.password-reset.public-origin", () -> "https://taxido.example.test");
    }

    @Autowired private PasswordEncoder passwords;
    @Autowired private TokenSecrets tokens;
    @Autowired private ObjectMapper mapper;
    @Autowired private WebCookiePolicy policy;
    @Autowired private IdentityEmailDispatcher dispatcher;
    @MockitoSpyBean private JavaMailSender mail;
    @MockitoSpyBean private VerificationCodes codes;
    @LocalServerPort private int port;
    private JdbcTemplate owner;

    @BeforeEach
    void fixture() throws Exception {
        owner = new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(), "taxido_migration", MIGRATION_PASSWORD));
        owner.execute("TRUNCATE taxido.identity_account CASCADE");
        owner.execute("TRUNCATE taxido.identity_rate_limit, taxido.identity_registration");
        assertThat(mailbox("DELETE", "/api/v1/messages").statusCode()).isEqualTo(200);
    }

    @Test
    void accountAppearsOnlyAfterTheAddressIsProvedAndIsSignedIn() throws Exception {
        String registration = start(OWNER, "  Customer@Example.test ");
        String code = deliver();
        assertThat(login(OWNER, EMAIL, PASSWORD).statusCode()).isEqualTo(401);
        String completion = verified(OWNER, registration, EMAIL, code);
        for (String table : List.of("identity_account", "identity_credentials", "identity_account_role", "identity_session", "identity_known_device"))
            assertThat(count(table)).as(table).isZero();

        var response = complete(OWNER, registration, completion, EMAIL, PASSWORD);
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("cache-control")).contains("no-store");
        assertThat(response.headers().firstValue("X-Device-Token").orElseThrow()).matches("[A-Za-z0-9_-]{43}");
        var me = tree(send(OWNER, "GET", "/api/v1/auth/me", null, Map.of("Authorization", "Bearer " + tree(response).get("accessToken").asString())));
        assertThat(me.get("email").asString()).isEqualTo(EMAIL);
        assertThat(me.get("roles").toString()).isEqualTo("[\"CUSTOMER\"]");
        assertThat(post(OWNER, "/refresh", Map.of("refreshToken", tree(response).get("refreshToken").asString())).statusCode()).isEqualTo(200);
        assertThat(owner.queryForObject("SELECT state = 'ACTIVE' AND email_verified_at IS NOT NULL FROM taxido.identity_account "
                + "WHERE email_normalized = ?", Boolean.class, EMAIL)).isTrue();
        assertThat(login(OWNER, EMAIL, PASSWORD).statusCode()).isEqualTo(200);
    }

    @Test
    void strangerWithoutTheMailboxCannotTakeTheAddressOrHinderItsOwner() throws Exception {
        String theirs = start(ATTACKER, EMAIL);
        deliver();
        for (int i = 0; i < 5; i++) assertThat(verify(ATTACKER, theirs, EMAIL, "000000").statusCode()).isEqualTo(400);
        assertThat(complete(ATTACKER, theirs, tokens.generate(), EMAIL, STRANGER_PASSWORD).statusCode()).isEqualTo(400);
        assertThat(count("identity_account")).isZero();

        assertThat(register(OWNER, EMAIL, PASSWORD).statusCode()).isEqualTo(200);
        assertThat(login(ATTACKER, EMAIL, STRANGER_PASSWORD).statusCode()).isEqualTo(401);
        assertThat(login(OWNER, EMAIL, PASSWORD).statusCode()).isEqualTo(200);
    }

    @Test
    void deliveredCodeSurvivesEverythingStrangersDoWithTheSameAddress() throws Exception {
        String mine = start(OWNER, EMAIL);
        String code = deliver();
        for (int i = 1; i <= 9; i++) {
            String from = "127.0.1." + i, theirs = start(from, EMAIL);
            assertThat(dispatcher.deliverNext()).isTrue();
            for (int guess = 0; guess < 6; guess++) verify(from, theirs, EMAIL, "000000");
            // The owner's real code is worthless with somebody else's registration.
            assertThat(verify(from, theirs, EMAIL, code).statusCode()).isEqualTo(400);
        }
        assertThat(owner.queryForObject("SELECT failed_attempts FROM taxido.identity_registration WHERE session_hash = ?", Integer.class,
                (Object) tokens.hash("registration:" + mine))).isZero();
        // The address has had enough mail for this hour, taken or not; the running registration is not affected.
        assertThat(post("127.0.1.99", "/registration", Map.of("email", EMAIL)).statusCode()).isEqualTo(429);
        assertThat(complete(OWNER, mine, verified(OWNER, mine, EMAIL, code), EMAIL, PASSWORD).statusCode()).isEqualTo(200);
    }

    @Test
    void accountCannotBeCreatedAroundVerification() throws Exception {
        String registration = start(OWNER, EMAIL);
        deliver();
        for (String guess : List.of(registration, tokens.generate(), "A".repeat(43)))
            assertThat(code(complete(OWNER, registration, guess, EMAIL, PASSWORD))).isEqualTo("INVALID_REGISTRATION");
        assertThat(code(complete(OWNER, tokens.generate(), tokens.generate(), EMAIL, PASSWORD))).isEqualTo("INVALID_REGISTRATION");
        var withoutToken = Map.of("registrationToken", registration, "email", EMAIL, "password", PASSWORD);
        assertThat(post(OWNER, "/registration/complete", withoutToken).statusCode()).isEqualTo(400);
        assertThat(post(OWNER, "/registration", Map.of("email", EMAIL, "password", PASSWORD)).statusCode()).isEqualTo(400);
        // The old ways to an account are gone.
        var old = Map.of("email", EMAIL, "password", PASSWORD, "code", "000000", "newEmail", "other@example.test");
        for (String path : List.of("/auth/register", "/auth/verify-email", "/auth/verification/resend", "/auth/verification/change-email",
                "/driver-registration/account"))
            assertThat(send(OWNER, "POST", "/api/v1" + path, old, Map.of()).statusCode()).as(path).isBetween(400, 404);
        assertThat(post(OWNER, "/login", Map.of("email", EMAIL, "password", PASSWORD, "resumeVerification", true)).statusCode()).isEqualTo(400);
        assertThat(count("identity_account")).isZero();
        assertThat(count("identity_credentials")).isZero();
        assertThat(count("driver_registration")).isZero();
    }

    @Test
    void codeAndCompletionTokenWorkOnceAndOnlyInOrder() throws Exception {
        String registration = start(OWNER, EMAIL);
        String code = deliver();
        String completion = verified(OWNER, registration, EMAIL, code);
        assertThat(verify(OWNER, registration, EMAIL, code).statusCode()).isEqualTo(400);
        assertThat(complete(OWNER, registration, completion, EMAIL, PASSWORD).statusCode()).isEqualTo(200);
        assertThat(code(complete(OWNER, registration, completion, EMAIL, STRANGER_PASSWORD))).isEqualTo("INVALID_REGISTRATION");
        assertThat(verify(OWNER, registration, EMAIL, code).statusCode()).isEqualTo(400);
        assertThat(post(OWNER, "/registration/resend", Map.of("registrationToken", registration, "email", EMAIL)).statusCode()).isEqualTo(400);
        assertThat(count("identity_account")).isOne();
        assertThat(login(OWNER, EMAIL, PASSWORD).statusCode()).isEqualTo(200);
    }

    @Test
    void secretsAreBoundToTheirAddressAndRegistration() throws Exception {
        String mine = start(OWNER, EMAIL), code = deliver();
        String other = start(OWNER, "other@example.test"), otherCode = deliver();
        assertThat(verify(OWNER, mine, "other@example.test", code).statusCode()).isEqualTo(400);
        assertThat(verify(OWNER, other, "other@example.test", code.equals(otherCode) ? "x" : code).statusCode()).isEqualTo(400);
        String completion = verified(OWNER, mine, EMAIL, code), otherCompletion = verified(OWNER, other, "other@example.test", otherCode);
        assertThat(complete(OWNER, mine, completion, "victim@example.test", PASSWORD).statusCode()).isEqualTo(400);
        assertThat(complete(OWNER, other, completion, EMAIL, PASSWORD).statusCode()).isEqualTo(400);
        assertThat(complete(OWNER, mine, otherCompletion, EMAIL, PASSWORD).statusCode()).isEqualTo(400);
        assertThat(count("identity_account")).isZero();
        assertThat(complete(OWNER, mine, completion, EMAIL, PASSWORD).statusCode()).isEqualTo(200);
        assertThat(owner.queryForList("SELECT email_normalized FROM taxido.identity_account", String.class)).containsExactly(EMAIL);
    }

    @Test
    void codeRightToFinishAndRegistrationExpire() throws Exception {
        String registration = start(OWNER, EMAIL), code = deliver();
        assertThat(seconds("code_expires_at", "requested_at")).isBetween(595, 610);
        owner.update("UPDATE taxido.identity_registration SET code_expires_at = now() - interval '1 second'");
        assertThat(verify(OWNER, registration, EMAIL, code).statusCode()).isEqualTo(400);
        elapse();
        assertThat(resend(OWNER, registration, EMAIL).statusCode()).isEqualTo(202);
        String completion = verified(OWNER, registration, EMAIL, deliver());
        assertThat(owner.queryForObject("SELECT extract(epoch FROM grant_expires_at - now())::integer FROM taxido.identity_registration", Integer.class)).isBetween(880, 900);
        owner.update("UPDATE taxido.identity_registration SET grant_expires_at = now() - interval '1 second'");
        assertThat(complete(OWNER, registration, completion, EMAIL, PASSWORD).statusCode()).isEqualTo(400);
        assertThat(count("identity_account")).isZero();
        // An expired right can be renewed by a new code in the same registration, an expired registration cannot.
        elapse();
        assertThat(resend(OWNER, registration, EMAIL).statusCode()).isEqualTo(202);
        code = deliver();
        owner.update("UPDATE taxido.identity_registration SET created_at = now() - interval '2 hours', expires_at = now() - interval '1 second'");
        assertThat(verify(OWNER, registration, EMAIL, code).statusCode()).isEqualTo(400);
        assertThat(code(resend("127.0.0.2", registration, EMAIL))).isEqualTo("INVALID_REGISTRATION");
    }

    @Test
    void wrongCodesAreLimitedForTheWholeRegistrationWhateverTheSource() throws Exception {
        String registration = start(OWNER, EMAIL), code = deliver();
        String wrong = code.equals("000000") ? "999999" : "000000";
        for (int i = 0; i < 4; i++) assertThat(verify("127.0.2." + (i + 1), registration, EMAIL, wrong).statusCode()).isEqualTo(400);
        elapse();
        // A new code does not bring new guesses.
        assertThat(resend(OWNER, registration, EMAIL).statusCode()).isEqualTo(202);
        String second = deliver();
        assertThat(verify("127.0.2.9", registration, EMAIL, second.equals("000000") ? "999999" : "000000").statusCode()).isEqualTo(400);
        assertThat(verify(OWNER, registration, EMAIL, second).statusCode()).isEqualTo(400);
        elapse();
        assertThat(code(resend(OWNER, registration, EMAIL))).isEqualTo("INVALID_REGISTRATION");
        assertThat(owner.queryForObject("SELECT failed_attempts FROM taxido.identity_registration", Integer.class)).isEqualTo(5);
        assertThat(register(OWNER, EMAIL, PASSWORD).statusCode()).isEqualTo(200);
    }

    @Test
    void oneSourceCannotTryCodesOfManyRegistrations() throws Exception {
        for (int i = 0; i < 60; i++)
            assertThat(verify(ATTACKER, tokens.generate(), "guess" + i + "@example.test", "000000").statusCode()).isEqualTo(400);
        assertThat(verify(ATTACKER, tokens.generate(), "guess61@example.test", "000000").statusCode()).isEqualTo(429);
        assertThat(register(OWNER, EMAIL, PASSWORD).statusCode()).isEqualTo(200);
    }

    @Test
    void newCodeReplacesTheOldOneOnlyWhenItIsSentAndTakesTheRightToFinishBack() throws Exception {
        doReturn("004281", "111111", "222222").when(codes).generate();
        String registration = start(OWNER, EMAIL);
        assertThat(deliver()).isEqualTo("004281");
        var early = resend(OWNER, registration, EMAIL);
        assertThat(early.statusCode()).isEqualTo(429);
        assertThat(early.headers().firstValue("retry-after").map(Long::parseLong).orElseThrow()).isBetween(50L, 61L);
        elapse();
        assertThat(resend(OWNER, registration, EMAIL).statusCode()).isEqualTo(202);
        String completion = verified(OWNER, registration, EMAIL, "004281");
        assertThat(dispatcher.deliverNext()).isFalse();
        elapse();
        assertThat(resend(OWNER, registration, EMAIL).statusCode()).isEqualTo(202);
        assertThat(complete(OWNER, registration, completion, EMAIL, PASSWORD).statusCode()).isEqualTo(400);
        String second = deliver();
        assertThat(verify(OWNER, registration, EMAIL, "004281").statusCode()).isEqualTo(400);
        assertThat(complete(OWNER, registration, verified(OWNER, registration, EMAIL, second), EMAIL, PASSWORD).statusCode()).isEqualTo(200);
    }

    @Test
    void concurrentRequestsCreateExactlyOneAccountWithOnePassword() throws Exception {
        var ready = new ArrayList<Map.Entry<String, String>>();
        for (int i = 1; i <= 6; i++) {
            String from = "127.0.3." + i, registration = start(from, EMAIL);
            ready.add(Map.entry(registration, verified(from, registration, EMAIL, deliver())));
        }
        var calls = new ArrayList<Callable<Integer>>();
        for (int i = 0; i < 12; i++) {
            var proof = ready.get(i / 2);
            String password = PASSWORD + i / 2;
            calls.add(() -> complete(OWNER, proof.getKey(), proof.getValue(), EMAIL, password).statusCode());
        }
        owner.execute("TRUNCATE taxido.identity_rate_limit");
        var statuses = parallel(calls);
        assertThat(statuses).filteredOn(Integer.valueOf(200)::equals).hasSize(1);
        assertThat(new HashSet<>(statuses)).isSubsetOf(200, 400, 409, 429);
        assertThat(count("identity_account")).isOne();
        assertThat(count("identity_credentials")).isOne();
        assertThat(count("identity_refresh_family")).isOne();
        String hash = owner.queryForObject("SELECT password_hash FROM taxido.identity_credentials", String.class);
        assertThat(passwords.matches(PASSWORD + statuses.indexOf(200) / 2, hash)).isTrue();
    }

    @Test
    void concurrentVerificationIssuesOneRightToFinish() throws Exception {
        String registration = start(OWNER, EMAIL), code = deliver();
        var statuses = parallel(java.util.Collections.nCopies(8, () -> verify(OWNER, registration, EMAIL, code).statusCode()));
        assertThat(statuses).filteredOn(Integer.valueOf(200)::equals).hasSize(1);
        assertThat(statuses).filteredOn(Integer.valueOf(400)::equals).hasSize(7);
    }

    @Test
    void existingAccountIsNeverChangedAndNeverRevealed() throws Exception {
        UUID account = seed(EMAIL);
        String before = accountData();
        var known = post(ATTACKER, "/registration", Map.of("email", EMAIL));
        var unknown = post(ATTACKER, "/registration", Map.of("email", "unknown@example.test"));
        assertThat(known.statusCode()).isEqualTo(unknown.statusCode()).isEqualTo(202);
        assertThat(tree(known).propertyNames()).isEqualTo(tree(unknown).propertyNames());
        assertThat(known.body()).doesNotContain("exist", account.toString());
        assertThat(dispatcher.deliverNext()).isTrue();
        assertThat(latestText()).contains("už máte účet").doesNotContainPattern("[0-9]{6}");
        dispatcher.deliverNext();
        for (var started : List.of(Map.entry(known, EMAIL), Map.entry(unknown, "unknown@example.test"))) {
            String token = tree(started.getKey()).get("registrationToken").asString();
            assertThat(code(verify(ATTACKER, token, started.getValue(), "000000"))).isEqualTo("INVALID_VERIFICATION");
            assertThat(code(complete(ATTACKER, token, tokens.generate(), started.getValue(), STRANGER_PASSWORD))).isEqualTo("INVALID_REGISTRATION");
        }
        assertThat(accountData()).isEqualTo(before);
        assertThat(login(OWNER, EMAIL, PASSWORD).statusCode()).isEqualTo(200);
    }

    @Test
    void accountCreatedMeanwhileWinsOverAnUnfinishedRegistration() throws Exception {
        String registration = start(OWNER, EMAIL);
        String completion = verified(OWNER, registration, EMAIL, deliver());
        seed(EMAIL);
        String before = accountData();
        var refused = complete(OWNER, registration, completion, EMAIL, STRANGER_PASSWORD);
        assertThat(refused.statusCode()).isEqualTo(409);
        assertThat(code(refused)).isEqualTo("EMAIL_ALREADY_REGISTERED");
        assertThat(refused.headers().firstValue("X-Device-Token")).isEmpty();
        assertThat(accountData()).isEqualTo(before);
        assertThat(count("identity_refresh_family")).isZero();
    }

    @Test
    void ownerOfAnAccountIsToldAboutARegistrationAtMostOnceADay() throws Exception {
        seed(EMAIL);
        for (int i = 1; i <= 5; i++) {
            start("127.0.4." + i, EMAIL);
            assertThat(dispatcher.deliverNext()).isTrue();
        }
        assertThat(tree(mailbox("GET", "/api/v1/messages")).get("total").asInt()).isOne();
        assertThat(dispatcher.deliverNext()).isFalse();
    }

    @Test
    void registrationsFromManyNetworksCannotFloodMailOrDatabase(CapturedOutput output) throws Exception {
        String mine = start(OWNER, EMAIL), code = deliver();
        int accepted = 1;
        // One network gets less as soon as the shared budget runs low.
        for (int i = 0; i < MAILS_PER_HOUR / 2 + 5; i++)
            if (post(ATTACKER, "/registration", Map.of("email", "flood" + i + "@example.test")).statusCode() == 202) accepted++;
        assertThat(accepted).isEqualTo(MAILS_PER_HOUR / 2);
        // The rest arrives at once, so many of them see the last free place.
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(8)) {
            var calls = new java.util.ArrayList<java.util.concurrent.Callable<Integer>>();
            for (int i = 0; i < MAILS_PER_HOUR; i++) {
                String source = "127.0.5." + (i + 1), address = "many" + i + "@example.test";
                calls.add(() -> post(source, "/registration", Map.of("email", address)).statusCode());
            }
            for (var call : pool.invokeAll(calls)) if (call.get() == 202) accepted++;
        }
        assertThat(accepted).isEqualTo(MAILS_PER_HOUR);
        assertThat(count("identity_registration")).isEqualTo(MAILS_PER_HOUR);
        int rows = count("identity_rate_limit");
        var refused = post("127.0.6.1", "/registration", Map.of("email", "late@example.test"));
        assertThat(refused.statusCode()).isEqualTo(429);
        assertThat(refused.headers().firstValue("retry-after").map(Long::parseLong).orElseThrow()).isBetween(3400L, 3601L);
        assertThat(count("identity_rate_limit")).isEqualTo(rows);
        // One scheduled run sends a batch, so an honest code does not wait behind the whole flood.
        org.springframework.test.util.ReflectionTestUtils.setField(dispatcher, "enabled", true);
        try { dispatcher.dispatchScheduled(); }
        finally { org.springframework.test.util.ReflectionTestUtils.setField(dispatcher, "enabled", false); }
        int sent = tree(mailbox("GET", "/api/v1/messages")).get("total").asInt() - 1;
        assertThat(sent).isEqualTo(Math.min(10, MAILS_PER_HOUR - 1));
        while (dispatcher.deliverNext()) sent++;
        assertThat(sent).isEqualTo(MAILS_PER_HOUR - 1);
        assertThat(output.getAll()).contains("REGISTRATION_MAIL_BUDGET used=" + MAILS_PER_HOUR).doesNotContain("late@example.test", ATTACKER);
        // Running registrations, sign-in and password recovery do not depend on that budget.
        assertThat(complete(OWNER, mine, verified(OWNER, mine, EMAIL, code), EMAIL, PASSWORD).statusCode()).isEqualTo(200);
        assertThat(login(OWNER, EMAIL, PASSWORD).statusCode()).isEqualTo(200);
        assertThat(post(OWNER, "/password-reset/request", Map.of("email", EMAIL)).statusCode()).isEqualTo(202);
        assertThat(dispatcher.deliverPasswordReset()).isTrue();
    }

    @Test
    void passwordResetMailHasItsOwnBudget() throws Exception {
        for (int i = 0; i <= MAILS_PER_HOUR; i++) {
            seed("reset" + i + "@example.test");
            assertThat(post("127.0.7." + (i + 1), "/password-reset/request", Map.of("email", "reset" + i + "@example.test")).statusCode()).isEqualTo(202);
        }
        int sent = 0;
        while (dispatcher.deliverPasswordReset()) sent++;
        assertThat(sent).isEqualTo(MAILS_PER_HOUR);
        assertThat(register(OWNER, EMAIL, PASSWORD).statusCode()).isEqualTo(200);
        owner.execute("TRUNCATE taxido.identity_rate_limit");
        assertThat(dispatcher.deliverPasswordReset()).isTrue();
    }

    @Test
    void mailOutageIsRetriedWithinBoundsAndTheRegistrationContinues() throws Exception {
        String registration = start(OWNER, EMAIL);
        doThrow(new MailSendException("simulated SMTP outage")).when(mail).send(any(MimeMessage.class));
        for (int i = 0; i < 2; i++) {
            assertThat(dispatcher.deliverNext()).isTrue();
            assertThat(dispatcher.deliverNext()).isFalse();
            owner.update("UPDATE taxido.identity_registration SET next_attempt_at = now() - interval '1 second'");
        }
        org.mockito.Mockito.doCallRealMethod().when(mail).send(any(MimeMessage.class));
        assertThat(complete(OWNER, registration, verified(OWNER, registration, EMAIL, deliver()), EMAIL, PASSWORD).statusCode()).isEqualTo(200);

        String second = start(OWNER, "outage@example.test");
        doThrow(new MailSendException("simulated SMTP outage")).when(mail).send(any(MimeMessage.class));
        int tries = 0;
        while (dispatcher.deliverNext()) {
            tries++;
            owner.update("UPDATE taxido.identity_registration SET next_attempt_at = now() - interval '1 second' WHERE next_attempt_at IS NOT NULL");
        }
        assertThat(tries).isEqualTo(5);
        elapse();
        assertThat(code(resend(OWNER, second, "outage@example.test"))).isEqualTo("INVALID_REGISTRATION");
    }

    @Test
    void secretsAreStoredOnlyAsHashesAndNeverLogged(CapturedOutput output) throws Exception {
        String registration = start(OWNER, EMAIL), code = deliver();
        UUID id = owner.queryForObject("SELECT id FROM taxido.identity_registration", UUID.class);
        assertThat(owner.queryForObject("SELECT code_hash FROM taxido.identity_registration", byte[].class))
                .isEqualTo(codes.hash(id, EMAIL, code)).isNotEqualTo(tokens.hash(code));
        String completion = verified(OWNER, registration, EMAIL, code);
        String row = owner.queryForObject("SELECT to_jsonb(r)::text FROM taxido.identity_registration r", String.class);
        assertThat(row).doesNotContain(registration, completion, "\"" + code + "\"");
        var session = complete(OWNER, registration, completion, EMAIL, PASSWORD);
        assertThat(output.getAll()).doesNotContain(registration, completion, PASSWORD, EMAIL, tree(session).get("accessToken").asString(),
                session.headers().firstValue("X-Device-Token").orElseThrow());
        assertThat(output.getAll()).doesNotContainPattern("(?<![0-9])" + code + "(?![0-9])");
    }

    @Test
    void webFinishesWithCookiesAndCsrfAndReplacesThePreviousSession() throws Exception {
        var jar = new LinkedHashMap<String, String>();
        String registration = start(OWNER, EMAIL);
        String completion = verified(OWNER, registration, EMAIL, deliver());
        var body = Map.of("registrationToken", registration, "completionToken", completion, "email", EMAIL, "password", PASSWORD);
        assertThat(sendWithCookies(OWNER, "POST", "/api/v1/web/auth/registration/complete", body, Map.of(), jar).statusCode()).isEqualTo(403);
        assertThat(count("identity_account")).isZero();
        assertThat(sendWithCookies(OWNER, "GET", "/api/v1/web/auth/csrf", null, Map.of(), jar).statusCode()).isEqualTo(200);
        var response = sendWithCookies(OWNER, "POST", "/api/v1/web/auth/registration/complete", body,
                Map.of("X-XSRF-TOKEN", jar.get(policy.csrfCookieName())), jar);
        assertThat(response.statusCode()).isEqualTo(204);
        assertThat(response.body()).isEmpty();
        assertThat(jar).containsKeys(policy.sessionCookieName(), policy.refreshCookieName(), policy.deviceCookieName());
        assertThat(tree(sendWithCookies(OWNER, "GET", "/api/v1/web/auth/me", null, Map.of(), jar)).get("email").asString()).isEqualTo(EMAIL);
    }

    @Test
    void finishedAndExpiredRegistrationsAreRemoved() throws Exception {
        start(OWNER, "running@example.test");
        assertThat(dispatcher.deliverNext()).isTrue();
        register(OWNER, EMAIL, PASSWORD);
        owner.update("UPDATE taxido.identity_registration SET created_at = now() - interval '3 hours', expires_at = now() - interval '2 hours' "
                + "WHERE completed_at IS NOT NULL");
        dispatcher.cleanupExpiredRecords();
        assertThat(owner.queryForList("SELECT email_normalized FROM taxido.identity_registration", String.class)).containsExactly("running@example.test");
        assertThat(count("identity_account")).isOne();
    }

    @Test
    void upgradeRemovesUnprovedAccountsAndKeepsEverythingElse() {
        try (var db = database("taxido_registration_upgrade")) {
            db.start();
            Flyway.configure().dataSource(db.getJdbcUrl(), "taxido_migration", MIGRATION_PASSWORD).defaultSchema("taxido")
                    .createSchemas(false).target("81").load().migrate();
            owner = new JdbcTemplate(new DriverManagerDataSource(db.getJdbcUrl(), "taxido_migration", MIGRATION_PASSWORD));
            UUID customer = old("verified@example.test", "ACTIVE", "CUSTOMER"), admin = old("admin@example.test", "ACTIVE", "ADMIN");
            UUID disabled = old("disabled@example.test", "DISABLED", "CUSTOMER");
            owner.update("INSERT INTO taxido.customer_profile(id,account_id,first_name,last_name,phone_number,created_at,updated_at) "
                    + "VALUES (?,?,'Synthetic','Customer','+421900000000',now(),now())", UUID.randomUUID(), customer);
            String kept = accountData() + owner.queryForObject("SELECT jsonb_agg(to_jsonb(p))::text FROM taxido.customer_profile p", String.class);

            UUID squatted = old("victim@example.test", "PENDING_VERIFICATION", "CUSTOMER");
            UUID driver = old("new-driver@example.test", "PENDING_VERIFICATION", "CUSTOMER");
            owner.update("INSERT INTO taxido.driver_registration(account_id,first_name,updated_at) VALUES (?,'Synthetic',now())", driver);
            for (UUID account : List.of(squatted, driver))
                owner.update("INSERT INTO taxido.identity_email_verification(id,account_id,token_hash,created_at,expires_at,next_attempt_at,"
                        + "last_requested_at,window_expires_at) VALUES (?,?,?,now(),now()+interval '10 minutes',now(),now(),now()+interval '1 hour')",
                        UUID.randomUUID(), account, tokens.hash(tokens.generate()));
            // Must not happen, but an administrator is never deleted, only made unusable.
            UUID odd = old("odd-admin@example.test", "PENDING_VERIFICATION", "ADMIN");

            var latest = Flyway.configure().dataSource(db.getJdbcUrl(), "taxido_migration", MIGRATION_PASSWORD).defaultSchema("taxido")
                    .createSchemas(false).load();
            assertThat(latest.migrate().migrationsExecuted).isOne();
            assertThat(owner.queryForList("SELECT id FROM taxido.identity_account", UUID.class)).containsExactlyInAnyOrder(customer, admin, disabled, odd);
            assertThat(owner.queryForObject("SELECT state FROM taxido.identity_account WHERE id = ?", String.class, odd)).isEqualTo("DISABLED");
            assertThat(owner.queryForObject("SELECT count(*) FROM taxido.identity_credentials WHERE account_id = ?", Integer.class, odd)).isZero();
            assertThat(count("driver_registration")).isZero();
            owner.update("DELETE FROM taxido.identity_account WHERE id = ?", odd);
            assertThat(accountData() + owner.queryForObject("SELECT jsonb_agg(to_jsonb(p))::text FROM taxido.customer_profile p", String.class)).isEqualTo(kept);
            assertThat(owner.queryForObject("SELECT to_regclass('taxido.identity_email_verification') IS NULL "
                    + "AND to_regprocedure('taxido.correct_pending_email(uuid,text)') IS NULL", Boolean.class)).isTrue();
        }
    }

    private UUID old(String email, String state, String role) {
        UUID id = UUID.randomUUID();
        owner.update("INSERT INTO taxido.identity_account VALUES (?, ?, ?, now(), CASE WHEN ? THEN now() END)", id, email, state, !state.startsWith("PENDING"));
        owner.update("INSERT INTO taxido.identity_credentials VALUES (?, ?)", id, "{pbkdf2@SpringSecurity_v5_8}SQL_ONLY_FIXTURE");
        owner.update("INSERT INTO taxido.identity_account_role VALUES (?, ?)", id, role);
        return id;
    }

    private UUID seed(String email) {
        UUID id = UUID.randomUUID();
        owner.update("INSERT INTO taxido.identity_account VALUES (?, ?, 'ACTIVE', now(), now())", id, email);
        owner.update("INSERT INTO taxido.identity_credentials VALUES (?, ?)", id, passwords.encode(PASSWORD));
        owner.update("INSERT INTO taxido.identity_account_role VALUES (?, 'CUSTOMER')", id);
        return id;
    }

    private String accountData() {
        return owner.queryForObject("SELECT jsonb_agg(to_jsonb(a) || jsonb_build_object('hash', c.password_hash, 'roles', "
                + "(SELECT array_agg(r.role) FROM taxido.identity_account_role r WHERE r.account_id = a.id)) ORDER BY a.id)::text "
                + "FROM taxido.identity_account a LEFT JOIN taxido.identity_credentials c ON c.account_id = a.id", String.class);
    }

    private int count(String table) { return owner.queryForObject("SELECT count(*) FROM taxido." + table, Integer.class); }

    private int seconds(String later, String earlier) {
        return owner.queryForObject("SELECT extract(epoch FROM " + later + " - " + earlier + ")::integer FROM taxido.identity_registration", Integer.class);
    }

    /** The minute between two codes has passed and the hourly budget of the source is not what the test is about. */
    private void elapse() {
        owner.update("UPDATE taxido.identity_registration SET requested_at = requested_at - interval '61 seconds'");
        owner.execute("TRUNCATE taxido.identity_rate_limit");
    }

    private HttpResponse<String> register(String from, String email, String password) throws Exception {
        String registration = start(from, email);
        return complete(from, registration, verified(from, registration, email, deliver()), email, password);
    }

    private String start(String from, String email) throws Exception {
        var response = post(from, "/registration", Map.of("email", email));
        assertThat(response.statusCode()).isEqualTo(202);
        return tree(response).get("registrationToken").asString();
    }

    private HttpResponse<String> resend(String from, String registration, String email) throws Exception {
        return post(from, "/registration/resend", Map.of("registrationToken", registration, "email", email));
    }

    private HttpResponse<String> verify(String from, String registration, String email, String code) throws Exception {
        return post(from, "/registration/verify", Map.of("registrationToken", registration, "email", email, "code", code));
    }

    private String verified(String from, String registration, String email, String code) throws Exception {
        var response = verify(from, registration, email, code);
        assertThat(response.statusCode()).isEqualTo(200);
        return tree(response).get("completionToken").asString();
    }

    private HttpResponse<String> complete(String from, String registration, String completion, String email, String password) throws Exception {
        return post(from, "/registration/complete", Map.of("registrationToken", registration, "completionToken", completion,
                "email", email, "password", password));
    }

    private HttpResponse<String> login(String from, String email, String password) throws Exception {
        return post(from, "/login", Map.of("email", email, "password", password));
    }

    private String deliver() throws Exception {
        assertThat(dispatcher.deliverNext()).isTrue();
        var match = Pattern.compile("(?m)^([0-9]{6})\\r?$").matcher(latestText());
        assertThat(match.find()).isTrue();
        return match.group(1);
    }

    private String latestText() throws Exception { return tree(mailbox("GET", "/api/v1/message/latest")).get("Text").asString(); }

    private HttpResponse<String> mailbox(String method, String path) throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            return client.send(HttpRequest.newBuilder(URI.create("http://" + MAILPIT.getHost() + ":" + MAILPIT.getMappedPort(8025) + path))
                    .method(method, HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
        }
    }

    private <T> List<T> parallel(List<Callable<T>> calls) throws Exception {
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(calls.size())) {
            var futures = new ArrayList<java.util.concurrent.Future<T>>();
            for (var call : calls) futures.add(executor.submit(() -> { start.await(); return call.call(); }));
            start.countDown();
            var results = new ArrayList<T>();
            for (var future : futures) results.add(future.get(60, TimeUnit.SECONDS));
            return results;
        }
    }

    private String code(HttpResponse<String> response) { return tree(response).get("code").asString(); }

    private JsonNode tree(HttpResponse<String> response) { return mapper.readTree(response.body()); }

    private HttpResponse<String> post(String from, String path, Object body) throws Exception {
        return send(from, "POST", "/api/v1/auth" + path, body, Map.of());
    }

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
