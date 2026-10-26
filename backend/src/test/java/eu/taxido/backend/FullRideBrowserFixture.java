package eu.taxido.backend;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Explicit opt-in standalone fixture, excluded from the production JAR. */
public final class FullRideBrowserFixture {
    public static void main(String[] args) throws Exception {
        if(!"yes".equals(System.getenv("TAXIDO_I19_BROWSER_FIXTURE"))) throw new IllegalStateException("I19 requires explicit isolated fixture opt-in");
        Path ready=Path.of("/host-results/i19-browser-fixture.json");
        try(var environment=new FullRideTestEnvironment();
            var backend=new FullRideTestEnvironment.Hop(18126,"127.0.0.1",URI.create(environment.origin).getPort());
            var mailpit=new FullRideTestEnvironment.Hop(18128,environment.mailpit.getHost(),environment.mailpit.getMappedPort(8025))) {
            Files.writeString(ready,environment.mapper.writeValueAsString(Map.of("password",environment.password,"adminEmail",environment.adminEmail,
                    "adminAccountId",environment.adminId,"backend","http://127.0.0.1:18126","mailpit","http://127.0.0.1:18128",
                    "postgresContainerId",environment.postgres.getContainerId(),"database",environment.postgres.getDatabaseName())));
            var stop=new CountDownLatch(1);Runtime.getRuntime().addShutdownHook(new Thread(stop::countDown));
            System.out.println("ISOLATED_I19_BROWSER_FIXTURE_READY");stop.await(45,TimeUnit.MINUTES);
        } finally {Files.deleteIfExists(ready);}
    }
}
