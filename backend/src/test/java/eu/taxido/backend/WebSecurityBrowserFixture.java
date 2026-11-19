package eu.taxido.backend;

import com.sun.net.httpserver.HttpServer;
import jakarta.servlet.Filter;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.security.crypto.password.PasswordEncoder;

/** Real HTTPS browser reads/pricing; imported pre-V36 history is not a newly executed ride. */
public final class WebSecurityBrowserFixture {
    static final AtomicBoolean pricingOffline = new AtomicBoolean(), bookingsOffline = new AtomicBoolean();
    @TestConfiguration(proxyBeanMethods=false)
    static class Faults {
        @Bean FilterRegistrationBean<Filter> browserOutage() {
            var bean = new FilterRegistrationBean<Filter>((request, response, chain) -> {
                String path = ((jakarta.servlet.http.HttpServletRequest) request).getRequestURI();
                if (pricingOffline.get() && (path.endsWith("/ride-options") || path.endsWith("/quotes"))
                        || bookingsOffline.get() && path.startsWith("/api/v1/bookings")) {
                    ((jakarta.servlet.http.HttpServletResponse) response).setStatus(503);
                } else chain.doFilter(request, response);
            });
            bean.setOrder(Integer.MIN_VALUE + 10);
            return bean;
        }
    }
    public static void main(String[] args) throws Exception {
        if (!"yes".equals(System.getenv("TAXIDO_NEXT_WEB_SECURITY"))) throw new IllegalStateException("Explicit isolated browser gate required");
        Path ready = Path.of(System.getenv("TAXIDO_NEXT_AUTH_READY"));
        if (!ready.isAbsolute() || Files.exists(ready)) throw new IllegalArgumentException("Fresh protected manifest required");
        Path coverage = Files.createTempFile(Path.of("target"), "web-sec-osrm-", ".json");
        Files.writeString(coverage, """
            {"approvalReference":"ISOLATED_BROWSER_TEST_ONLY","cells":[{"regionCode":"TEST","municipalityCode":"TEST_CITY",
            "minLatitude":48.145,"maxLatitude":48.153,"minLongitude":17.108,"maxLongitude":17.120}]}
            """);
        var history = new HistoricalEarningsFixture();
        var stop = new CountDownLatch(1);
        var control = HttpServer.create(new InetSocketAddress("127.0.0.1", 18161), 0);
        var workers = Executors.newVirtualThreadPerTaskExecutor();
        control.setExecutor(workers);
        Runtime.getRuntime().addShutdownHook(new Thread(stop::countDown));
        try (var router = LocalOsrmTestRouter.create()) {
        router.start();
        try (var env = new FullRideTestEnvironment("i19", Faults.class, history::seed,
                "--server.port=18160", "--taxido.identity.web.development-http=false",
                "--taxido.test.gopay.fixture=false", "--taxido.payments.gopay.enabled=false",
                "--taxido.payments.gopay.checkout-enabled=false", "--taxido.payments.gopay.worker-enabled=false",
                "--taxido.dispatch.automatic.enabled=false", "--taxido.dispatch.offers.enabled=false",
                "--taxido.bookings.search.enabled=false", "--taxido.pricing.public.enabled=true",
                "--taxido.pricing.public.verified-instance-count=1", "--taxido.pricing.public.client-requests-per-minute=10",
                "--taxido.pricing.routing.provider=OSRM", "--taxido.pricing.osrm.enabled=true",
                "--taxido.pricing.osrm.base-url=http://127.0.0.1:" + router.getMappedPort(5000), "--taxido.pricing.osrm.allowed-addresses=127.0.0.1",
                "--taxido.pricing.osrm.allow-loopback=true", "--taxido.pricing.osrm.coverage-file=" + coverage.toAbsolutePath())) {
            var admin = env.client(); admin.login(env.adminEmail);
            for (String category : List.of("BUSINESS", "FIRST_CLASS", "XX7")) {
                var tariff = admin.call("POST", "/admin/pricing/tariffs", Map.ofEntries(
                    Map.entry("versionNumber", 1), Map.entry("serviceType", "TAXI"), Map.entry("vehicleCategory", category),
                    Map.entry("currency", "EUR"), Map.entry("perKmNet", 2), Map.entry("outsidePerKmNet", 2),
                    Map.entry("minimumNet", 0), Map.entry("vatPercent", 23), Map.entry("validFrom", Instant.now().minusSeconds(60)),
                    Map.entry("validUntil", Instant.now().plusSeconds(7200))), 201);
                admin.call("POST", "/admin/pricing/tariffs/" + tariff.get("id").asString() + "/activate", null, 200);
            }
            String email = env.sql.queryForObject("SELECT email_normalized FROM taxido.identity_account WHERE id=?", String.class, history.customer);
            env.sql.update("UPDATE taxido.identity_credentials SET password_hash=? WHERE account_id=?",
                    env.app.getBean(PasswordEncoder.class).encode(env.password), history.customer);
            String key = UUID.randomUUID().toString();
            UUID completed = history.entries.getFirst().booking();
            control.createContext("/", exchange -> {
                try {
                    if (!exchange.getRequestMethod().equals("POST") || !key.equals(exchange.getRequestHeaders().getFirst("X-Fixture-Key"))) {
                        exchange.sendResponseHeaders(403, -1); return;
                    }
                    switch (exchange.getRequestURI().getPath()) {
                        case "/pricing-offline" -> pricingOffline.set(true);
                        case "/bookings-offline" -> bookingsOffline.set(true);
                        case "/recover" -> { pricingOffline.set(false); bookingsOffline.set(false); }
                        case "/state" -> { }
                        case "/stop" -> stop.countDown();
                        default -> throw new IllegalArgumentException("Unknown control");
                    }
                    byte[] body = env.mapper.writeValueAsBytes(Map.of("migration", env.sql.queryForObject(
                        "SELECT max(version::int) FROM taxido.flyway_schema_history WHERE success", Integer.class),
                        "bookings", env.sql.queryForObject("SELECT count(*) FROM taxido.booking", Integer.class),
                        "financialOperations", env.sql.queryForObject("SELECT count(*) FROM taxido.gopay_operation", Integer.class),
                        "historyUnchanged", history.beforeUpgrade.equals(history.fingerprint(env.sql))));
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, body.length); exchange.getResponseBody().write(body);
                } catch (Exception failure) { exchange.sendResponseHeaders(500, -1); }
                finally { exchange.close(); }
            });
            control.start();
            Files.writeString(ready, env.mapper.writeValueAsString(Map.of("backend", env.origin, "control", "http://127.0.0.1:18161",
                "controlKey", key, "email", email, "password", env.password, "completedBooking", completed,
                "historySource", "IMPORTED_PRE_V36_NOT_NEW_RIDE")));
            System.out.println("WEB_SECURITY_REAL_SPRING_READY");
            if (!stop.await(30, TimeUnit.MINUTES)) throw new IllegalStateException("Browser gate timed out");
            if (!history.beforeUpgrade.equals(history.fingerprint(env.sql)) || env.sql.queryForObject(
                    "SELECT count(*) FROM taxido.gopay_operation", Integer.class) != 0) throw new IllegalStateException("Read-only financial boundary changed");
        }
        } finally { control.stop(0); workers.close(); Files.deleteIfExists(ready); Files.deleteIfExists(coverage); }
    }
}
