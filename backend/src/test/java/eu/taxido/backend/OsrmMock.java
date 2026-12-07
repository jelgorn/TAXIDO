package eu.taxido.backend;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import com.sun.net.httpserver.HttpServer;
import tools.jackson.databind.ObjectMapper;

/** Loopback-only HTTP provider fixture; never compiled into the application artifact. */
final class OsrmMock implements AutoCloseable {
    private final HttpServer server;
    private final java.util.concurrent.ExecutorService executor=Executors.newCachedThreadPool();
    final AtomicInteger calls=new AtomicInteger();
    final CopyOnWriteArrayList<String> paths=new CopyOnWriteArrayList<>();
    volatile String mode="OK";
    volatile long delayMillis;
    volatile long legDistanceMeters=1000;
    OsrmMock() {
        try {
            server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);server.setExecutor(executor);
            server.createContext("/",exchange->{
                calls.incrementAndGet();paths.add(exchange.getRequestURI().toString());
                try {
                    if(delayMillis>0) Thread.sleep(delayMillis);
                    int status=200;String body;
                    switch(mode) {
                        case "HTTP400_NO_ROUTE"->{status=400;body="{\"code\":\"NoRoute\"}";}
                        case "HTTP200_NO_ROUTE"->body="{\"code\":\"NoRoute\"}";
                        case "NO_SEGMENT"->{status=400;body="{\"code\":\"NoSegment\"}";}
                        case "HTTP400"->{status=400;body="{\"code\":\"InvalidQuery\"}";}
                        case "HTTP404"->{status=404;body="{}";}
                        case "HTTP503"->{status=503;body="{}";}
                        case "RETRY"->{if(calls.get()==1) {status=503;body="{}";} else body=success(exchange.getRequestURI().getPath());}
                        case "REDIRECT"->{status=302;exchange.getResponseHeaders().set("Location","http://169.254.169.254/latest/meta-data/");body="{}";}
                        case "RATE_LIMIT"->{status=429;body="{}";}
                        case "JSON"->body="{malformed";
                        case "DUPLICATE_CODE"->body=success(exchange.getRequestURI().getPath()).replace("\"code\":\"Ok\"","\"code\":\"InvalidQuery\",\"code\":\"Ok\"");
                        case "TRAILING_JSON"->body=success(exchange.getRequestURI().getPath())+" {}";
                        case "MISSING_METRIC"->body=success(exchange.getRequestURI().getPath()).replace("\"duration\"", "\"absentDuration\"");
                        case "NON_FINITE"->body=success(exchange.getRequestURI().getPath()).replace("\"duration\":60", "\"duration\":NaN");
                        case "OVERSIZE"->body="x".repeat(300000);
                        case "NO_ROUTES"->body="{\"code\":\"Ok\",\"routes\":[],\"waypoints\":[]}";
                        default->body=success(exchange.getRequestURI().getPath());
                    }
                    byte[] bytes=body.getBytes(StandardCharsets.UTF_8);exchange.getResponseHeaders().set("Content-Type",mode.equals("HTML")?"text/html":"application/json");
                    exchange.sendResponseHeaders(status,bytes.length);
                    if(mode.equals("BODY_TIMEOUT")) Thread.sleep(1000);
                    exchange.getResponseBody().write(bytes);
                } catch(InterruptedException interrupted) {Thread.currentThread().interrupt();}
                catch(IOException disconnected) { /* Expected for cancelled timeout/size-limit tests. */ }
                finally {exchange.close();}
            });server.start();
        } catch(IOException failed) {throw new IllegalStateException(failed);}
    }
    String origin() {return "http://127.0.0.1:"+server.getAddress().getPort();}
    void reset() {calls.set(0);paths.clear();mode="OK";delayMillis=0;legDistanceMeters=1000;}
    private String success(String path) {
        var raw=path.substring(path.lastIndexOf('/')+1).split(";");var waypoints=new ArrayList<Map<String,Object>>();
        for(String coordinate:raw) {
            var parts=coordinate.split(",");
            var lon=new java.math.BigDecimal(parts[0]);var lat=new java.math.BigDecimal(parts[1]);
            if(mode.equals("SNAP")) lon=lon.add(java.math.BigDecimal.ONE);
            waypoints.add(Map.of("location",java.util.List.of(lon,lat),"distance",new java.math.BigDecimal("0.123456")));
        }
        if(mode.equals("WAYPOINTS")) java.util.Collections.reverse(waypoints);
        var legs=new ArrayList<Map<String,Object>>();
        for(int i=1;i<raw.length;i++) legs.add(Map.of("distance",legDistanceMeters,"duration",60));
        Object distance=mode.equals("ZERO")?0:mode.equals("NEGATIVE")?-1:mode.equals("STRING_METRIC")?"1000":legDistanceMeters*(raw.length-1);
        Object duration=mode.equals("DURATION")?0:60*(raw.length-1);
        if(mode.equals("LEGS")) legs.clear();
        return new ObjectMapper().writeValueAsString(Map.of("code","Ok","routes",java.util.List.of(Map.of("distance",distance,"duration",duration,"legs",legs)),"waypoints",waypoints));
    }
    public void close() {server.stop(0);executor.shutdownNow();}
}
