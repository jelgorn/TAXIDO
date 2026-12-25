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
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * I25-A/B, CARD only: real Spring/DB payment intent and booking transactions with the SYNTHETIC GoPay provider.
 * No business SQL seeding, no live or sandbox providers.
 */
final class AndroidCustomerBookingFixture {
    public static void main(String[] args) throws Exception {
        if (!"yes".equals(System.getenv("TAXIDO_I25_A_FIXTURE"))) throw new IllegalStateException("Explicit isolated I25-A opt-in required");
        Path folder = Path.of("../.cache/cust03/a"); Files.createDirectories(folder);
        Path manifest = folder.resolve("device-fixture.json");
        if (Files.exists(manifest)) throw new IllegalStateException("Existing I25-A fixture manifest");
        var stop = new CountDownLatch(1); String controlKey = UUID.randomUUID().toString();
        var cancelLoss = new AtomicBoolean(); var loss = new AtomicBoolean(); var hideReads = new AtomicBoolean(); var posts = new AtomicInteger(); var bookingPosts = new AtomicInteger(); var reads = new AtomicInteger();
        var keyHashes = new CopyOnWriteArrayList<String>(); var evidence = new LinkedHashMap<String, Object>();
        try (var env = new FullRideTestEnvironment("d1", AndroidCustomerRouteFixture.CheckoutConfiguration.class,
                // An intent expires with its quote: the fault scenario (two account switches and a process death) must fit; "/short-quotes" covers expiry.
                "--taxido.pricing.quote-ttl=PT10M", "--taxido.test.gopay.fixture=false",
                "--taxido.pricing.public.enabled=true", "--taxido.pricing.public.verified-instance-count=1")) {
            require("taxido_app".equals(env.app.getEnvironment().getProperty("spring.datasource.username")));
            require(env.sql.queryForObject("SELECT count(*) FROM taxido.flyway_schema_history WHERE success AND type='SQL'", Integer.class) == 72);
            String email = "i25-a-" + env.suffix + "@example.test", other = "i25-b-" + env.suffix + "@example.test";
            for (String value : List.of(email, other)) {
                var client = env.client(); UUID account = client.register(value);
                if (value.equals(email)) GoPayTestConfiguration.admit(env, List.of(account), 10000, 8, 8, 80000L, "CONTROLLED_I24_CHECKOUT_ONLY");
                client.call("POST", "/customers/me", Map.of("firstName", "Žofia", "lastName", "Testová", "phoneNumber", "+421900000025", "preferredLanguage", "sk"), 201);
                client.call("POST", "/web/auth/logout", null, 204);
            }
            var workers = Executors.newCachedThreadPool();
            var relay = HttpServer.create(new InetSocketAddress("127.0.0.1", 18140), 0); relay.setExecutor(workers);
            relay.createContext("/", exchange -> {
                try {
                    String method = exchange.getRequestMethod(), path = exchange.getRequestURI().getPath();
                    boolean create = method.equals("POST") && path.equals("/api/v1/payment-intents");
                    if (method.equals("POST") && path.equals("/api/v1/bookings")) bookingPosts.incrementAndGet(); // the card flow never creates a booking from the app
                    if (create) {
                        posts.incrementAndGet();
                        var keys = exchange.getRequestHeaders().get("Idempotency-Key"); require(keys != null && keys.size() == 1);
                        require(keys.getFirst().matches("[A-Za-z0-9_-]{16,128}"));
                        keyHashes.add(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(keys.getFirst().getBytes(StandardCharsets.UTF_8))));
                    }
                    boolean intentRead = method.equals("GET") && path.startsWith("/api/v1/payment-intents/");
                    if (intentRead || method.equals("GET") && path.startsWith("/api/v1/bookings")) reads.incrementAndGet();
                    // The committed outcome stays undiscoverable until "/reads".
                    if (hideReads.get() && (intentRead || method.equals("GET") && path.equals("/api/v1/bookings"))) return;
                    byte[] input = exchange.getRequestBody().readAllBytes();
                    var request = HttpRequest.newBuilder(URI.create(env.origin + exchange.getRequestURI())).timeout(java.time.Duration.ofSeconds(30));
                    for (String name : new String[]{"Authorization", "Content-Type", "Accept", "Cache-Control", "Idempotency-Key"}) {
                        String value = exchange.getRequestHeaders().getFirst(name); if (value != null) request.header(name, value);
                    }
                    var response = env.http.send(request.method(method, input.length == 0 ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(input)).build(), HttpResponse.BodyHandlers.ofByteArray());
                    if (method.equals("POST") && path.endsWith("/cancel") && cancelLoss.compareAndSet(true, false)) { require(response.statusCode() == 200); return; }
                    if (create && loss.compareAndSet(true, false)) { require(response.statusCode() == 200); return; }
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
                    String operation = exchange.getRequestURI().getPath();
                    Object result = operation.startsWith("/authorize/") ? authorize(env, UUID.fromString(operation.substring("/authorize/".length()))) : switch (operation) {
                        case "/loss" -> { hideReads.set(true); loss.set(true); yield Map.of("armed", true); }
                        case "/reads" -> { hideReads.set(false); yield Map.of("restored", true); }
                        case "/hide-reads" -> { hideReads.set(true); yield Map.of("hidden", true); }
                        case "/short-quotes" -> {
                            ReflectionTestUtils.setField(AopTestUtils.<Object>getUltimateTargetObject(env.app.getBean(eu.taxido.backend.pricing.application.QuoteService.class)), "ttl", java.time.Duration.ofSeconds(30));
                            yield Map.of("ttlSeconds", 30);
                        }
                        case "/cancel-loss" -> { cancelLoss.set(true); yield Map.of("armed", true); }
                        case "/assert-b" -> {
                            require(count(env, "booking") == 2); require(count(env, "booking_creation_idempotency") == 2);
                            require(count(env, "booking WHERE status='SEARCHING'") == 1); require(count(env, "booking WHERE status='CANCELLED'") == 1);
                            require(count(env, "booking_transition_audit WHERE operation='CANCEL'") == 1);
                            require(count(env, "payment_intent") == 2); require(count(env, "payment_intent WHERE status='BOOKING_CREATED'") == 2);
                            // Cancelling releases exactly the cancelled ride's authorization and never captures.
                            require(count(env, "gopay_operation WHERE kind='VOID'") == 1); require(count(env, "gopay_operation WHERE kind='CAPTURE'") == 0);
                            require(count(env, "gopay_operation o JOIN taxido.booking b ON b.payment_intent_id=o.intent_id WHERE o.kind='VOID' AND b.status='CANCELLED'") == 1);
                            require(posts.get() == 3); require(keyHashes.stream().distinct().count() == 2); require(bookingPosts.get() == 0);
                            evidence.put("multipleBookingsAndCommittedCancelLoss", true); yield Map.of("verified", true);
                        }
                        case "/counts" -> Map.of("posts", posts.get(), "reads", reads.get(), "bookingPosts", bookingPosts.get(),
                            "intents", count(env, "payment_intent"), "bookingRows", count(env, "booking"), "quotes", count(env, "pricing_quote"));
                        case "/booking" -> Map.of("bookingId", env.sql.queryForObject("SELECT id FROM taxido.booking", UUID.class));
                        // Lost response and its explicit replay: one committed intent under one key, and no booking before authorization.
                        case "/assert-one", "/assert-replay" -> {
                            require(count(env, "payment_intent") == 1); require(count(env, "payment_intent_event WHERE operation='CREATE'") == 1);
                            require(count(env, "gopay_operation") == 1); require(count(env, "gopay_operation WHERE kind='CREATE'") == 1);
                            require(count(env, "booking") == 0); require(count(env, "booking_creation_idempotency") == 0);
                            require(env.sql.queryForObject("SELECT i.amount=q.gross_total AND i.owner_account_id=q.owner_account_id FROM taxido.payment_intent i JOIN taxido.pricing_quote q ON q.id=i.quote_id", Boolean.class));
                            boolean replay = operation.equals("/assert-replay");
                            require(posts.get() == (replay ? 2 : 1)); require(keyHashes.stream().distinct().count() == 1); require(bookingPosts.get() == 0);
                            require(keyHashes.getFirst().equals(env.sql.queryForObject("SELECT encode(key_hash,'hex') FROM taxido.payment_intent", String.class)));
                            evidence.put(replay ? "explicitReplaySameKeyOneIntent" : "committedResponseLossOneIntentNoBooking", true);
                            yield Map.of("verified", true, "keyHash", keyHashes.getFirst());
                        }
                        // After the verified authorization the server alone created exactly one booking with one receipt from that intent.
                        case "/assert-booked" -> {
                            require(count(env, "booking") == 1); require(count(env, "booking_creation_idempotency") == 1);
                            require(count(env, "booking_stop") == 2); // pickup and dropoff; the product has no intermediate stops
                            require(count(env, "booking_transition_audit WHERE operation='CREATE'") == 1);
                            require(env.sql.queryForObject("SELECT b.quote_snapshot=q.snapshot FROM taxido.booking b JOIN taxido.pricing_quote q ON q.id=b.quote_id", Boolean.class));
                            require(env.sql.queryForObject("SELECT b.payment_method='CARD' AND b.payment_intent_id=i.id AND i.booking_id=b.id AND i.quote_id=b.quote_id FROM taxido.booking b CROSS JOIN taxido.payment_intent i", Boolean.class));
                            require(posts.get() == 2); require(keyHashes.stream().distinct().count() == 1); require(bookingPosts.get() == 0);
                            evidence.put("authorizedReplayOneBookingOneReceipt", true); yield Map.of("verified", true);
                        }
                        case "/shutdown" -> { stop.countDown(); yield Map.of("stopping", true); }
                        default -> throw new IllegalArgumentException("Unknown isolated I25-A operation");
                    };
                    byte[] bytes = env.mapper.writeValueAsBytes(result); exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, bytes.length); exchange.getResponseBody().write(bytes);
                } catch (Exception | AssertionError failure) {
                    // Operation name and failing fixture line only; no identities, keys or SQL values.
                    System.err.println("I25-A control rejected " + exchange.getRequestURI().getPath().split("/")[1] + ": " + failure.getClass().getSimpleName() + " at " + Arrays.stream(failure.getStackTrace())
                        .filter(f -> f.getClassName().contains("AndroidCustomerBookingFixture") && !f.getMethodName().equals("require")).findFirst().orElse(null));
                    exchange.sendResponseHeaders(409, -1);
                }
                finally { exchange.close(); }
            });
            relay.start(); control.start();
            try {
                Files.writeString(manifest, env.mapper.writeValueAsString(Map.of("email", email, "otherEmail", other, "password", env.password, "controlKey", controlKey)));
                Runtime.getRuntime().addShutdownHook(new Thread(stop::countDown)); System.out.println("ISOLATED_I25_A_READY");
                stop.await(45, TimeUnit.MINUTES);
                evidence.put("runtimeTaxidoApp", true); evidence.put("flywayV1ThroughV26", true); evidence.put("liveProviderCalls", 0);
                evidence.put("intentPosts", posts.get()); evidence.put("bookingPosts", bookingPosts.get()); evidence.put("readRequests", reads.get());
                Files.writeString(folder.resolve("server-results.json"), env.mapper.writeValueAsString(evidence));
            } finally { relay.stop(0); control.stop(0); workers.shutdownNow(); Files.deleteIfExists(manifest); }
        }
    }
    private static int count(FullRideTestEnvironment env, String source) { return env.sql.queryForObject("SELECT count(*) FROM taxido." + source, Integer.class); }
    /** Controlled provider fact only; the real worker and the owned notification endpoint must verify it and create the booking. */
    private static Object authorize(FullRideTestEnvironment env, UUID intent) throws Exception {
        var worker = env.app.getBean(eu.taxido.backend.payments.application.GoPayLifecycle.class); worker.runBatch();
        GoPayTestConfiguration.state(intent, eu.taxido.backend.payments.infrastructure.GoPayPaymentGateway.State.AUTHORIZED);
        String payment = env.sql.queryForObject("SELECT provider_payment_id FROM taxido.gopay_payment WHERE intent_id=?", String.class, intent);
        require(env.http.send(HttpRequest.newBuilder(URI.create(env.origin + "/api/v1/payments/gopay/notifications?id=" + payment)).GET().build(), HttpResponse.BodyHandlers.discarding()).statusCode() == 200);
        // The worker honours its own verification schedule: poll like production instead of forcing a state.
        for (int attempt = 0; attempt < 60; attempt++) {
            worker.runBatch();
            if ("BOOKING_CREATED".equals(env.sql.queryForObject("SELECT status FROM taxido.payment_intent WHERE id=?", String.class, intent))) return Map.of("verified", true);
            Thread.sleep(1000);
        }
        throw new AssertionError("I25-A authorization did not create a booking");
    }
    private static void require(boolean value) { if (!value) throw new AssertionError("Isolated I25-A invariant failed (redacted)"); }
}
