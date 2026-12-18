package eu.taxido.backend;

import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Test classpath only: reuse the runtime-role HTTP fixture, without a Driver APK. */
final class AndroidCustomerTrackingFixture extends AndroidActiveRideDeviceFixture {
    AndroidCustomerTrackingFixture() throws Exception {
        super(18150,18151,"d1",AndroidRideTrackingFixture.Configuration.class,
            "--taxido.dispatch.automatic.worker-enabled=false","--taxido.bookings.search.worker-enabled=false",
            "--taxido.dispatch.offers.worker-enabled=false","--taxido.tracking.location.cleanup-enabled=false");
        driver.client().call("PATCH","/drivers/me/presence",Map.of("online",true),200);
    }
    @Override Object operation(String path) throws Exception {
        return switch(path) {
            case "/customer/prepare" -> {
                current=book(customerA);
                String offer=eu.taxido.backend.dispatch.application.AutomaticOfferFixture.offer(env.app,current,driver.id()).offerId().toString();
                driver.client().call("POST","/drivers/me/offers/"+offer+"/accept",null,200);
                customerA.call("GET","/bookings/"+current+"/driver-location",null,204);
                yield Map.of("bookingId",current);
            }
            case "/customer/point" -> {
                driver.client().call("PUT","/drivers/me/bookings/"+current+"/location",
                    Map.of("latitude",0,"longitude",0,"accuracyMeters",10,"observedAt",Instant.now().toString()),200);
                require(count("ride_current_location","booking_id=?",current)==1);
                yield Map.of("uploaded",true);
            }
            case "/customer/arrive" -> {driver.client().call("POST","/drivers/me/bookings/"+current+"/arrive",ArrivalFixture.MANUAL,200);yield Map.of("ok",true);}
            case "/customer/start" -> {driver.client().call("POST","/drivers/me/bookings/"+current+"/start",null,200);yield Map.of("ok",true);}
            case "/customer/complete" -> {driver.client().call("POST","/drivers/me/bookings/"+current+"/complete",null,200);yield Map.of("ok",true);}
            case "/customer/results" -> {
                require(locationUploads.get()==0); // GPS upload uses fixture HTTP, never the Customer client.
                yield Map.of("migration",env.sql.queryForObject("SELECT max(version::int) FROM taxido.flyway_schema_history WHERE success",Integer.class),
                        "runtimeRole","taxido_app","sql",env.app.getBean(SqlCounter.class).snapshot());
            }
            default -> super.operation(path);
        };
    }
    public static void main(String[] args) throws Exception {
        if(!"yes".equals(System.getenv("TAXIDO_I26_CUST01"))) throw new IllegalStateException("Explicit isolated fixture opt-in required");
        Path directory=Path.of("../.cache/i26-cust01"),ready=directory.resolve("device-fixture.json");Files.createDirectories(directory);
        try(var fixture=new AndroidCustomerTrackingFixture()) {
            Files.writeString(ready,fixture.env.mapper.writeValueAsString(Map.of("email","i22-customer-a-"+fixture.env.suffix+"@example.test",
                "otherEmail","i22-customer-b-"+fixture.env.suffix+"@example.test","password",fixture.env.password,"controlKey",fixture.controlKey)));
            Runtime.getRuntime().addShutdownHook(new Thread(fixture.stop::countDown));
            System.out.println("ISOLATED_I26_CUST01_READY");fixture.stop.await(30,TimeUnit.MINUTES);
            Files.writeString(directory.resolve("server-results.json"),fixture.env.mapper.writeValueAsString(fixture.operation("/customer/results")));
        } finally {Files.deleteIfExists(ready);}
    }
}
