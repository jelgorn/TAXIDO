package eu.taxido.backend;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import eu.taxido.backend.payments.application.GoPayLifecycle;
import eu.taxido.backend.payments.infrastructure.GoPayPaymentGateway;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationState;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

/** Test-classpath only. Browser creates the intent; the real worker observes a controlled provider. */
public final class FullAppE2eFixture {
    private final AndroidDriverDeviceFixture driver;
    private String phase = "WAITING_DRIVER";
    private boolean simulatedRoute;
    private FullAppE2eFixture(AndroidDriverDeviceFixture driver) { this.driver = driver; driver.fullApp = this; }
    private int count(String table) { return driver.count(table, "true"); }
    private String status() { return driver.booking == null ? "NONE" : driver.env.sql.queryForObject("SELECT status FROM taxido.booking WHERE id=?", String.class, driver.booking); }
    private Map<String,Object> identity() {
        return verifiedIdentity(driver.env.sql, driver.env.postgres.getContainerId(), driver.a.id());
    }
    static Map<String,Object> verifiedIdentity(JdbcTemplate sql, String postgresContainer, UUID driverId) {
        var flyway = Flyway.configure().dataSource(sql.getDataSource()).defaultSchema("taxido").createSchemas(false)
            .ignoreMigrationPatterns(new String[0]).load();
        flyway.validate();
        var history = flyway.info();
        var current = history.current();
        assertThat(current).isNotNull();
        assertThat(current.getVersion().toString()).isEqualTo("60");
        assertThat(history.pending()).isEmpty();
        assertThat(history.applied()).allSatisfy(migration -> assertThat(migration.getState()).isEqualTo(MigrationState.SUCCESS));
        assertThat(history.applied()).extracting(MigrationInfo::getVersion).isSorted();
        assertThat(history.applied()).extracting(MigrationInfo::getInstalledRank).isSorted();
        return Map.of("springPid", ProcessHandle.current().pid(), "database", sql.queryForObject("SELECT current_database()", String.class),
            "postgresContainer", postgresContainer, "driverId", driverId.toString(), "migration", Integer.parseInt(current.getVersion().toString()));
    }
    private Map<String,Object> state() {
        var result = new LinkedHashMap<String,Object>();
        result.put("identity", identity()); result.put("phase", phase); result.put("status", status());
        result.put("bookingId", driver.booking == null ? null : driver.booking.toString());
        result.put("bookings", count("booking")); result.put("intents", count("payment_intent"));
        result.put("businessPosts", driver.commandTrace.size()); result.put("paymentProvider", "CONTROLLED_TEST_ONLY_NOT_LIVE_GOPAY");
        return result;
    }
    Object operation(String path) throws Exception {
        switch (path) {
            case "/fullapp/state" -> { return state(); }
            case "/fullapp/driver-ready" -> {
                assertThat(count("booking")).isZero();
                assertThat(driver.androidLocationUploads).isPositive(); assertThat(driver.env.hasMatchableLocation(driver.a.id())).isTrue();
                phase = "DRIVER_READY";
            }
            case "/fullapp/authorize" -> {
                assertThat(phase).isEqualTo("DRIVER_READY"); assertThat(count("payment_intent")).isEqualTo(1); assertThat(count("booking")).isZero();
                assertThat(driver.env.sql.queryForObject("SELECT owner_account_id FROM taxido.payment_intent", UUID.class)).isEqualTo(driver.customerAccount);
                var gateway = driver.env.app.getBean(GoPayPaymentGateway.class);
                assertThat(mockingDetails(gateway).isMock()).isTrue();
                var worker = driver.env.app.getBean(GoPayLifecycle.class);
                for (int batch = 0; batch < 8 && count("booking") == 0; batch++) { worker.runBatch(); Thread.sleep(20); }
                assertThat(count("booking")).isEqualTo(1);
                driver.booking = driver.env.sql.queryForObject("SELECT id FROM taxido.booking WHERE owner_account_id=? AND payment_method='CARD'", UUID.class, driver.customerAccount);
                assertThat(status()).isEqualTo("SEARCHING");
            }
            case "/fullapp/booking-seen" -> acknowledge("BOOKING_SEEN", "SEARCHING");
            case "/fullapp/assigned-seen" -> acknowledge("ASSIGNED_SEEN", "ASSIGNED");
            case "/fullapp/arrived-seen" -> acknowledge("ARRIVED_SEEN", "ARRIVED");
            case "/fullapp/started-seen" -> acknowledge("STARTED_SEEN", "IN_PROGRESS");
            case "/fullapp/simulated-motion" -> {
                assertThat(simulatedRoute).isTrue(); assertThat(phase).isEqualTo("STARTED_SEEN");
                acknowledge("SIMULATED_MOTION_DONE", "IN_PROGRESS");
            }
            case "/fullapp/history-seen" -> acknowledge("HISTORY_SEEN", "COMPLETED");
            case "/fullapp/driver-finished" -> {
                assertThat(phase).isEqualTo("HISTORY_SEEN");
                assertThat(driver.a.client().call("GET", "/drivers/me", null, 200).get("online").asBoolean()).isFalse();
                phase = "FINISHED";
            }
            case "/fullapp/verify" -> { return verifyFinal(); }
            default -> throw new IllegalArgumentException("Unknown shared E2E control");
        }
        return state();
    }
    private void acknowledge(String next, String expected) { assertThat(status()).isEqualTo(expected); phase = next; }
    private Map<String,Object> verifyFinal() throws Exception {
        assertThat(phase).isEqualTo("FINISHED"); assertThat(status()).isEqualTo("COMPLETED");
        assertThat(count("booking")).isEqualTo(1); assertThat(count("payment_intent")).isEqualTo(1);
        assertThat(count("dispatch_offer")).isEqualTo(1); assertThat(count("dispatch_capacity_reservation")).isEqualTo(1);
        assertThat(driver.count("dispatch_offer", "booking_id=? AND driver_id=? AND status='ACCEPTED'", driver.booking, driver.a.id())).isEqualTo(1);
        assertThat(driver.count("dispatch_offer_audit", "actor_type='SYSTEM' AND reason_code='OFFER_CREATED'")).isEqualTo(1);
        assertThat(driver.count("dispatch_offer_audit", "actor_type='ADMIN'")).isZero();
        for (String operation : List.of("CREATE", "ASSIGN", "ARRIVE", "START", "COMPLETE"))
            assertThat(driver.count("booking_transition_audit", "booking_id=? AND operation=?", driver.booking, operation)).isEqualTo(1);
        assertThat(driver.count("dispatch_capacity_reservation", "booking_id=? AND status='RELEASED' AND release_reason='RIDE_COMPLETED'", driver.booking)).isEqualTo(1);
        assertThat(driver.count("payment_record", "booking_id=? AND method='CARD' AND mode='GOPAY' AND status='AUTHORIZED'", driver.booking)).isEqualTo(1);
        assertThat(driver.count("gopay_payment", "provider_state='AUTHORIZED' AND captured_at IS NULL")).isEqualTo(1);
        assertThat(driver.count("gopay_operation", "kind='CAPTURE' AND state='READY'")).isEqualTo(1);
        assertThat(driver.count("gopay_operation", "kind IN ('VOID','REFUND')")).isZero();
        assertThat(count("driver_earning")).isZero();
        assertThat(driver.customer.call("GET", "/bookings/" + driver.booking, null, 200).get("status").asString()).isEqualTo("COMPLETED");
        var history = driver.customer.call("GET", "/bookings?scope=HISTORY&limit=20", null, 200).get("items");
        assertThat(history.size()).isEqualTo(1); assertThat(history.get(0).get("bookingId").asString()).isEqualTo(driver.booking.toString());
        driver.b.client().call("GET", "/bookings/" + driver.booking, null, 404);
        var gateway = driver.env.app.getBean(GoPayPaymentGateway.class);
        verify(gateway, times(1)).create(any(), anyLong(), anyString());
        verify(gateway, never()).capture(anyString()); verify(gateway, never()).voidAuthorization(anyString()); verify(gateway, never()).refund(anyString(), anyLong());
        assertThat(driver.matrix.requests).isEmpty(); driver.scenario.verifyLosses(driver.droppedResponses);
        var result = new LinkedHashMap<>(state()); result.put("status", "PASS"); result.put("bookingStatus", "COMPLETED");
        result.put("financialResult", "CONTROLLED_AUTHORIZED_ONLY_CAPTURE_QUEUED_NOT_EXECUTED");
        result.put("liveGoPay", "NOT_RUN"); result.put("paidGoogle", "NOT_RUN"); result.put("serverEvidence", Map.copyOf(driver.evidence));
        if (simulatedRoute) result.put("motion", "SIMULATED_EMULATOR_ONLY_NOT_PHYSICAL");
        return result;
    }
    public static void main(String[] args) throws Exception {
        if (!"confirm-isolated-controlled-card-only".equals(System.getenv("TAXIDO_FULL_APP_E2E")))
            throw new IllegalStateException("Explicit isolated controlled CARD E2E required");
        Path ready = Path.of(System.getenv("TAXIDO_NEXT_AUTH_READY"));
        if (!ready.isAbsolute() || Files.exists(ready)) throw new IllegalArgumentException("Fresh protected manifest required");
        var mapper = tools.jackson.databind.json.JsonMapper.builder().build();
        tools.jackson.databind.JsonNode plan = null;
        Path coverage = null;
        String planFile = System.getenv("TAXIDO_FULL_APP_PLAN");
        if (planFile != null) {
            Path file = Path.of(planFile);
            if (!file.isAbsolute()) throw new IllegalArgumentException("Absolute approved plan required");
            plan = mapper.readTree(Files.readString(file));
            if (!"APPROVED_SIMULATED_ONLY".equals(plan.path("status").asString()) ||
                    !plan.path("approvalReference").asString("").matches("[A-Za-z0-9_./-]{1,160}") || plan.path("route").size() != 2)
                throw new IllegalArgumentException("Approved isolated simulation plan required");
            coverage = Path.of(plan.path("coverageFile").asString());
            var approved = new eu.taxido.backend.pricing.infrastructure.PilotCoverage(coverage, mapper);
            for (var point : plan.path("route")) approved.resolve(point.get("latitude").decimalValue(), point.get("longitude").decimalValue());
        }
        try (var router = LocalOsrmTestRouter.create()) {
            router.start();
            try (var driver = new AndroidDriverDeviceFixture(18160, 18161, AndroidDriverDeviceFixture.Scenario.FULL_APP,
                    "http://127.0.0.1:" + router.getMappedPort(5000), coverage)) {
                var fixture = new FullAppE2eFixture(driver);
                if (plan != null) {
                    fixture.simulatedRoute = true;
                    var input=mapper.convertValue(plan.get("tariff"),new tools.jackson.core.type.TypeReference<Map<String,Object>>() {});
                    var tariff=TariffFixtures.drafts(input,
                            body->driver.admin.call("POST","/admin/pricing/tariffs",body,201).get("id").asString());
                    driver.admin.call("POST", "/admin/pricing/tariffs/" + tariff + "/activate", null, 200);
                }
                assertThat(mockingDetails(driver.env.app.getBean(GoPayPaymentGateway.class)).isMock()).isTrue();
                for (String flag : List.of("enabled", "checkout-enabled", "worker-enabled"))
                    assertThat(driver.env.app.getEnvironment().getProperty("taxido.payments.gopay." + flag, Boolean.class)).isFalse();
                assertThat(fixture.count("booking")).isZero(); assertThat(fixture.count("payment_intent")).isZero();
                var manifest = new LinkedHashMap<String,Object>();
                manifest.put("email", driver.a.email()); manifest.put("otherEmail", driver.b.email());
                manifest.put("customerEmail", driver.customerEmail); manifest.put("password", driver.env.password);
                manifest.put("controlKey", driver.controlKey); manifest.put("driverId", driver.a.id());
                manifest.put("backend", "http://127.0.0.1:18160"); manifest.put("control", "http://127.0.0.1:18161");
                manifest.put("identity", fixture.identity()); manifest.put("controlledCard", "TEST_CLASSPATH_ONLY_NO_HOSTED_CHECKOUT");
                if (plan != null) {
                    manifest.put("route", plan.get("route")); manifest.put("simulationOnly", true);
                    manifest.put("expectedGrossTotal", plan.get("expectedGrossTotal"));
                }
                Files.writeString(ready, driver.env.mapper.writeValueAsString(manifest));
                Runtime.getRuntime().addShutdownHook(new Thread(driver.stop::countDown));
                System.out.println("FULL_APP_CONTROLLED_CARD_READY");
                if (!driver.stop.await(30, TimeUnit.MINUTES)) throw new IllegalStateException("Shared E2E timed out");
                if (fixture.phase.equals("FINISHED")) Files.writeString(ready.getParent().resolve("full-app-server-results.json"), driver.env.mapper.writeValueAsString(fixture.verifyFinal()));
            }
        } finally { Files.deleteIfExists(ready); }
    }
}
