package eu.taxido.backend;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** The existing device gateway, with explicit DEMO payments on a disposable V31 database. */
final class AndroidEarningsDeviceFixture extends AndroidActiveRideDeviceFixture {
    private UUID booking;
    private final String settlementKey = UUID.randomUUID().toString();

    private AndroidEarningsDeviceFixture() throws Exception {
        super(18130, 18131, "earn01", TaxidoApplication.class,
                "--taxido.identity.web.development-http=false",
                "--taxido.dispatch.automatic.enabled=false", "--taxido.dispatch.automatic.worker-enabled=false",
                "--taxido.payments.demo.enabled=true", "--taxido.earnings.demo.enabled=true",
                "--taxido.earnings.demo.policy-version=EARN02_SYNTHETIC",
                "--taxido.earnings.demo.commission-rate=0.12345678");
    }

    @Override synchronized Object operation(String path) throws Exception {
        return switch (path) {
            case "/earnings-prepare" -> {
                require(booking == null);
                driver.client().call("PATCH", "/drivers/me/presence", Map.of("online", true), 200);
                booking = book(customerA);
                var offer = admin.call("POST", "/admin/dispatch/offers",
                        Map.of("bookingId", booking, "driverId", driver.id()), 201);
                driver.client().call("POST", "/drivers/me/offers/" + offer.get("offerId").asString() + "/accept", null, 200);
                finishExternally(booking);
                assertCompleted(booking, customerA);
                driver.client().call("PATCH", "/drivers/me/presence", Map.of("online", false), 200);
                require(count("payment_record", "booking_id=? AND status='UNSETTLED'", booking) == 1);
                verifyLedger(false);
                var amount = env.sql.queryForObject("SELECT driver_earning FROM taxido.driver_earning WHERE booking_id=?",
                        BigDecimal.class, booking);
                yield Map.of("amount", amount.toPlainString());
            }
            case "/earnings-settle" -> {
                require(booking != null);
                for (int i = 0; i < 2; i++) {
                    var payment = admin.call("POST", "/admin/demo-payments/" + booking + "/settle", Map.of(), 200, settlementKey);
                    require(payment.get("status").asString().equals("DEMO_SUCCEEDED"));
                }
                verifyLedger(true);
                yield Map.of("confirmed", true);
            }
            case "/earnings-verify" -> {
                verifyLedger(true);
                require(other.client().call("GET", "/drivers/me/earnings?page=0&size=20", null, 200).get("items").isEmpty());
                require(other.client().call("GET", "/drivers/me/earnings/summary", null, 200).get("totalCompletedRides").asLong() == 0);
                yield Map.of("singleAccrual", true, "singleConfirmation", true, "foreignOwnerIsolated", true);
            }
            default -> super.operation(path);
        };
    }

    private void verifyLedger(boolean confirmed) {
        require(booking != null && count("driver_earning", "booking_id=? AND driver_id=?", booking, driver.id()) == 1);
        require(env.sql.queryForObject("""
                SELECT count(*) FROM taxido.earning_event v JOIN taxido.driver_earning e ON e.id=v.earning_id
                WHERE e.booking_id=?
                """, Integer.class, booking) == (confirmed ? 2 : 1));
        if (confirmed) require(env.sql.queryForObject("""
                SELECT count(*) FROM taxido.earning_event v JOIN taxido.driver_earning e ON e.id=v.earning_id
                JOIN taxido.payment_event p ON p.id=v.payment_event_id
                WHERE e.booking_id=? AND v.sequence=2 AND p.status='DEMO_SUCCEEDED'
                """, Integer.class, booking) == 1);
    }

    public static void main(String[] args) throws Exception {
        if (!"yes".equals(System.getenv("TAXIDO_EARN02_DEVICE_FIXTURE"))) throw new IllegalStateException("Explicit EARN-02 opt-in required");
        Path ready = Path.of("../.cache/earn02/device-fixture.json");
        Files.createDirectories(ready.getParent());
        try (var fixture = new AndroidEarningsDeviceFixture()) {
            Files.writeString(ready, fixture.env.mapper.writeValueAsString(Map.of("email", fixture.driver.email(),
                    "otherEmail", fixture.other.email(), "password", fixture.env.password, "controlKey", fixture.controlKey,
                    "driverId", fixture.driver.id())));
            Runtime.getRuntime().addShutdownHook(new Thread(fixture.stop::countDown));
            if (!fixture.stop.await(75, TimeUnit.MINUTES)) throw new IllegalStateException("EARN-02 fixture deadline expired");
            fixture.control.stop(1); // Let the authenticated shutdown response finish before closing the gateway.
        } finally { Files.deleteIfExists(ready); }
    }
}
