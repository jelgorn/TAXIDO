package eu.taxido.backend;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import com.sun.net.httpserver.HttpServer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Isolated loopback Google Routes contract stub; not a live Google smoke test. */
final class GoogleRoutesMock implements AutoCloseable {
    private final HttpServer server;
    private final java.util.concurrent.ExecutorService executor=Executors.newCachedThreadPool();
    private final ObjectMapper mapper=new ObjectMapper();
    final AtomicInteger calls=new AtomicInteger();
    final AtomicInteger upgrades=new AtomicInteger();
    final CopyOnWriteArrayList<JsonNode> requests=new CopyOnWriteArrayList<>();
    final CopyOnWriteArrayList<String> masks=new CopyOnWriteArrayList<>(),keys=new CopyOnWriteArrayList<>();
    final CopyOnWriteArrayList<String> requestLines=new CopyOnWriteArrayList<>();
    volatile Runnable beforeResponse=()->{};
    volatile String mode="OK";
    volatile long delayMillis;
    volatile int legMeters=1000;
    volatile Map<String,eu.taxido.backend.pricing.domain.RouteRequest.Point> placeLocations=Map.of();
    GoogleRoutesMock() {
        try {
            server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);server.setExecutor(executor);
            server.createContext("/directions/v2:computeRoutes",exchange->{
                int attempt=calls.incrementAndGet();
                try {
                    var input=mapper.readTree(exchange.getRequestBody().readAllBytes());requests.add(input);
                    requestLines.add(exchange.getRequestMethod()+" "+exchange.getProtocol());
                    if(exchange.getRequestHeaders().containsKey("Upgrade")) upgrades.incrementAndGet();
                    masks.add(exchange.getRequestHeaders().getFirst("X-Goog-FieldMask"));keys.add(exchange.getRequestHeaders().getFirst("X-Goog-Api-Key"));
                    beforeResponse.run();
                    if(mode.equals("DISCONNECT")) return;
                    if(delayMillis>0) Thread.sleep(delayMillis);
                    int status=200;String body;
                    switch(mode) {
                        case "HTTP503"->{status=503;body="{}";}
                        case "RETRY"->{if(attempt==1) {status=503;body="{}";} else body=success(input);}
                        case "HTTP429"->{status=429;body="{}";}
                        case "HTTP403"->{status=403;body="{}";}
                        case "HTTP400"->{status=400;body="{}";}
                        case "REDIRECT"->{status=302;exchange.getResponseHeaders().set("Location","http://169.254.169.254/latest/meta-data/");body="{}";}
                        case "JSON"->body="{malformed";
                        case "DUPLICATE"->body=success(input).replaceFirst("\\{\"routes\"", "{\"routes\":[],\"routes\"");
                        case "TRAILING"->body=success(input)+"{}";
                        case "FALLBACK"->body=success(input).replaceFirst("\\{\"routes\"", "{\"fallbackInfo\":{},\"routes\"");
                        case "OVERSIZE"->body="x".repeat(300000);
                        case "EMPTY"->body="{}";
                        case "NO_ROUTE"->body="{\"routes\":[]}";
                        default->body=success(input);
                    }
                    byte[] bytes=body.getBytes(StandardCharsets.UTF_8);exchange.getResponseHeaders().set("Content-Type",mode.equals("HTML")?"text/html":"application/json");
                    if(mode.equals("ENCODING")) exchange.getResponseHeaders().set("Content-Encoding","gzip");
                    exchange.sendResponseHeaders(status,bytes.length);
                    if(mode.equals("BODY_TIMEOUT")) Thread.sleep(1000);
                    exchange.getResponseBody().write(bytes);
                } catch(UnknownPlace invalid) {
                    exchange.getResponseHeaders().set("Content-Type","application/json");
                    exchange.sendResponseHeaders(400,-1);
                } catch(InterruptedException interrupted) {Thread.currentThread().interrupt();}
                catch(IOException cancelled) { /* Expected cancellation in timeout/size tests. */ }
                finally {exchange.close();}
            });server.start();
        } catch(IOException failure) {throw new IllegalStateException(failure);}
    }
    void configure(org.springframework.test.context.DynamicPropertyRegistry registry,java.nio.file.Path coverage) {
        registry.add("taxido.pricing.routing.provider",()->"GOOGLE");
        registry.add("taxido.pricing.google-routes.endpoint",this::endpoint);
        registry.add("taxido.pricing.google-routes.isolated-test",()->true);
        registry.add("taxido.pricing.google-routes.api-key",()->"isolated-test-server-key-no-access");
        registry.add("taxido.pricing.google-routes.coverage-file",()->coverage.toString());
        registry.add("taxido.pricing.google-routes.requests-per-minute",()->600);
    }
    String endpoint() {return "http://127.0.0.1:"+server.getAddress().getPort()+"/directions/v2:computeRoutes";}
    void reset() {calls.set(0);upgrades.set(0);requests.clear();requestLines.clear();masks.clear();keys.clear();mode="OK";delayMillis=0;legMeters=1000;placeLocations=Map.of();beforeResponse=()->{};}
    private JsonNode location(JsonNode waypoint) {
        if(!waypoint.has("placeId")) return waypoint.get("location");
        var point=placeLocations.get(waypoint.get("placeId").asString());
        if(point==null) throw new UnknownPlace();
        return mapper.valueToTree(Map.of("latLng",Map.of("latitude",point.latitude(),"longitude",point.longitude())));
    }
    private static final class UnknownPlace extends RuntimeException { }
    private String success(JsonNode input) {
        var points=new ArrayList<JsonNode>();points.add(location(input.get("origin")));
        input.get("intermediates").forEach(p->points.add(location(p)));points.add(location(input.get("destination")));
        var legs=new ArrayList<Map<String,Object>>();
        for(int i=1;i<points.size();i++) {
            var start=mapper.readTree(points.get(i-1).toString());var end=mapper.readTree(points.get(i).toString());
            if(mode.equals("SNAP") || (mode.equals("STOP_SNAP") && i==1 && points.size()>2)) {
                ((tools.jackson.databind.node.ObjectNode)end.get("latLng")).put("longitude",19);
            }
            if(mode.equals("ORDER")) {var swap=start;start=end;end=swap;}
            if(mode.equals("INVALID_LOCATION")) ((tools.jackson.databind.node.ObjectNode)end.get("latLng")).put("latitude",91);
            if(mode.equals("BOUNDARY")) ((tools.jackson.databind.node.ObjectNode)start.get("latLng")).put("latitude",48);
            if(mode.equals("PRECISION")) ((tools.jackson.databind.node.ObjectNode)start.get("latLng")).put("latitude",new java.math.BigDecimal("48.100000001"));
            var leg=new HashMap<String,Object>();leg.put("distanceMeters",legMeters);leg.put("duration",mode.equals("FRACTION")?"60.123456789s":"60s");
            leg.put("startLocation",start);leg.put("endLocation",end);
            if(mode.equals("MISSING_LOCATION")) leg.remove("endLocation");
            if(mode.equals("ZERO_LEG")) leg.put("distanceMeters",0);
            legs.add(leg);
        }
        var route=new HashMap<String,Object>();route.put("distanceMeters",legMeters*(points.size()-1));
        route.put("duration",mode.equals("FRACTION")?new java.math.BigDecimal("60.123456789").multiply(java.math.BigDecimal.valueOf(points.size()-1)).toPlainString()+"s":60*(points.size()-1)+"s");
        route.put("legs",legs);
        var encoded=new StringBuilder();long lat=0,lng=0;
        for(var point:points) {
            long nextLat=Math.round(point.get("latLng").get("latitude").asDouble()*100000);
            long nextLng=Math.round(point.get("latLng").get("longitude").asDouble()*100000);
            encode(encoded,nextLat-lat);encode(encoded,nextLng-lng);lat=nextLat;lng=nextLng;
        }
        route.put("polyline",Map.of("encodedPolyline",encoded.toString()));
        if(mode.equals("POLYLINE_MISSING")) route.remove("polyline");
        if(mode.equals("POLYLINE_INVALID")) route.put("polyline",Map.of("encodedPolyline","~"));
        if(mode.equals("POLYLINE_WRONG_ROUTE")) route.put("polyline",Map.of("encodedPolyline","_p~iF~ps|U_ulLnnqC_mqNvxq`@"));
        switch(mode) {
            case "ZERO"->route.put("distanceMeters",0);
            case "NEGATIVE"->route.put("distanceMeters",-1);
            case "STRING_METRIC"->route.put("distanceMeters","1000");
            case "DISTANCE_LIMIT"->route.put("distanceMeters",10000001);
            case "DURATION_LIMIT"->route.put("duration","604801s");
            case "DURATION_FORMAT"->route.put("duration","1e3s");
            case "DURATION_ZERO"->route.put("duration","0s");
            case "TOTAL"->route.put("distanceMeters",9000);
            case "TIME_TOTAL"->route.put("duration","9000s");
            case "LEGS"->legs.clear();
            case "MISSING_METRIC"->route.remove("duration");
        }
        return mapper.writeValueAsString(Map.of("routes",mode.equals("MULTIPLE")?List.of(route,route):List.of(route)));
    }
    private void encode(StringBuilder output,long delta) {
        long value=delta<0?~(delta<<1):delta<<1;
        while(value>=32) {output.append((char)((32|(value&31))+63));value>>=5;}
        output.append((char)(value+63));
    }
    public void close() {server.stop(0);executor.shutdownNow();}
}
