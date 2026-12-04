package eu.taxido.backend;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Base64;
import org.springframework.security.crypto.password.PasswordEncoder;

/** Loopback-only Spring/PostGIS fixture for DriverRealtimeDeviceTest. Input and output are private temporary files. */
public class DriverRealtimeFixture {
    public static void main(String[] args) throws Exception {
        var seed = new HistoricalEarningsFixture();
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        try (var env = new FullRideTestEnvironment("i19", GoPayTestConfiguration.class,
                db -> seed.seedSettledRides(db, 101), db -> {},
                "--taxido.realtime.delivery.enabled=true", "--spring.datasource.hikari.maximum-pool-size=10",
                "--taxido.realtime.cursor-key=" + Base64.getUrlEncoder().withoutPadding().encodeToString(key))) {
            var encoder = env.app.getBean(PasswordEncoder.class);
            env.sql.update("UPDATE taxido.identity_credentials SET password_hash=? WHERE account_id=?",
                    encoder.encode(env.password), seed.driver.account());
            env.sql.update("UPDATE taxido.realtime_policy SET enabled=true");
            var config = Path.of(args[0]);
            try {
                Files.writeString(config, env.origin + "\n" + seed.driver.email() + "\n" + env.password);
                System.in.read();
            } finally {
                Files.deleteIfExists(config);
            }
        }
    }
}
