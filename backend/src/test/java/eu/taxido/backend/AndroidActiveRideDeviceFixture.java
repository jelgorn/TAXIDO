package eu.taxido.backend;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Fresh I22 infrastructure. All business changes use existing HTTP; SQL only asserts invariants. */
class AndroidActiveRideDeviceFixture implements AutoCloseable {
    final MatrixHttpStub matrix = new MatrixHttpStub();
    final FullRideTestEnvironment env;
    final FullRideTestEnvironment.Client admin, customerA, customerB;
    final Driver driver, other;
    final HttpServer gateway, control;
    final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
    final String controlKey = UUID.randomUUID().toString();
    final CountDownLatch stop = new CountDownLatch(1);
    final AtomicReference<String> drop = new AtomicReference<>("");
    final AtomicInteger mobileMutations = new AtomicInteger(), dropped = new AtomicInteger(), locationUploads = new AtomicInteger();
    final AtomicInteger offerReads = new AtomicInteger(), offerPosts = new AtomicInteger();
    final Map<String, AtomicInteger> posts = new ConcurrentHashMap<>();
    final Map<String, Object> evidence = new ConcurrentHashMap<>();
    final AtomicBoolean holdContact = new AtomicBoolean();
    volatile boolean blockReads;
    volatile CountDownLatch contactHeld = new CountDownLatch(1), releaseContact = new CountDownLatch(1);
    volatile CountDownLatch contactDelivered = new CountDownLatch(1);
    volatile boolean contactExpired;
    volatile UUID current, first, lostComplete, next, contactRide, lateReplacement;
    record Driver(FullRideTestEnvironment.Client client, UUID id, UUID vehicle, String email) { }

    AndroidActiveRideDeviceFixture(int apiPort, int controlPort) throws Exception {
        this(apiPort, controlPort, TaxidoApplication.class);
    }
    AndroidActiveRideDeviceFixture(int apiPort, int controlPort, Class<?> configuration, String... extra) throws Exception {
        this(apiPort,controlPort,"ad03",configuration,extra);
    }
    AndroidActiveRideDeviceFixture(int apiPort, int controlPort, String stage, Class<?> configuration, String... extra) throws Exception {
        env = new FullRideTestEnvironment(stage, configuration, java.util.stream.Stream.concat(java.util.stream.Stream.of(
            "--taxido.dispatch.automatic.enabled=true", "--taxido.dispatch.automatic.api-key=isolated-i22-no-access",
            "--taxido.dispatch.automatic.endpoint=" + matrix.endpoint(), "--taxido.dispatch.automatic.isolated-test=true",
            "--taxido.dispatch.automatic.worker-enabled=true", "--taxido.dispatch.automatic.poll-delay=PT0.2S",
            "--taxido.dispatch.automatic.response-window=PT20S", "--taxido.dispatch.automatic.round-deadline=PT2S",
            "--taxido.dispatch.automatic.connect-timeout=PT0.2S", "--taxido.dispatch.automatic.response-timeout=PT1S",
            "--taxido.dispatch.automatic.lease-duration=PT5S", "--taxido.dispatch.automatic.retry-backoff-min=PT0.5S",
            "--taxido.dispatch.automatic.retry-backoff-max=PT2S", "--taxido.bookings.search.worker-enabled=true",
            "--taxido.bookings.search.poll-delay=PT0.2S", "--taxido.dispatch.offers.worker-enabled=true", "--taxido.dispatch.offers.poll-delay=PT0.2S"), java.util.Arrays.stream(extra)).toArray(String[]::new));
        admin = env.client(); admin.login(env.adminEmail);
        customerA = customer("a", "I22A", "+421900000021"); customerB = customer("b", "I22B", "+421900000022");
        driver = driver("A"); other = driver("B");
        try (var connection = env.app.getBean(javax.sql.DataSource.class).getConnection()) { require(connection.getMetaData().getUserName().equals("taxido_app")); }
        require(env.sql.queryForObject("SELECT max(version::int) FROM taxido.flyway_schema_history WHERE success", Integer.class) == 31);
        gateway = HttpServer.create(new InetSocketAddress("127.0.0.1", apiPort), 0); gateway.setExecutor(workers); gateway.createContext("/api/v1/", this::forward); gateway.start();
        control = HttpServer.create(new InetSocketAddress("127.0.0.1", controlPort), 0); control.setExecutor(workers); control.createContext("/", this::control); control.start();
    }
    private FullRideTestEnvironment.Client customer(String name, String lastName, String phone) throws Exception {
        var client = env.client(); client.register("i22-customer-" + name + "-" + env.suffix + "@example.test");
        client.call("POST", "/customers/me", Map.of("firstName", "Synthetic", "lastName", lastName, "phoneNumber", phone), 201); return client;
    }
    Driver driver(String name) throws Exception {
        var client = env.client(); String email = "i22-driver-" + name.toLowerCase() + "-" + env.suffix + "@example.test";
        UUID account = client.register(email);
        UUID id = UUID.fromString(admin.call("POST", "/admin/drivers", Map.of("accountId", account), 201).get("driverId").asString());
        admin.call("POST", "/admin/drivers/" + id + "/approve", null, 200);
        UUID vehicle = UUID.fromString(admin.call("POST", "/admin/vehicles", Map.of("registrationNumber", "I22TEST" + name,
            "brand", "Synthetic", "model", "I22", "passengerCapacity", 4, "category", "ECONOMY"), 201).get("vehicleId").asString());
        admin.call("POST", "/admin/vehicles/" + vehicle + "/approve", null, 200);
        admin.call("POST", "/admin/vehicles/" + vehicle + "/activity", Map.of("active", true), 200);
        if(env.stage.equals("d1")) {
            String fleet=admin.call("POST","/admin/fleets",Map.of("name","SYNTHETIC D1 "+name),201).get("fleetId").asString();
            admin.call("POST","/admin/fleets/"+fleet+"/activity",Map.of("active",true),200);
            admin.call("POST","/admin/fleets/"+fleet+"/drivers",Map.of("driverId",id),201);
            admin.call("POST","/admin/fleets/"+fleet+"/vehicles",Map.of("vehicleId",vehicle),201);
        }
        admin.call("POST", "/admin/drivers/" + id + "/vehicle-assignments", Map.of("vehicleId", vehicle), 201);
        return new Driver(client, id, vehicle, email);
    }
    String origin() { return "http://127.0.0.1:" + gateway.getAddress().getPort(); }
    void forward(HttpExchange exchange) {
        boolean heldContact = false;
        try {
            String path = exchange.getRequestURI().getPath(), method = exchange.getRequestMethod();
            if(path.contains("/offers/") && method.equals("GET")) offerReads.incrementAndGet();
            if(path.contains("/offers/") && method.equals("POST")) offerPosts.incrementAndGet();
            if (path.startsWith("/api/v1/drivers/") && !method.equals("GET")) mobileMutations.incrementAndGet();
            if (blockReads && method.equals("GET") && path.startsWith("/api/v1/drivers/")) { respond(exchange, 503, Map.of()); return; }
            byte[] body = exchange.getRequestBody().readNBytes(65537); require(body.length <= 65536);
            var request = HttpRequest.newBuilder(URI.create(env.origin + exchange.getRequestURI())).timeout(Duration.ofSeconds(20));
            for (String header : List.of("Authorization", "Content-Type", "Accept", "Cache-Control", "Cookie", "X-XSRF-TOKEN", "Idempotency-Key")) {
                String value = exchange.getRequestHeaders().getFirst(header); if (value != null) request.header(header, value);
            }
            var response = env.http.send(request.method(method, body.length == 0 ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofByteArray(body)).build(), HttpResponse.BodyHandlers.ofByteArray());
            if (path.endsWith("/location") && response.statusCode() == 200) locationUploads.incrementAndGet();
            if (method.equals("POST") && path.contains("/bookings/")) posts.computeIfAbsent(path, ignored -> new AtomicInteger()).incrementAndGet();
            String loss = drop.get();
            if (loss.equals("device") && method.equals("DELETE") && path.contains("/devices/") && response.statusCode() == 200 && drop.compareAndSet(loss, "")) {
                dropped.incrementAndGet(); exchange.close(); return;
            }
            if (!loss.isEmpty() && method.equals("POST") && path.endsWith("/" + loss) && response.statusCode() == 200 && drop.compareAndSet(loss, "")) {
                // The complete real Spring response has been received: its transaction has committed.
                blockReads = !loss.equals("complete"); dropped.incrementAndGet(); exchange.close(); return;
            }
            if (path.endsWith("/customer-contact") && response.statusCode() == 200 && holdContact.compareAndSet(true, false)) {
                heldContact = true;
                contactHeld.countDown(); contactExpired = !releaseContact.await(45, TimeUnit.SECONDS);
                require(!contactExpired);
            }
            response.headers().map().forEach((key, values) -> { if (!Set.of("content-length", "transfer-encoding", "connection").contains(key.toLowerCase())) exchange.getResponseHeaders().put(key, values); });
            exchange.sendResponseHeaders(response.statusCode(), response.statusCode() == 204 ? -1 : response.body().length); exchange.getResponseBody().write(response.body());
        } catch (Exception | AssertionError failure) { exchange.close(); }
        finally { exchange.close(); if (heldContact) contactDelivered.countDown(); }
    }
    UUID book(FullRideTestEnvironment.Client customer) throws Exception {
        var quote = customer.call("POST", "/quotes", Map.of("serviceType", "TAXI", "vehicleCategory", "ECONOMY",
            "pickup", Map.of("latitude", 48.123456, "longitude", 17.123456), "stops", List.of(Map.of("latitude", 48.234567, "longitude", 17.234567)),
            "dropoff", Map.of("latitude", 48.4, "longitude", 17.4)), 201);
        return UUID.fromString(customer.call("POST", "/bookings", Map.of("quoteId", quote.get("quoteId").asString(), "paymentMethod", "CASH"), 201, UUID.randomUUID().toString()).get("bookingId").asString());
    }
    UUID offered(UUID booking) throws Exception {
        await(() -> count("dispatch_offer", "booking_id=? AND driver_id=? AND status='OFFERED'", booking, driver.id()) == 1);
        UUID id = env.sql.queryForObject("SELECT id FROM taxido.dispatch_offer WHERE booking_id=? AND driver_id=?", UUID.class, booking, driver.id());
        require(env.sql.queryForObject("SELECT count(*) FROM taxido.dispatch_offer_audit WHERE offer_id=? AND actor_type='SYSTEM' AND reason_code='OFFER_CREATED'", Integer.class, id) == 1);
        require(env.sql.queryForObject("SELECT count(*) FROM taxido.dispatch_offer_audit WHERE offer_id=? AND actor_type='ADMIN'", Integer.class, id) == 0);
        return id;
    }
    UUID assignNext(FullRideTestEnvironment.Client customer) throws Exception {
        // Another legitimate session supplies a fresh dispatch location after Android stopped its service for the old ride.
        require(count("dispatch_capacity_reservation", "status='ACTIVE' AND (driver_id=? OR vehicle_id=?)", driver.id(), driver.vehicle()) == 0);
        driver.client().call("GET", "/drivers/me/active-booking", null, 404);
        boolean recent = count("driver_current_location", "driver_id=? AND received_at>=CURRENT_TIMESTAMP-interval '2 seconds'", driver.id()) == 1;
        if (!recent) driver.client().call("PUT", "/drivers/me/location", Map.of("latitude", 48.1235, "longitude", 17.1235,
            "accuracyMeters", 10, "observedAt", Instant.now()), 200);
        evidence.put("freshLocationAfterCapacityRelease", "PASS");
        UUID id = book(customer), offer = offered(id);
        driver.client().call("POST", "/drivers/me/offers/" + offer + "/accept", null, 200); return id;
    }
    void finishExternally(UUID booking) throws Exception {
        for (String operation : List.of("arrive", "start", "complete")) driver.client().call("POST", "/drivers/me/bookings/" + booking + "/" + operation, null, 200);
    }
    void assertCompleted(UUID booking, FullRideTestEnvironment.Client owner) throws Exception {
        require(count("dispatch_capacity_reservation", "booking_id=?", booking) == 1);
        require(count("dispatch_capacity_reservation", "booking_id=? AND status='RELEASED' AND release_reason='RIDE_COMPLETED'", booking) == 1);
        require(count("dispatch_capacity_release_audit", "booking_id=? AND reason_code='RIDE_COMPLETED'", booking) == 1);
        for (String operation : List.of("ARRIVE", "START", "COMPLETE")) require(count("booking_transition_audit", "booking_id=? AND operation=?", booking, operation) == 1);
        var receipt = owner.call("GET", "/bookings/" + booking, null, 200);
        Instant arrived = Instant.parse(receipt.get("arrivedAt").asString()), started = Instant.parse(receipt.get("startedAt").asString()), completed = Instant.parse(receipt.get("completedAt").asString());
        require(!started.isBefore(arrived) && !completed.isBefore(started));
        require(env.sql.queryForObject("SELECT released_at FROM taxido.dispatch_capacity_reservation WHERE booking_id=?", java.sql.Timestamp.class, booking).toInstant().equals(completed));
        boolean found = false;
        for (var item : owner.call("GET", "/bookings?scope=HISTORY&limit=20", null, 200).get("items"))
            if (item.get("bookingId").asString().equals(booking.toString()) && item.get("status").asString().equals("COMPLETED")) found = true;
        require(found);
        require(count("dispatch_capacity_release_audit", "booking_id=?", booking) == 1);
    }
    private void assertContactCapacityReleased() throws Exception {
        assertCompleted(contactRide, customerA);
        require(count("dispatch_capacity_reservation", "status='ACTIVE' AND (driver_id=? OR vehicle_id=?)", driver.id(), driver.vehicle()) == 0);
        driver.client().call("GET", "/drivers/me/active-booking", null, 404);
    }
    int count(String table, String condition, Object... args) { return env.sql.queryForObject("SELECT count(*) FROM taxido." + table + " WHERE " + condition, Integer.class, args); }
    int posted(UUID booking, String action) { var value = posts.get("/api/v1/drivers/me/bookings/" + booking + "/" + action); return value == null ? 0 : value.get(); }
    static void require(boolean condition) { if (!condition) throw new AssertionError("I22 fixture invariant failed (details redacted)"); }
    static void await(Callable<Boolean> condition) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (System.nanoTime() < end) { if (condition.call()) return; Thread.sleep(100); }
        throw new AssertionError("I22 bounded fixture wait expired");
    }
    // Fixed, authenticated test-only operations are defined below; none is packaged in the application.
    Object operation(String path) throws Exception {
        return switch (path) {
            case "/book-first" -> { first = current = book(customerA); yield Map.of("bookingId", current); }
            case "/book-loss" -> { lostComplete = current = book(customerA); yield Map.of("bookingId", current); }
            case "/book-contact" -> { contactRide = current = book(customerA); yield Map.of("bookingId", current); }
            case "/offer" -> Map.of("offerId", offered(current));
            case "/lose-start" -> { drop.set("start"); yield Map.of("armed", true); }
            case "/lose-complete" -> { drop.set("complete"); yield Map.of("armed", true); }
            case "/recover" -> { blockReads = false; yield Map.of("readOnlyRecovery", true); }
            case "/assert-location" -> {
                await(() -> locationUploads.get() > 0 && count("driver_current_location", "driver_id=?", driver.id()) == 1);
                evidence.put("androidPlatformGpsAndRealUpload", "PASS"); yield Map.of("verified", true);
            }
            case "/assert-start-loss" -> {
                require(count("booking_transition_audit", "booking_id=? AND operation='START'", first) == 1);
                require(posted(first, "start") == 1 && dropped.get() == 1);
                require(driver.client().call("GET", "/drivers/me/active-booking", null, 200).get("status").asString().equals("IN_PROGRESS"));
                evidence.put("realStartResponseLossAfterCommit", "PASS"); yield Map.of("verified", true);
            }
            case "/assert-normal" -> {
                assertCompleted(first, customerA); require(posted(first, "arrive") == 1 && posted(first, "start") == 1 && posted(first, "complete") == 1);
                driver.client().call("GET", "/drivers/me/active-booking/customer-contact", null, 404);
                evidence.put("customerAutomaticOfferAndroidFullLifecycleHistory", "PASS"); yield Map.of("verified", true);
            }
            case "/assert-loss-404" -> {
                assertCompleted(lostComplete, customerA); require(posted(lostComplete, "complete") == 1 && dropped.get() == 2);
                driver.client().call("GET", "/drivers/me/active-booking", null, 404);
                driver.client().call("GET", "/drivers/me/active-booking/customer-contact", null, 404);
                evidence.put("realCompleteResponseLossAfterCommitAndActive404", "PASS"); yield Map.of("verified", true);
            }
            case "/create-b" -> { next = current = assignNext(customerB); yield Map.of("bookingId", next); }
            case "/scenario" -> {
                var result = new LinkedHashMap<String, Object>();
                if (lostComplete != null) result.put("originalBookingId", lostComplete);
                if (next != null) result.put("nextBookingId", next);
                if (current != null) result.put("currentBookingId", current);
                yield result;
            }
            case "/assert-replayed-a-preserved-b" -> {
                assertCompleted(lostComplete, customerA); require(posted(lostComplete, "complete") == 2);
                require(count("dispatch_capacity_reservation", "booking_id=? AND status='ACTIVE'", next) == 1);
                require(count("booking_transition_audit", "booking_id=? AND operation IN ('ARRIVE','START','COMPLETE')", next) == 0);
                require(driver.client().call("GET", "/drivers/me/active-booking", null, 200).get("bookingId").asString().equals(next.toString()));
                evidence.put("explicitCompleteAReplayPreservesActiveB", "PASS"); yield Map.of("verified", true);
            }
            case "/assert-next-completed" -> {
                assertCompleted(next, customerB); require(posted(next, "arrive") == 1 && posted(next, "start") == 1 && posted(next, "complete") == 1);
                evidence.put("newBLifecycleAndHistory", "PASS"); yield Map.of("verified", true);
            }
            case "/check-ownership" -> {
                driver.client().call("GET", "/drivers/me/active-booking/customer-contact", null, 200);
                other.client().call("GET", "/drivers/me/active-booking/customer-contact", null, 404);
                admin.call("GET", "/drivers/me/active-booking/customer-contact", null, 403);
                customerA.call("GET", "/drivers/me/active-booking/customer-contact", null, 403);
                evidence.put("contactOwnershipHttp", "PASS"); yield Map.of("verified", true);
            }
            case "/suspend" -> {
                admin.call("POST", "/admin/drivers/" + driver.id() + "/suspend", Map.of("reason", "Isolated I22 verification"), 200);
                driver.client().call("GET", "/drivers/me/active-booking", null, 200);
                driver.client().call("GET", "/drivers/me/active-booking/customer-contact", null, 404);
                driver.client().call("POST", "/drivers/me/bookings/" + contactRide + "/arrive", null, 409);
                evidence.put("suspendedReadWithoutContactOrLifecycle", "PASS"); yield Map.of("verified", true);
            }
            case "/approve" -> { admin.call("POST", "/admin/drivers/" + driver.id() + "/approve", null, 200); yield Map.of("approved", true); }
            case "/hold-contact" -> { contactHeld = new CountDownLatch(1); releaseContact = new CountDownLatch(1);
                contactDelivered = new CountDownLatch(1); contactExpired = false; holdContact.set(true); yield Map.of("armed", true); }
            case "/contact-held" -> { await(() -> contactHeld.getCount() == 0); yield Map.of("held", true); }
            case "/finish-contact-ride" -> {
                finishExternally(contactRide); assertContactCapacityReleased();
                evidence.put("contactRideAuthorizedLifecycleAndCapacityReleasedBeforeGps", "PASS"); yield Map.of("verified", true);
            }
            case "/replace-contact-ride" -> {
                assertContactCapacityReleased();
                evidence.put("driverAndVehicleCapacityFreeBeforeReplacement", "PASS");
                lateReplacement = current = assignNext(customerB); yield Map.of("bookingId", current);
            }
            case "/release-contact" -> {
                releaseContact.countDown(); require(contactDelivered.await(15, TimeUnit.SECONDS)); require(!contactExpired);
                evidence.put("oldContactResponseReleasedAfterReplacement", "PASS"); yield Map.of("released", true);
            }
            case "/abort" -> {
                admin.call("POST", "/admin/bookings/" + lateReplacement + "/abort", Map.of("reasonCode", "DRIVER_UNAVAILABLE"), 200, UUID.randomUUID().toString());
                driver.client().call("GET", "/drivers/me/active-booking", null, 404);
                driver.client().call("GET", "/drivers/me/active-booking/customer-contact", null, 404);
                require(count("dispatch_capacity_reservation", "booking_id=? AND status='RELEASED' AND release_reason='RIDE_ABORTED'", lateReplacement) == 1);
                evidence.put("adminAbortRevokesActiveContact", "PASS"); yield Map.of("verified", true);
            }
            case "/transport" -> Map.of("mobileMutations", mobileMutations.get(), "droppedResponses", dropped.get(),
                "originalCompletePosts", lostComplete == null ? 0 : posted(lostComplete, "complete"), "readBlocked", blockReads);
            case "/evidence" -> Map.copyOf(evidence);
            case "/shutdown" -> { stop.countDown(); yield Map.of("stopping", true); }
            default -> throw new IllegalArgumentException("Unknown I22 operation");
        };
    }
    private void control(HttpExchange exchange) {
        try {
            if (!exchange.getRequestMethod().equals("POST") || !Objects.equals(exchange.getRequestHeaders().getFirst("Authorization"), "Bearer " + controlKey)) { respond(exchange, 403, Map.of()); return; }
            respond(exchange, 200, operation(exchange.getRequestURI().getPath()));
        } catch (Exception | AssertionError failure) { try { respond(exchange, 500, Map.of("result", "ERROR")); } catch (Exception closed) { exchange.close(); } }
        finally { exchange.close(); }
    }
    private void respond(HttpExchange exchange, int code, Object body) throws Exception {
        byte[] bytes = env.mapper.writeValueAsBytes(body); exchange.getResponseHeaders().set("Content-Type", "application/json"); exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(code, bytes.length); exchange.getResponseBody().write(bytes);
    }
    public void close() { releaseContact.countDown(); control.stop(0); gateway.stop(0); workers.shutdownNow(); env.close(); matrix.close(); }
    public static void main(String[] args) throws Exception {
        if (!"yes".equals(System.getenv("TAXIDO_I22_DEVICE_FIXTURE"))) throw new IllegalStateException("Explicit I22 isolated fixture opt-in required");
        Path ready = Path.of("../.cache/i22/device-fixture.json");
        try (var fixture = new AndroidActiveRideDeviceFixture(18130, 18131)) {
            Files.createDirectories(ready.getParent());
            Files.writeString(ready, fixture.env.mapper.writeValueAsString(Map.of("email", fixture.driver.email(), "otherEmail", fixture.other.email(), "password", fixture.env.password,
                "controlKey", fixture.controlKey, "driverId", fixture.driver.id())));
            Runtime.getRuntime().addShutdownHook(new Thread(fixture.stop::countDown));
            System.out.println("ISOLATED_I22_DEVICE_FIXTURE_READY"); fixture.stop.await(75, TimeUnit.MINUTES);
            Files.writeString(Path.of("../.cache/i22/server-results.json"), fixture.env.mapper.writeValueAsString(fixture.evidence));
        } finally { Files.deleteIfExists(ready); }
    }
}
