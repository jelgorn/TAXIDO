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
    public static void main(String[] args) throws Exception {
        if (!"yes".equals(System.getenv("TAXIDO_I24_CUSTOMER_FIXTURE"))) throw new IllegalStateException("Explicit I24 isolated opt-in required");
        Path folder = Path.of("../.cache/i24/route"); Files.createDirectories(folder);
        Path manifest = folder.resolve("device-fixture.json");
        if (Files.exists(manifest)) throw new IllegalStateException("Existing I24 fixture manifest");
        var stop = new CountDownLatch(1);
        String controlKey = UUID.randomUUID().toString();
        var posts = new AtomicInteger(); var bookings = new AtomicInteger(); var loseNext = new AtomicBoolean();
        try (var env = new FullRideTestEnvironment("d1", "--taxido.pricing.quote-ttl=PT20S", "--taxido.pricing.google-routes.retries=0")) {
            require("taxido_app".equals(env.app.getEnvironment().getProperty("spring.datasource.username")));
            require(env.sql.queryForObject("SELECT count(*) FROM taxido.flyway_schema_history WHERE success AND type='SQL'", Integer.class) == 69);
            String email = "i24-customer-" + env.suffix + "@example.test", other = "i24-other-" + env.suffix + "@example.test";
            var primary = env.client(); UUID account = primary.register(email);
            env.client().register(other);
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
                    if (path.equals("/api/v1/bookings") && method.equals("POST")) bookings.incrementAndGet();
                    byte[] input = exchange.getRequestBody().readAllBytes();
                    var request = HttpRequest.newBuilder(URI.create(env.origin + path)).timeout(java.time.Duration.ofSeconds(30));
                    for (String name : new String[]{"Authorization", "Content-Type", "Accept", "Cache-Control"}) {
                        String value = exchange.getRequestHeaders().getFirst(name); if (value != null) request.header(name, value);
                    }
                    var result = env.http.send(request.method(method, input.length == 0 ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(input)).build(), HttpResponse.BodyHandlers.ofByteArray());
                    // Deliberately lose only the response AFTER the real Pricing transaction committed.
                    if (quote && loseNext.compareAndSet(true, false)) return;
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
                    Object result = switch (exchange.getRequestURI().getPath()) {
                        case "/ok" -> { env.routing.mode = "OK"; yield Map.of("ok", true); }
                        case "/no-route" -> { env.routing.mode = "NO_ROUTE"; yield Map.of("ok", true); }
                        case "/unavailable" -> { env.routing.mode = "HTTP503"; yield Map.of("ok", true); }
                        case "/loss" -> { loseNext.set(true); yield Map.of("ok", true); }
                        case "/counts" -> Map.of("posts", posts.get(), "bookings", bookings.get(), "quotes", env.sql.queryForObject("SELECT count(*) FROM taxido.pricing_quote", Integer.class));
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
                } catch (Exception | AssertionError failure) { exchange.sendResponseHeaders(409, -1); }
                finally { exchange.close(); }
            });
            relay.start(); control.start();
            try {
                Files.writeString(manifest, env.mapper.writeValueAsString(Map.of("email", email, "otherEmail", other, "password", env.password, "controlKey", controlKey)));
                Runtime.getRuntime().addShutdownHook(new Thread(stop::countDown));
                System.out.println("ISOLATED_I24_CUSTOMER_ROUTE_READY"); stop.await(45, TimeUnit.MINUTES);
                Files.writeString(folder.resolve("server-results.json"), env.mapper.writeValueAsString(Map.of("runtimeTaxidoApp", true, "flywayV1ThroughV26", true,
                        "quotePosts", posts.get(), "bookingPosts", bookings.get(), "quoteRows", env.sql.queryForObject("SELECT count(*) FROM taxido.pricing_quote", Integer.class), "liveProviderCalls", 0)));
            } finally { relay.stop(0); control.stop(0); workers.shutdownNow(); Files.deleteIfExists(manifest); }
        }
    }
    private static void require(boolean value) { if (!value) throw new AssertionError("I24 invariant failed"); }
}
