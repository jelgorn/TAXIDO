package eu.taxido.backend.payments.infrastructure;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.mock.env.MockEnvironment;
import tools.jackson.databind.ObjectMapper;

/** Counts requests actually received by a loopback provider, including lost responses. */
public final class GoPayRecoveryHttpFixture implements AutoCloseable {
    private static final long PAYMENT_ID=3000000001L;
    private final HttpServer server;
    private final java.util.concurrent.ExecutorService exchanges=Executors.newVirtualThreadPerTaskExecutor();
    private final GoPayPaymentGateway.Transport transport=GoPayPaymentGateway.liveTransport();
    private final ObjectMapper json=new ObjectMapper();
    private final Map<String,AtomicInteger> calls=new ConcurrentHashMap<>();
    private final GoPayPaymentGateway gateway;
    private volatile String order;
    private volatile long cents;
    public volatile String state="AUTHORIZED";
    public volatile String lostResponse;
    public volatile boolean rejectToken;
    /** The provider answers every payment request with 503 and performs nothing. */
    public volatile boolean outage;
    public volatile StatusGate statusGate;
    public volatile StatusGate captureGate;
    public record StatusGate(CountDownLatch entered,CountDownLatch release) {
        void await() throws IOException {
            entered.countDown();
            try {
                if(!release.await(6,TimeUnit.SECONDS))throw new IOException("STATUS fixture gate timed out");
            } catch(InterruptedException stopped) {
                Thread.currentThread().interrupt();
                throw new IOException("STATUS fixture gate interrupted",stopped);
            }
        }
    }

    public GoPayRecoveryHttpFixture() throws IOException {
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/api/",this::respond);
        server.setExecutor(exchanges);
        server.start();
        var env=new MockEnvironment().withProperty("taxido.payments.gopay.enabled","true")
                .withProperty("taxido.payments.gopay.v3-preauthorization-confirmed","true")
                .withProperty("taxido.payments.gopay.sandbox.goid","1234567890")
                .withProperty("taxido.payments.gopay.sandbox.client-id","loopback")
                .withProperty("taxido.payments.gopay.sandbox.client-secret","fixture")
                .withProperty("taxido.payments.gopay.return-url","https://taxido.example/return")
                .withProperty("taxido.payments.gopay.notification-url","https://taxido.example/notify");
        gateway=gateway(new GoPayConfiguration(env),json);
    }

    public GoPayPaymentGateway gateway(GoPayConfiguration configuration,ObjectMapper mapper) {
        return new GoPayPaymentGateway(configuration,mapper,request->transport.send(
                new GoPayPaymentGateway.Request(URI.create("http://127.0.0.1:"+server.getAddress().getPort()+request.uri().getPath()),
                        request.method(),request.timeout(),request.contentType(),request.authorization(),request.body())));
    }

    public long paymentId() {return PAYMENT_ID;}
    public GoPayPaymentGateway gateway() {return gateway;}
    public int count(String operation) {
        var count=calls.get(operation);
        return count==null?0:count.get();
    }
    public int mutations() {return count("CREATE")+count("CAPTURE")+count("VOID")+count("REFUND");}
    private void countCall(String operation) {calls.computeIfAbsent(operation,unused->new AtomicInteger()).incrementAndGet();}

    private void respond(HttpExchange exchange) throws IOException {
        try(exchange) {
            String path=exchange.getRequestURI().getPath();
            byte[] request=exchange.getRequestBody().readAllBytes();
            if(path.equals("/api/oauth2/token") && exchange.getRequestMethod().equals("POST")) {
                countCall("TOKEN");
                reply(exchange,rejectToken?503:200,"{\"access_token\":\"fixture-token\",\"token_type\":\"bearer\",\"expires_in\":1800}");
            } else if(path.equals("/api/payments/payment") && exchange.getRequestMethod().equals("POST")) {
                countCall("CREATE");
                var input=json.readTree(request);
                order=input.path("order_number").asString();cents=input.path("amount").asLong();
                if(!"CREATE".equals(lostResponse))reply(exchange,200,payment(PAYMENT_ID,"CREATED"));
            } else {
                if(outage) {countCall("OUTAGE");reply(exchange,503,"{}");return;}
                var parts=path.split("/");
                long id=Long.parseLong(parts[4]);
                if(exchange.getRequestMethod().equals("GET")) {
                    countCall("STATUS");
                    String observed=state;
                    var gate=statusGate;
                    if(gate!=null)gate.await();
                    if(id==PAYMENT_ID+1)reply(exchange,200,payment(id,"AUTHORIZED").replace(order,"99999999-9999-9999-9999-999999999999"));
                    else reply(exchange,id==PAYMENT_ID && order!=null?200:404,payment(id,observed));
                } else {
                    String kind=switch(parts[5]) {case "capture"->"CAPTURE";case "void-authorization"->"VOID";case "refund"->"REFUND";default->throw new IllegalArgumentException(path);};
                    countCall(kind);
                    if(id!=PAYMENT_ID || order==null) {
                        reply(exchange,404,"{}");
                        return;
                    }
                    state=switch(kind) {case "CAPTURE"->"PAID";case "VOID"->"CANCELED";default->"REFUNDED";};
                    var gate=captureGate;
                    if(kind.equals("CAPTURE") && gate!=null)gate.await();
                    if(!kind.equals(lostResponse))reply(exchange,200,"{\"id\":"+id+",\"result\":\"ACCEPTED\"}");
                }
            }
        }
    }

    private String payment(long id,String paymentState) {
        return """
                {"id":%d,"order_number":"%s","amount":%d,"currency":"EUR","state":"%s","target":{"type":"ACCOUNT","goid":1234567890},
                 "gw_url":"https://gw.sandbox.gopay.com/gw/v3/checkout?token=loopback"}
                """.formatted(id,order,cents,paymentState);
    }
    private static void reply(HttpExchange exchange,int status,String body) throws IOException {
        byte[] bytes=body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status,bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    @Override public void close() {
        server.stop(0);
        exchanges.close();
        transport.close();
    }
}
