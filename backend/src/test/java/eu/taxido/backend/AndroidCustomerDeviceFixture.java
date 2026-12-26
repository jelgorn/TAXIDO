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
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicBoolean;

/** Opt-in I23 real Android harness. Primary registration/profile are exclusively Android HTTP/UI. */
final class AndroidCustomerDeviceFixture {
    public static void main(String[] args) throws Exception {
        if (!"yes".equals(System.getenv("TAXIDO_I23_CUSTOMER_FIXTURE")))
            throw new IllegalStateException("Explicit isolated I23 fixture opt-in required");
        Path folder = Path.of("../.cache/i23/customer");
        Path ready = folder.resolve("device-fixture.json");
        if (Files.exists(ready)) throw new IllegalStateException("Existing I23 fixture manifest");
        Files.createDirectories(folder);
        var stop = new CountDownLatch(1);
        String controlKey = UUID.randomUUID().toString();
        var results = new LinkedHashMap<String, Object>();
        // Reuse the loopback-only disposable D1 infra and approved first-ADMIN bootstrap.
        // Its tariff setup uses HTTP. No customer business row is inserted or updated by SQL.
        try (var env = new FullRideTestEnvironment("d1")) {
            if (!"taxido_app".equals(env.app.getEnvironment().getProperty("spring.datasource.username")))
                throw new AssertionError("Runtime principal invariant failed");
            if (env.sql.queryForObject("SELECT count(*) FROM taxido.flyway_schema_history WHERE success AND type='SQL'", Integer.class) != MigrationCatalog.total())
                throw new AssertionError("Migration invariant failed");
            String email = "i23-customer-" + env.suffix + "@example.test";
            String other = "i23-other-" + env.suffix + "@example.test";
            // Only the secondary account is prepared through public register + delivered SMTP code.
            AndroidAuthenticationHttpIntegrationTest.call(env, "POST", "/register", Map.of("email", other, "password", env.password), null, 202);
            AndroidAuthenticationHttpIntegrationTest.call(env, "POST", "/verify-email", Map.of("email", other, "code", env.code(other)), null, 204);
            var workers = Executors.newCachedThreadPool();
            var loseNext = new AtomicReference<String>();
            var counts = new ConcurrentHashMap<String, AtomicInteger>();
            var holdRefresh = new AtomicBoolean();
            var refreshCommitted = new AtomicBoolean();
            var releaseRefresh = new CountDownLatch(1);
            // Same real I23 server; response loss is injected only after Spring completed the request.
            var relay = HttpServer.create(new InetSocketAddress("127.0.0.1", 18140), 0);
            relay.setExecutor(workers);
            relay.createContext("/", exchange -> {
                try {
                    String path = exchange.getRequestURI().getPath(), method = exchange.getRequestMethod();
                    String operation = method + " " + path;
                    counts.computeIfAbsent(operation, ignored -> new AtomicInteger()).incrementAndGet();
                    byte[] input = exchange.getRequestBody().readAllBytes();
                    var request = HttpRequest.newBuilder(URI.create(env.origin + path)).timeout(java.time.Duration.ofSeconds(30));
                    for (String name : new String[]{"Authorization", "Content-Type", "Accept", "Cache-Control"}) {
                        String value = exchange.getRequestHeaders().getFirst(name);
                        if (value != null) request.header(name, value);
                    }
                    var response = env.http.send(request.method(method, input.length == 0 ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(input)).build(), HttpResponse.BodyHandlers.ofByteArray());
                    if (operation.equals("POST /api/v1/auth/refresh") && holdRefresh.compareAndSet(true, false)) {
                        require(response.statusCode() == 200);
                        refreshCommitted.set(true);
                        releaseRefresh.await(30, TimeUnit.SECONDS);
                    }
                    String armed = loseNext.get();
                    if (operation.equals(armed) && loseNext.compareAndSet(armed, null)) return;
                    for (String name : new String[]{"Content-Type", "Cache-Control"}) response.headers().firstValue(name).ifPresent(value -> exchange.getResponseHeaders().set(name, value));
                    exchange.sendResponseHeaders(response.statusCode(), response.statusCode() == 204 ? -1 : response.body().length);
                    if (response.statusCode() != 204) exchange.getResponseBody().write(response.body());
                } catch (Exception ignored) { /* No request bodies, credentials or exception text in evidence. */ }
                finally { exchange.close(); }
            });
            var control = HttpServer.create(new InetSocketAddress("127.0.0.1", 18141), 0);
            control.setExecutor(workers);
            control.createContext("/", exchange -> {
                try {
                    String supplied = exchange.getRequestHeaders().getFirst("Authorization");
                    if (!exchange.getRequestMethod().equals("POST") || supplied == null || !MessageDigest.isEqual(
                            supplied.getBytes(StandardCharsets.UTF_8), ("Bearer " + controlKey).getBytes(StandardCharsets.UTF_8))) {
                        exchange.sendResponseHeaders(403, -1); return;
                    }
                    Object body = switch (exchange.getRequestURI().getPath()) {
                        case "/code" -> Map.of("code", env.code(email)); // Read the actual delivered Mailpit message.
                        case "/reset-token" -> Map.of("token", resetToken(env, email));
                        case "/hold-refresh" -> { holdRefresh.set(true); yield Map.of("armed", true); }
                        case "/refresh-held" -> Map.of("committed", refreshCommitted.get());
                        case "/release-refresh" -> { releaseRefresh.countDown(); yield Map.of("released", true); }
                        case "/loss-create", "/loss-patch", "/loss-logout" -> {
                            loseNext.set(switch (exchange.getRequestURI().getPath()) {
                                case "/loss-create" -> "POST /api/v1/customers/me";
                                case "/loss-patch" -> "PATCH /api/v1/customers/me";
                                default -> "POST /api/v1/auth/logout";
                            });
                            yield Map.of("armed", true);
                        }
                        case "/counts" -> {
                            var snapshot = new LinkedHashMap<String, Integer>();
                            counts.forEach((key, value) -> snapshot.put(key, value.get()));
                            yield snapshot;
                        }
                        case "/assert-recovery" -> {
                            var primary = env.sql.queryForMap("SELECT c.phone_number,c.preferred_language FROM taxido.customer_profile c JOIN taxido.identity_account a ON a.id=c.account_id WHERE a.email_normalized=?", email);
                            require("+421900000024".equals(primary.get("phone_number")) && "en".equals(primary.get("preferred_language")));
                            require(env.sql.queryForObject("SELECT count(*) FROM taxido.customer_profile c JOIN taxido.identity_account a ON a.id=c.account_id WHERE a.email_normalized=?", Integer.class, other) == 1);
                            results.put("responseLossCreatePatchLogout", true);
                            yield Map.of("verified", true);
                        }
                        case "/assert-onboarding" -> {
                            require(env.sql.queryForObject("SELECT count(*) FROM taxido.customer_profile c JOIN taxido.identity_account a ON a.id=c.account_id WHERE a.email_normalized=?", Integer.class, email) == 0);
                            results.put("http404Onboarding", true); yield Map.of("verified", true);
                        }
                        case "/assert-created", "/assert-updated", "/assert-restored" -> {
                            String expectedName = exchange.getRequestURI().getPath().equals("/assert-created") ? "Žofia" : "Zuzana";
                            var rows = env.sql.queryForList("SELECT c.first_name,c.last_name,c.phone_number,c.preferred_language,c.created_at,c.updated_at FROM taxido.customer_profile c JOIN taxido.identity_account a ON a.id=c.account_id WHERE a.email_normalized=?", email);
                            require(rows.size() == 1);
                            var row = rows.getFirst();
                            require(expectedName.equals(row.get("first_name")) && "Šťastná".equals(row.get("last_name"))
                                    && "+421900000023".equals(row.get("phone_number")) && "sk".equals(row.get("preferred_language")));
                            require(env.sql.queryForObject("SELECT count(*) FROM taxido.identity_account_role r JOIN taxido.identity_account a ON a.id=r.account_id WHERE a.email_normalized=? AND r.role='CUSTOMER'", Integer.class, email) == 1);
                            results.put(exchange.getRequestURI().getPath().substring(1), true); yield Map.of("verified", true);
                        }
                        case "/assert-logout" -> {
                            require(env.sql.queryForObject("SELECT count(*) FROM taxido.identity_refresh_family f JOIN taxido.identity_account a ON a.id=f.account_id WHERE a.email_normalized=? AND f.revoked_at IS NULL", Integer.class, email) == 0);
                            results.put("serverLogoutRevokedCustomerFamilies", true); yield Map.of("verified", true);
                        }
                        case "/shutdown" -> { stop.countDown(); yield Map.of("stopping", true); }
                        default -> throw new IllegalArgumentException("Unknown fixture operation");
                    };
                    byte[] bytes = env.mapper.writeValueAsBytes(body);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, bytes.length);
                    exchange.getResponseBody().write(bytes);
                } catch (Exception | AssertionError failure) {
                    // Never include mailbox contents, UUIDs, tokens, SQL values or exception text.
                    exchange.sendResponseHeaders(409, -1);
                } finally { exchange.close(); }
            });
            relay.start(); control.start();
            try {
                Files.writeString(ready, env.mapper.writeValueAsString(Map.of("email", email, "otherEmail", other,
                        "password", env.password, "controlKey", controlKey)));
                Runtime.getRuntime().addShutdownHook(new Thread(stop::countDown));
                System.out.println("ISOLATED_I23_CUSTOMER_FIXTURE_READY");
                stop.await(45, TimeUnit.MINUTES);
                results.put("runtimeTaxidoApp", true); results.put("flywayV1ThroughV26", true);
                results.put("liveProviderCalls", 0);
                Files.writeString(folder.resolve("server-results.json"), env.mapper.writeValueAsString(results));
            } finally { relay.stop(0); control.stop(0); workers.shutdownNow(); Files.deleteIfExists(ready); }
        }
    }
    private static void require(boolean value) { if (!value) throw new AssertionError("I23 server invariant failed"); }

    /** Actual delivered SMTP token, available only to the authenticated loopback test controller. */
    private static String resetToken(FullRideTestEnvironment env, String email) throws Exception {
        String origin = "http://" + env.mailpit.getHost() + ":" + env.mailpit.getMappedPort(8025);
        long deadline = System.nanoTime() + java.time.Duration.ofSeconds(20).toNanos();
        while (System.nanoTime() < deadline) {
            var response = env.http.send(HttpRequest.newBuilder(URI.create(origin + "/api/v1/messages")).GET().build(), HttpResponse.BodyHandlers.ofString());
            for (var message : env.mapper.readTree(response.body()).get("messages")) {
                if (!"TAXIDO \u2013 Obnovenie hesla".equals(message.get("Subject").asString())) continue;
                for (var recipient : message.get("To")) if (email.equals(recipient.get("Address").asString())) {
                    var detail = env.http.send(HttpRequest.newBuilder(URI.create(origin + "/api/v1/message/" + message.get("ID").asString())).GET().build(), HttpResponse.BodyHandlers.ofString());
                    var match = java.util.regex.Pattern.compile("(?m)(?:^|nove-heslo#token=)([A-Za-z0-9_-]{43})\\r?$").matcher(env.mapper.readTree(detail.body()).get("Text").asString());
                    if (match.find()) return match.group(1);
                }
            }
            Thread.sleep(100);
        }
        throw new AssertionError("I23 test SMTP reset deadline exceeded (redacted)");
    }
}
