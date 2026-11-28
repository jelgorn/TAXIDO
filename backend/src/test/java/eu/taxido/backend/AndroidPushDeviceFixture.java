package eu.taxido.backend;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** MD01-only loopback controls. Neither fixture nor synthetic push input is packaged in either APK. */
class AndroidPushDeviceFixture extends AndroidActiveRideDeviceFixture {
    final FcmHttpStub provider;
    int readsBefore,postsBefore;
    Map<String,String> lastPayload;
    AndroidPushDeviceFixture(int apiPort,int controlPort) throws Exception {this(apiPort,controlPort,new FcmHttpStub());}
    private AndroidPushDeviceFixture(int apiPort,int controlPort,FcmHttpStub provider) throws Exception {
        super(apiPort,controlPort,Md01ProviderConfiguration.class,
                "--taxido.notifications.push.enabled=true","--taxido.notifications.push.registration-enabled=true",
                "--taxido.notifications.push.project-id=md01-isolated","--taxido.notifications.push.poll-delay=PT0.1S",
                "--taxido.notifications.push.encryption-key="+Base64.getEncoder().encodeToString(java.security.SecureRandom.getSeed(32)),
                "--md01.provider.endpoint="+provider.endpoint());
        this.provider=provider;
    }
    @Override Object operation(String path) throws Exception {
        return switch(path) {
            case "/await-location" -> {
                await(()->locationUploads.get()>0 && count("driver_current_location", "driver_id=? AND observed_at>clock_timestamp()-interval '30 seconds'",driver.id())==1);
                yield Map.of("verified",true);
            }
            case "/await-other-location" -> {
                await(()->count("driver_current_location", "driver_id=? AND observed_at>clock_timestamp()-interval '30 seconds'",other.id())==1);
                yield Map.of("verified",true);
            }
            case "/push/read-count" -> Map.of("count",offerReads.get());
            case "/refresh-other-location" -> {
                await(()->count("driver_current_location","driver_id=? AND observed_at>clock_timestamp()-interval '2.1 seconds'",other.id())==0);
                other.client().call("PUT","/drivers/me/location",Map.of("latitude",48.1235,"longitude",17.1235,
                        "accuracyMeters",10,"observedAt",java.time.Instant.now()),200);
                yield Map.of("verified",true);
            }
            case "/push/cancelled-other" -> {
                await(()->count("dispatch_offer","booking_id=? AND driver_id=? AND status='REVOKED'",current,other.id())==1);
                require(count("dispatch_capacity_reservation","booking_id=?",current)==0);
                evidence.put("cancelledOfferNoReservation","PASS");yield Map.of("verified",true);
            }
            case "/push/book-other" -> {
                driver.client().call("PATCH","/drivers/me/presence",Map.of("online",false),200);
                current=book(customerA);
                await(()->count("dispatch_offer","booking_id=? AND driver_id=? AND status='OFFERED'",current,other.id())==1);
                UUID offer=env.sql.queryForObject("SELECT id FROM taxido.dispatch_offer WHERE booking_id=? AND driver_id=?",UUID.class,current,other.id());
                await(()->provider.requests.stream().anyMatch(r->r.get("message").get("data").get("offerId").asString().equals(offer.toString())));
                var data=provider.requests.stream().filter(r->r.get("message").get("data").get("offerId").asString().equals(offer.toString())).findFirst().orElseThrow().get("message").get("data");
                var payload=new LinkedHashMap<String,String>();data.properties().forEach(e->payload.put(e.getKey(),e.getValue().asString()));
                readsBefore=offerReads.get();postsBefore=offerPosts.get();
                require(count("dispatch_capacity_reservation","booking_id=?",current)==0);
                evidence.put("otherOwnerSchedulerOutbox","PASS");yield Map.of("payload",payload);
            }
            case "/push/registered" -> {
                require(count("mobile_device_registration","driver_id=? AND revoked_at IS NULL",driver.id())==1);
                evidence.put("bearerDeviceRegistration","PASS");yield Map.of("registered",true);
            }
            case "/push/book" -> {
                current=book(customerA);UUID offer=offered(current);readsBefore=offerReads.get();postsBefore=offerPosts.get();
                await(()->provider.requests.stream().anyMatch(r->r.get("message").get("data").get("offerId").asString().equals(offer.toString())));
                var message=provider.requests.stream().filter(r->r.get("message").get("data").get("offerId").asString().equals(offer.toString())).findFirst().orElseThrow().get("message");
                lastPayload=new LinkedHashMap<>();message.get("data").properties().forEach(entry->lastPayload.put(entry.getKey(),entry.getValue().asString()));
                require(count("push_event","offer_id=? AND event_type='OFFER_AVAILABLE'",offer)==1 && count("dispatch_capacity_reservation","booking_id=?",current)==0);
                evidence.put("schedulerOfferAtomicOutboxProviderContract","PASS");yield Map.of("payload",lastPayload,"postsBefore",postsBefore);
            }
            case "/push/no-post" -> {require(offerPosts.get()==postsBefore);yield Map.of("noAutoAccept",true);}
            case "/push/accepted" -> {
                require(offerReads.get()>readsBefore && offerPosts.get()==postsBefore+1);
                require(count("dispatch_capacity_reservation","booking_id=? AND status='ACTIVE'",current)==1);
                require(driver.client().call("GET","/drivers/me/active-booking",null,200).get("status").asString().equals("ASSIGNED"));
                evidence.put("notificationTapFreshBearerGetExplicitAcceptSingleReservation","PASS");finishExternally(current);yield Map.of("verified",true);
            }
            case "/push/cancel" -> {customerA.call("POST","/bookings/"+current+"/cancel",null,200);yield Map.of("cancelled",true);}
            case "/push/expired" -> {
                await(()->count("dispatch_offer","booking_id=? AND status='EXPIRED'",current)==1);
                yield Map.of("expired",true);
            }
            case "/push/revoked" -> {
                require(count("mobile_device_registration","driver_id=? AND revoked_at IS NULL",driver.id())==0);
                evidence.put("logoutDeviceRevoked","PASS");yield Map.of("revoked",true);
            }
            case "/push/lose-revoke" -> {drop.set("device");yield Map.of("armed",true);}
            case "/push/permission-denied" -> {
                require(count("mobile_device_registration","driver_id=? AND revoked_at IS NULL AND notifications_enabled=false",driver.id())==1);
                evidence.put("deniedPermissionSeparateFromRegistration","PASS");yield Map.of("verified",true);
            }
            default -> super.operation(path);
        };
    }
    @Override public void close() {super.close();if(provider!=null) provider.close();}
    public static void main(String[] args) throws Exception {
        if(!"yes".equals(System.getenv("TAXIDO_MD01_DEVICE_FIXTURE"))) throw new IllegalStateException("Explicit MD01 isolated fixture opt-in required");
        Path ready=Path.of("../.cache/md01/device-fixture.json");
        if(Files.exists(ready)) throw new IllegalStateException("Existing MD01 fixture must not be overwritten");
        try(var fixture=new AndroidPushDeviceFixture(18130,18131)) {
            Files.createDirectories(ready.getParent());Files.writeString(ready,fixture.env.mapper.writeValueAsString(Map.of("email",fixture.driver.email(),"otherEmail",fixture.other.email(),
                    "password",fixture.env.password,"controlKey",fixture.controlKey,"driverId",fixture.driver.id())));
            Runtime.getRuntime().addShutdownHook(new Thread(fixture.stop::countDown));
            System.out.println("ISOLATED_MD01_DEVICE_FIXTURE_READY");fixture.stop.await(75,TimeUnit.MINUTES);
            Files.writeString(Path.of("../.cache/md01/server-results.json"),fixture.env.mapper.writeValueAsString(fixture.evidence));
        } finally {Files.deleteIfExists(ready);}
    }
}
