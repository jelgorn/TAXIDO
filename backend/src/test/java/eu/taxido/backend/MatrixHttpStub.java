package eu.taxido.backend;

import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import com.sun.net.httpserver.HttpServer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Contract-shaped localhost Matrix response; never contacts Google. All coordinates are synthetic. */
public final class MatrixHttpStub implements AutoCloseable {
    private final HttpServer server;
    private final java.util.concurrent.ExecutorService executor=Executors.newVirtualThreadPerTaskExecutor();
    private final ObjectMapper mapper=new ObjectMapper();
    public final AtomicInteger calls=new AtomicInteger();
    public final AtomicInteger upgradeRequests=new AtomicInteger();
    public final List<String> requestLines=new CopyOnWriteArrayList<>();
    public final List<JsonNode> requests=new CopyOnWriteArrayList<>();
    public final List<String> masks=new CopyOnWriteArrayList<>();
    public volatile String response;
    public volatile int status=200;
    public volatile boolean disconnect;
    public volatile long delayMillis;
    public volatile String contentType="application/json",encoding="identity";
    public volatile Runnable beforeResponse=()->{};
    public MatrixHttpStub() {
        try {
            server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);server.setExecutor(executor);
            server.createContext("/distanceMatrix/v2:computeRouteMatrix",exchange->{
                try {
                    calls.incrementAndGet();var request=mapper.readTree(exchange.getRequestBody().readAllBytes());requests.add(request);
                    requestLines.add(exchange.getRequestMethod()+" "+exchange.getProtocol());
                    if(exchange.getRequestHeaders().containsKey("Upgrade")) upgradeRequests.incrementAndGet();
                    masks.add(exchange.getRequestHeaders().getFirst("X-Goog-FieldMask"));beforeResponse.run();
                    if(disconnect) return;
                    if(delayMillis>0) Thread.sleep(delayMillis);
                    String body=response;
                    if(body==null) {
                        var elements=new ArrayList<Map<String,Object>>();
                        for(int i=request.get("origins").size()-1;i>=0;i--) elements.add(Map.of("originIndex",i,"destinationIndex",0,"status",Map.of(),
                                "condition","ROUTE_EXISTS","distanceMeters",i==0?3000:1500,"duration",i==0?"300s":"90s"));
                        body=mapper.writeValueAsString(elements);
                    }
                    exchange.getResponseHeaders().set("Content-Type",contentType);exchange.getResponseHeaders().set("Content-Encoding",encoding);
                    exchange.getResponseHeaders().set("Location","http://169.254.169.254/latest/meta-data/");
                    byte[] bytes=body.getBytes(java.nio.charset.StandardCharsets.UTF_8);exchange.sendResponseHeaders(status,bytes.length);exchange.getResponseBody().write(bytes);
                } catch(InterruptedException interrupted) {Thread.currentThread().interrupt();}
                catch(java.io.IOException closed) { /* Timeout/size cancellation is expected. */ }
                finally {exchange.close();}
            });server.start();
        } catch(java.io.IOException failure) {throw new IllegalStateException(failure);}
    }
    public String endpoint() {return "http://127.0.0.1:"+server.getAddress().getPort()+"/distanceMatrix/v2:computeRouteMatrix";}
    public void close() {server.stop(0);executor.shutdownNow();}
}
