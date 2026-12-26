package eu.taxido.backend;

import java.net.*;
import java.net.http.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import static org.assertj.core.api.Assertions.*;

/** Independent real Spring/MOBILE HTTP proof; never described as Android instrumentation. */
class AndroidActiveRideHttpIntegrationTest {
    @Test void automaticLifecyclePostCommitLossOriginalCompleteReplayAndNewBRemainConsistent() throws Exception {
        try (var f = new AndroidActiveRideDeviceFixture(0, 0)) {
            String access = AndroidAuthenticationHttpIntegrationTest.login(f.env, f.driver.email()).get("accessToken").asString();
            call(f, access, "PATCH", "/drivers/me/presence", Map.of("online", true), 200);
            location(f, access); f.operation("/assert-location");
            f.operation("/book-first"); accept(f, access);
            var ride = call(f, access, "GET", "/drivers/me/active-booking", null, 200);
            assertThat(ride.get("stops").size()).isEqualTo(2);
            var contact = call(f, access, "GET", "/drivers/me/active-booking/customer-contact", null, 200);
            assertThat(contact.get("bookingId").asString()).isEqualTo(f.first.toString());
            AndroidActiveRideDeviceFixture.require(contact.get("customer").get("phoneNumber").asString().matches("\\+[1-9][0-9]{6,14}"));
            call(f, access, "POST", path(f.first, "arrive"), ArrivalFixture.MANUAL, 200);
            f.operation("/lose-start"); lost(f, access, path(f.first, "start")); f.operation("/assert-start-loss");
            call(f, access, "GET", "/drivers/me/active-booking", null, 503); f.operation("/recover");
            assertThat(call(f, access, "GET", "/drivers/me/active-booking", null, 200).get("status").asString()).isEqualTo("IN_PROGRESS");
            ArrivalFixture.atDropoff(f.env.sql, f.first, Instant.now());
            call(f, access, "POST", path(f.first, "complete"), null, 200); f.operation("/assert-normal");
            Thread.sleep(2100); location(f, access);
            f.operation("/book-loss"); accept(f, access);
            call(f, access, "POST", path(f.lostComplete, "arrive"), ArrivalFixture.MANUAL, 200);
            call(f, access, "POST", path(f.lostComplete, "start"), null, 200);
            ArrivalFixture.atDropoff(f.env.sql, f.lostComplete, Instant.now());
            f.operation("/lose-complete"); lost(f, access, path(f.lostComplete, "complete")); f.operation("/assert-loss-404");
            // Back near the next pickup before it is offered, respecting the minimum upload interval.
            Thread.sleep(2100); location(f, access);
            call(f, access, "GET", "/drivers/me/bookings/history/" + f.lostComplete, null, 503);
            f.operation("/show-history");
            assertThat(call(f, access, "GET", "/drivers/me/bookings/history/" + f.lostComplete, null, 200).toString()).contains("COMPLETED");
            f.operation("/create-b");
            assertThat(call(f, access, "GET", "/drivers/me/active-booking", null, 200).get("bookingId").asString()).isEqualTo(f.next.toString());
            var replay = call(f, access, "POST", path(f.lostComplete, "complete"), null, 200);
            assertThat(replay.get("bookingId").asString()).isEqualTo(f.lostComplete.toString());
            assertThat(replay.get("status").asString()).isEqualTo("COMPLETED"); assertThat(replay.get("completed").asBoolean()).isTrue();
            f.operation("/assert-replayed-a-preserved-b");
            for (String operation : List.of("arrive", "start", "complete")) {
                if (operation.equals("complete")) ArrivalFixture.atDropoff(f.env.sql, f.next, Instant.now());
                call(f, access, "POST", path(f.next, operation), ArrivalFixture.body(operation,null), 200);
            }
            f.operation("/assert-next-completed");
            assertThat(f.dropped.get()).isEqualTo(2);
        }
    }
    private static String path(UUID id, String operation) { return "/drivers/me/bookings/" + id + "/" + operation; }
    private static void location(AndroidActiveRideDeviceFixture f, String access) throws Exception {
        call(f, access, "PUT", "/drivers/me/location", Map.of("latitude", 48.1235, "longitude", 17.1235, "accuracyMeters", 10, "observedAt", Instant.now()), 200);
    }
    private static void accept(AndroidActiveRideDeviceFixture f, String access) throws Exception {
        UUID offer = f.offered(f.current); call(f, access, "POST", "/drivers/me/offers/" + offer + "/accept", null, 200);
    }
    private static JsonNode call(AndroidActiveRideDeviceFixture f, String access, String method, String path, Object body, int expected) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create(f.origin() + "/api/v1" + path)).timeout(Duration.ofSeconds(20)).header("Authorization", "Bearer " + access);
        if (body != null) builder.header("Content-Type", "application/json");
        var response = f.env.http.send(builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
            : HttpRequest.BodyPublishers.ofString(f.env.mapper.writeValueAsString(body))).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("MOBILE lifecycle status (body redacted)").isEqualTo(expected);
        assertThat(response.headers().allValues("set-cookie")).isEmpty();
        return response.body().isEmpty() ? null : f.env.mapper.readTree(response.body());
    }
    private static void lost(AndroidActiveRideDeviceFixture f, String access, String path) throws Exception {
        var connection = (HttpURLConnection) URI.create(f.origin() + "/api/v1" + path).toURL().openConnection();
        connection.setRequestMethod("POST"); connection.setRequestProperty("Authorization", "Bearer " + access); connection.setRequestProperty("Content-Type", "application/json");
        connection.setDoOutput(true); connection.setFixedLengthStreamingMode(0); connection.setReadTimeout(5000);
        try { connection.getOutputStream().close(); try { assertThat(connection.getResponseCode()).isEqualTo(-1); } catch (java.io.IOException noResponse) { /* No HTTP response. */ } }
        finally { connection.disconnect(); }
    }
}
