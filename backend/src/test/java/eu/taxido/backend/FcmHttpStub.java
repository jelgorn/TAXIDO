package eu.taxido.backend;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Strict HTTP v1 contract stub. Stores synthetic routing only in memory; never prints requests. */
final class FcmHttpStub implements AutoCloseable {
    final HttpServer server;
    final java.util.concurrent.ExecutorService executor=Executors.newVirtualThreadPerTaskExecutor();
    final ObjectMapper mapper=new ObjectMapper();
    final List<JsonNode> requests=new CopyOnWriteArrayList<>();
    volatile int status=200;
    volatile String error="UNREGISTERED",retryAfter="";
    volatile long delay;
    FcmHttpStub() throws Exception {
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);server.setExecutor(executor);
        server.createContext("/v1/projects/md01-isolated/messages:send",exchange->{
            try {
                if(!exchange.getRequestMethod().equals("POST") || !"Bearer isolated-synthetic-oauth".equals(exchange.getRequestHeaders().getFirst("Authorization"))) throw new IllegalArgumentException("Invalid fixture auth");
                var root=mapper.readTree(exchange.getRequestBody().readNBytes(16385));var message=root.get("message");
                if(root.size()!=1 || message==null || message.size()!=3 || !message.has("fid") || message.has("notification")) throw new IllegalArgumentException("Invalid message contract");
                var data=message.get("data");
                if(data.size()!=8 || !data.get("eventType").asString().equals("OFFER_AVAILABLE") || !data.get("version").asString().equals("1")) throw new IllegalArgumentException("Invalid payload");
                var android=message.get("android");long ttl=Long.parseLong(android.get("ttl").asString().replace("s",""));
                if(ttl<=0 || ttl>java.time.Duration.between(Instant.now(),Instant.parse(data.get("expiresAt").asString())).toSeconds()+1
                        || !android.get("priority").asString().equals("HIGH") || !android.get("restricted_package_name").asString().equals("eu.taxido.mobile.debug")) throw new IllegalArgumentException("Invalid Android contract");
                requests.add(root);
                if(delay>0) Thread.sleep(delay);
                Object result=status==200?Map.of("name","projects/md01-isolated/messages/accepted"):
                        Map.of("error",Map.of("status",error,"details",List.of(Map.of("@type","type.googleapis.com/google.firebase.fcm.v1.FcmError","errorCode",error))));
                byte[] body=mapper.writeValueAsBytes(result);exchange.getResponseHeaders().set("Content-Type","application/json");
                if(!retryAfter.isEmpty()) exchange.getResponseHeaders().set("Retry-After",retryAfter);
                exchange.sendResponseHeaders(status,body.length);exchange.getResponseBody().write(body);
            } catch(Exception invalid) {exchange.close();} finally {exchange.close();}
        });server.start();
    }
    String endpoint() {return "http://127.0.0.1:"+server.getAddress().getPort()+"/v1/projects/md01-isolated/messages:send";}
    public void close() {server.stop(0);executor.shutdownNow();}
}
