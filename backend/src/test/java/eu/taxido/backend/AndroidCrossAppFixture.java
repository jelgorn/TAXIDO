package eu.taxido.backend;

import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import eu.taxido.backend.payments.application.GoPayLifecycle;
import eu.taxido.backend.payments.infrastructure.GoPayConfiguration;
import eu.taxido.backend.payments.infrastructure.GoPayPaymentGateway;

/** I25-C: two real Android APKs; controls coordinate and read SQL, never alter business state. */
final class AndroidCrossAppFixture extends AndroidActiveRideDeviceFixture {
    @org.springframework.boot.test.context.TestConfiguration(proxyBeanMethods=false)
    static class CardConfiguration extends D1ProviderConfiguration {
        @org.springframework.context.annotation.Bean @org.springframework.context.annotation.Primary
        GoPayConfiguration nativeCardConfiguration() throws Exception {
            var file=Files.createTempDirectory("taxido-dual-card-").resolve("native-admission.json");
            return new GoPayConfiguration(new org.springframework.mock.env.MockEnvironment()
                .withProperty("taxido.payments.gopay.enabled","true").withProperty("taxido.payments.gopay.checkout-enabled","true")
                .withProperty("taxido.payments.gopay.worker-enabled","true").withProperty("taxido.payments.gopay.v3-preauthorization-confirmed","true")
                .withProperty("taxido.payments.gopay.verification-reference","CONTROLLED_DUAL_APK_ONLY")
                .withProperty("taxido.payments.gopay.native-admission-file",file.toString())
                .withProperty("taxido.payments.gopay.sandbox.goid","1234567890").withProperty("taxido.payments.gopay.sandbox.client-id","controlled-client")
                .withProperty("taxido.payments.gopay.sandbox.client-secret","controlled-secret")
                .withProperty("taxido.payments.gopay.return-url","https://taxido.example/return").withProperty("taxido.payments.gopay.notification-url","https://taxido.example/notify"));
        }
        @org.springframework.context.annotation.Bean @org.springframework.context.annotation.Primary
        GoPayPaymentGateway nativeCardProvider() {return GoPayTestConfiguration.provider(GoPayPaymentGateway.State.CREATED);}
    }
    final FcmHttpStub provider;
    final FullRideTestEnvironment.Client owner;
    final String customerEmail;
    final UUID customerAccount;
    final HttpServer customerRelay, driverRelay;
    final Set<String> observed = ConcurrentHashMap.newKeySet();
    final Set<UUID> unownedPushReads = ConcurrentHashMap.newKeySet();
    final AtomicInteger creates = new AtomicInteger(), cancelStatus = new AtomicInteger(), acceptStatus = new AtomicInteger();
    final CountDownLatch raceBarrier = new CountDownLatch(2);
    final boolean tracking = "yes".equals(System.getenv("TAXIDO_DEMO03_TRACKING"));
    final boolean rideHistory = "yes".equals(System.getenv("TAXIDO_DEMO04_HISTORY"));
    final boolean earnings = "yes".equals(System.getenv("TAXIDO_DEMO04_EARNINGS"));
    final boolean customerDetail = "yes".equals(System.getenv("TAXIDO_DEMO05_DETAIL"));
    final boolean customerRoutes = "yes".equals(System.getenv("TAXIDO_DEMO06_ROUTES"));
    final boolean termination = "yes".equals(System.getenv("TAXIDO_DEMO07_TERMINATION"));
    final boolean pushDemo = pushDemo();
    final boolean recovery = recoveryDemo();
    final AtomicInteger offlineMe = new AtomicInteger(), failedMe = new AtomicInteger();
    final AtomicBoolean paymentReplyDropped = new AtomicBoolean(), arriveReplyDropped = new AtomicBoolean();
    final List<UUID> terminalBookings = new CopyOnWriteArrayList<>();
    final Set<UUID> terminalVerified = ConcurrentHashMap.newKeySet();
    final Map<UUID,AtomicInteger> abortPosts = new ConcurrentHashMap<>();
    final AtomicBoolean abortReplyDropped = new AtomicBoolean(), abortReceiptRevealed = new AtomicBoolean();
    final AtomicBoolean terminalTrackingObserved = new AtomicBoolean(), abortProcessRecovered = new AtomicBoolean();
    volatile boolean ratingVerified, vehicleChanged;
    // --series: consecutive rides of one Driver with transport faults injected only in this test relay.
    final boolean series = series();
    final List<UUID> seriesBookings = new CopyOnWriteArrayList<>();
    final Map<UUID,String> seriesTimestamps = new ConcurrentHashMap<>();
    final AtomicBoolean driverOffline = new AtomicBoolean(), loseComplete = new AtomicBoolean();
    final AtomicInteger refusedWhileOffline = new AtomicInteger(), lostCompleteReplies = new AtomicInteger();
    // A COMPLETE request closed by the relay before it reaches Spring: nothing is committed.
    final AtomicBoolean dropCompleteRequest = new AtomicBoolean();
    final AtomicInteger droppedCompleteRequests = new AtomicInteger();
    // Status of every series COMPLETE the backend answered, for telling a dropped retry from a rejected one.
    final Queue<Integer> completeStatuses = new java.util.concurrent.ConcurrentLinkedQueue<>();
    volatile int seriesReady, seriesVerified;
    // Time from the relay coming back to the first readiness read it answered; -1 until then.
    volatile long onlineAtNanos, firstReadAfterOnlineMillis=-1;
    private static boolean series() {return "yes".equals(System.getenv("TAXIDO_STATE_RECOVERY_SERIES"));}
    final Set<String> trackingMarks = ConcurrentHashMap.newKeySet();
    final AtomicInteger ridePuts = new AtomicInteger(), acceptedRidePuts = new AtomicInteger(), locationGets = new AtomicInteger();
    final AtomicInteger dispatchPuts = new AtomicInteger(), acceptedDispatchPuts = new AtomicInteger();
    final AtomicInteger getsInFlight = new AtomicInteger(), maxGetsInFlight = new AtomicInteger();
    final AtomicBoolean dropTrackingRead = new AtomicBoolean();
    volatile String gpsFeed = "BASE";
    int finalGets, finalPuts;
    volatile boolean ready, history, raceDriverReady, raceCustomerReady, raceShiftReady, raceCustomerObserved;
    volatile boolean historyPending, historyCaptured, historyReloaded, historySecond;
    volatile UUID raceBooking;
    volatile String verifiedOfferExit;
    String quoteSnapshot;
    private static boolean recoveryDemo() {return "yes".equals(System.getenv("TAXIDO_DEMO09_RECOVERY"));}
    private static boolean pushDemo() {return recoveryDemo() || "yes".equals(System.getenv("TAXIDO_DEMO08_PUSH"));}
    AndroidCrossAppFixture() throws Exception { this(new FcmHttpStub()); }
    private AndroidCrossAppFixture(FcmHttpStub provider) throws Exception {
        super(18230,18131,"d1",CardConfiguration.class,
            "--taxido.test.gopay.fixture=false",
            "--taxido.pricing.public.enabled=true","--taxido.pricing.public.verified-instance-count=1","--taxido.pricing.public.client-requests-per-minute=10",
            "--taxido.tracking.grant.enabled="+!"no".equals(System.getenv("TAXIDO_TRACKING_GRANT_ENABLED")),
            "--spring.datasource.hikari.maximum-pool-size="+("yes".equals(System.getenv("TAXIDO_REALTIME_FIXTURE"))?"16":"10"),
            "--taxido.realtime.delivery.enabled="+"yes".equals(System.getenv("TAXIDO_REALTIME_FIXTURE")),
            "--taxido.realtime.cursor-key="+("yes".equals(System.getenv("TAXIDO_REALTIME_FIXTURE"))?Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]):""),
            "--taxido.notifications.push.enabled=true","--taxido.notifications.push.registration-enabled=true",
            "--taxido.notifications.push.project-id=md01-isolated","--taxido.notifications.push.poll-delay=PT0.1S",
            "--taxido.notifications.push.encryption-key="+Base64.getEncoder().encodeToString(java.security.SecureRandom.getSeed(32)),
            "--d1.provider.endpoint="+provider.endpoint(),
            "--taxido.notifications.push.driver-updates-enabled="+pushDemo(),
            "--taxido.notifications.push.customer-registration-enabled="+pushDemo(),
            "--taxido.notifications.push.customer-project-id="+(pushDemo()?FcmHttpStub.CUSTOMER_PROJECT:""),
            "--d1.provider.customer-endpoint="+(pushDemo()?provider.customerEndpoint():""),
            "--taxido.earnings.sandbox.enabled="+(series() || recoveryDemo() || "yes".equals(System.getenv("TAXIDO_DEMO04_EARNINGS"))),
            "--taxido.earnings.sandbox.activation-at=2026-01-01T00:00:00Z",
            "--taxido.earnings.sandbox.policy-version=1","--taxido.earnings.sandbox.activation-reference=CONTROLLED_DUAL_APK_ONLY");
        this.provider=provider;
        // Delivery also has a database switch that is off by default.
        if("yes".equals(System.getenv("TAXIDO_REALTIME_FIXTURE")))env.sql.update("UPDATE taxido.realtime_policy SET enabled=true");
        // Rides are A to B only (no stops): one 2 km leg keeps the fixture fare, commission and earning figures the original two 1 km legs produced.
        env.routing.legMeters=2000;
        customerEmail="i25-c-customer-"+env.suffix+"@example.test";
        owner=env.client();customerAccount=owner.register(customerEmail);
        int intentCount=series?21:termination?4:2;
        GoPayTestConfiguration.admit(env,List.of(customerAccount),10000,intentCount,intentCount,10000L*intentCount,"CONTROLLED_DUAL_APK_ONLY");
        owner.call("POST","/customers/me",Map.of("firstName","Žofia","lastName","Testová","phoneNumber","+421900000025","preferredLanguage","sk"),201);
        require(env.sql.queryForObject("SELECT count(*) FROM taxido.identity_role_grant_audit WHERE source='LOCAL_BOOTSTRAP'",Integer.class)==1);
        if(customerDetail) prepareCustomerDriverIdentity();
        customerRelay=relay(18140);driverRelay=relay(18130);
    }
    private void prepareCustomerDriverIdentity() throws Exception {
        String profile="/admin/drivers/"+driver.id()+"/customer-profile";
        admin.call("PUT",profile,Map.of("displayName","Testovací vodič A"),204);
        admin.call("PUT","/admin/vehicles/"+driver.vehicle()+"/color",Map.of("color","Modrá"),204);
        var image=new java.awt.image.BufferedImage(8,8,java.awt.image.BufferedImage.TYPE_INT_RGB);
        var bytes=new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(image,"png",bytes);
        admin.call("GET","/web/auth/csrf",null,200);
        var policy=env.app.getBean(eu.taxido.backend.identity.infrastructure.WebCookiePolicy.class);
        var upload=HttpRequest.newBuilder(URI.create(env.origin+"/api/v1"+profile+"/image"))
                .header("Cookie",admin.cookies.entrySet().stream().map(e->e.getKey()+"="+e.getValue()).collect(java.util.stream.Collectors.joining("; ")))
                .header("X-XSRF-TOKEN",admin.cookies.get(policy.csrfCookieName())).header("Content-Type","image/png")
                .PUT(HttpRequest.BodyPublishers.ofByteArray(bytes.toByteArray())).build();
        require(env.http.send(upload,HttpResponse.BodyHandlers.discarding()).statusCode()==204);
    }
    private void replaceCustomerVehicle() throws Exception {
        require(ratingVerified && !vehicleChanged);
        driver.client().call("PATCH","/drivers/me/presence",Map.of("online",false),200);
        String path="/admin/drivers/"+driver.id()+"/vehicle-assignments";
        admin.call("POST",path+"/current/end",null,204);
        String vehicle=admin.call("POST","/admin/vehicles",Map.of("registrationNumber","I22NEW05",
                "brand","Synthetic","model","Demo05","passengerCapacity",4,"category","ECONOMY","color","Biela"),201).get("vehicleId").asString();
        admin.call("POST","/admin/vehicles/"+vehicle+"/approve",null,200);
        admin.call("POST","/admin/vehicles/"+vehicle+"/activity",Map.of("active",true),200);
        UUID fleet=env.sql.queryForObject("SELECT fleet_id FROM taxido.fleet_driver_affiliation WHERE driver_id=? AND ended_at IS NULL",UUID.class,driver.id());
        admin.call("POST","/admin/fleets/"+fleet+"/vehicles",Map.of("vehicleId",vehicle),201);
        admin.call("POST",path,Map.of("vehicleId",vehicle),201);
        admin.call("PUT","/admin/drivers/"+driver.id()+"/customer-profile",Map.of("displayName","Testovací vodič A po zmene"),204);
        var original=owner.call("GET","/bookings/"+first,null,200);
        require(original.get("vehicle").get("registrationNumber").asString().equals("I22TESTA"));
        require(original.get("driver").get("displayName").asString().equals("Testovací vodič A"));
        vehicleChanged=true;
    }
    private HttpServer relay(int port) throws Exception {
        var relay=HttpServer.create(new InetSocketAddress("127.0.0.1",port),0);relay.setExecutor(workers);
        relay.createContext("/api/v1/",exchange->{
            boolean locationRead=false;
            try {
                String path=exchange.getRequestURI().getPath(),method=exchange.getRequestMethod();
                if(series && port==18130 && driverOffline.get()) {refusedWhileOffline.incrementAndGet();return;}
                if(series && port==18130 && method.equals("POST") && path.endsWith("/complete") && dropCompleteRequest.compareAndSet(true,false)) {
                    droppedCompleteRequests.incrementAndGet();return; // Never forwarded to Spring.
                }
                if(recovery && port==18140 && method.equals("GET") && path.equals("/api/v1/auth/me")) {
                    int outage=offlineMe.getAndSet(0);
                    if(outage!=0) {
                        failedMe.incrementAndGet();
                        exchange.sendResponseHeaders(outage,-1);
                        return;
                    }
                }
                locationRead=tracking && method.equals("GET") && path.endsWith("/driver-location");
                boolean ridePut=tracking && method.equals("PUT") && path.matches("/api/v1/drivers/me/bookings/[0-9a-f-]+/location");
                boolean dispatchPut=tracking && method.equals("PUT") && path.equals("/api/v1/drivers/me/location");
                if(locationRead) {
                    locationGets.incrementAndGet();
                    maxGetsInFlight.accumulateAndGet(getsInFlight.incrementAndGet(),Math::max);
                    if(dropTrackingRead.get()) return;
                }
                if(ridePut)ridePuts.incrementAndGet();
                if(dispatchPut)dispatchPuts.incrementAndGet();
                boolean create=method.equals("POST") && path.equals("/api/v1/payment-intents");
                UUID abortBooking=termination && path.matches("/api/v1/drivers/me/bookings/[0-9a-f-]+/abort")?
                        UUID.fromString(path.split("/")[6]):null;
                boolean lostAbort=abortBooking!=null && terminalBookings.size()>=3 && abortBooking.equals(terminalBookings.get(2));
                if(lostAbort && method.equals("GET") && !abortReceiptRevealed.get()) {
                    exchange.sendResponseHeaders(503,-1);
                    return;
                }
                if(abortBooking!=null && method.equals("POST"))abortPosts.computeIfAbsent(abortBooking,key->new AtomicInteger()).incrementAndGet();
                boolean cancel=method.equals("POST") && raceBooking!=null && path.equals("/api/v1/bookings/"+raceBooking+"/cancel");
                boolean accept=method.equals("POST") && raceBooking!=null && path.matches("/api/v1/drivers/me/offers/[0-9a-f-]+/accept");
                if(create) {
                    var keys=exchange.getRequestHeaders().get("Idempotency-Key");
                    require(keys!=null && keys.size()==1 && keys.getFirst().matches("[A-Za-z0-9_-]{16,128}"));creates.incrementAndGet();
                }
                if(!tracking && !rideHistory && (cancel || accept)) {
                    raceBarrier.countDown();require(raceBarrier.await(20,TimeUnit.SECONDS));
                    // A second run delays only the Customer network hop, exercising ACCEPT winning.
                    if(cancel && "yes".equals(System.getenv("TAXIDO_I25_C_ACCEPT_FIRST")) ||
                        accept && "yes".equals(System.getenv("TAXIDO_I25_C_CANCEL_FIRST")))Thread.sleep(200);
                }
                byte[] input=exchange.getRequestBody().readNBytes(65537);require(input.length<=65536);
                var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:18230"+exchange.getRequestURI())).timeout(Duration.ofSeconds(30));
                for(String name:List.of("Authorization","Content-Type","Accept","Cache-Control","Idempotency-Key","X-Realtime-Cursor","X-Tracking-Authorization")) {
                    String value=exchange.getRequestHeaders().getFirst(name);if(value!=null)request.header(name,value);
                }
                if(path.startsWith("/api/v1/realtime/") && path.endsWith("/stream")) {
                    // A live stream never ends, so it has to be passed through as it arrives.
                    String last=exchange.getRequestHeaders().getFirst("Last-Event-ID");if(last!=null)request.header("Last-Event-ID",last);
                    var live=env.http.send(request.uri(URI.create(env.origin+exchange.getRequestURI())).GET().timeout(Duration.ofMinutes(10)).build(),HttpResponse.BodyHandlers.ofInputStream());
                    for(String name:List.of("Content-Type","Cache-Control","X-Tracking-Authorization"))live.headers().firstValue(name).ifPresent(value->exchange.getResponseHeaders().set(name,value));
                    exchange.sendResponseHeaders(live.statusCode(),0);
                    try(var from=live.body();var to=exchange.getResponseBody()) {
                        var chunk=new byte[4096];
                        for(int read;(read=from.read(chunk))!=-1;) {to.write(chunk,0,read);to.flush();}
                    }
                    return;
                }
                var response=env.http.send(request.method(method,input.length==0?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofByteArray(input)).build(),HttpResponse.BodyHandlers.ofByteArray());
                if(recovery && create && response.statusCode()==200 && paymentReplyDropped.compareAndSet(false,true)) return;
                if(recovery && port==18130 && method.equals("POST") && first!=null &&
                        path.equals("/api/v1/drivers/me/bookings/"+first+"/arrive") &&
                        response.statusCode()==200 && arriveReplyDropped.compareAndSet(false,true)) return;
                if(lostAbort && method.equals("POST") && response.statusCode()==200 && abortReplyDropped.compareAndSet(false,true)) {
                    return; // Close the downstream socket without forwarding the committed receipt.
                }
                if(series && port==18130 && method.equals("POST") && path.endsWith("/complete"))completeStatuses.add(response.statusCode());
                if(series && port==18130 && method.equals("POST") && path.endsWith("/complete") &&
                        response.statusCode()==200 && loseComplete.compareAndSet(true,false)) {
                    lostCompleteReplies.incrementAndGet();return; // Committed, but the Driver never learns it.
                }
                if(series && port==18130 && onlineAtNanos>0 && firstReadAfterOnlineMillis<0 && response.statusCode()==200 &&
                        method.equals("GET") && path.equals("/api/v1/drivers/me/readiness"))
                    firstReadAfterOnlineMillis=(System.nanoTime()-onlineAtNanos)/1_000_000;
                if(ridePut && response.statusCode()==200)acceptedRidePuts.incrementAndGet();
                if(dispatchPut && response.statusCode()==200)acceptedDispatchPuts.incrementAndGet();
                if(pushDemo && port==18140 && method.equals("GET") && response.statusCode()==404 &&
                        path.matches("/api/v1/bookings/[0-9a-f-]{36}"))
                    unownedPushReads.add(UUID.fromString(path.substring("/api/v1/bookings/".length())));
                if(cancel)cancelStatus.set(response.statusCode());if(accept)acceptStatus.set(response.statusCode());
                for(String name:List.of("Content-Type","Cache-Control"))response.headers().firstValue(name).ifPresent(value->exchange.getResponseHeaders().set(name,value));
                exchange.sendResponseHeaders(response.statusCode(),response.statusCode()==204?-1:response.body().length);
                if(response.statusCode()!=204)exchange.getResponseBody().write(response.body());
            } catch(Exception | AssertionError ignored) { /* Redacted isolated relay failure. */ }
            finally {if(locationRead)getsInFlight.decrementAndGet();exchange.close();}
        });relay.start();return relay;
    }
    @Override Object operation(String path) throws Exception {
        if(recovery && Set.of("/c/demo09/fail-me","/c/demo09/rate-limit-me").contains(path)) {
            require(offlineMe.compareAndSet(0,path.endsWith("/fail-me")?503:429));
            return Map.of("armed",true);
        }
        if(pushDemo && path.startsWith("/c/demo08/unowned-read/")) {
            UUID id=UUID.fromString(path.substring("/c/demo08/unowned-read/".length()));
            await(()->unownedPushReads.contains(id));
            evidence.put("demo08UnownedOwnerGet404",true);
            return Map.of("verified",true);
        }
        if(pushDemo && path.equals("/c/demo08/customer-ready")) {
            await(()->count("mobile_device_registration","driver_id IS NULL AND application_id='eu.taxido.customer.debug' AND revoked_at IS NULL AND notifications_enabled AND account_id=?",customerAccount)==1);
            evidence.put("demo08CustomerNativeRegistration",true);
            return Map.of("registered",true);
        }
        if(pushDemo && path.equals("/c/demo08/binding")) {
            var rows=env.sql.queryForList("""
                    SELECT generation,account_id=? AS original,notifications_enabled
                    FROM taxido.mobile_device_registration
                    WHERE application_id='eu.taxido.customer.debug' AND revoked_at IS NULL
                    """,customerAccount);
            require(rows.size()<=1);
            if(rows.isEmpty()) return Map.of("active",false);
            var binding=rows.getFirst();
            return Map.of("active",true,"generation",binding.get("generation"),"original",binding.get("original"),
                    "allowed",binding.get("notifications_enabled"));
        }
        if(pushDemo && path.equals("/c/demo08/withdrawal")) {
            require(raceBooking!=null);
            UUID offer=env.sql.queryForObject("SELECT id FROM taxido.dispatch_offer WHERE booking_id=? AND driver_id=?",UUID.class,raceBooking,driver.id());
            var before=awaitPushPayload("offerId",offer,"OFFER_AVAILABLE");
            var withdrawn=awaitPushPayload("offerId",offer,"OFFER_UNAVAILABLE");
            await(()->env.sql.queryForObject("""
                    SELECT count(*) FROM taxido.push_delivery d JOIN taxido.push_event e ON e.id=d.event_id
                    WHERE e.offer_id=? AND e.event_type='OFFER_UNAVAILABLE' AND d.status='ACCEPTED'
                    """,Integer.class,offer)==1);
            evidence.put("demo08ProviderAcceptedOFFER_UNAVAILABLE",true);
            return Map.of("before",before,"withdrawn",withdrawn);
        }
        if(pushDemo && path.startsWith("/c/demo08/payload/")) {
            var parts=path.substring("/c/demo08/payload/".length()).split("/");
            var type=eu.taxido.backend.notifications.application.PushEventType.valueOf(parts[0]);
            UUID booking=UUID.fromString(parts[1]);
            require(booking.equals(first) || booking.equals(raceBooking));
            if(type==eu.taxido.backend.notifications.application.PushEventType.VOIDED && booking.equals(raceBooking))
                verifyPayment(booking,"VOIDED","VOID");
            var app=type.customer()?"eu.taxido.customer.debug":"eu.taxido.mobile.debug";
            var payload=awaitPushPayload("bookingId",booking,type.name());
            require(payload.get("applicationId").asString().equals(app));
            await(()->env.sql.queryForObject("""
                    SELECT count(*) FROM taxido.push_delivery d JOIN taxido.push_event e ON e.id=d.event_id
                    JOIN taxido.mobile_device_registration r ON r.id=d.registration_id
                    WHERE e.booking_id=? AND e.event_type=? AND r.application_id=? AND d.status='ACCEPTED'
                    """,Integer.class,booking,type.name(),app)==1);
            evidence.put("demo08ProviderAccepted"+type.name(),true);
            return Map.of("payload",payload);
        }
        if(series && path.startsWith("/c/series/"))return seriesOperation(path.substring("/c/series/".length()));
        if(termination && path.startsWith("/c/termination/"))return terminationOperation(path.substring("/c/termination/".length()));
        if(tracking && path.startsWith("/c/tracking/"))return trackingOperation(path.substring("/c/tracking/".length()));
        if(rideHistory && path.startsWith("/c/driver-history/"))return historyOperation(path.substring("/c/driver-history/".length()));
        if(path.startsWith("/c/authorize/")) {
            UUID id=UUID.fromString(path.substring("/c/authorize/".length()));
            require(owner.call("GET","/payment-intents/"+id,null,200).get("bookingId").isNull());
            var worker=env.app.getBean(GoPayLifecycle.class);worker.runBatch();
            require(count("booking","quote_id=(SELECT quote_id FROM taxido.payment_intent WHERE id=?)",id)==0);
            GoPayTestConfiguration.state(id,GoPayPaymentGateway.State.AUTHORIZED);
            String payment=env.sql.queryForObject("SELECT provider_payment_id FROM taxido.gopay_payment WHERE intent_id=?",String.class,id);
            var response=env.http.send(HttpRequest.newBuilder(URI.create(env.origin+"/api/v1/payments/gopay/notifications?id="+payment)).GET().build(),HttpResponse.BodyHandlers.discarding());
            require(response.statusCode()==200);worker.runBatch();
            require(owner.call("GET","/payment-intents/"+id,null,200).get("status").asString().equals("BOOKING_CREATED"));
            evidence.put("controlledProviderHintThenVerifiedAuthorization",true);return Map.of("verified",true);
        }
        if(path.startsWith("/c/adopt/")) {
            require(first==null);first=current=UUID.fromString(path.substring("/c/adopt/".length()));
            require(count("booking","id=? AND status='SEARCHING' AND payment_method='CARD'",first)==1 && creates.get()==1);
            owner.call("GET","/bookings/"+first,null,200);
            quoteSnapshot=env.sql.queryForObject("SELECT to_jsonb(q)::text FROM taxido.pricing_quote q JOIN taxido.booking b ON b.quote_id=q.id WHERE b.id=?",String.class,first);
            return Map.of("adopted",true);
        }
        if(path.startsWith("/c/observed/")) {
            String status=path.substring("/c/observed/".length());
            require(List.of("SEARCHING","ASSIGNED","ARRIVED","IN_PROGRESS","COMPLETED").contains(status));
            require(owner.call("GET","/bookings/"+first,null,200).get("status").asString().equals(status));
            if(List.of("ASSIGNED","ARRIVED","IN_PROGRESS").contains(status))owner.call("GET","/bookings/"+first+"/assignment",null,200);
            if(tracking && List.of("ARRIVED","IN_PROGRESS").contains(status))gpsFeed=status;
            observed.add(status);return Map.of("verified",true);
        }
        if(path.startsWith("/c/race-adopt/")) {
            require(raceBooking==null && history && raceShiftReady);raceBooking=current=UUID.fromString(path.substring("/c/race-adopt/".length()));
            require(count("booking","id=? AND status='SEARCHING'",raceBooking)==1 && creates.get()==2);
            if(tracking)gpsFeed="HOLD";
            return Map.of("adopted",true);
        }
        return switch(path) {
            case "/c/state" -> Map.ofEntries(Map.entry("ready",ready),Map.entry("booked",first!=null),Map.entry("history",history),Map.entry("raceShiftReady",raceShiftReady),
                Map.entry("raceBooked",raceBooking!=null),Map.entry("raceDriverReady",raceDriverReady),Map.entry("raceCustomerReady",raceCustomerReady),
                Map.entry("raceCustomerObserved",raceCustomerObserved),Map.entry("observed",new ArrayList<>(observed)),Map.entry("trackingMarks",new ArrayList<>(trackingMarks)),
                Map.entry("historyPending",historyPending),Map.entry("historyCaptured",historyCaptured),Map.entry("historySecond",historySecond),
                Map.entry("offerExitVerified",verifiedOfferExit!=null));
            case "/c/ready" -> {
                require(locationUploads.get()>0 && count("mobile_device_registration","driver_id=? AND revoked_at IS NULL AND notifications_enabled",driver.id())==1);
                ready=true;evidence.put("realMd02GpsAndRegistration",true);yield Map.of("verified",true);
            }
            case "/c/gps/feed" -> Map.of("feed",gpsFeed);
            case "/c/gps/pause" -> {gpsFeed="HOLD";yield Map.of("paused",true);}
            case "/c/gps/resume" -> {gpsFeed="BASE";yield Map.of("resumed",true);}
            case "/c/offer-exit/next" -> {
                require(first!=null && verifiedOfferExit==null && count("dispatch_offer",
                    "booking_id=? AND driver_id=? AND status='OFFERED'",first,driver.id())==1);
                other.client().call("PATCH","/drivers/me/presence",Map.of("online",true),200);
                nextDriverLocation();
                yield Map.of("ready",true);
            }
            case "/c/offer-exit/decline","/c/offer-exit/expiry" -> {
                String terminal=path.endsWith("decline")?"DECLINED":"EXPIRED";
                var nextUpdate=new java.util.concurrent.atomic.AtomicLong(System.nanoTime()+Duration.ofSeconds(5).toNanos());
                AutomaticOrchestrationIntegrationTest.until(25,()->{
                    long now=System.nanoTime();
                    if(now>=nextUpdate.get()) {
                        nextDriverLocation();
                        nextUpdate.set(now+Duration.ofSeconds(5).toNanos());
                    }
                    return count("dispatch_offer","booking_id=? AND driver_id=? AND status='OFFERED'",first,other.id())==1;
                });
                require(count("dispatch_offer","booking_id=?",first)==2);
                require(count("dispatch_offer","booking_id=? AND driver_id=? AND status=?",first,driver.id(),terminal)==1);
                require(count("dispatch_offer_audit","offer_id IN (SELECT id FROM taxido.dispatch_offer WHERE booking_id=?) AND previous_state='OFFERED' AND new_state=?",first,terminal)==1);
                require(count("booking","id=? AND status='SEARCHING'",first)==1);
                require(count("dispatch_capacity_reservation","booking_id=?",first)==0);
                verifiedOfferExit=terminal;
                yield Map.of("verified",true);
            }
            case "/c/offer-exit/final" -> {
                require(verifiedOfferExit!=null);
                require(count("booking","id=? AND status='CANCELLED'",first)==1);
                await(()->count("dispatch_offer","booking_id=? AND driver_id=? AND status='REVOKED'",first,other.id())==1);
                require(count("dispatch_offer_audit","offer_id IN (SELECT id FROM taxido.dispatch_offer WHERE booking_id=?) AND previous_state='OFFERED'",first)==2);
                require(count("dispatch_capacity_reservation","booking_id=?",first)==0);
                evidence.put("pairedOfferExit",Map.of("first",verifiedOfferExit,"nextDriverOffered",true,
                    "customerCancelled",true,"terminalExits",2,"reservations",0));
                yield Map.of("verified",true);
            }
            case "/c/push" -> {
                UUID offer=offered(current);
                await(()->provider.requests.stream().anyMatch(r->r.get("message").get("data").path("offerId").asString().equals(offer.toString())));
                var payload=provider.requests.stream().filter(r->r.get("message").get("data").path("offerId").asString().equals(offer.toString())).findFirst().orElseThrow().get("message").get("data");
                evidence.put("realAd03SystemOfferAndLocalFcmOutbox",true);yield Map.of("payload",payload,"bookingId",current);
            }
            case "/c/assert-main" -> {
                require(observed.containsAll(List.of("SEARCHING","ASSIGNED","ARRIVED","IN_PROGRESS","COMPLETED")));
                assertCompleted(first,owner);
                verifyPayment(first,"CAPTURED","CAPTURE");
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
            case "/c/detail-rated" -> {
                require(customerDetail && historyCaptured);
                String ride="/bookings/"+first;
                require(owner.call("GET",ride,null,200).get("rating").asInt()==4);
                require(owner.call("POST",ride+"/rating",Map.of("stars",2),409).get("code").asString().equals("RATING_EXISTS"));
                customerB.call("GET",ride,null,404);
                require(customerB.send("GET",ride+"/driver-image",null,null,false).statusCode()==404);
                customerB.call("POST",ride+"/rating",Map.of("stars",5),404);
                require(owner.send("GET",ride+"/driver-image",null,null,false).statusCode()==200);
                require(count("booking_driver_rating","booking_id=?",first)==1);
                if(customerRoutes) {
                    var profile=driver.client().call("GET","/drivers/me/profile",null,200);
                    require(profile.get("displayName").asString().equals("Testovací vodič A"));
                    require(profile.get("ratingAverage").decimalValue().compareTo(new java.math.BigDecimal("4"))==0);
                    require(profile.get("ratingCount").asInt()==1);
                    require(driver.client().send("GET","/drivers/me/profile-image",null,null,false).statusCode()==200);
                    require(other.client().send("GET","/drivers/me/profile-image",null,null,false).statusCode()==404);
                    customerB.call("GET","/drivers/me/profile-image",null,403);
                }
                ratingVerified=true;
                yield Map.of("verified",true);
            }
            case "/c/history" -> {
                require(observed.contains("COMPLETED"));assertCompleted(first,owner);
                if(customerDetail) replaceCustomerVehicle();
                history=true;evidence.put("customerHistoryAfterProcessDeath",true);yield Map.of("verified",true);
            }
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
                if(rideHistory) {
                    require(historyCaptured && historyReloaded && historySecond && creates.get()==2);
                    require(count("booking","status='COMPLETED'")==2 && count("driver_earning","true")==0);
                    require(count("dispatch_capacity_reservation","status='ACTIVE'")==0);
                    require(env.sql.queryForObject("SELECT bool_and(taxido.booking_lifecycle_violation(id) IS NULL) FROM taxido.booking",Boolean.class));
                    if(customerDetail) {
                        require(ratingVerified && vehicleChanged && count("booking_driver_rating","true")==1);
                        require(count("sandbox_driver_earning","true")==2);
                        sandboxEarning(first,"CONFIRMED");sandboxEarning(raceBooking,"CONFIRMED");
                        var current=owner.call("GET","/bookings/"+raceBooking,null,200);
                        require(current.get("vehicle").get("registrationNumber").asString().equals("I22NEW05"));
                        require(current.get("driver").get("displayName").asString().equals("Testovací vodič A po zmene"));
                        if(customerRoutes) {
                            // Each ride asks once for the public estimates and once for the binding quote, both for the same confirmed route.
                            var routes=env.routing.requests;
                            require(env.routing.calls.get()==4 && routes.size()==4);
                            require(routes.get(0).equals(routes.get(1)) && routes.get(2).equals(routes.get(3)) && !routes.get(0).equals(routes.get(2)));
                            require(env.routing.requests.stream().allMatch(request->!request.has("intermediates")));
                            require(count("booking_stop","kind='VIA'")==0);
                            evidence.put("demo06",Map.of("routingCalls",4,"distinctRoutes",true,
                                    "ownDriverProfile",true,"foreignDriverPhotoDenied",true));
                        }
                        evidence.put("demo05",Map.of("oneRating",true,"foreignResourcesDenied",true,"snapshotAfterReassignment",true,
                                "secondIdentity",true,"v43EarningsPreserved",true,"baseEarnings",2));
                    } else if(earnings) {
                        require(historyPending && count("sandbox_driver_earning","true")==2);
                        var summary=driver.client().call("GET","/drivers/me/earnings/sandbox/summary",null,200);
                        require(summary.get("allTime").get("totalCompletedRides").asInt()==2);
                        require(summary.get("allTime").get("confirmedEarnings").decimalValue().compareTo(new java.math.BigDecimal("4.42"))==0);
                        require(summary.get("day").get("confirmedEarnings").equals(summary.get("allTime").get("confirmedEarnings")));
                        String key=UUID.randomUUID().toString();
                        var approval=Map.of("approvalReference","CONTROLLED_DUAL_APK_ONLY");
                        var request=admin.call("POST","/admin/bookings/"+first+"/refund",approval,202,key);
                        require(admin.call("POST","/admin/bookings/"+first+"/refund",approval,202,key).get("operationId").equals(request.get("operationId")));
                        verifyPayment(first,"REFUNDED","REFUND");
                        require(sandboxEarning(first,"REFUNDED").get("netDriverEarning").decimalValue().signum()==0);
                        require(driver.client().call("GET","/drivers/me/earnings/sandbox/summary",null,200).get("allTime")
                            .get("totalDriverEarnings").decimalValue().compareTo(new java.math.BigDecimal("2.21"))==0);
                        require(count("sandbox_driver_earning","true")==2);
                        evidence.put("demo04Earnings",Map.of("pendingRestart",true,"baseEntries",2,"legacyEntries",0,
                            "gross","2.46","commission","0.25","earning","2.21","verifiedFullRefundNet","0.00","foreignDenied",true));
                    }
                    evidence.put("demo04History",Map.of("pendingThenCaptured",true,"driverRestart",true,
                        "twoTerminalRows",true,"foreignListAndDetailDenied",true,"newEarnings",earnings?2:0));
                    yield Map.of("verified",true);
                }
                if(tracking) {
                    verifyPayment(raceBooking,"CAPTURED","CAPTURE");
                    require(trackingMarks.containsAll(List.of("ASSIGNED","EXPIRED","RESTORED","ARRIVED","NETWORK","RECOVERED","IN_PROGRESS","RESTARTED","SWITCHED","SECOND_EMPTY","SECOND","TERMINAL")));
                    require(count("dispatch_capacity_reservation","status='ACTIVE'")==0 && creates.get()==2);
                    require(env.sql.queryForObject("SELECT taxido.booking_lifecycle_violation(?) IS NULL",Boolean.class,raceBooking));
                    for(String transition:List.of("CREATE","ASSIGN","ARRIVE","START","COMPLETE"))
                        require(count("booking_transition_audit","booking_id=? AND operation=?",raceBooking,transition)==1);
                    require(finalGets==locationGets.get() && finalPuts==ridePuts.get() && maxGetsInFlight.get()==1);
                    if(recovery) {
                        require(failedMe.get()==4 && paymentReplyDropped.get() && arriveReplyDropped.get());
                        require(count("sandbox_driver_earning","booking_id=?",first)==1);
                        require(count("sandbox_driver_earning","booking_id=?",raceBooking)==1);
                        sandboxEarning(first,"CONFIRMED"); sandboxEarning(raceBooking,"CONFIRMED");
                        evidence.put("demo09",Map.of("failedMe",failedMe.get(),"lostCreateAfterCommit",true,
                            "lostArriveAfterCommit",true,"twoBookingsAndTwoVerifiedCaptures",true,"v43EarningsPerBooking",1));
                    }
                    evidence.put("demo03",Map.of("trackingStates",new TreeSet<>(trackingMarks),"ridePuts",ridePuts.get(),
                        "ridePutsAccepted",acceptedRidePuts.get(),"customerGets",locationGets.get(),"maxCustomerGetFlights",maxGetsInFlight.get(),
                        "dispatchPuts",dispatchPuts.get(),"dispatchPutsAccepted",acceptedDispatchPuts.get(),"postTerminalNewGets",0,"postTerminalNewRidePuts",0));
                    yield Map.of("verified",true);
                }
                String terminal=owner.call("GET","/bookings/"+raceBooking,null,200).get("status").asString();
                verifyPayment(raceBooking,terminal.equals("CANCELLED")?"VOIDED":"CAPTURED",terminal.equals("CANCELLED")?"VOID":"CAPTURE");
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
    private tools.jackson.databind.JsonNode awaitPushPayload(String subject,UUID id,String type) throws Exception {
        java.util.function.Supplier<Optional<tools.jackson.databind.JsonNode>> lookup=()->provider.requests.stream()
                .map(r->r.get("message").get("data")).filter(data->type.equals(data.path("eventType").asString())
                        && id.toString().equals(data.path(subject).asString())).findFirst();
        await(()->lookup.get().isPresent());
        return lookup.get().orElseThrow();
    }
    private Object terminationOperation(String step) throws Exception {
        if(step.startsWith("adopt/")) {
            UUID id=UUID.fromString(step.substring("adopt/".length()));
            require(terminalBookings.size()==terminalVerified.size() && terminalBookings.size()<4);
            require(count("booking","id=? AND status='SEARCHING' AND payment_method='CARD'",id)==1);
            terminalBookings.add(id);
            current=id;
            return Map.of("adopted",true);
        }
        if(step.equals("state")) {
            UUID id=terminalBookings.isEmpty()?null:terminalBookings.getLast();
            return Map.of("count",terminalBookings.size(),"dropped",abortReplyDropped.get(),"bookingId",id==null?"":id.toString(),
                    "trackingObserved",terminalTrackingObserved.get(),"recovered",abortProcessRecovered.get());
        }
        if(step.equals("offer")) {
            UUID id=terminalBookings.getLast();
            require(terminalBookings.size()>1 && !terminalVerified.contains(id));
            UUID offer=offered(id);
            return Map.of("offerId",offer,"bookingId",id);
        }
        if(step.equals("reveal")) {
            require(abortReplyDropped.get() && abortPosts.get(terminalBookings.get(2)).get()==1);
            abortReceiptRevealed.set(true);
            return Map.of("verified",true);
        }
        if(step.equals("tracking")) {
            UUID id=terminalBookings.getLast();
            require(count("tracking_current_location","booking_id=?",id)==1);
            terminalTrackingObserved.set(true);
            return Map.of("verified",true);
        }
        if(step.equals("recovered")) {
            require(abortReceiptRevealed.get());
            abortProcessRecovered.set(true);
            return Map.of("verified",true);
        }
        if(step.startsWith("verified/")) {
            UUID id=UUID.fromString(step.substring("verified/".length()));
            int index=terminalBookings.indexOf(id);
            require(index>=0 && !terminalVerified.contains(id));
            String expected=index==0?"CANCELLED":index==3?"COMPLETED":"ABORTED";
            var detail=owner.call("GET","/bookings/"+id,null,200);
            require(detail.get("status").asString().equals(expected));
            require(detail.get("payment").get("status").asString().equals("AUTHORIZED"));
            require(count("booking_transition_audit","booking_id=? AND operation=?",id,index==0?"CANCEL":index==3?"COMPLETE":"ABORT")==1);
            require(count("dispatch_capacity_reservation","booking_id=?",id)==(index==0?0:1));
            require(count("dispatch_capacity_release_audit","booking_id=?",id)==(index==0?0:1));
            require(count("dispatch_capacity_reservation","booking_id=? AND status='ACTIVE'",id)==0);
            require(Boolean.TRUE.equals(env.sql.queryForObject("SELECT taxido.booking_lifecycle_violation(?) IS NULL",Boolean.class,id)));
            if(index==1 || index==2) {
                require(detail.get("abortedByDriver").asBoolean());
                var receipt=driver.client().call("GET","/drivers/me/bookings/"+id+"/abort",null,200);
                require(receipt.get("abortedAt").equals(detail.get("abortedAt")));
                require(abortPosts.get(id).get()==1);
                require(count("booking_transition_audit","booking_id=? AND operation='ARRIVE'",id)==index-1);
            }
            verifyPayment(id,index==3?"CAPTURED":"VOIDED",index==3?"CAPTURE":"VOID");
            require(count("sandbox_driver_earning","booking_id=?",id)==(index==3?1:0));
            require(count("driver_earning","booking_id=?",id)==0);
            terminalVerified.add(id);
            return Map.of("verified",true);
        }
        if(step.equals("final")) {
            require(terminalVerified.size()==4 && creates.get()==4 && abortReplyDropped.get() && abortReceiptRevealed.get()
                    && terminalTrackingObserved.get() && abortProcessRecovered.get());
            require(count("dispatch_capacity_reservation","status='ACTIVE'")==0);
            evidence.put("demo07",Map.of("customerCancel",true,"assignedAbort",true,"arrivedAbort",true,
                    "lostReplyRecovered",true,"secondRideCaptured",true,"verifiedBookings",terminalVerified.size(),
                    "voidOperations",count("gopay_operation","kind='VOID'"),"earnings",count("sandbox_driver_earning","true")));
            return Map.of("verified",true);
        }
        throw new IllegalArgumentException("Unknown termination test step");
    }
    private String lifecycle(UUID booking) {
        return env.sql.queryForObject("SELECT string_agg(operation||'@'||occurred_at::text,',' ORDER BY operation) FROM taxido.booking_transition_audit WHERE booking_id=?",String.class,booking);
    }
    private Object seriesOperation(String step) throws Exception {
        if(step.equals("state")) return Map.of("completePosts",completeStatuses.toString(),"ready",seriesReady,"booked",seriesBookings.size(),"verified",seriesVerified,
                "firstReadAfterOnlineMillis",firstReadAfterOnlineMillis,"lostCompleteReplies",lostCompleteReplies.get(),
                "droppedCompleteRequests",droppedCompleteRequests.get());
        if(step.startsWith("focused-final/")) {
            // Driver-only COMPLETE recovery: every ride verified, one effect per ride whatever the number of POSTs.
            String[] expected=step.substring("focused-final/".length()).split("/");
            int rides=Integer.parseInt(expected[0]),lost=Integer.parseInt(expected[1]),dropped=Integer.parseInt(expected[2]);
            require(seriesVerified==rides && seriesBookings.size()==rides);
            require(lostCompleteReplies.get()==lost && droppedCompleteRequests.get()==dropped);
            require(count("booking","true")==rides && count("booking","status='COMPLETED'")==rides);
            require(count("dispatch_capacity_reservation","status='ACTIVE'")==0 && count("dispatch_capacity_reservation","true")==rides);
            require(count("sandbox_driver_earning","true")==rides && count("driver_earning","true")==0);
            require(count("gopay_operation","kind='CAPTURE'")==rides);
            require(count("booking_transition_audit","operation='COMPLETE'")==rides);
            require(env.sql.queryForObject("SELECT bool_and(taxido.booking_lifecycle_violation(id) IS NULL) FROM taxido.booking",Boolean.class));
            for(UUID id:seriesBookings)require(seriesTimestamps.get(id).equals(lifecycle(id)));
            List<Map<String,Object>> posted=new ArrayList<>();
            int extra=0;
            for(UUID id:seriesBookings) {
                int complete=posted(id,"complete");require(complete==1 || complete==2);extra+=complete-1;
                posted.add(Map.of("arrive",posted(id,"arrive"),"start",posted(id,"start"),"complete",complete));
            }
            require(extra==lost);
            evidence.put("completeRecoveryFocused",Map.of("rides",rides,"postsPerRide",posted,"lostCompleteReplies",lost,
                    "droppedCompleteRequests",dropped,"completeStatuses",completeStatuses.toString(),"captures",rides,"earnings",rides,
                    "completeTransitions",rides,"activeReservations",0,"lifecycleTimestampsUnchanged",true));
            return Map.of("verified",true,"postsPerRide",posted,"completeStatuses",completeStatuses.toString());
        }
        if(step.startsWith("ready/")) {
            int ride=Integer.parseInt(step.substring("ready/".length()));
            require(ride==seriesVerified+1);
            await(()->count("driver_current_location","driver_id=? AND received_at>=CURRENT_TIMESTAMP-interval '30 seconds'",driver.id())==1);
            require(count("dispatch_capacity_reservation","status='ACTIVE' AND (driver_id=? OR vehicle_id=?)",driver.id(),driver.vehicle())==0);
            driver.client().call("GET","/drivers/me/active-booking",null,404);
            seriesReady=ride;return Map.of("verified",true);
        }
        if(step.startsWith("adopt/")) {
            UUID id=UUID.fromString(step.substring("adopt/".length()));
            require(seriesBookings.size()+1==seriesReady);
            require(count("booking","id=? AND payment_method='CARD'",id)==1);
            seriesBookings.add(id);current=id;return Map.of("adopted",true);
        }
        if(step.equals("book")) {
            // Driver-only COMPLETE recovery scenario: the synthetic Customer books through the same public API.
            require(seriesBookings.size()+1==seriesReady);
            String quote=owner.call("POST","/quotes",Map.of("serviceType","TAXI","vehicleCategory","ECONOMY",
                    "pickup",Map.of("latitude",48.123456,"longitude",17.123456),"dropoff",Map.of("latitude",48.4,"longitude",17.4)),201)
                    .get("quoteId").asString();
            UUID intent=UUID.randomUUID();
            owner.call("POST","/payment-intents",Map.of("intentId",intent,"quoteId",quote),200,
                    UUID.randomUUID().toString().replace("-",""));
            // The same controlled provider authorization as /c/authorize, through the real worker and notification.
            var worker=env.app.getBean(GoPayLifecycle.class);worker.runBatch();
            GoPayTestConfiguration.state(intent,GoPayPaymentGateway.State.AUTHORIZED);
            String payment=env.sql.queryForObject("SELECT provider_payment_id FROM taxido.gopay_payment WHERE intent_id=?",String.class,intent);
            require(env.http.send(HttpRequest.newBuilder(URI.create(env.origin+"/api/v1/payments/gopay/notifications?id="+payment)).GET().build(),
                    HttpResponse.BodyHandlers.discarding()).statusCode()==200);
            worker.runBatch();
            var created=owner.call("GET","/payment-intents/"+intent,null,200);
            require(created.get("status").asString().equals("BOOKING_CREATED"));
            UUID id=UUID.fromString(created.get("bookingId").asString());
            require(count("booking","id=? AND payment_method='CARD'",id)==1);
            seriesBookings.add(id);current=id;return Map.of("adopted",true);
        }
        if(step.equals("offer")) {
            UUID id=seriesBookings.getLast();
            return Map.of("offerId",offered(id),"bookingId",id);
        }
        if(step.startsWith("fault/")) {
            switch(step.substring("fault/".length())) {
                case "offline" -> driverOffline.set(true);
                case "online" -> {firstReadAfterOnlineMillis=-1;onlineAtNanos=System.nanoTime();driverOffline.set(false);}
                case "lose-complete" -> loseComplete.set(true);
                case "drop-complete-request" -> dropCompleteRequest.set(true);
                // The Driver's current mobile access token reaches its natural expiry now; refresh stays valid.
                case "expire-driver-access" -> require(env.sql.update("""
                        UPDATE taxido.identity_session s SET expires_at=now() FROM taxido.identity_refresh_family f
                        WHERE f.id=s.family_id AND f.transport='MOBILE' AND s.revoked_at IS NULL AND s.expires_at>now()
                          AND s.account_id=(SELECT id FROM taxido.identity_account WHERE email_normalized=?)
                        """,driver.email())==1);
                default -> throw new AssertionError("Unknown series fault");
            }
            return Map.of("armed",true);
        }
        if(step.startsWith("verify/")) {
            int ride=Integer.parseInt(step.substring("verify/".length()));
            require(ride==seriesVerified+1 && ride==seriesBookings.size());
            UUID id=seriesBookings.get(ride-1);
            assertCompleted(id,owner);
            verifyPayment(id,"CAPTURED","CAPTURE");
            sandboxEarning(id,"CONFIRMED");
            require(count("sandbox_driver_earning","booking_id=?",id)==1 && count("driver_earning","booking_id=?",id)==0);
            require(count("dispatch_offer","booking_id=?",id)==1 && count("dispatch_offer","booking_id=? AND driver_id=? AND status='ACCEPTED'",id,driver.id())==1);
            require(count("booking_transition_audit","booking_id=? AND operation='ASSIGN'",id)==1);
            require(env.sql.queryForObject("SELECT taxido.booking_lifecycle_violation(?) IS NULL",Boolean.class,id));
            require(driver.client().call("GET","/drivers/me/bookings/history/"+id,null,200).get("ride").get("status").asString().equals("COMPLETED"));
            seriesTimestamps.put(id,lifecycle(id));
            seriesVerified=ride;System.out.println("SERIES_RIDE_VERIFIED_"+ride);
            return Map.of("verified",true);
        }
        if(step.equals("final")) {
            require(seriesVerified==20 && seriesBookings.size()==20 && lostCompleteReplies.get()==1 && refusedWhileOffline.get()>0);
            require(count("booking","true")==20 && count("booking","status='COMPLETED'")==20);
            require(count("dispatch_capacity_reservation","status='ACTIVE'")==0 && count("dispatch_capacity_reservation","true")==20);
            require(count("sandbox_driver_earning","true")==20 && count("gopay_operation","kind='CAPTURE'")==20);
            require(env.sql.queryForObject("SELECT bool_and(taxido.booking_lifecycle_violation(id) IS NULL) FROM taxido.booking",Boolean.class));
            // Later rides and replayed commands changed no earlier lifecycle timestamp.
            for(UUID id:seriesBookings)require(seriesTimestamps.get(id).equals(lifecycle(id)));
            List<Map<String,Object>> posted=new ArrayList<>();
            for(UUID id:seriesBookings)posted.add(Map.of("arrive",posted(id,"arrive"),"start",posted(id,"start"),"complete",posted(id,"complete")));
            require(posted(seriesBookings.get(7),"complete")==2);
            evidence.put("stateRecoverySeries",Map.of("rides",20,"postsPerRide",posted,"refusedWhileOffline",refusedWhileOffline.get(),
                    "lostCompleteReplies",lostCompleteReplies.get(),"captures",20,"earnings",20,"activeReservations",0,
                    "onePerRideAssignStartComplete",true,"lifecycleTimestampsUnchanged",true));
            return Map.of("verified",true);
        }
        throw new IllegalArgumentException("Unknown series step");
    }
    private Object historyOperation(String phase) throws Exception {
        String root="/drivers/me/bookings/history";
        switch(phase) {
            case "pending" -> {
                require(earnings);
                sandboxEarning(first,"PENDING");
                require(count("sandbox_driver_earning","booking_id=?",first)==1);
                historyPending=true;
            }
            case "capture" -> {
                var detail=driver.client().call("GET",root+"/"+first,null,200);
                require(detail.get("ride").get("status").asString().equals("COMPLETED"));
                require(detail.get("payment").get("status").asString().equals("AUTHORIZED"));
                require(other.client().call("GET",root,null,200).get("items").isEmpty());
                other.client().call("GET",root+"/"+first,null,404);
                if(earnings) {
                    require(historyPending);
                    sandboxEarning(first,"PENDING");
                    require(other.client().call("GET","/drivers/me/earnings/sandbox",null,200).get("items").isEmpty());
                    other.client().call("GET","/drivers/me/earnings/sandbox/"+first,null,404);
                    driver.client().call("POST","/drivers/me/bookings/"+first+"/complete",null,200);
                }
                verifyPayment(first,"CAPTURED","CAPTURE");
                if(earnings) {
                    String id=env.sql.queryForObject("SELECT g.provider_payment_id FROM taxido.gopay_payment g JOIN taxido.payment_intent i ON i.id=g.intent_id WHERE i.booking_id=?",String.class,first);
                    for(int n=0;n<2;n++)owner.call("GET","/payments/gopay/notifications?id="+id,null,200);
                    env.app.getBean(GoPayLifecycle.class).runBatch();
                    sandboxEarning(first,"CONFIRMED");
                    require(count("sandbox_driver_earning","booking_id=?",first)==1);
                }
                historyCaptured=true;
            }
            case "reloaded" -> {
                require(historyCaptured && driver.client().call("GET",root+"/"+first,null,200)
                        .get("payment").get("status").asString().equals("CAPTURED"));
                historyReloaded=true;
            }
            case "second" -> {
                require(historyReloaded);
                var items=driver.client().call("GET",root,null,200).get("items");
                require(items.size()==2 && items.get(0).get("bookingId").asString().equals(raceBooking.toString())
                        && items.get(1).get("bookingId").asString().equals(first.toString()));
                verifyPayment(raceBooking,"CAPTURED","CAPTURE");
                if(earnings) sandboxEarning(raceBooking,"CONFIRMED");
                historySecond=true;
            }
            default -> throw new AssertionError("Unknown driver history step");
        }
        System.out.println("DEMO04_HISTORY_"+phase);
        return Map.of("verified",true);
    }
    private tools.jackson.databind.JsonNode sandboxEarning(UUID booking,String status) throws Exception {
        var row=driver.client().call("GET","/drivers/me/earnings/sandbox/"+booking,null,200);
        require(row.get("status").asString().equals(status));
        require(row.get("grossAmount").decimalValue().compareTo(new java.math.BigDecimal("2.46"))==0);
        require(row.get("commissionRate").decimalValue().compareTo(new java.math.BigDecimal("0.10"))==0);
        require(row.get("platformCommission").decimalValue().compareTo(new java.math.BigDecimal("0.25"))==0);
        require(row.get("driverEarning").decimalValue().compareTo(new java.math.BigDecimal("2.21"))==0);
        require(row.get("policyVersion").asInt()==1);
        require(env.sql.queryForObject("SELECT platform_commission=0.25 AND driver_earning=2.21 FROM taxido.sandbox_driver_earning WHERE booking_id=?",Boolean.class,booking));
        return row;
    }
    private Object trackingOperation(String step) throws Exception {
        String firstLocation="/bookings/"+first+"/driver-location";
        switch (step) {
            case "feed" -> { return Map.of("feed",gpsFeed); }
            case "ASSIGNED" -> {
                var point=owner.call("GET",firstLocation,null,200);
                customerB.call("GET",firstLocation,null,404);
                // The second provisioned Driver also has CUSTOMER, but owns neither side of this ride.
                other.client().call("GET",firstLocation,null,404);
                var update=Map.of(
                    "latitude",point.get("latitude").asDouble(),"longitude",point.get("longitude").asDouble(),
                    "accuracyMeters",12,"observedAt",java.time.Instant.now().toString());
                String upload="/drivers/me/bookings/"+first+"/location";
                customerB.call("PUT",upload,update,403);
                other.client().call("PUT",upload,update,404);
                gpsFeed="PAUSE";
            }
            case "EXPIRED" -> {
                // The client expires conservatively. Check the independently timed DB expiry before resuming the feed.
                await(()->owner.send("GET",firstLocation,null,null,false).statusCode()==204);
                gpsFeed="MOVED";
            }
            case "RESTORED","IN_PROGRESS","RESTARTED","SWITCHED" -> owner.call("GET",firstLocation,null,200);
            case "ARRIVED" -> {owner.call("GET",firstLocation,null,200);dropTrackingRead.set(true);}
            case "NETWORK" -> dropTrackingRead.set(false);
            case "RECOVERED" -> owner.call("GET",firstLocation,null,200);
            case "SECOND_EMPTY" -> {
                owner.call("GET","/bookings/"+raceBooking+"/driver-location",null,204);
                gpsFeed="SECOND";
            }
            case "SECOND" -> {
                require(!first.equals(raceBooking));
                owner.call("GET",firstLocation,null,409);
                owner.call("GET","/bookings/"+raceBooking+"/driver-location",null,200);
            }
            case "TERMINAL" -> {
                owner.call("GET","/bookings/"+raceBooking+"/driver-location",null,409);
                finalGets=locationGets.get();
                finalPuts=ridePuts.get();
            }
            default -> throw new AssertionError("Unknown tracking step");
        }
        trackingMarks.add(step);
        System.out.println("DEMO03_TRACKING_"+step);
        return Map.of("verified",true);
    }
    private synchronized void verifyPayment(UUID booking,String status,String operation) throws Exception {
        env.app.getBean(GoPayLifecycle.class).runBatch();
        require(owner.call("GET","/bookings/"+booking+"/payment",null,200).get("status").asString().equals(status));
        require(count("gopay_operation","intent_id=(SELECT id FROM taxido.payment_intent WHERE booking_id=?) AND kind=? AND state='FINISHED'",booking,operation)==1);
        require(count("gopay_operation","intent_id=(SELECT id FROM taxido.payment_intent WHERE booking_id=?) AND kind=?",booking,operation)==1);
        String payment=env.sql.queryForObject("SELECT g.provider_payment_id FROM taxido.gopay_payment g JOIN taxido.payment_intent i ON i.id=g.intent_id WHERE i.booking_id=?",String.class,booking);
        var gateway=env.app.getBean(GoPayPaymentGateway.class);
        if(operation.equals("CAPTURE"))org.mockito.Mockito.verify(gateway,org.mockito.Mockito.times(1)).capture(payment);
        else if(operation.equals("REFUND"))org.mockito.Mockito.verify(gateway,org.mockito.Mockito.times(1)).refund(org.mockito.ArgumentMatchers.eq(payment),org.mockito.ArgumentMatchers.anyLong());
        else org.mockito.Mockito.verify(gateway,org.mockito.Mockito.times(1)).voidAuthorization(payment);
        evidence.put("controlled"+status,true);
    }
    private void nextDriverLocation() throws Exception {
        other.client().call("PUT","/drivers/me/location",Map.of("latitude",48.13,"longitude",17.13,
                "accuracyMeters",10,"observedAt",Instant.now()),200);
    }
    @Override public void close() {customerRelay.stop(0);driverRelay.stop(0);super.close();provider.close();}
    public static void main(String[] args) throws Exception {
        if(!"yes".equals(System.getenv("TAXIDO_I25_C_FIXTURE")) || !"yes".equals(System.getenv("TAXIDO_D1_TECH")))throw new IllegalStateException("Explicit isolated I25-C opt-in required");
        require(!("yes".equals(System.getenv("TAXIDO_I25_C_ACCEPT_FIRST")) && "yes".equals(System.getenv("TAXIDO_I25_C_CANCEL_FIRST"))));
        require(!"yes".equals(System.getenv("TAXIDO_DEMO04_EARNINGS")) || "yes".equals(System.getenv("TAXIDO_DEMO04_HISTORY")));
        require(!series() || !recoveryDemo() && !"yes".equals(System.getenv("TAXIDO_DEMO03_TRACKING")));
        require(!"yes".equals(System.getenv("TAXIDO_DEMO05_DETAIL")) || "yes".equals(System.getenv("TAXIDO_DEMO04_EARNINGS")));
        Path folder=Path.of(System.getProperty("taxido.test.cross-app.directory","../.cache/demo-13-i/c")),manifest=folder.resolve("device-fixture.json");Files.createDirectories(folder);
        require(!Files.exists(manifest));
        try(var fixture=new AndroidCrossAppFixture()) {
            Files.writeString(manifest,fixture.env.mapper.writeValueAsString(Map.of("email",fixture.driver.email(),"otherEmail",fixture.other.email(),"customerEmail",fixture.customerEmail,
                "foreignCustomerEmail","i22-customer-b-"+fixture.env.suffix+"@example.test","password",fixture.env.password,"controlKey",fixture.controlKey)));
            Runtime.getRuntime().addShutdownHook(new Thread(fixture.stop::countDown));System.out.println("ISOLATED_I25_C_READY");
            fixture.stop.await(90,TimeUnit.MINUTES);
            require(fixture.env.sql.queryForList(
                    "SELECT version::int FROM taxido.flyway_schema_history WHERE success AND version IS NOT NULL ORDER BY version::int",
                    Integer.class).equals(java.util.stream.IntStream.rangeClosed(1,71).boxed().toList()));
            fixture.evidence.put("runtimeTaxidoApp",true);fixture.evidence.put("flywayV1ThroughV71",true);fixture.evidence.put("liveProviderCalls",0);
            Files.writeString(folder.resolve("server-results.json"),fixture.env.mapper.writeValueAsString(fixture.evidence));
        } finally {Files.deleteIfExists(manifest);}
    }
}
