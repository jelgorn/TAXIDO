package eu.taxido.backend;

import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import eu.taxido.backend.payments.application.*;
import eu.taxido.backend.payments.infrastructure.*;
import org.junit.jupiter.api.*;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Actual HTTP, worker and time boundaries on fresh PostGIS; only GoPay facts are controlled. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class GoPayBReadinessIT {
    static final Map<String,GoPayPaymentGateway.Payment> provider=new ConcurrentHashMap<>();
    static final AtomicLong ids=new AtomicLong(5000000000L);
    static volatile boolean loseCapture;
    Ad03TestEnvironment live;FullRideTestEnvironment env;GoPayLifecycle worker;OsrmTableHttpStub matrix;
    Path preparation;Process gps;
    @org.junit.jupiter.api.io.TempDir static Path temporary;
    @TestConfiguration(proxyBeanMethods=false) static class Configuration {
        @Bean @Primary GoPayConfiguration bConfiguration() {
            var c=mock(GoPayConfiguration.class);when(c.enabled()).thenReturn(true);when(c.checkoutEnabled()).thenReturn(true);
            when(c.environment()).thenReturn("SANDBOX");when(c.merchantGoId()).thenReturn(1234567890L);return c;
        }
        @Bean @Primary GoPayPaymentGateway bProvider() {
            var gateway=mock(GoPayPaymentGateway.class);
            when(gateway.create(any(),anyLong(),anyString())).thenAnswer(c->{
                String id=Long.toString(ids.incrementAndGet());var p=new GoPayPaymentGateway.Payment(id,c.getArgument(0),c.getArgument(1),"EUR",GoPayPaymentGateway.State.CREATED,URI.create("https://gw.sandbox.gopay.com/gw/v3/checkout?token=controlled-b"));provider.put(id,p);return p;
            });
            when(gateway.status(anyString(),any(),anyLong())).thenAnswer(c->{var p=provider.get((String)c.getArgument(0));assertThat(p.order()).isEqualTo((UUID)c.getArgument(1));assertThat(p.amountCents()).isEqualTo((Long)c.getArgument(2));return p;});
            when(gateway.capture(anyString())).thenAnswer(c->{String id=c.getArgument(0);state(id,GoPayPaymentGateway.State.PAID);
                if(loseCapture)throw new PaymentException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE,"GOPAY_OUTCOME_UNKNOWN","Controlled lost capture response");
                return new GoPayPaymentGateway.Receipt(id,GoPayPaymentGateway.Result.ACCEPTED);});
            when(gateway.voidAuthorization(anyString())).thenAnswer(c->{String id=c.getArgument(0);state(id,GoPayPaymentGateway.State.CANCELED);return new GoPayPaymentGateway.Receipt(id,GoPayPaymentGateway.Result.ACCEPTED);});
            return gateway;
        }
    }
    static void state(String id,GoPayPaymentGateway.State state) {provider.compute(id,(key,p)->new GoPayPaymentGateway.Payment(p.id(),p.order(),p.amountCents(),p.currency(),state,p.checkoutUrl()));}
    @BeforeAll void start() throws Exception {
        matrix=new OsrmTableHttpStub();
        Path coverage=temporary.resolve("coverage.json");Files.writeString(coverage,"""
                {"approvalReference":"ISOLATED_B_TEST_ONLY","cells":[{"regionCode":"TEST","municipalityCode":"TEST_CITY","minLatitude":48.145,"maxLatitude":48.153,"minLongitude":17.108,"maxLongitude":17.120}]}
                """);
        var args=new ArrayList<>(List.of("--taxido.test.gopay.fixture=false","--taxido.dispatch.automatic.provider=OSRM",
                "--taxido.dispatch.automatic.osrm.base-url="+System.getProperty("taxido.test.osrm.origin",matrix.origin()),
                "--taxido.dispatch.automatic.osrm.allowed-addresses=127.0.0.1","--taxido.dispatch.automatic.osrm.allow-loopback=true"));
        if(System.getProperty("taxido.test.osrm.origin")!=null)args.addAll(List.of("--taxido.pricing.routing.provider=OSRM","--taxido.pricing.osrm.enabled=true",
                "--taxido.pricing.osrm.base-url="+System.getProperty("taxido.test.osrm.origin"),"--taxido.pricing.osrm.allowed-addresses=127.0.0.1",
                "--taxido.pricing.osrm.allow-loopback=true","--taxido.pricing.osrm.coverage-file="+coverage));
        live=new Ad03TestEnvironment(true,Configuration.class,args.toArray(String[]::new));env=live.env;worker=env.app.getBean(GoPayLifecycle.class);
        GoPayTestConfiguration.admit(env,List.of(UUID.fromString(live.customer.call("GET","/web/auth/me",null,200).get("accountId").asString())),100000000,1000,1000,100000000,"CONTROLLED_B_READINESS");
        live.b.client().call("PATCH","/drivers/me/presence",Map.of("online",false),200);
    }
    @AfterEach void stopGps() throws Exception {
        if(gps!=null) {Files.writeString(preparation.resolve("driver-location.stop"),"STOP");assertThat(gps.waitFor(15,TimeUnit.SECONDS)).isTrue();assertThat(gps.exitValue()).isZero();gps=null;}
    }
    @AfterAll void stop() {if(live!=null)live.close();if(matrix!=null)matrix.close();}
    UUID intent() throws Exception {
        var q=live.customer.call("POST","/quotes",Map.of("serviceType","TAXI","vehicleCategory","ECONOMY","pickup",Map.of("latitude",48.1486,"longitude",17.1112),"dropoff",Map.of("latitude",48.1465,"longitude",17.1170)),201);
        UUID id=UUID.randomUUID();live.customer.call("POST","/payment-intents",Map.of("intentId",id,"quoteId",q.get("quoteId").asString()),200,UUID.randomUUID().toString());
        worker.runBatch();assertThat(env.sql.queryForObject("SELECT booking_id FROM taxido.payment_intent WHERE id=?",UUID.class,id)).isNull();return id;
    }
    String payment(UUID intent) {return env.sql.queryForObject("SELECT provider_payment_id FROM taxido.gopay_payment WHERE intent_id=?",String.class,intent);}
    UUID authorize(UUID id) throws Exception {
        state(payment(id),GoPayPaymentGateway.State.AUTHORIZED);worker.runBatch();
        await(5,()->{worker.runBatch();return env.sql.queryForObject("SELECT booking_id FROM taxido.payment_intent WHERE id=?",UUID.class,id)!=null;});
        return env.sql.queryForObject("SELECT booking_id FROM taxido.payment_intent WHERE id=?",UUID.class,id);
    }
    int operations(UUID id,String kind) {return env.sql.queryForObject("SELECT count(*) FROM taxido.gopay_operation WHERE intent_id=? AND kind=?",Integer.class,id,kind);}
    void cancel(UUID id,UUID booking) throws Exception {
        var result=live.customer.call("POST","/bookings/"+booking+"/cancel",Map.of(),200);assertThat(result.get("status").asString()).isEqualTo("CANCELLED");worker.runBatch();
        assertThat(operations(id,"CAPTURE")).isZero();assertThat(operations(id,"VOID")).isEqualTo(1);assertThat(provider.get(payment(id)).state()).isEqualTo(GoPayPaymentGateway.State.CANCELED);
    }
    @Test @Order(1) void gpsAgesDuringHostedAuthorizationAndNoDriverMeansNoCapture() throws Exception {
        UUID id=intent();Thread.sleep(31000);UUID booking=authorize(id);Thread.sleep(1200);
        assertThat(live.offers(booking)).isZero();assertThat(operations(id,"CAPTURE")).isZero();cancel(id,booking);
    }
    @Test @Order(2) void actualGpsHelperMaintainsHostedReadinessAndLostCompleteAndCaptureDoNotDuplicate() throws Exception {
        startGps();UUID id=intent();Thread.sleep(31000);
        assertThat(env.sql.queryForObject("SELECT observed_at>clock_timestamp()-interval '10 seconds' FROM taxido.driver_current_location WHERE driver_id=?",Boolean.class,live.a.id())).isTrue();
        var heartbeat=env.mapper.readTree(Files.readString(preparation.resolve("driver-location-heartbeat.json")));assertThat(heartbeat.get("updates").asInt()).isGreaterThanOrEqualTo(5);
        UUID booking=authorize(id);UUID offer=offer(booking);live.a.client().call("POST","/drivers/me/offers/"+offer+"/accept",Map.of(),200);
        for(String action:List.of("arrive","start"))live.a.client().call("POST","/drivers/me/bookings/"+booking+"/"+action,Map.of(),200);
        var gateway=env.app.getBean(GoPayPaymentGateway.class);clearInvocations(gateway);
        try(var drop=new LostComplete(env.origin)) {
            var driver=env.new Client(drop.origin());driver.cookies.putAll(live.a.client().cookies);
            assertThatThrownBy(()->driver.call("POST","/drivers/me/bookings/"+booking+"/complete",Map.of(),200)).isInstanceOf(java.io.IOException.class);
            assertThat(drop.completions).isEqualTo(1);
        }
        assertThat(env.sql.queryForObject("SELECT status FROM taxido.booking WHERE id=?",String.class,booking)).isEqualTo("COMPLETED");
        live.a.client().call("POST","/drivers/me/bookings/"+booking+"/complete",Map.of(),200);
        assertThat(operations(id,"CAPTURE")).isEqualTo(1);
        loseCapture=true;try {worker.runBatch();}finally{loseCapture=false;}
        assertThat(env.sql.queryForObject("SELECT state FROM taxido.gopay_operation WHERE intent_id=? AND kind='CAPTURE'",String.class,id)).isEqualTo("UNKNOWN");
        await(15,()->{worker.runBatch();return "CAPTURED".equals(env.sql.queryForObject("SELECT status FROM taxido.payment_record WHERE intent_id=?",String.class,id));});
        worker.runBatch();verify(gateway,times(1)).capture(payment(id));verify(gateway,never()).refund(anyString(),anyLong());verify(gateway,never()).voidAuthorization(anyString());
        assertThat(operations(id,"CAPTURE")).isEqualTo(1);assertThat(provider.get(payment(id)).state()).isEqualTo(GoPayPaymentGateway.State.PAID);
    }
    @Test @Order(3) void expiredRealAutomaticOfferCannotBeAcceptedAndHoldCanBeCancelledSafely() throws Exception {
        startGps();UUID id=intent();UUID booking=authorize(id);UUID offer=offer(booking);
        Thread.sleep(15500);live.a.client().call("POST","/drivers/me/offers/"+offer+"/accept",Map.of(),409);
        assertThat(env.sql.queryForObject("SELECT status FROM taxido.dispatch_offer WHERE id=?",String.class,offer)).isEqualTo("EXPIRED");
        assertThat(operations(id,"CAPTURE")).isZero();cancel(id,booking);
    }
    UUID offer(UUID booking) throws Exception {await(10,()->live.offers(booking)==1);return env.sql.queryForObject("SELECT id FROM taxido.dispatch_offer WHERE booking_id=? AND automatic",UUID.class,booking);}
    void startGps() throws Exception {
        preparation=Path.of("C:/Temp/taxido-gopay05b-"+UUID.randomUUID().toString().replace("-",""));Files.createDirectory(preparation);
        String sid=System.getenv("USERDOMAIN")+"\\"+System.getenv("USERNAME");
        var acl=new ProcessBuilder("icacls",preparation.toString(),"/inheritance:r","/grant:r",sid+":(OI)(CI)F","*S-1-5-18:(OI)(CI)F").redirectErrorStream(true).redirectOutput(temporary.resolve("acl.log").toFile()).start();assertThat(acl.waitFor()).isZero();
        Path identities=preparation.resolve("identities.json"),configuration=preparation.resolve("backend.env");
        Files.writeString(identities,env.mapper.writeValueAsString(Map.of(live.a.email(),env.password)));
        Files.writeString(configuration,"TAXIDO_GOPAY_ENVIRONMENT=SANDBOX\nTAXIDO_GOPAY_PRODUCTION_APPROVED=false\n");
        UUID account=UUID.fromString(live.a.client().call("GET","/web/auth/me",null,200).get("accountId").asString());
        var state=Map.ofEntries(Map.entry("scenario","B"),Map.entry("operatorOrigin",env.origin),Map.entry("driverId",live.a.id()),Map.entry("driverAccountId",account),Map.entry("vehicleId",live.a.vehicle()),
                Map.entry("driverEmail",live.a.email()),Map.entry("identitiesFile",identities.toString()),Map.entry("backendEnvFile",configuration.toString()),
                Map.entry("backendEnvSha256",java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(configuration)))),
                Map.entry("driverLocationApprovalReference","ISOLATED_TEST_ONLY"),Map.entry("locationMode","APPROVED_SANDBOX_TEST_POSITION"),
                Map.entry("locationOwner","GOPAY_05B_STATIONARY_HELPER"),
                Map.entry("testPosition",Map.of("latitude",48.1486,"longitude",17.1112,"accuracyMeters",10)),Map.entry("driverHeartbeatFile",preparation.toString().replace('\\','/')+"/driver-location-heartbeat.json"));
        Files.writeString(preparation.resolve("runtime.json"),env.mapper.writeValueAsString(state));
        Path helper=Path.of(System.getProperty("taxido.test.ops-root","../ops/staging"),"Run-GoPay05BDriverLocation.ps1");
        gps=new ProcessBuilder("pwsh","-NoProfile","-File",helper.toString(),"-RunDirectory",preparation.toString().replace('\\','/'),"-EnableLocationUpdates").redirectErrorStream(true).redirectOutput(temporary.resolve("gps-"+UUID.randomUUID()+".log").toFile()).start();
        await(12,()->{if(!gps.isAlive())throw new AssertionError("Location helper stopped; inspect protected isolated test log");return Files.isRegularFile(preparation.resolve("driver-location-heartbeat.json"));});
    }
    void await(int seconds,java.util.function.BooleanSupplier predicate) throws Exception {Instant deadline=Instant.now().plusSeconds(seconds);while(Instant.now().isBefore(deadline)){if(predicate.getAsBoolean())return;Thread.sleep(100);}throw new AssertionError("Bounded B readiness deadline exceeded");}
    static final class LostComplete implements AutoCloseable {
        final com.sun.net.httpserver.HttpServer server;final HttpClient client=HttpClient.newHttpClient();int completions;
        final ExecutorService executor=Executors.newVirtualThreadPerTaskExecutor();
        LostComplete(String target) throws Exception {
            server=com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);server.setExecutor(executor);
            server.createContext("/",exchange->{try {
                var request=HttpRequest.newBuilder(URI.create(target+exchange.getRequestURI())).timeout(Duration.ofSeconds(8));
                for(String name:List.of("Cookie","X-XSRF-TOKEN","Content-Type"))if(exchange.getRequestHeaders().getFirst(name)!=null)request.header(name,exchange.getRequestHeaders().getFirst(name));
                var response=client.send(request.method(exchange.getRequestMethod(),HttpRequest.BodyPublishers.ofByteArray(exchange.getRequestBody().readAllBytes())).build(),HttpResponse.BodyHandlers.ofByteArray());
                if(exchange.getRequestURI().getPath().endsWith("/complete") && response.statusCode()==200){completions++;return;}
                response.headers().allValues("set-cookie").forEach(c->exchange.getResponseHeaders().add("Set-Cookie",c));
                exchange.sendResponseHeaders(response.statusCode(),response.body().length);exchange.getResponseBody().write(response.body());
            }catch(InterruptedException interrupted){Thread.currentThread().interrupt();}finally{exchange.close();}});server.start();
        }
        String origin(){return "http://127.0.0.1:"+server.getAddress().getPort();}
        public void close(){server.stop(0);executor.shutdownNow();client.close();}
    }
}
