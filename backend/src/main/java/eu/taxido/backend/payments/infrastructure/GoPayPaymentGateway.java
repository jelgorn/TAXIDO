package eu.taxido.backend.payments.infrastructure;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import jakarta.annotation.PreDestroy;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import eu.taxido.backend.payments.application.PaymentException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Wire boundary only: an operation receipt is never a financial settlement or a Booking authority. */
@Component
public class GoPayPaymentGateway {
    public enum State { CREATED, PAYMENT_METHOD_CHOSEN, AUTHORIZED, PAID, CANCELED, TIMEOUTED, REFUNDED, PARTIALLY_REFUNDED }
    public enum Result { ACCEPTED, FINISHED, FAILED }
    public enum Boundary { PROVIDER_TOKEN, PROVIDER_CREATE, PROVIDER_STATUS, CAPTURE, VOID, REFUND }
    public static final class BoundaryFailure extends PaymentException {
        private final Boundary boundary;
        private final Integer providerHttpStatus;

        private BoundaryFailure(Boundary boundary,Integer providerHttpStatus,PaymentException failure) {
            super(failure.status(),failure.code(),failure.getMessage());
            this.boundary=boundary;this.providerHttpStatus=providerHttpStatus;
        }
        public Boundary boundary() {return boundary;}
        public Integer providerHttpStatus() {return providerHttpStatus;}
    }
    public record Payment(String id,UUID order,long amountCents,String currency,State state,URI checkoutUrl) {
        @Override public String toString() {return "GoPayPayment[redacted]";}
    }
    public record Receipt(String id,Result result) { }
    record Response(int status,String body) {
        @Override public String toString() {return "GoPayResponse[redacted]";}
    }
    @FunctionalInterface interface Transport extends AutoCloseable {
        Response send(HttpRequest request) throws IOException,InterruptedException;
        @Override default void close() { }
    }
    private final GoPayConfiguration config;
    private final ObjectMapper json;
    private final Transport transport;

    @Autowired
    public GoPayPaymentGateway(GoPayConfiguration config,ObjectMapper json) {
        this(config,json,liveTransport());
    }
    // Package-private injection is for contract tests; runtime always constructs the real HTTP transport.
    GoPayPaymentGateway(GoPayConfiguration config,ObjectMapper json,Transport transport) {
        this.config=config;this.json=json;this.transport=transport;
    }
    static Transport liveTransport() {
        var client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).followRedirects(HttpClient.Redirect.NEVER).build();
        return new Transport() {
            @Override public Response send(HttpRequest request) throws IOException,InterruptedException {
                var response=client.sendAsync(request,info->boundedBody());
                try {
                    // Bound receipt of the body as well as the headers on Java 21.
                    var completed=response.get(request.timeout().orElseThrow().toNanos(),TimeUnit.NANOSECONDS);
                    return new Response(completed.statusCode(),completed.body());
                } catch(TimeoutException timeout) {
                    throw new HttpTimeoutException("GoPay HTTP exchange timed out");
                } catch(ExecutionException failure) {
                    throw new IOException("GoPay HTTP exchange failed",failure.getCause());
                } finally {
                    if(!response.isDone())response.cancel(true);
                }
            }
            @Override public void close() {client.shutdownNow();}
        };
    }
    @PreDestroy void close() {transport.close();}

    static HttpResponse.BodySubscriber<String> boundedBody() {
        return new HttpResponse.BodySubscriber<>() {
            private final java.util.concurrent.CompletableFuture<String> result=new java.util.concurrent.CompletableFuture<>();
            private final java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream();
            private java.util.concurrent.Flow.Subscription subscription;
            public java.util.concurrent.CompletionStage<String> getBody() {return result;}
            public void onSubscribe(java.util.concurrent.Flow.Subscription value) {subscription=value;value.request(1);}
            public void onNext(java.util.List<java.nio.ByteBuffer> chunks) {
                for(var chunk:chunks) {
                    if(chunk.remaining()>65536-bytes.size()) {subscription.cancel();result.completeExceptionally(new IOException("GoPay response exceeded limit"));return;}
                    byte[] data=new byte[chunk.remaining()];chunk.get(data);bytes.writeBytes(data);
                }
                subscription.request(1);
            }
            public void onError(Throwable failure) {result.completeExceptionally(failure);}
            public void onComplete() {result.complete(bytes.toString(StandardCharsets.UTF_8));}
        };
    }
    public Payment create(UUID order,long amountCents,String email) {
        requireAvailable();if(order==null || amountCents<=0)throw new IllegalArgumentException("Invalid GoPay order");
        if(email==null || email.length()>128 || !email.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+"))throw new IllegalArgumentException("Invalid GoPay payer contact");
        var body=Map.of("payer",Map.of("contact",Map.of("email",email),"default_payment_instrument","PAYMENT_CARD","allowed_payment_instruments",java.util.List.of("PAYMENT_CARD")),
                "target",Map.of("type","ACCOUNT","goid",Long.parseLong(config.goid)),"amount",amountCents,"currency","EUR",
                "order_number",order.toString(),"order_description","TAXIDO ride","preauthorization",true,
                "callback",Map.of("return_url",config.returnUrl.toString(),"notification_url",config.notificationUrl.toString()));
        return call(Boundary.PROVIDER_CREATE,"POST","/payments/payment",json.writeValueAsString(body),"application/json",
                response->payment(response,null,order,amountCents,true));
    }
    public Payment status(String id,UUID order,long amountCents) {
        requireAvailable();id=paymentId(id);
        if(order==null || amountCents<=0)throw new IllegalArgumentException("Invalid GoPay order");
        String paymentId=id;
        return call(Boundary.PROVIDER_STATUS,"GET","/payments/payment/"+id,"","application/x-www-form-urlencoded",
                response->payment(response,paymentId,order,amountCents,false));
    }
    /** Full capture uses the provider's original amount; the caller must validate a fresh status first. */
    public Receipt capture(String id) {return operation(id,Boundary.CAPTURE,"capture","");}
    public Receipt voidAuthorization(String id) {return operation(id,Boundary.VOID,"void-authorization","");}
    public Receipt refund(String id,long amountCents) {
        if(amountCents<=0)throw new IllegalArgumentException("Invalid GoPay refund amount");
        return operation(id,Boundary.REFUND,"refund","amount="+amountCents);
    }
    private Receipt operation(String id,Boundary boundary,String operation,String body) {
        requireAvailable();String paymentId=paymentId(id);
        return call(boundary,"POST","/payments/payment/"+paymentId+"/"+operation,body,"application/x-www-form-urlencoded",response->{
            if(!paymentId.equals(identifier(response.get("id"))))throw unavailable("GOPAY_RESPONSE_MISMATCH");
            try {return new Receipt(paymentId,Result.valueOf(text(response,"result")));}
            catch(IllegalArgumentException invalid) {throw unavailable("GOPAY_INVALID_RESPONSE");}
        });
    }
    private Payment payment(JsonNode node,String expectedId,UUID order,long cents,boolean requireCheckout) {
        String id=identifier(node.get("id"));
        JsonNode target=node.path("target");
        if(expectedId!=null && !expectedId.equals(id) || !order.toString().equals(text(node,"order_number"))
                || !"ACCOUNT".equals(text(target,"type")) || !config.goid.equals(identifier(target.get("goid")))
                || !node.path("amount").isIntegralNumber() || !node.path("amount").canConvertToLong() || node.path("amount").asLong()!=cents
                || !"EUR".equals(text(node,"currency")))throw unavailable("GOPAY_RESPONSE_MISMATCH");
        try {
            State state=State.valueOf(text(node,"state"));
            String url=text(node,"gw_url");
            URI checkout=url.isEmpty()?null:config.checkout(url);
            if(requireCheckout && checkout==null)throw unavailable("GOPAY_INVALID_RESPONSE");
            return new Payment(id,order,cents,"EUR",state,checkout);
        } catch(IllegalArgumentException invalid) {throw unavailable("GOPAY_INVALID_RESPONSE");}
    }
    private <T> T call(Boundary boundary,String method,String path,String body,String contentType,Function<JsonNode,T> decode) {
        requireAvailable();
        String basic=Base64.getEncoder().encodeToString((config.clientId+":"+config.clientSecret).getBytes(StandardCharsets.UTF_8));
        String access=exchange(Boundary.PROVIDER_TOKEN,
                request("POST","/oauth2/token","grant_type=client_credentials&scope=payment-all","application/x-www-form-urlencoded","Basic "+basic),false,token->{
            String value=text(token,"access_token");
            if(!"bearer".equalsIgnoreCase(text(token,"token_type")) || !value.matches("[A-Za-z0-9._~+/-]+=*")
                    || !token.path("expires_in").isIntegralNumber() || token.path("expires_in").asLong()<=0)throw unavailable("GOPAY_INVALID_RESPONSE");
            return value;
        });
        return exchange(boundary,request(method,path,body,contentType,"Bearer "+access),method.equals("GET"),decode);
    }
    private <T> T exchange(Boundary boundary,HttpRequest request,boolean safeRead,Function<JsonNode,T> decode) {
        Integer status=null;
        try {
            Response response=send(request,safeRead);
            status=response.status();
            if(status<200 || status>=300)throw unavailable(status==401 || status==403?"GOPAY_CREDENTIALS_REJECTED":"GOPAY_OUTCOME_UNKNOWN");
            return decode.apply(read(response));
        } catch(PaymentException failure) {
            throw new BoundaryFailure(boundary,status,failure);
        }
    }
    private HttpRequest request(String method,String path,String body,String contentType,String authorization) {
        return HttpRequest.newBuilder(URI.create(config.mode.baseUrl+path)).timeout(Duration.ofSeconds(8))
                .header("Accept","application/json").header("Content-Type",contentType).header("Authorization",authorization)
                .header("User-Agent","TAXIDO-GoPay-v3")
                .method(method,body.isEmpty()?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(body,StandardCharsets.UTF_8)).build();
    }
    private Response send(HttpRequest request,boolean safeRead) {
        for(int attempt=0;attempt<(safeRead?2:1);attempt++) {
            try {
                Response response=transport.send(request);
                if(safeRead && attempt==0 && response.status()>=500 && response.status()<=599)continue;
                return response;
            } catch(InterruptedException interrupted) {Thread.currentThread().interrupt();throw unavailable("GOPAY_OUTCOME_UNKNOWN");}
            catch(IOException failure) {if(!safeRead || attempt==1)throw unavailable("GOPAY_OUTCOME_UNKNOWN");}
        }
        throw unavailable("GOPAY_OUTCOME_UNKNOWN");
    }
    private JsonNode read(Response response) {
        try {
            if(response.body()==null || response.body().length()>65536)throw unavailable("GOPAY_INVALID_RESPONSE");
            JsonNode node=json.readTree(response.body());
            if(node==null || !node.isObject())throw unavailable("GOPAY_INVALID_RESPONSE");
            return node;
        } catch(tools.jackson.core.JacksonException invalid) {throw unavailable("GOPAY_INVALID_RESPONSE");}
    }
    private static String text(JsonNode node,String field) {return node.path(field).isString()?node.path(field).asString():"";}
    private static String identifier(JsonNode node) {
        if(node==null || !node.isIntegralNumber() || !node.canConvertToLong() || node.asLong()<=0)throw unavailable("GOPAY_INVALID_RESPONSE");
        return Long.toString(node.asLong());
    }
    private static String paymentId(String id) {
        if(id==null || !id.matches("[1-9][0-9]{0,18}"))throw new IllegalArgumentException("Invalid GoPay payment ID");
        try {if(Long.parseLong(id)<=0)throw new NumberFormatException();return id;}
        catch(NumberFormatException invalid) {throw new IllegalArgumentException("Invalid GoPay payment ID");}
    }
    private void requireAvailable() {
        if(TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("GoPay HTTP must run outside a database transaction");
        if(!config.enabled)throw unavailable("GOPAY_DISABLED");
    }
    private static PaymentException unavailable(String code) {return new PaymentException(HttpStatus.SERVICE_UNAVAILABLE,code,"GoPay operation requires provider reconciliation; details redacted.");}
}
