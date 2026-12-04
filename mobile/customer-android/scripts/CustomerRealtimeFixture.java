package eu.taxido.backend;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import org.springframework.security.crypto.password.PasswordEncoder;
import static eu.taxido.backend.CustomerDispatchDriverHttpLifecycleIntegrationTest.quote;

/** Private, disposable Customer fixture. All provider calls use the existing test adapters. */
public class CustomerRealtimeFixture {
    public static void main(String[] args) throws Exception {
        var seed = new HistoricalEarningsFixture();
        var key = Base64.getUrlEncoder().withoutPadding().encodeToString(SecureRandom.getSeed(32));
        try (var env = new FullRideTestEnvironment("i19", GoPayTestConfiguration.class,
                db -> seed.seedSettledRides(db, 101), db -> {},
                "--taxido.realtime.delivery.enabled=true", "--spring.datasource.hikari.maximum-pool-size=10",
                "--taxido.realtime.cursor-key=" + key)) {
            var email = "historical-customer-" + seed.customer + "@example.test";
            env.sql.update("UPDATE taxido.identity_credentials SET password_hash=? WHERE account_id=?",
                    env.app.getBean(PasswordEncoder.class).encode(env.password), seed.customer);
            env.sql.update("UPDATE taxido.realtime_policy SET enabled=true");
            var customer = env.client();
            customer.login(email);
            var booking = customer.cardBooking(quote(customer).get("quoteId").asString(), UUID.randomUUID().toString());
            var bookingId = booking.get("bookingId").asString();
            var intentId = UUID.randomUUID();
            customer.call("POST", "/payment-intents", Map.of("intentId", intentId,
                    "quoteId", quote(customer).get("quoteId").asString()), 200, UUID.randomUUID().toString());
            var file = Path.of(args[0]);
            try {
                Files.writeString(file, String.join("\n", env.origin, email, env.password, bookingId, intentId.toString()));
                var input = new java.io.BufferedReader(new java.io.InputStreamReader(System.in));
                if ("cancel".equals(input.readLine())) {
                    customer.call("POST", "/bookings/" + bookingId + "/cancel", Map.of(), 200);
                    input.readLine();
                }
            } finally { Files.deleteIfExists(file); }
        }
    }
}
