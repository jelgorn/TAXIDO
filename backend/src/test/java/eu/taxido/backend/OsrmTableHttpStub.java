package eu.taxido.backend;

import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import com.sun.net.httpserver.HttpServer;
import tools.jackson.databind.ObjectMapper;

/** Controlled Table transport only; never a real routing or payment receipt. */
final class OsrmTableHttpStub implements AutoCloseable {
    final HttpServer server;
    final java.util.concurrent.ExecutorService executor=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor();
    final List<String> requests=new CopyOnWriteArrayList<>();
    volatile String response;volatile int status=200;volatile long delayMillis;
    OsrmTableHttpStub() {
        try {
            server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);server.setExecutor(executor);
            server.createContext("/table/v1/driving/",exchange->{
                try {
                    requests.add(exchange.getRequestURI().toString());
                    if(delayMillis>0) Thread.sleep(delayMillis);
                    String body=response;
                    if(body==null) {
                        String[] coordinates=exchange.getRequestURI().getPath().substring("/table/v1/driving/".length()).split(";");
                        var points=java.util.Arrays.stream(coordinates).map(point->Map.of("location",java.util.Arrays.stream(point.split(",")).map(Double::valueOf).toList())).toList();
                        int n=points.size()-1;
                        body=new ObjectMapper().writeValueAsString(Map.of("code","Ok","sources",points.subList(0,n),"destinations",points.subList(n,n+1),
                                "durations",java.util.stream.IntStream.range(0,n).mapToObj(i->List.of(60+i)).toList(),
                                "distances",java.util.stream.IntStream.range(0,n).mapToObj(i->List.of(500.5+i)).toList()));
                    }
                    exchange.getResponseHeaders().set("Content-Type","application/json");
                    exchange.getResponseHeaders().set("Location","http://169.254.169.254/");
                    byte[] bytes=body.getBytes(java.nio.charset.StandardCharsets.UTF_8);exchange.sendResponseHeaders(status,bytes.length);exchange.getResponseBody().write(bytes);
                } catch(InterruptedException interrupted) {Thread.currentThread().interrupt();}
                catch(java.io.IOException closed) { /* Expected on timeout or bounded-body cancellation. */ }
                finally {exchange.close();}
            });server.start();
        } catch(java.io.IOException failure) {throw new IllegalStateException(failure);}
    }
    String origin() {return "http://127.0.0.1:"+server.getAddress().getPort();}
    public void close() {server.stop(0);executor.shutdownNow();}
}
