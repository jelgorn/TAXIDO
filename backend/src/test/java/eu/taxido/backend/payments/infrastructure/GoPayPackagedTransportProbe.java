package eu.taxido.backend.payments.infrastructure;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/** Entry point run with Spring Boot's loader and the production transport from the packaged JAR. */
public final class GoPayPackagedTransportProbe {
    public static void main(String[] args) throws Exception {
        require(GoPayPaymentGateway.class.getResource("GoPayPaymentGateway.class").toString().contains("BOOT-INF/classes"),
                "Production gateway must come from the packaged JAR");
        require(org.apache.hc.client5.http.impl.classic.HttpClients.class.getResource("HttpClients.class")
                .toString().contains("BOOT-INF/lib/httpclient5-"),"Apache client must come from the nested JAR");
        var counts=new java.util.concurrent.ConcurrentHashMap<String,AtomicInteger>();
        var release=new CountDownLatch(1);
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        try(var handlers=Executors.newVirtualThreadPerTaskExecutor();var transport=GoPayPaymentGateway.liveTransport()) {
            server.setExecutor(handlers);
            server.createContext("/",exchange->{
                try(exchange) {
                    if(!exchange.getRequestMethod().equals("POST"))throw new AssertionError("Expected POST");
                    exchange.getRequestBody().readAllBytes();
                    String path=exchange.getRequestURI().getPath();
                    counts.computeIfAbsent(path,unused->new AtomicInteger()).incrementAndGet();
                    switch(path) {
                        case "/lost" -> { }
                        case "/timeout" -> {
                            exchange.sendResponseHeaders(200,1);
                            try {release.await();}
                            catch(InterruptedException stopped) {Thread.currentThread().interrupt();}
                        }
                        case "/redirect" -> {
                            exchange.getResponseHeaders().set("Location","/duplicate");
                            exchange.sendResponseHeaders(307,-1);
                        }
                        case "/auth" -> {
                            exchange.getResponseHeaders().set("WWW-Authenticate","Basic realm=\"fixture\"");
                            exchange.sendResponseHeaders(401,-1);
                        }
                        default -> exchange.sendResponseHeaders(503,-1);
                    }
                }
            });
            server.start();
            int port=server.getAddress().getPort();
            try {
                expectIo(transport,request(port,"/lost",Duration.ofSeconds(3)),IOException.class);
                expectIo(transport,request(port,"/timeout",Duration.ofMillis(750)),HttpTimeoutException.class);
                require(transport.send(request(port,"/redirect",Duration.ofSeconds(3))).status()==307,"Redirect must be returned");
                require(transport.send(request(port,"/auth",Duration.ofSeconds(3))).status()==401,"Challenge must be returned");
                require(transport.send(request(port,"/unavailable",Duration.ofSeconds(3))).status()==503,"503 must be returned");
                int closedPort;
                try(var socket=new ServerSocket(0,1,java.net.InetAddress.getByName("127.0.0.1"))) {closedPort=socket.getLocalPort();}
                expectIo(transport,request(closedPort,"/connection-refused",Duration.ofSeconds(3)),IOException.class);
                for(String path:java.util.List.of("/lost","/timeout","/redirect","/auth","/unavailable"))
                    require(counts.containsKey(path) && counts.get(path).get()==1,"Exactly one wire POST required for "+path);
                require(counts.size()==5,"An unexpected replay path was reached");
            } finally {release.countDown();server.stop(0);}
        }
        System.out.println("GOPAY_PACKAGED_TRANSPORT_PASS lost=1 timeout=1 redirect=1 auth=1 http503=1 refused=0");
    }

    private static GoPayPaymentGateway.Request request(int port,String path,Duration timeout) {
        return new GoPayPaymentGateway.Request(URI.create("http://127.0.0.1:"+port+path),"POST",timeout,
                "application/x-www-form-urlencoded","Bearer fixture","amount=738");
    }
    private static void expectIo(GoPayPaymentGateway.Transport transport,GoPayPaymentGateway.Request request,
            Class<? extends IOException> type) throws InterruptedException {
        try {transport.send(request);}
        catch(IOException e) {require(type.isInstance(e),"Unexpected transport failure type");return;}
        throw new AssertionError("Expected transport failure");
    }
    private static void require(boolean condition,String message) {
        if(!condition)throw new AssertionError(message);
    }
}
