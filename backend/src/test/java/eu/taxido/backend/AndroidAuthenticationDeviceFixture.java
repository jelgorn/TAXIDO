package eu.taxido.backend;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Opt-in, disposable I19 infrastructure reused by the I20 Android device gate. */
public final class AndroidAuthenticationDeviceFixture {
    public static void main(String[] args) throws Exception {
        if (!"yes".equals(System.getenv("TAXIDO_I20_DEVICE_FIXTURE"))) throw new IllegalStateException("Explicit isolated fixture opt-in required");
        Path ready = Path.of("../.cache/i20/device-fixture.json");
        try (var environment = new FullRideTestEnvironment();
             var hop = new FullRideTestEnvironment.Hop(18130, "127.0.0.1", URI.create(environment.origin).getPort())) {
            String email = "i20-device-" + environment.suffix + "@example.test";
            AndroidAuthenticationHttpIntegrationTest.call(environment, "POST", "/register", Map.of("email", email, "password", environment.password), null, 202);
            AndroidAuthenticationHttpIntegrationTest.call(environment, "POST", "/verify-email", Map.of("email", email, "code", environment.code(email)), null, 204);
            String otherEmail = "i20-other-" + environment.suffix + "@example.test";
            AndroidAuthenticationHttpIntegrationTest.call(environment, "POST", "/register", Map.of("email", otherEmail, "password", environment.password), null, 202);
            AndroidAuthenticationHttpIntegrationTest.call(environment, "POST", "/verify-email", Map.of("email", otherEmail, "code", environment.code(otherEmail)), null, 204);
            Files.writeString(ready, environment.mapper.writeValueAsString(Map.of("email", email, "otherEmail", otherEmail, "password", environment.password)));
            var stop = new CountDownLatch(1);
            Runtime.getRuntime().addShutdownHook(new Thread(stop::countDown));
            System.out.println("ISOLATED_I20_DEVICE_FIXTURE_READY");
            stop.await(45, TimeUnit.MINUTES);
        } finally { Files.deleteIfExists(ready); }
    }
}
