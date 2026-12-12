package eu.taxido.backend;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** I25-A: real Spring/DB transaction, no business SQL seeding, no live providers. */
final class AndroidCustomerBookingFixture {
    public static void main(String[] args) throws Exception {
        if (!"yes".equals(System.getenv("TAXIDO_I25_A_FIXTURE"))) throw new IllegalStateException("Explicit isolated I25-A opt-in required");
        Path folder = Path.of("../.cache/cust03/a"); Files.createDirectories(folder);
        Path manifest = folder.resolve("device-fixture.json");
        if (Files.exists(manifest)) throw new IllegalStateException("Existing I25-A fixture manifest");
        var stop = new CountDownLatch(1); String controlKey = UUID.randomUUID().toString();
        var cancelLoss = new AtomicBoolean(); var loss = new AtomicBoolean(); var hideLists = new AtomicBoolean(); var posts = new AtomicInteger(); var reads = new AtomicInteger();
        var keyHashes = new CopyOnWriteArrayList<String>(); var evidence = new LinkedHashMap<String, Object>();
        try (var env = new FullRideTestEnvironment("d1", "--taxido.pricing.quote-ttl=PT30S")) {
            require("taxido_app".equals(env.app.getEnvironment().getProperty("spring.datasource.username")));
            require(env.sql.queryForObject("SELECT count(*) FROM taxido.flyway_schema_history WHERE success AND type='SQL'", Integer.class) == 64);
            String email = "i25-a-" + env.suffix + "@example.test", other = "i25-b-" + env.suffix + "@example.test";
            for (String value : List.of(email, other)) {
                var client = env.client(); client.register(value);
                client.call("POST", "/customers/me", Map.of("firstName", "Žofia", "lastName", "Testová", "phoneNumber", "+421900000025", "preferredLanguage", "sk"), 201);
                client.call("POST", "/web/auth/logout", null, 204);
            }
            var workers = Executors.newCachedThreadPool();
            var relay = HttpServer.create(new InetSocketAddress("127.0.0.1", 18140), 0); relay.setExecutor(workers);
            relay.createContext("/", exchange -> {
                try {
                    String method = exchange.getRequestMethod(), path = exchange.getRequestURI().getPath();
                    boolean create = method.equals("POST") && path.equals("/api/v1/bookings");
                    if (create) {
                        posts.incrementAndGet();
                        var keys = exchange.getRequestHeaders().get("Idempotency-Key"); require(keys != null && keys.size() == 1);
                        require(keys.getFirst().matches("[A-Za-z0-9_-]{16,128}"));
                        keyHashes.add(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(keys.getFirst().getBytes(StandardCharsets.UTF_8))));
                    }
                    if (method.equals("GET") && path.startsWith("/api/v1/bookings")) reads.incrementAndGet();
                    if (method.equals("GET") && path.equals("/api/v1/bookings") && hideLists.get()) return;
                    byte[] input = exchange.getRequestBody().readAllBytes();
                    var request = HttpRequest.newBuilder(URI.create(env.origin + exchange.getRequestURI())).timeout(java.time.Duration.ofSeconds(30));
                    for (String name : new String[]{"Authorization", "Content-Type", "Accept", "Cache-Control", "Idempotency-Key"}) {
                        String value = exchange.getRequestHeaders().getFirst(name); if (value != null) request.header(name, value);
                    }
                    var response = env.http.send(request.method(method, input.length == 0 ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(input)).build(), HttpResponse.BodyHandlers.ofByteArray());
                    if (method.equals("POST") && path.endsWith("/cancel") && cancelLoss.compareAndSet(true, false)) { require(response.statusCode() == 200); return; }
                    if (create && loss.compareAndSet(true, false)) { require(response.statusCode() == 201); return; }
                    for (String name : new String[]{"Content-Type", "Cache-Control"}) response.headers().firstValue(name).ifPresent(value -> exchange.getResponseHeaders().set(name, value));
                    exchange.sendResponseHeaders(response.statusCode(), response.statusCode() == 204 ? -1 : response.body().length);
                    if (response.statusCode() != 204) exchange.getResponseBody().write(response.body());
                } catch (Exception | AssertionError ignored) { /* No request bodies, tokens, contacts or keys in logs. */ }
                finally { exchange.close(); }
            });
            var control = HttpServer.create(new InetSocketAddress("127.0.0.1", 18141), 0); control.setExecutor(workers);
            control.createContext("/", exchange -> {
                try {
                    String supplied = exchange.getRequestHeaders().getFirst("Authorization");
                    if (!exchange.getRequestMethod().equals("POST") || supplied == null || !MessageDigest.isEqual(supplied.getBytes(StandardCharsets.UTF_8), ("Bearer " + controlKey).getBytes(StandardCharsets.UTF_8))) { exchange.sendResponseHeaders(403, -1); return; }
                    Object result = switch (exchange.getRequestURI().getPath()) {
                        case "/loss" -> { hideLists.set(true); loss.set(true); yield Map.of("armed", true); }
                        case "/reads" -> { hideLists.set(false); yield Map.of("restored", true); }
                        case "/cancel-loss" -> { cancelLoss.set(true); yield Map.of("armed", true); }
                        case "/assert-b" -> {
                            require(env.sql.queryForObject("SELECT count(*) FROM taxido.booking", Integer.class) == 2);
                            require(env.sql.queryForObject("SELECT count(*) FROM taxido.booking_creation_idempotency", Integer.class) == 2);
                            require(env.sql.queryForObject("SELECT count(*) FROM taxido.booking WHERE status='SEARCHING'", Integer.class) == 1);
                            require(env.sql.queryForObject("SELECT count(*) FROM taxido.booking WHERE status='CANCELLED'", Integer.class) == 1);
                            require(env.sql.queryForObject("SELECT count(*) FROM taxido.booking_transition_audit WHERE operation='CANCEL'", Integer.class) == 1);
                            evidence.put("multipleBookingsAndCommittedCancelLoss", true); yield Map.of("verified", true);
                        }
                        case "/counts" -> Map.of("posts", posts.get(), "reads", reads.get());
                        case "/booking" -> Map.of("bookingId", env.sql.queryForObject("SELECT id FROM taxido.booking", UUID.class));
                        case "/assert-one", "/assert-replay" -> {
                            require(env.sql.queryForObject("SELECT count(*) FROM taxido.booking", Integer.class) == 1);
                            require(env.sql.queryForObject("SELECT count(*) FROM taxido.booking_creation_idempotency", Integer.class) == 1);
                            require(env.sql.queryForObject("SELECT count(*) FROM taxido.booking_stop", Integer.class) == 3);
                            require(env.sql.queryForObject("SELECT count(*) FROM taxido.booking_transition_audit WHERE operation='CREATE'", Integer.class) == 1);
                            require(env.sql.queryForObject("SELECT b.quote_snapshot=q.snapshot FROM taxido.booking b JOIN taxido.pricing_quote q ON q.id=b.quote_id", Boolean.class));
                            boolean replay = exchange.getRequestURI().getPath().equals("/assert-replay");
                            require(posts.get() == (replay ? 2 : 1)); require(keyHashes.stream().distinct().count() == 1);
                            evidence.put(replay ? "explicitReplaySameKeyOneBookingOneReceipt" : "committedResponseLossOneBookingOneReceipt", true);
                            yield Map.of("verified", true);
                        }
                        case "/shutdown" -> { stop.countDown(); yield Map.of("stopping", true); }
                        default -> throw new IllegalArgumentException("Unknown isolated I25-A operation");
                    };
                    byte[] bytes = env.mapper.writeValueAsBytes(result); exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, bytes.length); exchange.getResponseBody().write(bytes);
                } catch (Exception | AssertionError ignored) { exchange.sendResponseHeaders(409, -1); }
                finally { exchange.close(); }
            });
            relay.start(); control.start();
            try {
                Files.writeString(manifest, env.mapper.writeValueAsString(Map.of("email", email, "otherEmail", other, "password", env.password, "controlKey", controlKey)));
                Runtime.getRuntime().addShutdownHook(new Thread(stop::countDown)); System.out.println("ISOLATED_I25_A_READY");
                stop.await(45, TimeUnit.MINUTES);
                evidence.put("runtimeTaxidoApp", true); evidence.put("flywayV1ThroughV26", true); evidence.put("liveProviderCalls", 0);
                evidence.put("bookingPosts", posts.get()); evidence.put("readRequests", reads.get());
                Files.writeString(folder.resolve("server-results.json"), env.mapper.writeValueAsString(evidence));
            } finally { relay.stop(0); control.stop(0); workers.shutdownNow(); Files.deleteIfExists(manifest); }
        }
    }
    private static void require(boolean value) { if (!value) throw new AssertionError("Isolated I25-A invariant failed (redacted)"); }
}
