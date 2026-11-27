package eu.taxido.backend;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Strict HTTP v1 contract stub. Stores synthetic routing only in memory; never prints requests. */
final class FcmHttpStub implements AutoCloseable {
    static final String DRIVER_PROJECT="md01-isolated", CUSTOMER_PROJECT="customer-push-isolated";
    final HttpServer server;
    final java.util.concurrent.ExecutorService executor=Executors.newVirtualThreadPerTaskExecutor();
    final ObjectMapper mapper=new ObjectMapper();
    final List<JsonNode> requests=new CopyOnWriteArrayList<>();
    volatile int status=200;
    volatile String error="UNREGISTERED",retryAfter="";
    volatile long delay;
    FcmHttpStub() throws Exception {
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);server.setExecutor(executor);
        bind(DRIVER_PROJECT,"eu.taxido.mobile.debug");
        bind(CUSTOMER_PROJECT,"eu.taxido.customer.debug");
        server.start();
    }
    private void bind(String project,String app) {
        server.createContext("/v1/projects/"+project+"/messages:send",exchange->{
            try {
                if(!exchange.getRequestMethod().equals("POST") || !"Bearer isolated-synthetic-oauth".equals(exchange.getRequestHeaders().getFirst("Authorization"))) throw new IllegalArgumentException("Invalid fixture auth");
                var root=mapper.readTree(exchange.getRequestBody().readNBytes(16385));var message=root.get("message");
                if(root.size()!=1 || message==null || message.size()!=3 || !message.has("fid") || message.has("notification")) throw new IllegalArgumentException("Invalid message contract");
                var data=message.get("data");
                String event=data.get("eventType").asString();
                boolean offer=event.equals("OFFER_AVAILABLE") || event.equals("OFFER_UNAVAILABLE");
                boolean customer=app.equals("eu.taxido.customer.debug");
                boolean allowed=customer?Set.of("ASSIGNED","ARRIVED","IN_PROGRESS","COMPLETED","CANCELLED","ABORTED","EXPIRED","CAPTURED","VOIDED").contains(event):
                        offer || Set.of("DRIVER_RIDE_COMPLETED","DRIVER_RIDE_ABORTED").contains(event);
                var keys=Set.of("eventType","version","eventId",offer?"offerId":"bookingId","contextId","expiresAt","applicationId","environment");
                if(!allowed || data.size()!=keys.size() || keys.stream().anyMatch(key->!data.has(key))
                        || !data.get("version").asString().equals("1") || !app.equals(data.get("applicationId").asString())
                        || !"test".equals(data.get("environment").asString())) throw new IllegalArgumentException("Invalid payload");
                var android=message.get("android");long ttl=Long.parseLong(android.get("ttl").asString().replace("s",""));
                if(ttl<=0 || ttl>java.time.Duration.between(Instant.now(),Instant.parse(data.get("expiresAt").asString())).toSeconds()+1
                        || !android.get("priority").asString().equals(customer || event.equals("OFFER_AVAILABLE")?"HIGH":"NORMAL")
                        || !android.get("restricted_package_name").asString().equals(app)) throw new IllegalArgumentException("Invalid Android contract");
                requests.add(root);
                if(delay>0) Thread.sleep(delay);
                Object result=status==200?Map.of("name","projects/"+project+"/messages/accepted"):
                        Map.of("error",Map.of("status",error,"details",List.of(Map.of("@type","type.googleapis.com/google.firebase.fcm.v1.FcmError","errorCode",error))));
                byte[] body=mapper.writeValueAsBytes(result);exchange.getResponseHeaders().set("Content-Type","application/json");
                if(!retryAfter.isEmpty()) exchange.getResponseHeaders().set("Retry-After",retryAfter);
                exchange.sendResponseHeaders(status,body.length);exchange.getResponseBody().write(body);
            } catch(Exception invalid) {exchange.close();} finally {exchange.close();}
        });
    }
    String endpoint() {return endpoint(DRIVER_PROJECT);}
    String customerEndpoint() {return endpoint(CUSTOMER_PROJECT);}
    private String endpoint(String project) {return "http://127.0.0.1:"+server.getAddress().getPort()+"/v1/projects/"+project+"/messages:send";}
    public void close() {server.stop(0);executor.shutdownNow();}
}
