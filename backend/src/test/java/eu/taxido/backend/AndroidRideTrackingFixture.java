package eu.taxido.backend;

import com.sun.net.httpserver.HttpExchange;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import eu.taxido.backend.identity.infrastructure.TokenSecrets;

/** Test-classpath only. Real V27/runtime-role HTTP, disposable identities and transport fault controls. */
final class AndroidRideTrackingFixture extends AndroidActiveRideDeviceFixture {
    @TestConfiguration(proxyBeanMethods=false)
    static class Configuration { @Bean static SqlCounter sqlCounter() { return new SqlCounter(); } }
    final SqlCounter queries;
    final AtomicInteger ridePuts=new AtomicInteger(),acceptedPuts=new AtomicInteger(),refreshes=new AtomicInteger(),lostPuts=new AtomicInteger(),providerCalls=new AtomicInteger();
    final AtomicInteger businessPosts=new AtomicInteger();
    final AtomicBoolean holdRefresh=new AtomicBoolean(),losePut=new AtomicBoolean();
    volatile CountDownLatch refreshHeld=new CountDownLatch(1),releaseRefresh=new CountDownLatch(1);
    volatile String lastBearer,lastBody;
    volatile UUID offer;

    AndroidRideTrackingFixture(int apiPort,int controlPort) throws Exception {
        super(apiPort,controlPort,"d1",Configuration.class,
            "--taxido.dispatch.automatic.worker-enabled=false","--taxido.bookings.search.worker-enabled=false",
            "--taxido.dispatch.offers.worker-enabled=false","--taxido.tracking.location.cleanup-enabled=false",
            "--taxido.pricing.google-routes.requests-per-minute=120");
        queries=env.app.getBean(SqlCounter.class);
        driver.client().call("PATCH","/drivers/me/presence",Map.of("online",true),200);
    }
    @Override void forward(HttpExchange exchange) {
        try {
            String path=exchange.getRequestURI().getPath(),method=exchange.getRequestMethod();
            boolean ride=method.equals("PUT") && path.matches("/api/v1/drivers/me/bookings/[0-9a-f-]+/location");
            if(method.equals("POST") && (path.startsWith("/api/v1/drivers/me/bookings/") || path.matches("/api/v1/drivers/me/offers/[0-9a-f-]+/accept"))) businessPosts.incrementAndGet();
            int routes=env.routing.calls.get(),matrices=matrix.calls.get();
            byte[] body=exchange.getRequestBody().readNBytes(65537);require(body.length<=65536);
            if(ride) {
                require(exchange.getRequestHeaders().getFirst("Idempotency-Key")==null);
                require(env.mapper.convertValue(env.mapper.readTree(body),Map.class).keySet().equals(Set.of("latitude","longitude","accuracyMeters","observedAt")));
                ridePuts.incrementAndGet();lastBearer=exchange.getRequestHeaders().getFirst("Authorization");
            }
            var request=HttpRequest.newBuilder(URI.create(env.origin+exchange.getRequestURI())).timeout(Duration.ofSeconds(20));
            for(String header:List.of("Authorization","Content-Type","Accept","Cache-Control","Cookie","X-XSRF-TOKEN","Idempotency-Key")) {
                String value=exchange.getRequestHeaders().getFirst(header);if(value!=null) request.header(header,value);
            }
            var response=env.http.send(request.method(method,body.length==0?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofByteArray(body)).build(),HttpResponse.BodyHandlers.ofByteArray());
            if(ride) {
                providerCalls.addAndGet(env.routing.calls.get()-routes+matrix.calls.get()-matrices);
                if(response.statusCode()==200) {acceptedPuts.incrementAndGet();lastBody=new String(body,java.nio.charset.StandardCharsets.UTF_8);}
                if(response.statusCode()==200 && losePut.compareAndSet(true,false)) {lostPuts.incrementAndGet();return;}
            }
            if(method.equals("POST") && path.equals("/api/v1/auth/refresh")) {
                refreshes.incrementAndGet();
                if(response.statusCode()==200 && holdRefresh.compareAndSet(true,false)) {
                    refreshHeld.countDown();require(releaseRefresh.await(20,TimeUnit.SECONDS));
                }
            }
            response.headers().map().forEach((key,values)->{if(!Set.of("content-length","transfer-encoding","connection").contains(key.toLowerCase())) exchange.getResponseHeaders().put(key,values);});
            exchange.sendResponseHeaders(response.statusCode(),response.statusCode()==204?-1:response.body().length);
            if(response.statusCode()!=204) exchange.getResponseBody().write(response.body());
        } catch(Exception|AssertionError failure) { /* Faults never expose credentials/GPS in transport errors. */ }
        finally {exchange.close();}
    }
    String writePath() {return "/drivers/me/bookings/"+current+"/location";}
    String readPath() {return "/bookings/"+current+"/driver-location";}
    HttpResponse<String> bearer(String method,String path,String body,String bearer) throws Exception {
        var request=HttpRequest.newBuilder(URI.create(env.origin+"/api/v1"+path)).timeout(Duration.ofSeconds(20));
        if(bearer!=null) request.header("Authorization",bearer);
        if(body!=null) request.header("Content-Type","application/json");
        return env.http.send(request.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(body)).build(),HttpResponse.BodyHandlers.ofString());
    }
    void assertSource() {
        byte[] hash=env.app.getBean(TokenSecrets.class).hash(lastBearer.substring(7));
        require(count("ride_current_location l JOIN taxido.identity_session s ON s.id=l.source_session_id","l.booking_id=? AND s.token_hash=? AND s.revoked_at IS NULL",current,hash)==1);
    }
    @Override Object operation(String path) throws Exception {
        return switch(path) {
            case "/i26/book" -> {
                current=book(customerA);
                offer=UUID.fromString(admin.call("POST","/admin/dispatch/offers",Map.of("bookingId",current,"driverId",driver.id()),201).get("offerId").asString());
                yield Map.of("bookingId",current,"offerId",offer,"driverId",driver.id(),"vehicleId",driver.vehicle());
            }
            case "/i26/point" -> {
                var point=customerA.call("GET",readPath(),null,200);
                var expected=env.mapper.readTree(lastBody);
                require(point.get("latitude").asDouble()==expected.get("latitude").asDouble() && point.get("longitude").asDouble()==expected.get("longitude").asDouble());
                require(Instant.parse(point.get("expiresAt").asString()).isAfter(Instant.now()));assertSource();
                customerB.call("GET",readPath(),null,404);other.client().call("PUT",writePath(),env.mapper.readTree(lastBody),404);
                evidence.put("androidSpringCustomerSourceSession","PASS");yield Map.of("verified",true);
            }
            case "/i26/no-point" -> {customerA.call("GET",readPath(),null,204);yield Map.of("verified",true);}
            case "/i26/expire-access" -> {
                byte[] hash=env.app.getBean(TokenSecrets.class).hash(lastBearer.substring(7));
                require(env.sql.update("UPDATE taxido.identity_session SET expires_at=clock_timestamp()-interval '1 microsecond' WHERE token_hash=?",hash)==1);
                customerA.call("GET",readPath(),null,204);
                holdRefresh.set(true);refreshHeld=new CountDownLatch(1);releaseRefresh=new CountDownLatch(1);
                yield Map.of("expired",true);
            }
            case "/i26/refresh-held" -> {require(refreshHeld.await(15,TimeUnit.SECONDS));customerA.call("GET",readPath(),null,204);yield Map.of("held",true);}
            case "/i26/release-refresh" -> {releaseRefresh.countDown();yield Map.of("released",true);}
            case "/i26/lose-put" -> {losePut.set(true);yield Map.of("armed",true);}
            case "/i26/duplicate-order-limit" -> {
                var first=bearer("PUT",writePath(),lastBody,lastBearer);require(first.statusCode()==200);
                String version=env.sql.queryForObject("SELECT xmin::text||':'||ctid::text FROM taxido.ride_current_location WHERE booking_id=?",String.class,current);
                require(bearer("PUT",writePath(),lastBody,lastBearer).statusCode()==200);
                require(version.equals(env.sql.queryForObject("SELECT xmin::text||':'||ctid::text FROM taxido.ride_current_location WHERE booking_id=?",String.class,current)));
                var sample=new LinkedHashMap<String,Object>(env.mapper.readValue(lastBody,Map.class));
                Instant observed=Instant.parse(sample.get("observedAt").toString());sample.put("observedAt",observed.minusMillis(1).toString());
                require(bearer("PUT",writePath(),env.mapper.writeValueAsString(sample),lastBearer).statusCode()==409);
                sample.put("observedAt",Instant.now().toString());require(bearer("PUT",writePath(),env.mapper.writeValueAsString(sample),lastBearer).statusCode()==429);
                yield Map.of("duplicate",true,"outOfOrder",true,"rateLimited",true);
            }
            case "/i26/terminal" -> {customerA.call("GET",readPath(),null,409);require(bearer("PUT",writePath(),lastBody,lastBearer).statusCode()==409);yield Map.of("verified",true);}
            case "/i26/abort" -> {admin.call("POST","/admin/bookings/"+current+"/abort",Map.of("reasonCode","DRIVER_UNAVAILABLE"),200,UUID.randomUUID().toString());customerA.call("GET",readPath(),null,409);yield Map.of("verified",true);}
            case "/i26/revoked" -> {require(bearer("GET","/drivers/me/active-booking",null,lastBearer).statusCode()==401);customerA.call("GET",readPath(),null,204);yield Map.of("verified",true);}
            case "/i26/reset-budget" -> {queries.reset();yield Map.of("reset",true);}
            case "/i26/results" -> {
                require(providerCalls.get()==0);
                yield Map.of("ridePuts",ridePuts.get(),"acceptedPuts",acceptedPuts.get(),"refreshes",refreshes.get(),"lostPuts",lostPuts.get(),"trackingProviderCalls",providerCalls.get(),"businessPosts",businessPosts.get(),"sql",queries.snapshot(),"evidence",evidence);
            }
            default -> super.operation(path);
        };
    }
    @Override public void close() {if(releaseRefresh!=null) releaseRefresh.countDown();super.close();}
    public static void main(String[] args) throws Exception {
        if(!"yes".equals(System.getenv("TAXIDO_I26_INT01"))) throw new IllegalStateException("Explicit isolated I26 integration opt-in required");
        Path directory=Path.of("../.cache/i26-int01"),ready=directory.resolve("device-fixture.json");Files.createDirectories(directory);
        try(var fixture=new AndroidRideTrackingFixture(18130,18131)) {
            Files.writeString(ready,fixture.env.mapper.writeValueAsString(Map.of("customerEmail",fixture.customerA.call("GET","/web/auth/me",null,200).get("email").asString(),"email",fixture.driver.email(),"otherEmail",fixture.other.email(),"password",fixture.env.password,"controlKey",fixture.controlKey)));
            Runtime.getRuntime().addShutdownHook(new Thread(fixture.stop::countDown));
            System.out.println("ISOLATED_I26_INT01_READY");fixture.stop.await(60,TimeUnit.MINUTES);
            Files.writeString(directory.resolve("server-results.json"),fixture.env.mapper.writeValueAsString(fixture.operation("/i26/results")));
        } finally {Files.deleteIfExists(ready);}
    }
}
