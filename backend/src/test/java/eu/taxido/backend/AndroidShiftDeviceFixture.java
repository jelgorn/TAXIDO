package eu.taxido.backend;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** MD02 isolated fixture. Reuses real HTTP provisioning and the AD03 scheduler. */
final class AndroidShiftDeviceFixture extends AndroidActiveRideDeviceFixture {
    int readsBefore,postsBefore;
    volatile int markedUploads;
    volatile java.time.Instant markedAt=java.time.Instant.EPOCH;
    AndroidShiftDeviceFixture(int apiPort,int controlPort) throws Exception {super(apiPort,controlPort);}
    private boolean fresh() {
        return env.sql.queryForObject("""
            SELECT count(*) FROM taxido.driver_current_location
            WHERE driver_id=? AND observed_at>clock_timestamp()-interval '30 seconds'
              AND received_at>clock_timestamp()-interval '30 seconds' AND accuracy_meters<=100
            """,Integer.class,driver.id())==1;
    }
    private boolean matchable() {
        return env.hasMatchableLocation(driver.id());
    }
    @Override Object operation(String path) throws Exception {
        return switch(path) {
            case "/shift/snapshot" -> {
                require(count("driver_current_location","driver_id=?",driver.id())<=1);
                yield Map.of("uploads",locationUploads.get(),"fresh",fresh(),"matchable",matchable(),
                    "currentRecords",count("driver_current_location","driver_id=?",driver.id()));
            }
            case "/shift/mark" -> {markedUploads=locationUploads.get();markedAt=java.time.Instant.now();yield Map.of("uploads",markedUploads);}
            case "/shift/locked-fresh" -> {
                require(locationUploads.get()>markedUploads && fresh() && matchable());
                require(env.sql.queryForObject("""
                    SELECT count(*) FROM taxido.driver_current_location
                    WHERE driver_id=? AND observed_at>? AND received_at>?
                    """,Integer.class,driver.id(),java.sql.Timestamp.from(markedAt),java.sql.Timestamp.from(markedAt))==1);
                require(count("driver_current_location","driver_id=?",driver.id())==1);
                evidence.put("lockedScreenNewHttpReceiptFreshSingleRecord","PASS");yield Map.of("verified",true,"uploads",locationUploads.get());
            }
            case "/offer/book" -> {
                readsBefore=offerReads.get();postsBefore=offerPosts.get();
                current=book(customerA);UUID offer=offered(current);
                require(count("dispatch_capacity_reservation","booking_id=?",current)==0);
                yield Map.of("offerId",offer);
            }
            case "/offer/no-post" -> {require(offerPosts.get()==postsBefore);yield Map.of("noAutoAccept",true);}
            case "/shift/expired" -> {
                require(locationUploads.get()==markedUploads && !fresh() && !matchable());
                current=book(customerA);Thread.sleep(3500);
                require(count("dispatch_offer","booking_id=?",current)==0);
                customerA.call("POST","/bookings/"+current+"/cancel",null,200);
                evidence.put("stopNoFurtherPutNaturalExpiryNoSystemOffer","PASS");yield Map.of("verified",true);
            }
            case "/shift/accepted" -> {
                require(offerReads.get()>readsBefore && offerPosts.get()==postsBefore+1);
                require(count("dispatch_capacity_reservation","booking_id=? AND status='ACTIVE'",current)==1 && !matchable());
                evidence.put("lockedSchedulerOfferExplicitAccept","PASS");yield Map.of("verified",true);
            }
            case "/shift/completed" -> {assertCompleted(current,customerA);evidence.put("androidArriveStartCompleteNoAutoRestart","PASS");yield Map.of("verified",true);}
            case "/shift/block-reads" -> {blockReads=true;yield Map.of("blocked",true);}
            case "/shift/restore-reads" -> {blockReads=false;yield Map.of("restored",true);}
            case "/shift/suspend" -> {
                admin.call("POST","/admin/drivers/"+driver.id()+"/suspend",Map.of("reason","Isolated MD02 gate"),200);
                yield Map.of("suspended",true);
            }
            default -> super.operation(path);
        };
    }
    public static void main(String[] args) throws Exception {
        if(!"yes".equals(System.getenv("TAXIDO_MD02_DEVICE_FIXTURE"))) throw new IllegalStateException("Explicit MD02 isolated fixture opt-in required");
        Path ready=Path.of("../.cache/md02/device-fixture.json");
        try(var fixture=new AndroidShiftDeviceFixture(18130,18131)) {
            Files.createDirectories(ready.getParent());Files.writeString(ready,fixture.env.mapper.writeValueAsString(Map.of(
                "email",fixture.driver.email(),"otherEmail",fixture.other.email(),"password",fixture.env.password,
                "controlKey",fixture.controlKey,"driverId",fixture.driver.id())));
            Runtime.getRuntime().addShutdownHook(new Thread(fixture.stop::countDown));
            System.out.println("ISOLATED_MD02_DEVICE_FIXTURE_READY");fixture.stop.await(75,TimeUnit.MINUTES);
            Files.writeString(Path.of("../.cache/md02/server-results.json"),fixture.env.mapper.writeValueAsString(fixture.evidence));
        } finally {Files.deleteIfExists(ready);}
    }
}
