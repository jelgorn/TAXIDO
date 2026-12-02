package eu.taxido.backend;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import static org.assertj.core.api.Assertions.assertThat;

/** Real Spring HTTP + PostgreSQL + SMTP/Mailpit; no MockWebServer or seeded sessions. */
class AndroidAuthenticationHttpIntegrationTest {
    @Test
    void mobileRegistrationRotationReplayLogoutAndLiveRevocation() throws Exception {
        try (var environment = new FullRideTestEnvironment()) {
            var email = "i20-" + environment.suffix + "@example.test";
            call(environment, "POST", "/register", Map.of("email", email, "password", environment.password), null, 202);
            call(environment, "POST", "/verify-email", Map.of("email", email, "code", environment.code(email)), null, 204);
            var first = login(environment, email);
            var identity = me(environment, first, 200);
            var account = UUID.fromString(identity.get("accountId").asString());
            assertThat(identity.get("email").asString()).isEqualTo(email);
            assertThat(identity.get("roles").toString()).isEqualTo("[\"CUSTOMER\"]");
            String sessionCount = "SELECT count(*) FROM taxido.identity_session WHERE account_id=?";
            long sessionsBefore = environment.sql.queryForObject(sessionCount, Long.class, account);
            for (var invalid : java.util.List.of(Map.of("resumeVerification", "true"), Map.of("unknownField", true))) {
                var invalidLogin = new java.util.HashMap<String, Object>(invalid);
                invalidLogin.put("email", email);
                invalidLogin.put("password", environment.password);
                assertThat(call(environment, "POST", "/login", invalidLogin, null, 400).get("code").asString())
                        .isEqualTo("INVALID_REQUEST");
            }
            assertThat(environment.sql.queryForObject(sessionCount, Long.class, account)).isEqualTo(sessionsBefore);
            var customerLogin = call(environment, "POST", "/login",
                    Map.of("email", email, "password", environment.password, "resumeVerification", true), null, 200);
            assertThat(me(environment, customerLogin, 200)).isEqualTo(identity);

            call(environment, "POST", "/refresh", refreshBody(first), access(first), 400);
            call(environment, "POST", "/logout", refreshBody(first), access(first), 400);
            var next = call(environment, "POST", "/refresh", refreshBody(first), null, 200);
            assertThat(next.get("refreshToken").asString()).isNotEqualTo(first.get("refreshToken").asString());
            me(environment, first, 401);
            me(environment, next, 200);
            call(environment, "POST", "/refresh", refreshBody(first), null, 401);
            me(environment, next, 401); // Replay revokes the winning successor's family too.

            var logout = login(environment, email);
            call(environment, "POST", "/logout", refreshBody(logout), null, 204);
            me(environment, logout, 401);
            call(environment, "POST", "/refresh", refreshBody(logout), null, 401);
            var bearerLogout = login(environment, email);
            call(environment, "POST", "/logout", null, access(bearerLogout), 204);
            me(environment, bearerLogout, 401);

            var live = login(environment, email);
            // Privileged fixture-only change in this disposable DB, never a mobile command.
            environment.sql.update("INSERT INTO taxido.identity_account_role VALUES (?,'DRIVER')", account);
            assertThat(me(environment, live, 200).get("roles").toString()).contains("DRIVER");
            environment.sql.update("DELETE FROM taxido.identity_account_role WHERE account_id=? AND role='DRIVER'", account);
            assertThat(me(environment, live, 200).get("roles").toString()).doesNotContain("DRIVER");
            environment.sql.update("UPDATE taxido.identity_account SET state='DISABLED' WHERE id=?", account);
            me(environment, live, 401);
            call(environment, "POST", "/refresh", refreshBody(live), null, 401);
        }
    }

    static JsonNode login(FullRideTestEnvironment environment, String email) throws Exception {
        return call(environment, "POST", "/login", Map.of("email", email, "password", environment.password), null, 200);
    }
    private static String access(JsonNode tokens) { return tokens.get("accessToken").asString(); }
    private static Map<String, String> refreshBody(JsonNode tokens) { return Map.of("refreshToken", tokens.get("refreshToken").asString()); }
    private static JsonNode me(FullRideTestEnvironment environment, JsonNode tokens, int expected) throws Exception {
        return call(environment, "GET", "/me", null, access(tokens), expected);
    }
    static JsonNode call(FullRideTestEnvironment environment, String method, String path, Object body, String bearer, int expected) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create(environment.origin + "/api/v1/auth" + path)).timeout(Duration.ofSeconds(20));
        if (bearer != null) builder.header("Authorization", "Bearer " + bearer);
        if (body != null) builder.header("Content-Type", "application/json");
        var response = environment.http.send(builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(environment.mapper.writeValueAsString(body))).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("%s %s status (body redacted)", method, path).isEqualTo(expected);
        assertThat(response.headers().allValues("set-cookie")).isEmpty();
        return response.body().isEmpty() ? null : environment.mapper.readTree(response.body());
    }
}
