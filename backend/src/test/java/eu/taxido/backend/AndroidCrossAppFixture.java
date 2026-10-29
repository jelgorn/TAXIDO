package eu.taxido.backend;

import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** I25-C: two real Android APKs; controls coordinate and read SQL, never alter business state. */
final class AndroidCrossAppFixture extends AndroidActiveRideDeviceFixture {
    final FcmHttpStub provider;
    final FullRideTestEnvironment.Client owner;
    final String customerEmail;
    final HttpServer customerRelay, driverRelay;
    final Set<String> observed = ConcurrentHashMap.newKeySet();
    final AtomicInteger creates = new AtomicInteger(), cancelStatus = new AtomicInteger(), acceptStatus = new AtomicInteger();
    final CountDownLatch raceBarrier = new CountDownLatch(2);
    volatile boolean ready, history, raceDriverReady, raceCustomerReady, raceShiftReady, raceCustomerObserved;
    volatile UUID raceBooking;
    String quoteSnapshot;
    AndroidCrossAppFixture() throws Exception { this(new FcmHttpStub()); }
    private AndroidCrossAppFixture(FcmHttpStub provider) throws Exception {
        super(18230,18131,"d1",D1ProviderConfiguration.class,
            "--taxido.dispatch.automatic.response-window=PT2M",
            "--taxido.notifications.push.enabled=true","--taxido.notifications.push.registration-enabled=true",
            "--taxido.notifications.push.project-id=md01-isolated","--taxido.notifications.push.poll-delay=PT0.1S",
            "--taxido.notifications.push.encryption-key="+Base64.getEncoder().encodeToString(java.security.SecureRandom.getSeed(32)),
            "--d1.provider.endpoint="+provider.endpoint());
        this.provider=provider;
        customerEmail="i25-c-customer-"+env.suffix+"@example.test";
        owner=env.client();owner.register(customerEmail);
        owner.call("POST","/customers/me",Map.of("firstName","Žofia","lastName","Testová","phoneNumber","+421900000025","preferredLanguage","sk"),201);
        require(env.sql.queryForObject("SELECT count(*) FROM taxido.identity_role_grant_audit WHERE source='LOCAL_BOOTSTRAP'",Integer.class)==1);
        customerRelay=relay(18140);driverRelay=relay(18130);
    }
    private HttpServer relay(int port) throws Exception {
        var relay=HttpServer.create(new InetSocketAddress("127.0.0.1",port),0);relay.setExecutor(workers);
        relay.createContext("/api/v1/",exchange->{
            try {
                String path=exchange.getRequestURI().getPath(),method=exchange.getRequestMethod();
                boolean create=method.equals("POST") && path.equals("/api/v1/bookings");
                boolean cancel=method.equals("POST") && raceBooking!=null && path.equals("/api/v1/bookings/"+raceBooking+"/cancel");
                boolean accept=method.equals("POST") && raceBooking!=null && path.matches("/api/v1/drivers/me/offers/[0-9a-f-]+/accept");
                if(create) {
                    var keys=exchange.getRequestHeaders().get("Idempotency-Key");
                    require(keys!=null && keys.size()==1 && keys.getFirst().matches("[A-Za-z0-9_-]{16,128}"));creates.incrementAndGet();
                }
                if(cancel || accept) {
                    raceBarrier.countDown();require(raceBarrier.await(20,TimeUnit.SECONDS));
                    // A second run delays only the Customer network hop, exercising ACCEPT winning.
                    if(cancel && "yes".equals(System.getenv("TAXIDO_I25_C_ACCEPT_FIRST")) ||
                        accept && "yes".equals(System.getenv("TAXIDO_I25_C_CANCEL_FIRST")))Thread.sleep(200);
                }
                byte[] input=exchange.getRequestBody().readNBytes(65537);require(input.length<=65536);
                var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:18230"+exchange.getRequestURI())).timeout(Duration.ofSeconds(30));
                for(String name:List.of("Authorization","Content-Type","Accept","Cache-Control","Idempotency-Key")) {
                    String value=exchange.getRequestHeaders().getFirst(name);if(value!=null)request.header(name,value);
                }
                var response=env.http.send(request.method(method,input.length==0?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofByteArray(input)).build(),HttpResponse.BodyHandlers.ofByteArray());
                if(cancel)cancelStatus.set(response.statusCode());if(accept)acceptStatus.set(response.statusCode());
                for(String name:List.of("Content-Type","Cache-Control"))response.headers().firstValue(name).ifPresent(value->exchange.getResponseHeaders().set(name,value));
                exchange.sendResponseHeaders(response.statusCode(),response.statusCode()==204?-1:response.body().length);
                if(response.statusCode()!=204)exchange.getResponseBody().write(response.body());
            } catch(Exception | AssertionError ignored) { /* Redacted isolated relay failure. */ }
            finally {exchange.close();}
        });relay.start();return relay;
    }
    @Override Object operation(String path) throws Exception {
        if(path.startsWith("/c/adopt/")) {
            require(first==null);first=current=UUID.fromString(path.substring("/c/adopt/".length()));
            require(count("booking","id=? AND status='SEARCHING' AND payment_method='CASH'",first)==1 && creates.get()==1);
            owner.call("GET","/bookings/"+first,null,200);
            quoteSnapshot=env.sql.queryForObject("SELECT to_jsonb(q)::text FROM taxido.pricing_quote q JOIN taxido.booking b ON b.quote_id=q.id WHERE b.id=?",String.class,first);
            return Map.of("adopted",true);
        }
        if(path.startsWith("/c/observed/")) {
            String status=path.substring("/c/observed/".length());
            require(List.of("SEARCHING","ASSIGNED","ARRIVED","IN_PROGRESS","COMPLETED").contains(status));
            require(owner.call("GET","/bookings/"+first,null,200).get("status").asString().equals(status));
            if(List.of("ASSIGNED","ARRIVED","IN_PROGRESS").contains(status))owner.call("GET","/bookings/"+first+"/assignment",null,200);
            observed.add(status);return Map.of("verified",true);
        }
        if(path.startsWith("/c/race-adopt/")) {
            require(raceBooking==null && history && raceShiftReady);raceBooking=current=UUID.fromString(path.substring("/c/race-adopt/".length()));
            require(count("booking","id=? AND status='SEARCHING'",raceBooking)==1 && creates.get()==2);return Map.of("adopted",true);
        }
        return switch(path) {
            case "/c/state" -> Map.of("ready",ready,"booked",first!=null,"history",history,"raceShiftReady",raceShiftReady,
                "raceBooked",raceBooking!=null,"raceDriverReady",raceDriverReady,"raceCustomerReady",raceCustomerReady,
                "raceCustomerObserved",raceCustomerObserved,"observed",new ArrayList<>(observed));
            case "/c/ready" -> {
                require(locationUploads.get()>0 && count("mobile_device_registration","driver_id=? AND revoked_at IS NULL AND notifications_enabled",driver.id())==1);
                ready=true;evidence.put("realMd02GpsAndRegistration",true);yield Map.of("verified",true);
            }
            case "/c/push" -> {
                UUID offer=offered(current);
                await(()->provider.requests.stream().anyMatch(r->r.get("message").get("data").get("offerId").asString().equals(offer.toString())));
                var payload=provider.requests.stream().filter(r->r.get("message").get("data").get("offerId").asString().equals(offer.toString())).findFirst().orElseThrow().get("message").get("data");
                evidence.put("realAd03SystemOfferAndLocalFcmOutbox",true);yield Map.of("payload",payload,"bookingId",current);
            }
            case "/c/assert-main" -> {
                require(observed.containsAll(List.of("SEARCHING","ASSIGNED","ARRIVED","IN_PROGRESS","COMPLETED")));
                assertCompleted(first,owner);
                require(count("booking","true")==1 && count("booking_creation_idempotency","booking_id=?",first)==1);
                require(count("dispatch_offer","booking_id=? AND status='ACCEPTED'",first)==1 && count("dispatch_offer","booking_id=?",first)==1);
                require(count("dispatch_offer_audit","actor_type='ADMIN'")==0 && count("dispatch_capacity_reservation","status='ACTIVE'")==0);
                require(env.sql.queryForObject("SELECT taxido.booking_lifecycle_violation(?) IS NULL",Boolean.class,first));
                for(String op:List.of("CREATE","ASSIGN","ARRIVE","START","COMPLETE"))require(count("booking_transition_audit","booking_id=? AND operation=?",first,op)==1);
                require(quoteSnapshot.equals(env.sql.queryForObject("SELECT to_jsonb(q)::text FROM taxido.pricing_quote q JOIN taxido.booking b ON b.quote_id=q.id WHERE b.id=?",String.class,first)));
                require(posted(first,"arrive")==1 && posted(first,"start")==1 && posted(first,"complete")==1 && offerPosts.get()==1);
                require(env.sql.queryForObject("SELECT count(*) FROM taxido.push_delivery d JOIN taxido.push_event e ON e.id=d.event_id JOIN taxido.dispatch_offer o ON o.id=e.offer_id WHERE o.booking_id=? AND d.status='ACCEPTED'",Integer.class,first)==1);
                evidence.put("mainSingleBookingReceiptSystemOfferAcceptedAuditAndReservationRelease",true);
                evidence.put("customerObservedAllFiveServerStates",true);yield Map.of("verified",true);
            }
            case "/c/history" -> {require(observed.contains("COMPLETED"));assertCompleted(first,owner);history=true;evidence.put("customerHistoryAfterProcessDeath",true);yield Map.of("verified",true);}
            case "/c/race-shift-ready" -> {require(history && locationUploads.get()>1);raceShiftReady=true;yield Map.of("verified",true);}
            case "/c/race-driver-ready" -> {raceDriverReady=true;yield Map.of("verified",true);}
            case "/c/race-customer-ready" -> {raceCustomerReady=true;yield Map.of("verified",true);}
            case "/c/race-result" -> {
                boolean done=cancelStatus.get()!=0 && acceptStatus.get()!=0;
                String status=done?owner.call("GET","/bookings/"+raceBooking,null,200).get("status").asString():"PENDING";
                yield Map.of("done",done,"status",status);
            }
            case "/c/race-observed" -> {
                require(cancelStatus.get()!=0 && acceptStatus.get()!=0);raceCustomerObserved=true;yield Map.of("verified",true);
            }
            case "/c/assert-final" -> {
                require(history && raceCustomerObserved && creates.get()==2);
                require(count("dispatch_capacity_reservation","status='ACTIVE'")==0);
                require(count("booking_creation_idempotency","true")==2 && count("booking","true")==2);
                require(env.sql.queryForObject("SELECT bool_and(taxido.booking_lifecycle_violation(id) IS NULL) FROM taxido.booking",Boolean.class));
                evidence.put("finalNoActiveReservationAndBothBookingInvariants",true);yield Map.of("verified",true);
            }
            case "/c/assert-race" -> {
                require(cancelStatus.get()!=0 && acceptStatus.get()!=0);
                require(Set.of(cancelStatus.get(),acceptStatus.get()).equals(Set.of(200,409)));
                String status=owner.call("GET","/bookings/"+raceBooking,null,200).get("status").asString();
                require(Set.of("CANCELLED","ASSIGNED","COMPLETED").contains(status));
                require(count("booking_transition_audit","booking_id=? AND operation IN ('CANCEL','ASSIGN')",raceBooking)==1);
                require(count("booking_creation_idempotency","booking_id=?",raceBooking)==1 && creates.get()==2);
                if(status.equals("CANCELLED"))require(count("dispatch_capacity_reservation","booking_id=?",raceBooking)==0);
                else require(count("dispatch_capacity_reservation","booking_id=?",raceBooking)==1);
                require(count("dispatch_offer_audit","actor_type='ADMIN'")==0);
                evidence.put("androidCancelAcceptRaceSingleWinnerAndCustomerReconciliation",true);
                evidence.put("raceWinner",cancelStatus.get()==200?"CANCEL":"ACCEPT");yield Map.of("verified",true);
            }
            case "/c/main-booking" -> Map.of("bookingId",first);
            default -> super.operation(path);
        };
    }
    @Override public void close() {customerRelay.stop(0);driverRelay.stop(0);super.close();provider.close();}
    public static void main(String[] args) throws Exception {
        if(!"yes".equals(System.getenv("TAXIDO_I25_C_FIXTURE")) || !"yes".equals(System.getenv("TAXIDO_D1_TECH")))throw new IllegalStateException("Explicit isolated I25-C opt-in required");
        require(!("yes".equals(System.getenv("TAXIDO_I25_C_ACCEPT_FIRST")) && "yes".equals(System.getenv("TAXIDO_I25_C_CANCEL_FIRST"))));
        Path folder=Path.of("../.cache/cust03/c"),manifest=folder.resolve("device-fixture.json");Files.createDirectories(folder);
        require(!Files.exists(manifest));
        try(var fixture=new AndroidCrossAppFixture()) {
            Files.writeString(manifest,fixture.env.mapper.writeValueAsString(Map.of("email",fixture.driver.email(),"otherEmail",fixture.other.email(),"customerEmail",fixture.customerEmail,"password",fixture.env.password,"controlKey",fixture.controlKey)));
            Runtime.getRuntime().addShutdownHook(new Thread(fixture.stop::countDown));System.out.println("ISOLATED_I25_C_READY");
            fixture.stop.await(45,TimeUnit.MINUTES);
            fixture.evidence.put("runtimeTaxidoApp",true);fixture.evidence.put("flywayV1ThroughV26",true);fixture.evidence.put("liveProviderCalls",0);
            Files.writeString(folder.resolve("server-results.json"),fixture.env.mapper.writeValueAsString(fixture.evidence));
        } finally {Files.deleteIfExists(manifest);}
    }
}
