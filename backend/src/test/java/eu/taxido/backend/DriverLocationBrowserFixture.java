package eu.taxido.backend;

import java.net.URI;
import java.nio.file.*;
import java.util.Map;
import java.util.concurrent.*;

/** Opt-in AD01 real server/DB fixture. All provisioning after the first ADMIN uses existing HTTP. */
public final class DriverLocationBrowserFixture {
    public static void main(String[] args) throws Exception {
        if(!"yes".equals(System.getenv("TAXIDO_AD01_BROWSER_FIXTURE"))) throw new IllegalStateException("Explicit AD01 fixture opt-in required");
        Path ready=Path.of("/host-results/ad01-browser-fixture.json");
        try(var env=new FullRideTestEnvironment("ad01");var hop=new FullRideTestEnvironment.Hop(18136,"127.0.0.1",URI.create(env.origin).getPort())) {
            var admin=env.client();admin.login(env.adminEmail);var driver=env.client();String email="ad01-driver-"+env.suffix+"@example.test";
            var account=driver.register(email);
            var profile=admin.call("POST","/admin/drivers",Map.of("accountId",account),201);String id=profile.get("driverId").asString();
            admin.call("POST","/admin/drivers/"+id+"/approve",null,200);
            var vehicle=admin.call("POST","/admin/vehicles",Map.of("registrationNumber","AD01REAL","brand","Synthetic","model","Location","passengerCapacity",4,"category","ECONOMY"),201).get("vehicleId").asString();
            admin.call("POST","/admin/vehicles/"+vehicle+"/approve",null,200);admin.call("POST","/admin/vehicles/"+vehicle+"/activity",Map.of("active",true),200);
            admin.call("POST","/admin/drivers/"+id+"/vehicle-assignments",Map.of("vehicleId",vehicle),201);
            var customer=env.client();String customerEmail="ad01-customer-"+env.suffix+"@example.test";customer.register(customerEmail);
            Files.writeString(ready,env.mapper.writeValueAsString(Map.ofEntries(Map.entry("backend","http://127.0.0.1:18136"),Map.entry("postgresContainerId",env.postgres.getContainerId()),
                    Map.entry("mailpitContainerId",env.mailpit.getContainerId()),Map.entry("database",env.postgres.getDatabaseName()),Map.entry("password",env.password),
                    Map.entry("adminEmail",env.adminEmail),Map.entry("driverEmail",email),Map.entry("customerEmail",customerEmail),Map.entry("driverId",id),Map.entry("driverAccountId",account),Map.entry("vehicleId",vehicle))));
            var stop=new CountDownLatch(1);Runtime.getRuntime().addShutdownHook(new Thread(stop::countDown));
            System.out.println("ISOLATED_AD01_BROWSER_FIXTURE_READY");stop.await(45,TimeUnit.MINUTES);
        } finally {Files.deleteIfExists(ready);}
    }
}
