package eu.taxido.backend;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import tools.jackson.databind.JsonNode;
import eu.taxido.backend.dispatch.application.MatchableDriverLocations;

/** I21 test-only gateway: loss happens AFTER the real Spring response/transaction commit. */
final class AndroidDriverDeviceFixture implements AutoCloseable {
    enum Scenario {
        I21(2), ACCEPT_RECOVERY(1), DECLINE_RECOVERY(1);
        final int expectedLosses;
        Scenario(int expectedLosses) { this.expectedLosses = expectedLosses; }
        void verifyLosses(int observed) { require(observed == expectedLosses); }
    }
    final Scenario scenario;
    final MatrixHttpStub matrix = new MatrixHttpStub();
    final FullRideTestEnvironment env;
    final FullRideTestEnvironment.Client admin, customer;
    final Driver a, b;
    final HttpServer gateway, control;
    final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
    final ScheduledExecutorService gps = Executors.newSingleThreadScheduledExecutor();
    final String controlKey = UUID.randomUUID().toString();
    final AtomicReference<String> drop = new AtomicReference<>("");
    final CountDownLatch stop = new CountDownLatch(1);
    volatile boolean blockReads, feedB;
    volatile UUID booking;
    volatile int androidLocationUploads, droppedResponses, mobileMutations;
    final Map<String, Object> evidence = new ConcurrentHashMap<>();
    final List<String> commandTrace = new CopyOnWriteArrayList<>();
    record Driver(FullRideTestEnvironment.Client client, UUID id, UUID vehicle, String email) { }

    AndroidDriverDeviceFixture(int apiPort, int controlPort) throws Exception {
        this(apiPort, controlPort, Scenario.I21);
    }
    AndroidDriverDeviceFixture(int apiPort, int controlPort, Scenario scenario) throws Exception {
        this.scenario = Objects.requireNonNull(scenario);
        evidence.put("responseLossScenario", scenario.name());
        evidence.put("expectedResponseLossCount", scenario.expectedLosses);
        env = new FullRideTestEnvironment("ad03",
            "--taxido.dispatch.automatic.enabled=true", "--taxido.dispatch.automatic.api-key=isolated-i21-no-access",
            "--taxido.dispatch.automatic.endpoint=" + matrix.endpoint(), "--taxido.dispatch.automatic.isolated-test=true",
            "--taxido.dispatch.automatic.worker-enabled=true", "--taxido.dispatch.automatic.poll-delay=PT0.2S",
            "--taxido.dispatch.automatic.response-window=PT20S", "--taxido.dispatch.automatic.round-deadline=PT2S",
            "--taxido.dispatch.automatic.connect-timeout=PT0.2S", "--taxido.dispatch.automatic.response-timeout=PT1S",
            "--taxido.dispatch.automatic.lease-duration=PT5S", "--taxido.dispatch.automatic.retry-backoff-min=PT0.5S",
            "--taxido.dispatch.automatic.retry-backoff-max=PT2S", "--taxido.bookings.search.worker-enabled=true",
            "--taxido.bookings.search.poll-delay=PT0.2S", "--taxido.dispatch.offers.worker-enabled=true",
            "--taxido.dispatch.offers.poll-delay=PT0.2S");
        admin = env.client(); admin.login(env.adminEmail);
        customer = env.client(); customer.register("i21-customer-" + env.suffix + "@example.test");
        customer.call("POST", "/customers/me", Map.of("firstName", "Synthetic", "lastName", "I21", "phoneNumber", "+421900000001"), 201);
        a = driver("A"); b = driver("B");
        gateway = HttpServer.create(new InetSocketAddress("127.0.0.1", apiPort), 0);
        gateway.setExecutor(workers); gateway.createContext("/api/v1/", this::forward); gateway.start();
        control = HttpServer.create(new InetSocketAddress("127.0.0.1", controlPort), 0);
        control.setExecutor(workers); control.createContext("/", this::control); control.start();
        gps.scheduleWithFixedDelay(() -> {
            if (feedB) try { b.client().call("PUT", "/drivers/me/location", Map.of("latitude", 48.13, "longitude", 17.13,
                "accuracyMeters", 10, "observedAt", Instant.now()), 200); }
            catch (Exception failure) { evidence.put("secondaryGps", "ERROR"); }
        }, 0, 5, TimeUnit.SECONDS);
    }
    Driver driver(String name) throws Exception {
        var client = env.client(); String email = "i21-driver-" + name.toLowerCase() + "-" + env.suffix + "@example.test";
        UUID account = client.register(email);
        UUID id = UUID.fromString(admin.call("POST", "/admin/drivers", Map.of("accountId", account), 201).get("driverId").asString());
        admin.call("POST", "/admin/drivers/" + id + "/approve", null, 200);
        UUID vehicle = UUID.fromString(admin.call("POST", "/admin/vehicles", Map.of("registrationNumber", "I21TEST" + name,
            "brand", "Synthetic", "model", "I21", "passengerCapacity", 4, "category", "ECONOMY"), 201).get("vehicleId").asString());
        admin.call("POST", "/admin/vehicles/" + vehicle + "/approve", null, 200);
        admin.call("POST", "/admin/vehicles/" + vehicle + "/activity", Map.of("active", true), 200);
        admin.call("POST", "/admin/drivers/" + id + "/vehicle-assignments", Map.of("vehicleId", vehicle), 201);
        return new Driver(client, id, vehicle, email);
    }
    String origin() { return "http://127.0.0.1:" + gateway.getAddress().getPort(); }
    private void forward(HttpExchange exchange) {
        try {
            String path = exchange.getRequestURI().getPath();
            if (path.startsWith("/api/v1/drivers/") && !exchange.getRequestMethod().equals("GET")) mobileMutations++;
            if (blockReads && exchange.getRequestMethod().equals("GET") && path.startsWith("/api/v1/drivers/")) {
                respond(exchange, 503, Map.of()); return;
            }
            byte[] body = exchange.getRequestBody().readNBytes(65537); if (body.length > 65536) throw new IllegalStateException();
            var request = HttpRequest.newBuilder(URI.create(env.origin + exchange.getRequestURI())).timeout(Duration.ofSeconds(20));
            for (String header : List.of("Authorization", "Content-Type", "Accept", "Cache-Control")) {
                String value = exchange.getRequestHeaders().getFirst(header); if (value != null) request.header(header, value);
            }
            var response = env.http.send(request.method(exchange.getRequestMethod(), body.length == 0 ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofByteArray(body)).build(), HttpResponse.BodyHandlers.ofByteArray());
            if (exchange.getRequestMethod().equals("POST") && (path.endsWith("/accept") || path.endsWith("/decline")))
                commandTrace.add(path.substring(path.lastIndexOf('/') + 1) + ":" + response.statusCode());
            if (path.endsWith("/location") && response.statusCode() == 200) androidLocationUploads++;
            String loss = drop.get();
            if (!loss.isEmpty() && exchange.getRequestMethod().equals("POST") && path.endsWith("/" + loss) && response.statusCode() == 200 && drop.compareAndSet(loss, "")) {
                blockReads = true; droppedResponses++; exchange.close(); return;
            }
            response.headers().map().forEach((key, values) -> {
                if (!Set.of("content-length", "transfer-encoding", "connection").contains(key.toLowerCase()))
                    exchange.getResponseHeaders().put(key, values);
            });
            exchange.sendResponseHeaders(response.statusCode(), response.statusCode() == 204 ? -1 : response.body().length);
            exchange.getResponseBody().write(response.body());
        } catch (Exception failure) { exchange.close(); }
        finally { exchange.close(); }
    }
    synchronized Object operation(String path) throws Exception {
        return switch (path) {
            case "/suspend" -> {
                admin.call("POST", "/admin/drivers/" + a.id() + "/suspend", Map.of("reason", "Isolated I21 eligibility gate"), 200);
                a.client().call("PATCH", "/drivers/me/presence", Map.of("online", true), 409);
                yield Map.of("verified", true);
            }
            case "/approve" -> {
                admin.call("POST", "/admin/drivers/" + a.id() + "/approve", null, 200);
                evidence.put("suspendedDriverCannotGoOnline", "PASS"); yield Map.of("verified", true);
            }
            case "/book" -> {
                var quote = customer.call("POST", "/quotes", Map.of("serviceType", "TAXI", "vehicleCategory", "ECONOMY",
                    "pickup", Map.of("latitude", 48.123456, "longitude", 17.123456), "dropoff", Map.of("latitude", 48.4, "longitude", 17.4)), 201);
                booking = UUID.fromString(customer.call("POST", "/bookings", Map.of("quoteId", quote.get("quoteId").asString(),
                    "paymentMethod", "CASH"), 201, UUID.randomUUID().toString()).get("bookingId").asString());
                yield Map.of("bookingId", booking);
            }
            case "/offer" -> {
                await(() -> count("dispatch_offer", "booking_id=? AND driver_id=?", booking, a.id()) == 1, 15);
                UUID id = env.sql.queryForObject("SELECT id FROM taxido.dispatch_offer WHERE booking_id=? AND driver_id=?", UUID.class, booking, a.id());
                b.client().call("GET", "/drivers/me/offers/" + id, null, 404);
                b.client().call("POST", "/drivers/me/offers/" + id + "/accept", null, 404);
                b.client().call("POST", "/drivers/me/offers/" + id + "/decline", null, 404);
                customer.call("GET", "/drivers/me/offers/" + id, null, 403);
                admin.call("GET", "/drivers/me/offers/" + id, null, 403);
                require(count("dispatch_capacity_reservation", "booking_id=?", booking) == 0);
                evidence.put("foreignOfferAndRoleBoundaries", "PASS");
                yield Map.of("offerId", id);
            }
            case "/enable-next" -> {
                b.client().call("PATCH", "/drivers/me/presence", Map.of("online", true), 200);
                b.client().call("PUT", "/drivers/me/location", Map.of("latitude", 48.13, "longitude", 17.13, "accuracyMeters", 10, "observedAt", Instant.now()), 200);
                feedB = true; yield Map.of("enabled", true);
            }
            case "/lose-accept" -> { drop.set("accept"); yield Map.of("armed", true); }
            case "/lose-decline" -> { drop.set("decline"); yield Map.of("armed", true); }
            case "/recover" -> { blockReads = false; yield Map.of("readOnlyRecovery", true); }
            case "/assert-location" -> {
                await(() -> androidLocationUploads > 0 && env.app.getBean(MatchableDriverLocations.class)
                    .page("ECONOMY", null, 100).stream().anyMatch(c -> c.driverId().equals(a.id())), 20);
                require(androidLocationUploads > 0 && count("driver_current_location", "driver_id=?", a.id()) == 1);
                require(env.sql.queryForObject("SELECT max(version::int) FROM taxido.flyway_schema_history WHERE success", Integer.class) == 31);
                require(env.app.getEnvironment().getProperty("spring.datasource.username", "taxido_app").equals("taxido_app"));
                require(env.app.getBean(MatchableDriverLocations.class).page("ECONOMY", null, 100).stream().anyMatch(c -> c.driverId().equals(a.id())));
                evidence.put("androidLocationHttpAndSql", "PASS"); yield Map.of("verified", true);
            }
            case "/assert-paused" -> {
                int before = androidLocationUploads; Thread.sleep(6000); require(before == androidLocationUploads);
                evidence.put("backgroundLocationStopped", "PASS"); yield Map.of("verified", true);
            }
            case "/assert-expired" -> {
                await(() -> count("driver_current_location", "driver_id=? AND observed_at>clock_timestamp()-interval '30 seconds'", a.id()) == 0, 35);
                require(env.app.getBean(MatchableDriverLocations.class).page("ECONOMY", null, 100).stream().noneMatch(c -> c.driverId().equals(a.id())));
                require(a.client().call("GET", "/drivers/me", null, 200).get("online").asBoolean());
                evidence.put("serverFreshnessFailClosedWhileOnline", "PASS"); yield Map.of("verified", true);
            }
            case "/assert-decline" -> {
                if (scenario == Scenario.DECLINE_RECOVERY) scenario.verifyLosses(droppedResponses);
                await(() -> count("dispatch_offer", "booking_id=? AND driver_id=? AND status='OFFERED'", booking, b.id()) == 1, 15);
                require(count("dispatch_offer", "booking_id=? AND driver_id=? AND status='DECLINED'", booking, a.id()) == 1);
                require(count("dispatch_offer", "booking_id=? AND status='OFFERED'", booking) == 1);
                require(count("dispatch_offer", "booking_id=? AND driver_id=?", booking, a.id()) == 1);
                systemOnly(); evidence.put("androidDeclineThenSchedulerNextDriver", "PASS");
                feedB = false; b.client().call("PATCH", "/drivers/me/presence", Map.of("online", false), 200);
                customer.call("POST", "/bookings/" + booking + "/cancel", null, 200);
                yield Map.of("verified", true);
            }
            case "/assert-offer-expired" -> {
                await(() -> count("dispatch_offer", "booking_id=? AND driver_id=? AND status='EXPIRED'", booking, a.id()) == 1, 25);
                systemOnly();
                require(count("dispatch_capacity_reservation", "booking_id=?", booking) == 0);
                UUID expired = env.sql.queryForObject("SELECT id FROM taxido.dispatch_offer WHERE booking_id=? AND driver_id=?", UUID.class, booking, a.id());
                a.client().call("POST", "/drivers/me/offers/" + expired + "/accept", null, 409);
                a.client().call("POST", "/drivers/me/offers/" + expired + "/decline", null, 409);
                customer.call("POST", "/bookings/" + booking + "/cancel", null, 200);
                evidence.put("systemOfferExpiredWithoutReservation", "PASS");
                yield Map.of("verified", true);
            }
            case "/assert-accepted" -> {
                UUID accepted = env.sql.queryForObject("SELECT id FROM taxido.dispatch_offer WHERE booking_id=? AND driver_id=? AND status='ACCEPTED'", UUID.class, booking, a.id());
                a.client().call("POST", "/drivers/me/offers/" + accepted + "/accept", null, 200);
                require(count("booking_transition_audit", "booking_id=? AND operation='ASSIGN'", booking) == 1);
                require(count("dispatch_capacity_reservation", "booking_id=? AND driver_id=? AND status='ACTIVE'", booking, a.id()) == 1);
                require(count("dispatch_offer", "booking_id=? AND driver_id=? AND status='ACCEPTED'", booking, a.id()) == 1);
                systemOnly(); evidence.put("androidSchedulerSystemOfferAccepted", "PASS");
                evidence.put("responseWindowSeconds", 20);
                evidence.put("acceptedWithinResponseWindow", env.sql.queryForObject("SELECT bool_and(responded_at<expires_at) FROM taxido.dispatch_offer WHERE booking_id=? AND status='ACCEPTED'", Boolean.class, booking));
                evidence.put("explicitSameCommandHasOneReservationAndTransition", "PASS");
                scenario.verifyLosses(droppedResponses);
                evidence.put("responseLossAfterCommit", "PASS");
                yield Map.of("verified", true);
            }
            case "/assert-invalid-start" -> {
                systemOnly();
                require(count("dispatch_capacity_reservation", "booking_id=? AND driver_id=? AND status='ACTIVE'", booking, a.id()) == 1);
                a.client().call("POST", "/drivers/me/bookings/" + booking + "/start", null, 409);
                yield Map.of("verified", true);
            }
            case "/assert-completed" -> {
                if (scenario == Scenario.ACCEPT_RECOVERY) scenario.verifyLosses(droppedResponses);
                systemOnly();
                require(customer.call("GET", "/bookings/" + booking, null, 200).get("status").asString().equals("COMPLETED"));
                require(count("dispatch_capacity_reservation", "booking_id=? AND driver_id=? AND status='RELEASED'", booking, a.id()) == 1);
                require(count("dispatch_capacity_reservation", "driver_id=? AND status='ACTIVE'", a.id()) == 0);
                a.client().call("GET", "/drivers/me/active-booking", null, 404);
                evidence.put("androidSystemOfferThroughCompletionAndCapacityRelease", "PASS");
                yield Map.of("verified", true);
            }
            case "/assert-stopped" -> {
                int before = androidLocationUploads;
                Thread.sleep(6000);
                require(before == androidLocationUploads);
                require(!a.client().call("GET", "/drivers/me", null, 200).get("online").asBoolean());
                evidence.put("offlineLocationStopped", "PASS"); yield Map.of("verified", true);
            }
            case "/evidence" -> Map.copyOf(evidence);
            case "/mutation-count" -> Map.of("count", mobileMutations);
            case "/transport" -> Map.of("commands", List.copyOf(commandTrace), "dropped", droppedResponses, "blocked", blockReads);
            case "/shutdown" -> { stop.countDown(); yield Map.of("stopping", true); }
            default -> throw new IllegalArgumentException("Unknown fixture operation");
        };
    }
    private void systemOnly() {
        require(env.sql.queryForObject("SELECT count(*) FROM taxido.dispatch_offer_audit a JOIN taxido.dispatch_offer o ON o.id=a.offer_id WHERE o.booking_id=? AND a.actor_type='SYSTEM' AND a.reason_code='OFFER_CREATED'", Integer.class, booking) > 0);
        require(env.sql.queryForObject("SELECT count(*) FROM taxido.dispatch_offer_audit a JOIN taxido.dispatch_offer o ON o.id=a.offer_id WHERE o.booking_id=? AND a.actor_type='ADMIN'", Integer.class, booking) == 0);
    }
    int count(String table, String condition, Object... args) { return env.sql.queryForObject("SELECT count(*) FROM taxido." + table + " WHERE " + condition, Integer.class, args); }
    static void await(Callable<Boolean> condition, int seconds) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        while (System.nanoTime() < end) { if (condition.call()) return; Thread.sleep(100); }
        throw new AssertionError("I21 bounded fixture wait expired");
    }
    private static void require(boolean condition) { if (!condition) throw new AssertionError("I21 fixture invariant failed (details redacted)"); }
    private void control(HttpExchange exchange) {
        try {
            if (!exchange.getRequestMethod().equals("POST") || !Objects.equals(exchange.getRequestHeaders().getFirst("Authorization"), "Bearer " + controlKey)) {
                respond(exchange, 403, Map.of()); return;
            }
            respond(exchange, 200, operation(exchange.getRequestURI().getPath()));
        } catch (Exception | AssertionError failure) { try { respond(exchange, 500, Map.of("result", "ERROR")); } catch (Exception closed) { exchange.close(); } }
        finally { exchange.close(); }
    }
    private void respond(HttpExchange exchange, int code, Object body) throws Exception {
        byte[] bytes = env.mapper.writeValueAsBytes(body); exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.getResponseHeaders().set("Cache-Control", "no-store"); exchange.sendResponseHeaders(code, bytes.length); exchange.getResponseBody().write(bytes);
    }
    public void close() { gps.shutdownNow(); control.stop(0); gateway.stop(0); workers.shutdownNow(); env.close(); matrix.close(); }

    public static void main(String[] args) throws Exception {
        if (!"yes".equals(System.getenv("TAXIDO_I21_DEVICE_FIXTURE"))) throw new IllegalStateException("Explicit isolated fixture opt-in required");
        Path output = args.length == 0 ? Path.of("../.cache/i21") : Path.of(args[0]);
        Path ready = output.resolve("device-fixture.json");
        var scenario = Scenario.valueOf(System.getenv().getOrDefault("TAXIDO_I21_FIXTURE_SCENARIO", "I21"));
        try (var fixture = new AndroidDriverDeviceFixture(18130, 18131, scenario)) {
            Files.createDirectories(ready.getParent());
            Files.writeString(ready, fixture.env.mapper.writeValueAsString(Map.of("email", fixture.a.email(), "otherEmail", fixture.b.email(),
                "password", fixture.env.password, "controlKey", fixture.controlKey, "driverId", fixture.a.id())));
            Runtime.getRuntime().addShutdownHook(new Thread(fixture.stop::countDown));
            System.out.println("ISOLATED_I21_DEVICE_FIXTURE_READY"); fixture.stop.await(60, TimeUnit.MINUTES);
            Files.writeString(output.resolve("real-device-server-results.json"), fixture.env.mapper.writeValueAsString(fixture.evidence));
        } finally { Files.deleteIfExists(ready); }
    }
}
