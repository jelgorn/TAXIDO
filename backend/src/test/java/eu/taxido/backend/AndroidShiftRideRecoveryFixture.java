package eu.taxido.backend;

import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Runs the unchanged I22 assertions under MD02's stop-at-active-ride policy. */
final class AndroidShiftRideRecoveryFixture extends AndroidActiveRideDeviceFixture {
    AndroidShiftRideRecoveryFixture() throws Exception {super(18130,18131);}
    @Override Object operation(String path) throws Exception {
        return switch(path) {
            case "/create-b" -> {
                // A second legitimate device can become available after the completed ride while
                // this Android installation still holds its uncertain COMPLETE. No Android replay
                // or consent bypass is needed to test the unchanged cross-device I22 recovery.
                driver.client().call("PUT","/drivers/me/location",Map.of("latitude",48.1235,"longitude",17.1235,
                    "accuracyMeters",10,"observedAt",Instant.now().toString()),200);
                yield super.operation(path);
            }
            case "/contact-held" -> {
                Object held=super.operation(path);
                // Finish A before the UI deliberately requests dispatch GPS again. The already
                // captured old contact response stays held until replacement D has been read.
                finishExternally(contactRide);assertCompleted(contactRide,customerA);
                yield held;
            }
            case "/replace-contact-ride" -> {
                lateReplacement=current=assignNext(customerB);yield Map.of("bookingId",current);
            }
            default -> super.operation(path);
        };
    }
    public static void main(String[] args) throws Exception {
        if(!"yes".equals(System.getenv("TAXIDO_MD02_I22_FIXTURE"))) throw new IllegalStateException("Explicit MD02 I22 isolated fixture opt-in required");
        Path ready=Path.of("../.cache/i22/device-fixture.json");
        try(var fixture=new AndroidShiftRideRecoveryFixture()) {
            Files.createDirectories(ready.getParent());Files.writeString(ready,fixture.env.mapper.writeValueAsString(Map.of(
                "email",fixture.driver.email(),"otherEmail",fixture.other.email(),"password",fixture.env.password,
                "controlKey",fixture.controlKey,"driverId",fixture.driver.id())));
            Runtime.getRuntime().addShutdownHook(new Thread(fixture.stop::countDown));
            System.out.println("ISOLATED_MD02_I22_FIXTURE_READY");fixture.stop.await(75,TimeUnit.MINUTES);
            Files.writeString(Path.of("../.cache/i22/server-results.json"),fixture.env.mapper.writeValueAsString(fixture.evidence));
        } finally {Files.deleteIfExists(ready);}
    }
}
