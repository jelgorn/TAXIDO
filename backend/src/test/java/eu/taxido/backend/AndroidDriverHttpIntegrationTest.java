package eu.taxido.backend;

import java.net.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import static org.assertj.core.api.Assertions.*;

/** Real-clock scheduler + MOBILE HTTP proof, separately identified from Android instrumentation. */
class AndroidDriverHttpIntegrationTest {
    @Test void standaloneAcceptWithOneCommittedResponseLossHasConsistentEvidence() throws Exception {
        try (var f = new AndroidDriverDeviceFixture(0, 0, AndroidDriverDeviceFixture.Scenario.ACCEPT_RECOVERY)) {
            String access = AndroidAuthenticationHttpIntegrationTest.login(f.env, f.a.email()).get("accessToken").asString();
            call(f, "PATCH", "/drivers/me/presence", Map.of("online", true), access, 200);
            call(f, "PUT", "/drivers/me/location", Map.of("latitude", 48.1235, "longitude", 17.1235,
                "accuracyMeters", 10, "observedAt", Instant.now()), access, 200);
            f.operation("/book"); String offer = ((Map<?, ?>) f.operation("/offer")).get("offerId").toString();
            f.operation("/lose-accept"); dropped(f, "/drivers/me/offers/" + offer + "/accept", access);
            f.operation("/recover"); f.operation("/assert-accepted");
            assertThat(f.droppedResponses).isEqualTo(1);
            assertThat(f.evidence.get("responseLossAfterCommit")).isEqualTo("PASS");
            assertThat(f.commandTrace).containsExactly("accept:200");
        }
    }
    @Test void bearerDriverSchedulerDeclineNextDriverAcceptAndPostCommitLoss() throws Exception {
        try (var f = new AndroidDriverDeviceFixture(0, 0)) {
            var tokens = AndroidAuthenticationHttpIntegrationTest.login(f.env, f.a.email());
            String access = tokens.get("accessToken").asString();
            var profile = call(f, "GET", "/drivers/me", null, access, 200);
            assertThat(profile.get("driverId").asString()).isEqualTo(f.a.id().toString());
            assertThat(call(f, "GET", "/drivers/me/vehicles", null, access, 200).size()).isEqualTo(1);
            call(f, "GET", "/drivers/me/active-vehicle", null, access, 200);
            call(f, "GET", "/drivers/me/active-booking", null, access, 404);
            call(f, "PATCH", "/drivers/me/presence", Map.of("online", true), access, 200);
            call(f, "PUT", "/drivers/me/location", Map.of("latitude", 48.1235, "longitude", 17.1235,
                "accuracyMeters", 10, "observedAt", Instant.now()), access, 200);
            f.operation("/assert-location");
            f.operation("/book"); var declined = (Map<?, ?>) f.operation("/offer");
            String first = declined.get("offerId").toString();
            var page = call(f, "GET", "/drivers/me/offers?page=0&size=20", null, access, 200);
            assertThat(page.get("items").get(0).get("offerId").asString()).isEqualTo(first);
            f.operation("/enable-next"); f.operation("/lose-decline");
            dropped(f, "/drivers/me/offers/" + first + "/decline", access);
            assertThat(f.count("dispatch_offer", "id=? AND status='DECLINED'", UUID.fromString(first))).isEqualTo(1);
            call(f, "GET", "/drivers/me/offers/" + first, null, access, 503);
            f.operation("/recover");
            assertThat(call(f, "GET", "/drivers/me/offers/" + first, null, access, 200).get("status").asString()).isEqualTo("DECLINED");
            f.operation("/assert-decline");
            // New sample only after the real server's minimum interval; old observedAt is never refreshed.
            Thread.sleep(2100);
            call(f, "PUT", "/drivers/me/location", Map.of("latitude", 48.1235, "longitude", 17.1235,
                "accuracyMeters", 10, "observedAt", Instant.now()), access, 200);
            f.operation("/book"); String second = ((Map<?, ?>) f.operation("/offer")).get("offerId").toString();
            f.operation("/lose-accept"); dropped(f, "/drivers/me/offers/" + second + "/accept", access);
            f.operation("/recover");
            assertThat(call(f, "GET", "/drivers/me/offers/" + second, null, access, 200).get("status").asString()).isEqualTo("ACCEPTED");
            assertThat(call(f, "GET", "/drivers/me/active-booking", null, access, 200).get("bookingId").asString()).isEqualTo(f.booking.toString());
            f.operation("/assert-accepted");
            assertThat(call(f, "PATCH", "/drivers/me/presence", Map.of("online", false), access, 409)
                .get("code").asString()).isEqualTo("DRIVER_ACTIVE_RESERVATION");
            assertThat(call(f, "GET", "/drivers/me", null, access, 200).get("online").asBoolean()).isTrue();
            assertThat(call(f, "GET", "/drivers/me/active-booking", null, access, 200).get("status").asString()).isEqualTo("ASSIGNED");
            assertThat(f.droppedResponses).isEqualTo(2);
        }
    }
    private static JsonNode call(AndroidDriverDeviceFixture f, String method, String path, Object body, String bearer, int expected) throws Exception {
        var request = java.net.http.HttpRequest.newBuilder(URI.create(f.origin() + "/api/v1" + path))
            .timeout(java.time.Duration.ofSeconds(20)).header("Authorization", "Bearer " + bearer);
        if (body != null) request.header("Content-Type", "application/json");
        var response = f.env.http.send(request.method(method, body == null ? java.net.http.HttpRequest.BodyPublishers.noBody()
            : java.net.http.HttpRequest.BodyPublishers.ofString(f.env.mapper.writeValueAsString(body))).build(), java.net.http.HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("MOBILE driver status; response redacted").isEqualTo(expected);
        assertThat(response.headers().allValues("set-cookie")).isEmpty();
        return response.body().isEmpty() ? null : f.env.mapper.readTree(response.body());
    }
    private static void dropped(AndroidDriverDeviceFixture f, String path, String access) throws Exception {
        var connection = (HttpURLConnection) URI.create(f.origin() + "/api/v1" + path).toURL().openConnection();
        connection.setRequestMethod("POST"); connection.setRequestProperty("Authorization", "Bearer " + access);
        connection.setRequestProperty("Content-Type", "application/json");
        connection.setDoOutput(true); connection.setFixedLengthStreamingMode(0); connection.setReadTimeout(5000);
        try {
            connection.getOutputStream().close();
            try { assertThat(connection.getResponseCode()).isEqualTo(-1); }
            catch (java.io.IOException noResponse) { /* Both platform outcomes represent no HTTP status line. */ }
            assertThat(f.blockReads).isTrue();
        } finally { connection.disconnect(); }
    }
}
