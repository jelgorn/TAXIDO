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
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Test-only: real Android bearer -> Spring Pricing -> immutable PostgreSQL snapshot; no live providers. */
final class AndroidCustomerRouteFixture {
    /** Synthetic GoPay only (Mockito gateway behind the real payment lifecycle); never a live or sandbox provider. */
    @org.springframework.boot.test.context.TestConfiguration(proxyBeanMethods=false)
    static class CheckoutConfiguration {
        @org.springframework.context.annotation.Bean @org.springframework.context.annotation.Primary
        eu.taxido.backend.payments.infrastructure.GoPayConfiguration checkoutConfiguration() throws Exception {
            var file=Files.createTempDirectory("taxido-i24-card-").resolve("native-admission.json");
            return new eu.taxido.backend.payments.infrastructure.GoPayConfiguration(new org.springframework.mock.env.MockEnvironment()
                .withProperty("taxido.payments.gopay.enabled","true").withProperty("taxido.payments.gopay.checkout-enabled","true")
                .withProperty("taxido.payments.gopay.worker-enabled","true").withProperty("taxido.payments.gopay.v3-preauthorization-confirmed","true")
                .withProperty("taxido.payments.gopay.verification-reference","CONTROLLED_I24_CHECKOUT_ONLY")
                .withProperty("taxido.payments.gopay.native-admission-file",file.toString())
                .withProperty("taxido.payments.gopay.sandbox.goid","1234567890").withProperty("taxido.payments.gopay.sandbox.client-id","controlled-client")
                .withProperty("taxido.payments.gopay.sandbox.client-secret","controlled-secret")
                .withProperty("taxido.payments.gopay.return-url","https://taxido.example/return").withProperty("taxido.payments.gopay.notification-url","https://taxido.example/notify"));
        }
        @org.springframework.context.annotation.Bean @org.springframework.context.annotation.Primary
        eu.taxido.backend.payments.infrastructure.GoPayPaymentGateway checkoutProvider() {
            return GoPayTestConfiguration.provider(eu.taxido.backend.payments.infrastructure.GoPayPaymentGateway.State.CREATED);
        }
    }
    public static void main(String[] args) throws Exception {
        if (!"yes".equals(System.getenv("TAXIDO_I24_CUSTOMER_FIXTURE"))) throw new IllegalStateException("Explicit I24 isolated opt-in required");
        Path folder = Path.of("../.cache/i24/route"); Files.createDirectories(folder);
        Path manifest = folder.resolve("device-fixture.json");
        if (Files.exists(manifest)) throw new IllegalStateException("Existing I24 fixture manifest");
        var stop = new CountDownLatch(1);
        String controlKey = UUID.randomUUID().toString();
        var posts = new AtomicInteger(); var intentPosts = new AtomicInteger(); var loseIntent = new AtomicBoolean(); var estimates = new AtomicInteger(); var estimatesAuthenticated = new AtomicInteger(); var bookings = new AtomicInteger(); var loseNext = new AtomicBoolean();
        try (var env = new FullRideTestEnvironment("d1", CheckoutConfiguration.class, "--taxido.pricing.quote-ttl=PT20S", "--taxido.pricing.google-routes.retries=0",
                "--taxido.test.gopay.fixture=false", "--taxido.pricing.public.enabled=true", "--taxido.pricing.public.verified-instance-count=1")) {
            require("taxido_app".equals(env.app.getEnvironment().getProperty("spring.datasource.username")));
            require(env.sql.queryForObject("SELECT count(*) FROM taxido.flyway_schema_history WHERE success AND type='SQL'", Integer.class) == 70);
            String email = "i24-customer-" + env.suffix + "@example.test", other = "i24-other-" + env.suffix + "@example.test";
            var primary = env.client(); UUID account = primary.register(email);
            var otherClient = env.client(); otherClient.register(other);
            // A third account with a complete profile and a bounded synthetic card admission is used only by the checkout scenario.
            String checkoutEmail = "i24-checkout-" + env.suffix + "@example.test";
            var checkoutClient = env.client(); UUID checkoutAccount = checkoutClient.register(checkoutEmail);
            GoPayTestConfiguration.admit(env, java.util.List.of(checkoutAccount), 10000, 8, 8, 80000L, "CONTROLLED_I24_CHECKOUT_ONLY");
            checkoutClient.call("POST", "/customers/me", Map.of("firstName", "Žofia", "lastName", "Testová", "phoneNumber", "+421900000025", "preferredLanguage", "sk"), 201);
            // Synthetic BUSINESS tariff via the same legitimate ADMIN HTTP workflow as ECONOMY.
            var admin = env.client(); admin.login(env.adminEmail); var now = Instant.now();
            var tariff=TariffFixtures.drafts(Map.ofEntries(Map.entry("versionNumber", 2), Map.entry("serviceType", "TAXI"),
                    Map.entry("vehicleCategory", "BUSINESS"), Map.entry("currency", "EUR"), Map.entry("perKmNet", 2), Map.entry("outsidePerKmNet", 2),
                    Map.entry("minimumNet", 0), Map.entry("vatPercent", 23), Map.entry("validFrom", now.minusSeconds(60)), Map.entry("validUntil", now.plusSeconds(7200))),
                    body->{
                        int rate="BUSINESS".equals(body.get("vehicleCategory"))?2:1;
                        body.put("perKmNet",rate);
                        body.put("outsidePerKmNet",rate);
                        return admin.call("POST","/admin/pricing/tariffs",body,201).get("id").asString();
                    });
            admin.call("POST", "/admin/pricing/tariffs/" + tariff + "/activate", null, 200);
            admin.call("POST", "/web/auth/logout", null, 204);
            var workers = Executors.newCachedThreadPool();
            var relay = HttpServer.create(new InetSocketAddress("127.0.0.1", 18140), 0); relay.setExecutor(workers);
            relay.createContext("/", exchange -> {
                try {
                    String path = exchange.getRequestURI().getPath(), method = exchange.getRequestMethod();
                    boolean quote = path.equals("/api/v1/quotes") && method.equals("POST");
                    if (quote) posts.incrementAndGet();
                    if (path.equals("/api/v1/public/ride-options") && method.equals("POST")) {
                        estimates.incrementAndGet();
                        if (exchange.getRequestHeaders().getFirst("Authorization") != null || exchange.getRequestHeaders().getFirst("Cookie") != null) estimatesAuthenticated.incrementAndGet();
                    }
                    if (path.equals("/api/v1/bookings") && method.equals("POST")) bookings.incrementAndGet();
                    boolean intentPost = path.equals("/api/v1/payment-intents") && method.equals("POST");
                    if (intentPost) intentPosts.incrementAndGet();
                    byte[] input = exchange.getRequestBody().readAllBytes();
                    var request = HttpRequest.newBuilder(URI.create(env.origin + path)).timeout(java.time.Duration.ofSeconds(30));
                    for (String name : new String[]{"Authorization", "Content-Type", "Accept", "Cache-Control", "Idempotency-Key"}) {
                        String value = exchange.getRequestHeaders().getFirst(name); if (value != null) request.header(name, value);
                    }
                    var result = env.http.send(request.method(method, input.length == 0 ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(input)).build(), HttpResponse.BodyHandlers.ofByteArray());
                    // Deliberately lose only the response AFTER the real Pricing transaction committed.
                    if (quote && loseNext.compareAndSet(true, false)) return;
                    if (intentPost && loseIntent.compareAndSet(true, false)) return;
                    for (String name : new String[]{"Content-Type", "Cache-Control"}) result.headers().firstValue(name).ifPresent(value -> exchange.getResponseHeaders().set(name, value));
                    exchange.sendResponseHeaders(result.statusCode(), result.statusCode() == 204 ? -1 : result.body().length);
                    if (result.statusCode() != 204) exchange.getResponseBody().write(result.body());
                } catch (Exception ignored) { /* Bounded, intentionally lost test response; never log credentials. */ }
                finally { exchange.close(); }
            });
            var control = HttpServer.create(new InetSocketAddress("127.0.0.1", 18141), 0); control.setExecutor(workers);
            control.createContext("/", exchange -> {
                try {
                    String supplied = exchange.getRequestHeaders().getFirst("Authorization");
                    if (!exchange.getRequestMethod().equals("POST") || supplied == null || !MessageDigest.isEqual(supplied.getBytes(StandardCharsets.UTF_8), ("Bearer " + controlKey).getBytes(StandardCharsets.UTF_8))) {
                        exchange.sendResponseHeaders(403, -1); return;
                    }
                    String requestPath = exchange.getRequestURI().getPath();
                    Object result = requestPath.startsWith("/foreign-intent/") ? foreignIntent(otherClient, requestPath)
                        : requestPath.startsWith("/authorize/") || requestPath.startsWith("/cancel/") ? providerOutcome(env, checkoutClient, requestPath) : switch (requestPath) {
                        case "/ok" -> { env.routing.mode = "OK"; yield Map.of("ok", true); }
                        case "/no-route" -> { env.routing.mode = "NO_ROUTE"; yield Map.of("ok", true); }
                        case "/unavailable" -> { env.routing.mode = "HTTP503"; yield Map.of("ok", true); }
                        case "/batch" -> { env.app.getBean(eu.taxido.backend.payments.application.GoPayLifecycle.class).runBatch(); yield Map.of("ok", true); }
                        case "/loss-intent" -> { loseIntent.set(true); yield Map.of("ok", true); }
                        case "/loss" -> { loseNext.set(true); yield Map.of("ok", true); }
                        case "/counts" -> Map.of("posts", posts.get(), "estimates", estimates.get(), "estimatesAuthenticated", estimatesAuthenticated.get(), "intentPosts", intentPosts.get(),
                            "intents", env.sql.queryForObject("SELECT count(*) FROM taxido.payment_intent", Integer.class), "bookingRows", env.sql.queryForObject("SELECT count(*) FROM taxido.booking", Integer.class), "bookings", bookings.get(), "quotes", env.sql.queryForObject("SELECT count(*) FROM taxido.pricing_quote", Integer.class));
                        case "/assert-economy", "/assert-business" -> {
                            boolean business = exchange.getRequestURI().getPath().endsWith("business");
                            String category = business ? "BUSINESS" : "ECONOMY", expected = business ? "2.46" : "1.23";
                            var rows = env.sql.queryForList("SELECT * FROM taxido.pricing_quote WHERE owner_account_id=? ORDER BY created_at DESC LIMIT 1", account);
                            require(rows.size() == 1); var row = rows.getFirst(); var snapshot = env.mapper.readTree(row.get("snapshot").toString());
                            require(new java.math.BigDecimal(row.get("gross_total").toString()).compareTo(new java.math.BigDecimal(expected)) == 0);
                            require(snapshot.get("ownerAccountId").asString().equals(account.toString()));
                            require(snapshot.get("tariff").get("vehicleCategory").asString().equals(category));
                            var inputs = env.mapper.readTree(row.get("confirmed_inputs").toString());
                            require(inputs.get("request").path("stops").size() == 0);
                            var route = env.mapper.readTree(env.sql.queryForObject("SELECT route::text FROM taxido.pricing_quote_route WHERE quote_id=?", String.class, row.get("id")));
                            require(route.get("distanceMeters").asDecimal().compareTo(new java.math.BigDecimal("1000")) == 0);
                            require(snapshot.get("breakdown").get("netTotal").asDecimal().add(snapshot.get("breakdown").get("vatTotal").asDecimal()).compareTo(new java.math.BigDecimal(expected)) == 0);
                            require(bookings.get() == 0); yield Map.of("verified", true);
                        }
                        case "/shutdown" -> { stop.countDown(); yield Map.of("stopping", true); }
                        default -> throw new IllegalArgumentException("Unknown I24 test operation");
                    };
                    byte[] bytes = env.mapper.writeValueAsBytes(result); exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, bytes.length); exchange.getResponseBody().write(bytes);
                } catch (Exception | AssertionError failure) { System.err.println("I24 control operation rejected: " + failure); exchange.sendResponseHeaders(409, -1); }
                finally { exchange.close(); }
            });
            relay.start(); control.start();
            try {
                Files.writeString(manifest, env.mapper.writeValueAsString(Map.of("email", email, "otherEmail", other, "checkoutEmail", checkoutEmail, "password", env.password, "controlKey", controlKey)));
                Runtime.getRuntime().addShutdownHook(new Thread(stop::countDown));
                System.out.println("ISOLATED_I24_CUSTOMER_ROUTE_READY"); stop.await(45, TimeUnit.MINUTES);
                Files.writeString(folder.resolve("server-results.json"), env.mapper.writeValueAsString(Map.of("runtimeTaxidoApp", true, "flywayV1ThroughV26", true,
                        "quotePosts", posts.get(), "bookingPosts", bookings.get(), "quoteRows", env.sql.queryForObject("SELECT count(*) FROM taxido.pricing_quote", Integer.class), "liveProviderCalls", 0)));
            } finally { relay.stop(0); control.stop(0); workers.shutdownNow(); Files.deleteIfExists(manifest); }
        }
    }
    /** Controlled provider facts only; the real worker and the owned notification endpoint must verify and bind. */
    /** Another customer must not read a foreign payment intent: the server answers as if it did not exist. */
    private static Object foreignIntent(FullRideTestEnvironment.Client other, String path) throws Exception {
        other.call("GET", "/payment-intents/" + java.util.UUID.fromString(path.substring("/foreign-intent/".length())), null, 404);
        return Map.of("hidden", true);
    }
    private static Object providerOutcome(FullRideTestEnvironment env, FullRideTestEnvironment.Client owner, String path) throws Exception {
        boolean authorize = path.startsWith("/authorize/");
        UUID id = UUID.fromString(path.substring(path.lastIndexOf('/') + 1));
        var before = owner.call("GET", "/payment-intents/" + id, null, 200);
        if (!before.get("bookingId").isNull()) throw new AssertionError("I24 intent already bound to a booking");
        var worker = env.app.getBean(eu.taxido.backend.payments.application.GoPayLifecycle.class); worker.runBatch();
        GoPayTestConfiguration.state(id, authorize ? eu.taxido.backend.payments.infrastructure.GoPayPaymentGateway.State.AUTHORIZED
                : eu.taxido.backend.payments.infrastructure.GoPayPaymentGateway.State.CANCELED);
        String payment = env.sql.queryForObject("SELECT provider_payment_id FROM taxido.gopay_payment WHERE intent_id=?", String.class, id);
        var response = env.http.send(HttpRequest.newBuilder(URI.create(env.origin + "/api/v1/payments/gopay/notifications?id=" + payment)).GET().build(), HttpResponse.BodyHandlers.discarding());
        require(response.statusCode() == 200);
        // The worker honours its own verification schedule: poll like production instead of forcing a state.
        String status = "";
        for (int attempt = 0; attempt < 60; attempt++) {
            worker.runBatch();
            status = owner.call("GET", "/payment-intents/" + id, null, 200).get("status").asString();
            if (status.equals(authorize ? "BOOKING_CREATED" : "REJECTED")) break;
            Thread.sleep(1000);
        }
        if (!(authorize ? status.equals("BOOKING_CREATED") : status.equals("REJECTED"))) throw new AssertionError("I24 provider outcome ended in status " + status);
        return Map.of("verified", true, "status", status);
    }
    private static void require(boolean value) { if (!value) throw new AssertionError("I24 invariant failed"); }
}
