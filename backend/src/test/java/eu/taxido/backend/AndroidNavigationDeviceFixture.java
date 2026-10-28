package eu.taxido.backend;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** MN01 test-only extension of I22: real HTTP, V1–V26, AD03 SYSTEM offers; no Google traffic. */
final class AndroidNavigationDeviceFixture extends AndroidActiveRideDeviceFixture {
    int navigationUploads;
    AndroidNavigationDeviceFixture() throws Exception {super(18130,18131);}
    @Override Object operation(String path) throws Exception {
        return switch(path) {
            case "/mn01/assigned" -> {
                require(driver.client().call("GET","/drivers/me/active-booking",null,200).get("status").asString().equals("ASSIGNED"));
                require(posts.values().stream().mapToInt(java.util.concurrent.atomic.AtomicInteger::get).sum()==0);
                require(count("dispatch_capacity_reservation","booking_id=? AND status='ACTIVE'",first)==1);
                navigationUploads=locationUploads.get();
                evidence.put("navigationArrivalDoesNotArrive","PASS");yield Map.of("verified",true);
            }
            case "/mn01/arrived" -> {
                require(driver.client().call("GET","/drivers/me/active-booking",null,200).get("status").asString().equals("ARRIVED"));
                evidence.put("explicitHttpArrive","PASS");yield Map.of("verified",true);
            }
            case "/mn01/started" -> {
                require(driver.client().call("GET","/drivers/me/active-booking",null,200).get("status").asString().equals("IN_PROGRESS"));
                require(posts.values().stream().mapToInt(java.util.concurrent.atomic.AtomicInteger::get).sum()==2);
                require(locationUploads.get()==navigationUploads);
                evidence.put("navigationArrivalDoesNotCompleteOrUploadGps","PASS");yield Map.of("verified",true);
            }
            case "/mn01/completed" -> {
                assertCompleted(first,customerA);
                require(posts.values().stream().mapToInt(java.util.concurrent.atomic.AtomicInteger::get).sum()==3);
                require(locationUploads.get()==navigationUploads);
                evidence.put("explicitHttpCompleteHistorySingleReservationRelease","PASS");yield Map.of("verified",true);
            }
            default -> super.operation(path);
        };
    }
    public static void main(String[] args) throws Exception {
        if(!"yes".equals(System.getenv("TAXIDO_MN01_DEVICE_FIXTURE"))) throw new IllegalStateException("Explicit isolated MN01 fixture opt-in required");
        Path ready=Path.of("../.cache/mn01/device-fixture.json");
        try(var fixture=new AndroidNavigationDeviceFixture()) {
            Files.createDirectories(ready.getParent());Files.writeString(ready,fixture.env.mapper.writeValueAsString(Map.of(
                "email",fixture.driver.email(),"otherEmail",fixture.other.email(),"password",fixture.env.password,
                "controlKey",fixture.controlKey,"driverId",fixture.driver.id())));
            Runtime.getRuntime().addShutdownHook(new Thread(fixture.stop::countDown));
            System.out.println("ISOLATED_MN01_DEVICE_FIXTURE_READY");fixture.stop.await(75,TimeUnit.MINUTES);
            Files.writeString(Path.of("../.cache/mn01/server-results.json"),fixture.env.mapper.writeValueAsString(fixture.evidence));
        } finally {Files.deleteIfExists(ready);}
    }
}
