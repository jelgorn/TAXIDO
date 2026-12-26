package eu.taxido.backend;

import java.net.HttpCookie;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import eu.taxido.backend.identity.application.GoogleIdentityService;
import eu.taxido.backend.identity.application.IdentityException;
import eu.taxido.backend.identity.domain.AuthenticatedIdentity;
import eu.taxido.backend.identity.infrastructure.GoogleOidcClient;
import eu.taxido.backend.identity.infrastructure.TokenSecrets;
import eu.taxido.backend.identity.infrastructure.WebCookiePolicy;
import eu.taxido.backend.identity.repository.IdentityRepository;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Real HTTP/security/DB, synthetic local OIDC provider. Never a real Google OAuth smoke test. */
@Testcontainers
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@ActiveProfiles("test")
@Import(GoogleOidcIntegrationTest.ProviderConfiguration.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class GoogleOidcIntegrationTest {
    static final String PASSWORD = "Synthetic-google-link-test-password";
    static final String APP_PASSWORD = UUID.randomUUID().toString();
    static final String MIGRATION_PASSWORD = UUID.randomUUID().toString();
    static final Simulator PROVIDER = new Simulator();
    @Container static final PostgreSQLContainer POSTGRES = database("taxido_google_test");
    static PostgreSQLContainer database(String name) {
        return new PostgisTestContainer().withDatabaseName(name).withUsername("test_bootstrap")
                .withPassword(UUID.randomUUID().toString()).withEnv("TAXIDO_DB_APP_PASSWORD", APP_PASSWORD)
                .withEnv("TAXIDO_DB_MIGRATION_PASSWORD", MIGRATION_PASSWORD)
                .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/00-bootstrap.sh").toAbsolutePath()), "/docker-entrypoint-initdb.d/00-bootstrap.sh")
                .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/postgres/bootstrap.sql").toAbsolutePath()), "/opt/taxido/bootstrap.sql");
    }
    @DynamicPropertySource static void configure(DynamicPropertyRegistry properties) {
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), "taxido_migration", MIGRATION_PASSWORD)
                .defaultSchema("taxido").createSchemas(false).load().migrate();
        properties.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        properties.add("spring.datasource.password", () -> APP_PASSWORD);
    }
    @Autowired ObjectMapper mapper;
    @Autowired PasswordEncoder passwords;
    @Autowired JdbcTemplate runtime;
    @Autowired GoogleIdentityService google;
    @Autowired IdentityRepository accounts;
    @Autowired TokenSecrets tokens;
    @Autowired WebCookiePolicy policy;
    @LocalServerPort int port;
    JdbcTemplate owner;
    Map<String, String> jar;

    @BeforeEach void fixture() {
        owner = new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(), "taxido_migration", MIGRATION_PASSWORD));
        owner.execute("TRUNCATE taxido.identity_account CASCADE");
        owner.execute("TRUNCATE taxido.identity_rate_limit");
        owner.execute("TRUNCATE taxido.identity_oauth_transaction");
        jar = new LinkedHashMap<>(); PROVIDER.codes.clear(); PROVIDER.requests = 0; PROVIDER.tokenEntered = null; PROVIDER.releaseToken = null;
    }
    @AfterAll static void closeProvider() { PROVIDER.server.stop(0); }

    @Test void newGoogleOnlyAccountUsesStandardCookiesCsrfAndCustomerRoleWithoutPassword() throws Exception {
        var response = callback(start(false), "new-subject", "new@example.test", Variant.VALID);
        assertThat(response.statusCode()).isEqualTo(303);
        assertThat(response.headers().firstValue("location")).contains("/prihlasenie?google=success");
        assertThat(response.headers().allValues("set-cookie")).anyMatch(value -> value.startsWith(policy.sessionCookieName()) && value.contains("HttpOnly") && value.contains("Secure") && value.contains("SameSite=Lax"));
        assertThat(jar).doesNotContainKey("JSESSIONID").doesNotContainKey(policy.csrfCookieName());
        assertThat(runtime.queryForObject("SELECT count(*) FROM taxido.identity_credentials", Integer.class)).isZero();
        var me = mapper.readTree(send("GET", "/api/v1/web/auth/me", null, null, jar).body());
        assertThat(me.get("roles").toString()).isEqualTo("[\"CUSTOMER\"]");
        UUID id = UUID.fromString(me.get("accountId").asString());
        var account = accounts.lockAccount(id).orElseThrow();
        assertThat(account.hasPassword()).isFalse(); assertThat(accounts.isActiveCustomer(id)).isTrue();
        assertThat(owner.queryForObject("SELECT count(*) FROM taxido.customer_profile", Integer.class)).isZero();
        csrf(); String first = jar.get(policy.csrfCookieName());
        assertThat(send("POST", "/api/v1/web/auth/refresh", null, first, jar).statusCode()).isEqualTo(204);
        csrf(); assertThat(jar.get(policy.csrfCookieName())).isNotEqualTo(first);
        assertThat(send("POST", "/api/v1/web/auth/logout", null, jar.get(policy.csrfCookieName()), jar).statusCode()).isEqualTo(204);
        assertThat(send("GET", "/api/v1/web/auth/me", null, null, jar).statusCode()).isEqualTo(401);
    }

    @Test void subjectRemainsStableWhenGoogleEmailChangesAndRolesCannotBeClaimed() throws Exception {
        assertThat(callback(start(false), "stable-sub", "original@example.test", Variant.VALID).statusCode()).isEqualTo(303);
        String id = meId(); jar.clear();
        callback(start(false), "stable-sub", "changed@example.test", Variant.VALID);
        var me = mapper.readTree(send("GET", "/api/v1/web/auth/me", null, null, jar).body());
        assertThat(me.get("accountId").asString()).isEqualTo(id);
        assertThat(me.get("email").asString()).isEqualTo("original@example.test");
        assertThat(me.get("roles").toString()).isEqualTo("[\"CUSTOMER\"]"); // Provider deliberately includes ADMIN role claim.
        assertThat(owner.queryForObject("SELECT count(*) FROM taxido.identity_account", Integer.class)).isEqualTo(1);
    }

    @Test void emailCollisionNeverAdoptsOrModifiesTheExistingAccount() throws Exception {
        UUID id = seed("existing@example.test", true, "CUSTOMER");
        var response = callback(start(false), "unlinked-sub", "existing@example.test", Variant.VALID);
        assertThat(response.headers().firstValue("location")).contains("/prihlasenie?google=link-required");
        assertThat(jar).doesNotContainKey(policy.sessionCookieName());
        assertThat(owner.queryForObject("SELECT count(*) FROM taxido.identity_external_identity", Integer.class)).isZero();
        assertThat(accounts.lockAccount(id).orElseThrow().hasPassword()).isTrue();
        passwordLogin("existing@example.test"); assertThat(meId()).isEqualTo(id.toString());
    }

    @Test void explicitLinkAndUnlinkPreserveAccountAndServerRolesAndRevokeOldSessions() throws Exception {
        UUID id = seed("operator@example.test", true, "DRIVER", "ADMIN"); passwordLogin("operator@example.test");
        assertThat(callback(start(true), "operator-google", "different-google@example.test", Variant.VALID).headers().firstValue("location")).contains("/ucet?google=linked");
        assertThat(meId()).isEqualTo(id.toString()); jar.clear();
        callback(start(false), "operator-google", "provider-changed@example.test", Variant.VALID);
        var me = mapper.readTree(send("GET", "/api/v1/web/auth/me", null, null, jar).body());
        assertThat(me.get("accountId").asString()).isEqualTo(id.toString());
        assertThat(me.get("email").asString()).isEqualTo("operator@example.test");
        assertThat(me.get("roles").toString()).contains("DRIVER", "ADMIN").doesNotContain("CUSTOMER");
        String oldSession = jar.get(policy.sessionCookieName());
        csrf(); var response = send("POST", "/api/v1/web/auth/google/unlink", Map.of("password", PASSWORD), jar.get(policy.csrfCookieName()), jar);
        assertThat(response.statusCode()).isEqualTo(204);
        assertThat(meId()).isEqualTo(id.toString());
        assertThat(send("GET", "/api/v1/web/auth/me", null, null, new LinkedHashMap<>(Map.of(policy.sessionCookieName(), oldSession))).statusCode()).isEqualTo(401);
        assertThat(owner.queryForObject("SELECT count(*) FROM taxido.identity_external_identity", Integer.class)).isZero();
        assertThat(owner.queryForObject("SELECT count(*) FROM taxido.identity_auth_method_audit WHERE event='UNLINKED'", Integer.class)).isEqualTo(1);
    }

    @Test void linkingRequiresCsrfAndCurrentPasswordAndRejectsAnotherAccountsSubject() throws Exception {
        google.login("occupied", "google-owner@example.test");
        seed("password-owner@example.test", true, "CUSTOMER"); passwordLogin("password-owner@example.test");
        assertThat(send("POST", "/api/v1/web/auth/google/link", Map.of("password", PASSWORD), null, jar).statusCode()).isEqualTo(403);
        csrf(); assertThat(send("POST", "/api/v1/web/auth/google/link", Map.of("password", "wrong"), jar.get(policy.csrfCookieName()), jar).statusCode()).isEqualTo(401);
        assertThat(callback(start(true), "occupied", "google-owner@example.test", Variant.VALID).headers().firstValue("location")).contains("/ucet?google=conflict");
        assertThat(owner.queryForObject("SELECT count(*) FROM taxido.identity_external_identity", Integer.class)).isEqualTo(1);
    }

    @Test void accountSwitchOrRevocationDuringLinkingCannotAttachToAnotherIdentity() throws Exception {
        UUID first = seed("first@example.test", true, "CUSTOMER"); seed("second@example.test", true, "CUSTOMER");
        passwordLogin("first@example.test"); var pending = start(true);
        passwordLogin("second@example.test");
        // The successful password login cancels the pending transaction before its callback can be correlated.
        assertThat(callback(pending, "switch-sub", "provider@example.test", Variant.VALID).headers().firstValue("location")).contains("/prihlasenie?google=failed");
        assertThat(owner.queryForObject("SELECT count(*) FROM taxido.identity_external_identity", Integer.class)).isZero();
        jar.clear(); passwordLogin("first@example.test"); pending = start(true);
        owner.update("UPDATE taxido.identity_session SET revoked_at=now() WHERE account_id=?", first);
        assertThat(callback(pending, "revoked-sub", "provider@example.test", Variant.VALID).headers().firstValue("location")).contains("/ucet?google=reauth-required");
    }

    @Test void lastMethodCannotBeRemovedAndGoogleOnlyResetIsNeutralWithoutCredentialsCreation() throws Exception {
        callback(start(false), "only-google", "only@example.test", Variant.VALID);
        csrf(); var denied = send("POST", "/api/v1/web/auth/google/unlink", Map.of("password", "anything"), jar.get(policy.csrfCookieName()), jar);
        assertThat(denied.statusCode()).isEqualTo(409); assertThat(denied.body()).contains("LAST_LOGIN_METHOD");
        assertThat(send("POST", "/api/v1/auth/password-reset/request", Map.of("email", "only@example.test"), null, new LinkedHashMap<>()).statusCode()).isEqualTo(202);
        assertThat(owner.queryForObject("SELECT count(*) FROM taxido.identity_password_reset", Integer.class)).isZero();
        assertThat(send("POST", "/api/v1/auth/password-reset/confirm", Map.of("token", tokens.generate(), "newPassword", PASSWORD), null, new LinkedHashMap<>()).statusCode()).isEqualTo(400);
        jar.clear(); csrf();
        assertThat(send("POST", "/api/v1/web/auth/login", Map.of("email", "only@example.test", "password", PASSWORD), jar.get(policy.csrfCookieName()), jar).statusCode()).isEqualTo(401);
        assertThat(owner.queryForObject("SELECT count(*) FROM taxido.identity_credentials", Integer.class)).isZero();
        assertThat(send("POST", "/api/v1/auth/register", Map.of("email", "only@example.test", "password", PASSWORD), null, new LinkedHashMap<>()).statusCode()).isEqualTo(202);
        assertThat(owner.queryForObject("SELECT count(*) FROM taxido.identity_credentials", Integer.class)).isZero();
    }

    @Test @ExtendWith(OutputCaptureExtension.class)
    void providerTokensSecretsAndAuthorizationRequestAreNotRetainedOrLogged(CapturedOutput output) throws Exception {
        assertThat(callback(start(false), "no-log-sub", "logs@example.test", Variant.VALID).headers().firstValue("location")).contains("/prihlasenie?google=success");
        assertThat(owner.queryForObject("SELECT count(*) FROM taxido.identity_oauth_transaction WHERE authorization_request IS NOT NULL", Integer.class)).isZero();
        assertThat(output.getAll()).doesNotContain(PASSWORD, "synthetic-client-secret", "synthetic-provider-access", PROVIDER.lastIdToken);
        assertThat(jar).doesNotContainKey("JSESSIONID");
    }

    @Test void aLaterPasswordLoginCancelsAnAlreadyRedeemingOAuthCallback() throws Exception {
        seed("later-password@example.test", true, "CUSTOMER");
        var pending = start(false);
        PROVIDER.tokenEntered = new CountDownLatch(1); PROVIDER.releaseToken = new CountDownLatch(1);
        try (var executor = Executors.newSingleThreadExecutor()) {
            var callback = executor.submit(() -> callback(pending, "late-provider", "late-google@example.test", Variant.VALID));
            assertThat(PROVIDER.tokenEntered.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            passwordLogin("later-password@example.test");
            PROVIDER.releaseToken.countDown();
            assertThat(callback.get(10, java.util.concurrent.TimeUnit.SECONDS).headers().firstValue("location")).contains("/prihlasenie?google=failed");
            assertThat(mapper.readTree(send("GET", "/api/v1/web/auth/me", null, null, jar).body()).get("email").asString()).isEqualTo("later-password@example.test");
            assertThat(owner.queryForObject("SELECT count(*) FROM taxido.identity_external_identity", Integer.class)).isZero();
        } finally { PROVIDER.releaseToken.countDown(); }
    }

    @Test void callbackCannotAttachToAnAccountThatIsAlreadySignedInDuringLogin() throws Exception {
        var pending = start(false);
        UUID id = seed("already@example.test", true, "CUSTOMER");
        // Obtain a separate session without replacing this browser's pending OAuth transaction.
        var session = google.login("other-account", "other@example.test");
        jar.put(policy.sessionCookieName(), session.token());
        assertThat(callback(pending, "new-identity", "new@example.test", Variant.VALID).headers().firstValue("location")).contains("/prihlasenie?google=already-authenticated");
        assertThat(owner.queryForObject("SELECT count(*) FROM taxido.identity_external_identity", Integer.class)).isEqualTo(1);
        assertThat(accounts.lockAccount(id).orElseThrow().hasPassword()).isTrue();
    }

    @ParameterizedTest @EnumSource(value = Variant.class, names = {"ISSUER", "AUDIENCE", "SIGNATURE", "NONCE", "EXPIRED", "UNVERIFIED"})
    void invalidIdTokenNeverCreatesAccountOrSession(Variant variant) throws Exception {
        var response = callback(start(false), "invalid-sub", "invalid@example.test", variant);
        assertThat(response.headers().firstValue("location")).contains("/prihlasenie?google=failed");
        assertThat(jar).doesNotContainKey(policy.sessionCookieName()).doesNotContainKey("JSESSIONID");
        assertThat(owner.queryForObject("SELECT count(*) FROM taxido.identity_account", Integer.class)).isZero();
    }

    @Test void stateBrowserBindingExpirationAndReplayAreEnforcedBeforeTokenExchange() throws Exception {
        var pending = start(false);
        String binding = jar.get(policy.oidcCookieName()); jar.remove(policy.oidcCookieName());
        assertThat(callback(pending, "binding-sub", "binding@example.test", Variant.VALID).headers().firstValue("location")).contains("/prihlasenie?google=failed");
        assertThat(PROVIDER.requests).isZero(); jar.put(policy.oidcCookieName(), binding);
        String wrongState = pending.get("state"); pending.put("state", "invalid-state");
        callback(pending, "state-sub", "state@example.test", Variant.VALID); assertThat(PROVIDER.requests).isZero();
        pending.put("state", wrongState);
        var good = callback(pending, "replay-sub", "replay@example.test", Variant.VALID);
        assertThat(good.headers().firstValue("location")).contains("/prihlasenie?google=success");
        jar.clear(); jar.put(policy.oidcCookieName(), binding);
        callback(pending, "replay-sub", "replay@example.test", Variant.VALID);
        assertThat(PROVIDER.requests).isEqualTo(1);
        jar.clear(); pending = start(false);
        owner.update("UPDATE taxido.identity_oauth_transaction SET created_at=now()-interval '10 minutes', expires_at=now()-interval '5 minutes'");
        callback(pending, "expired-flow", "expired@example.test", Variant.VALID);
        assertThat(PROVIDER.requests).isEqualTo(1);
    }

    @Test void ticketIsSingleUsePkceIsS256CancellationIsSafeAndReturnPathCannotEscape() throws Exception {
        csrf(); var invalid = send("POST", "/api/v1/web/auth/google/login", Map.of("returnTo", "//foreign.example/path"), jar.get(policy.csrfCookieName()), jar);
        assertThat(invalid.statusCode()).isEqualTo(400);
        var begin = send("POST", "/api/v1/web/auth/google/login", Map.of("returnTo", "/profil"), jar.get(policy.csrfCookieName()), jar);
        String url = mapper.readTree(begin.body()).get("authorizationUrl").asString();
        var authorization = send("GET", url, null, null, jar);
        var parameters = query(URI.create(authorization.headers().firstValue("location").orElseThrow()).getRawQuery());
        assertThat(parameters.get("code_challenge_method")).isEqualTo("S256");
        assertThat(parameters.get("nonce")).isNotBlank(); assertThat(parameters).doesNotContainKeys("access_type", "refresh_token");
        assertThat(send("GET", url, null, null, jar).headers().firstValue("location")).contains("/prihlasenie?google=failed");
        var cancelled = send("GET", "/api/v1/web/auth/google/callback?error=access_denied&state=" + encode(parameters.get("state")), null, null, jar);
        assertThat(cancelled.headers().firstValue("location")).contains("/prihlasenie?google=cancelled");
        assertThat(PROVIDER.requests).isZero();
    }

    @ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(strings={"/profil","/jazda"})
    void customerReturnPathSurvivesVerifiedLocalProviderCallback(String path) throws Exception {
        csrf();
        var begin = send("POST", "/api/v1/web/auth/google/login", Map.of("returnTo", path), jar.get(policy.csrfCookieName()), jar);
        assertThat(begin.statusCode()).isEqualTo(200);
        var authorization = send("GET", mapper.readTree(begin.body()).get("authorizationUrl").asString(), null, null, jar);
        var parameters = query(URI.create(authorization.headers().firstValue("location").orElseThrow()).getRawQuery());
        assertThat(callback(parameters, "profile-sub", "profile@example.test", Variant.VALID).headers().firstValue("location"))
                .contains(path+"?google=success");
    }

    @Test void disabledAccountAndAuthenticatedLoginCannotBypassIdentityPolicy() throws Exception {
        google.login("disabled-sub", "disabled@example.test");
        owner.update("UPDATE taxido.identity_account SET state='DISABLED' WHERE email_normalized='disabled@example.test'");
        assertThat(callback(start(false), "disabled-sub", "disabled@example.test", Variant.VALID).headers().firstValue("location")).contains("/prihlasenie?google=account-unavailable");
        seed("signed-in@example.test", true, "CUSTOMER"); passwordLogin("signed-in@example.test"); csrf();
        assertThat(send("POST", "/api/v1/web/auth/google/login", Map.of(), jar.get(policy.csrfCookieName()), jar).statusCode()).isEqualTo(409);
    }

    @Test void concurrentFirstLoginAndEmailCollisionHaveNoDuplicateOrOrphanAccounts() throws Exception {
        var results = race(() -> google.login("concurrent-sub", "race@example.test"), () -> google.login("concurrent-sub", "race@example.test"));
        assertThat(results).allMatch(result -> !(result instanceof Exception));
        assertThat(owner.queryForObject("SELECT count(*) FROM taxido.identity_account", Integer.class)).isEqualTo(1);
        assertThat(owner.queryForObject("SELECT count(*) FROM taxido.identity_account_role WHERE role='CUSTOMER'", Integer.class)).isEqualTo(1);
        var collision = race(() -> google.login("different-a", "collision@example.test"), () -> google.login("different-b", "collision@example.test"));
        assertThat(collision.stream().filter(result -> result instanceof IdentityException).count()).isEqualTo(1);
        assertThat(owner.queryForObject("SELECT count(*) FROM taxido.identity_account", Integer.class)).isEqualTo(2);
    }

    @Test void linkRaceCannotReassignProviderAndRuntimePrivilegesProtectImmutableIdentityAndRoles() throws Exception {
        seed("race-a@example.test", true, "CUSTOMER"); seed("race-b@example.test", true, "CUSTOMER");
        passwordLogin("race-a@example.test"); var first = actor(); jar.clear(); passwordLogin("race-b@example.test"); var second = actor();
        var results = race(() -> { google.link("one-sub", first); return true; }, () -> { google.link("one-sub", second); return true; });
        assertThat(results.stream().filter(result -> result instanceof IdentityException).count()).isEqualTo(1);
        assertThat(owner.queryForObject("SELECT count(*) FROM taxido.identity_external_identity", Integer.class)).isEqualTo(1);
        for (String sql : new String[]{"UPDATE taxido.identity_external_identity SET subject='replacement'", "UPDATE taxido.identity_external_identity SET account_id=account_id",
                "UPDATE taxido.identity_external_identity SET created_at=now()", "DELETE FROM taxido.identity_auth_method_audit", "UPDATE taxido.identity_auth_method_audit SET event='LOGIN'",
                "INSERT INTO taxido.identity_account_role SELECT id,'ADMIN' FROM taxido.identity_account"}) {
            assertThatThrownBy(() -> runtime.update(sql)).isInstanceOf(DataAccessException.class);
        }
    }

    @Test void v20UpgradeIsAppendOnlyIdempotentAndPreservesExistingPasswordAccount() {
        try (var db = database("taxido_google_upgrade_test")) {
            db.start();
            var previous = Flyway.configure().dataSource(db.getJdbcUrl(), "taxido_migration", MIGRATION_PASSWORD).defaultSchema("taxido").createSchemas(false).target("20").load();
            assertThat(previous.migrate().migrationsExecuted).isEqualTo(20);
            var jdbc = new JdbcTemplate(new DriverManagerDataSource(db.getJdbcUrl(), "taxido_migration", MIGRATION_PASSWORD));
            UUID id = UUID.randomUUID(); String hash = passwords.encode(PASSWORD);
            jdbc.update("INSERT INTO taxido.identity_account VALUES (?,?,'ACTIVE',now(),now())", id, "upgrade@example.test");
            jdbc.update("INSERT INTO taxido.identity_credentials VALUES (?,?)", id, hash);
            var current = Flyway.configure().dataSource(db.getJdbcUrl(), "taxido_migration", MIGRATION_PASSWORD).defaultSchema("taxido").createSchemas(false).load();
            assertThat(current.migrate().migrationsExecuted).isEqualTo(59);
            assertThat(current.migrate().migrationsExecuted).isZero(); assertThat(current.validateWithResult().validationSuccessful).isTrue();
            assertThat(jdbc.queryForObject("SELECT password_hash FROM taxido.identity_credentials WHERE account_id=?", String.class, id)).isEqualTo(hash);
        }
    }

    @Test void concurrentUnlinksRemoveExactlyOneBindingAndKeepOnlyTheFreshPasswordSession() throws Exception {
        UUID id = seed("unlink-race@example.test", true, "CUSTOMER");
        passwordLogin("unlink-race@example.test"); var actor = actor();
        google.link("unlink-race-sub", actor);
        google.login("unlink-race-sub", "unlink-race@example.test"); // Another session established using Google.
        var results = race(() -> google.unlink(actor, PASSWORD, eu.taxido.backend.identity.application.LoginSource.of("127.0.0.1")), () -> google.unlink(actor, PASSWORD, eu.taxido.backend.identity.application.LoginSource.of("127.0.0.1")));
        assertThat(results.stream().filter(result -> result instanceof eu.taxido.backend.identity.application.IdentityService.LoginResult).count()).isEqualTo(1);
        assertThat(results.stream().filter(result -> result instanceof IdentityException).count()).isEqualTo(1);
        assertThat(owner.queryForObject("SELECT count(*) FROM taxido.identity_external_identity", Integer.class)).isZero();
        assertThat(owner.queryForObject("SELECT count(*) FROM taxido.identity_auth_method_audit WHERE event='UNLINKED'", Integer.class)).isEqualTo(1);
        assertThat(owner.queryForObject("SELECT count(*) FROM taxido.identity_session WHERE account_id=? AND revoked_at IS NULL", Integer.class, id)).isEqualTo(1);
        assertThat(accounts.authenticate(tokens.hash(jar.get(policy.sessionCookieName())), Instant.now())).isEmpty();
        assertThat(accounts.lockAccount(id).orElseThrow().hasPassword()).isTrue();
    }

    Map<String, String> start(boolean link) throws Exception {
        csrf();
        var response = send("POST", "/api/v1/web/auth/google/" + (link ? "link" : "login"), link ? Map.of("password", PASSWORD) : Map.of("returnTo", "/prihlasenie"), jar.get(policy.csrfCookieName()), jar);
        assertThat(response.statusCode()).isEqualTo(200);
        String url = mapper.readTree(response.body()).get("authorizationUrl").asString();
        var redirect = send("GET", url, null, null, jar);
        assertThat(redirect.statusCode()).isEqualTo(302);
        return query(URI.create(redirect.headers().firstValue("location").orElseThrow()).getRawQuery());
    }
    HttpResponse<String> callback(Map<String, String> parameters, String subject, String email, Variant variant) throws Exception {
        String code = PROVIDER.code(parameters, subject, email, variant);
        return send("GET", "/api/v1/web/auth/google/callback?code=" + encode(code) + "&state=" + encode(parameters.get("state")), null, null, jar);
    }
    void csrf() throws Exception { assertThat(send("GET", "/api/v1/web/auth/csrf", null, null, jar).statusCode()).isEqualTo(200); }
    void passwordLogin(String email) throws Exception {
        csrf(); assertThat(send("POST", "/api/v1/web/auth/login", Map.of("email", email, "password", PASSWORD), jar.get(policy.csrfCookieName()), jar).statusCode()).isEqualTo(204);
    }
    String meId() throws Exception { return mapper.readTree(send("GET", "/api/v1/web/auth/me", null, null, jar).body()).get("accountId").asString(); }
    AuthenticatedIdentity actor() { return accounts.authenticate(tokens.hash(jar.get(policy.sessionCookieName())), Instant.now()).orElseThrow(); }
    UUID seed(String email, boolean password, String... roles) {
        UUID id = UUID.randomUUID(); owner.update("INSERT INTO taxido.identity_account VALUES (?,?,'ACTIVE',now(),now())", id, email);
        if (password) owner.update("INSERT INTO taxido.identity_credentials VALUES (?,?)", id, passwords.encode(PASSWORD));
        for (String role : roles) owner.update("INSERT INTO taxido.identity_account_role VALUES (?,?)", id, role);
        return id;
    }
    HttpResponse<String> send(String method, String path, Object body, String csrf, Map<String, String> cookies) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
        if (!cookies.isEmpty()) builder.header("Cookie", cookies.entrySet().stream().map(entry -> entry.getKey() + "=" + entry.getValue()).collect(java.util.stream.Collectors.joining("; ")));
        if (csrf != null) builder.header("X-XSRF-TOKEN", csrf);
        if (body != null) builder.header("Content-Type", "application/json");
        builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)));
        try (var client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()) {
            var response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            for (String header : response.headers().allValues("set-cookie")) {
                var cookie = HttpCookie.parse(header).getFirst();
                assertThat(cookie.getName()).isNotEqualTo("JSESSIONID");
                if (cookie.getMaxAge() == 0) cookies.remove(cookie.getName()); else cookies.put(cookie.getName(), cookie.getValue());
            }
            return response;
        }
    }
    static String encode(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }
    static Map<String, String> query(String raw) {
        var result = new LinkedHashMap<String, String>();
        for (String field : raw.split("&")) { var pair = field.split("=", 2); result.put(URLDecoder.decode(pair[0], StandardCharsets.UTF_8), URLDecoder.decode(pair[1], StandardCharsets.UTF_8)); }
        return result;
    }
    static java.util.List<Object> race(java.util.concurrent.Callable<?> a, java.util.concurrent.Callable<?> b) throws Exception {
        try (var executor = Executors.newFixedThreadPool(2)) {
            var start = new CountDownLatch(1);
            var first = executor.submit(() -> { start.await(); try { return a.call(); } catch (Exception exception) { return exception; } });
            var second = executor.submit(() -> { start.await(); try { return b.call(); } catch (Exception exception) { return exception; } });
            start.countDown(); return java.util.List.of(first.get(), second.get());
        }
    }

    @TestConfiguration(proxyBeanMethods = false) static class ProviderConfiguration {
        @Bean @Primary GoogleOidcClient simulatorClient() {
            return new GoogleOidcClient(ClientRegistration.withRegistrationId("google").clientId("synthetic-client").clientSecret("synthetic-client-secret")
                    .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE).clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                    .redirectUri("{baseUrl}/api/v1/web/auth/google/callback").authorizationUri(PROVIDER.base + "/authorize")
                    .tokenUri(PROVIDER.base + "/token").jwkSetUri(PROVIDER.base + "/jwks").issuerUri(PROVIDER.base)
                    .scope("openid", "email").userNameAttributeName("sub").build());
        }
    }
    enum Variant { VALID, ISSUER, AUDIENCE, SIGNATURE, NONCE, EXPIRED, UNVERIFIED }
    static class Simulator {
        final HttpServer server; final String base; final RSAKey key; final RSAKey wrongKey;
        final Map<String, Map<String, String>> codes = new ConcurrentHashMap<>();
        volatile int requests;
        volatile CountDownLatch tokenEntered;
        volatile CountDownLatch releaseToken;
        volatile String lastIdToken;
        Simulator() {
            try {
                key = new RSAKeyGenerator(2048).keyID("synthetic-key").generate(); wrongKey = new RSAKeyGenerator(2048).keyID("synthetic-key").generate();
                server = HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0); base = "http://127.0.0.1:" + server.getAddress().getPort();
                server.createContext("/jwks", exchange -> {
                    byte[] bytes = new JWKSet(key.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().add("Content-Type", "application/json"); exchange.sendResponseHeaders(200, bytes.length); exchange.getResponseBody().write(bytes); exchange.close();
                });
                server.createContext("/token", exchange -> {
                    requests++;
                    try {
                        if (tokenEntered != null) { tokenEntered.countDown(); if (!releaseToken.await(10, java.util.concurrent.TimeUnit.SECONDS)) throw new IllegalStateException("Synthetic token wait expired"); }
                        String basic = "Basic " + Base64.getEncoder().encodeToString("synthetic-client:synthetic-client-secret".getBytes(StandardCharsets.UTF_8));
                        if (!basic.equals(exchange.getRequestHeaders().getFirst("Authorization"))) throw new IllegalArgumentException("Invalid synthetic client authentication");
                        var form = query(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                        var data = codes.remove(form.get("code"));
                        String challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(java.security.MessageDigest.getInstance("SHA-256").digest(form.get("code_verifier").getBytes(StandardCharsets.US_ASCII)));
                        if (data == null || !challenge.equals(data.get("challenge"))) throw new IllegalArgumentException("Invalid synthetic code/PKCE");
                        Variant variant = Variant.valueOf(data.get("variant")); Instant now = Instant.now();
                        var claims = new JWTClaimsSet.Builder().issuer(variant == Variant.ISSUER ? "https://invalid.example.test" : base)
                                .subject(data.get("subject")).audience(variant == Variant.AUDIENCE ? "wrong-client" : "synthetic-client")
                                .issueTime(Date.from(now.minusSeconds(variant == Variant.EXPIRED ? 360 : 5)))
                                .expirationTime(Date.from(now.plusSeconds(variant == Variant.EXPIRED ? -180 : 300)))
                                .claim("email", data.get("email")).claim("email_verified", variant != Variant.UNVERIFIED)
                                .claim("nonce", variant == Variant.NONCE ? "wrong-nonce" : data.get("nonce"))
                                .claim("roles", Set.of("ADMIN")).claim("name", "Never copy this synthetic profile").build();
                        var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).type(JOSEObjectType.JWT).keyID(key.getKeyID()).build(), claims);
                        jwt.sign(new RSASSASigner(variant == Variant.SIGNATURE ? wrongKey : key));
                        lastIdToken = jwt.serialize();
                        String body = "{\"access_token\":\"synthetic-provider-access\",\"token_type\":\"Bearer\",\"expires_in\":300,\"scope\":\"openid email\",\"id_token\":\"" + jwt.serialize() + "\"}";
                        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                        exchange.getResponseHeaders().add("Content-Type", "application/json"); exchange.sendResponseHeaders(200, bytes.length); exchange.getResponseBody().write(bytes);
                    } catch (Exception exception) { exchange.sendResponseHeaders(400, -1); }
                    finally { exchange.close(); }
                }); server.start();
            } catch (Exception exception) { throw new IllegalStateException("Cannot start local synthetic OIDC provider", exception); }
        }
        String code(Map<String, String> parameters, String subject, String email, Variant variant) {
            String code = UUID.randomUUID().toString();
            codes.put(code, Map.of("subject", subject, "email", email, "variant", variant.name(), "nonce", parameters.get("nonce"), "challenge", parameters.get("code_challenge")));
            return code;
        }
    }
}
