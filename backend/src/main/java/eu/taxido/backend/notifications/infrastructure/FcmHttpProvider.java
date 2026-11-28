package eu.taxido.backend.notifications.infrastructure;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.concurrent.*;
import java.util.function.Supplier;
import eu.taxido.backend.notifications.application.PushProvider;
import eu.taxido.backend.notifications.application.PushSettings;
import eu.taxido.backend.notifications.application.PushEventType;
import tools.jackson.databind.ObjectMapper;

/** HTTP v1, fixed TLS endpoint, ADC OAuth scope; no SDK-internal retry or raw error logging. */
public final class FcmHttpProvider implements PushProvider,AutoCloseable {
    private final Map<String,URI> routes;
    private final Duration timeout;
    private final Supplier<String> accessToken;
    private final HttpClient http;
    private final ObjectMapper mapper=new ObjectMapper();
    private final ExecutorService execution;
    private final Object admission=new Object();
    private FutureTask<Result> active;
    public FcmHttpProvider(PushSettings settings) throws java.io.IOException {
        this(routes(settings),settings.timeout(),credentials(),executor());
    }
    private static Map<String,URI> routes(PushSettings settings) {
        var routes=new HashMap<String,URI>();
        routes.put(settings.applicationId(),endpoint(settings.projectId()));
        if(!settings.customerProjectId().isEmpty()) routes.put(settings.customerApplicationId(),endpoint(settings.customerProjectId()));
        return routes;
    }
    private static URI endpoint(String project) {
        return URI.create("https://fcm.googleapis.com/v1/projects/"+project+"/messages:send");
    }
    // Package-private seam: test sources alone can supply loopback HTTP and synthetic OAuth.
    FcmHttpProvider(URI endpoint,String applicationId,Duration timeout,Supplier<String> accessToken) {
        this(Map.of(applicationId,endpoint),timeout,accessToken,executor());
    }
    FcmHttpProvider(URI endpoint,String applicationId,Duration timeout,Supplier<String> accessToken,ExecutorService execution) {
        this(Map.of(applicationId,endpoint),timeout,accessToken,execution);
    }
    FcmHttpProvider(Map<String,URI> routes,Duration timeout,Supplier<String> accessToken) {
        this(routes,timeout,accessToken,executor());
    }
    private FcmHttpProvider(Map<String,URI> routes,Duration timeout,Supplier<String> accessToken,ExecutorService execution) {
        this.routes=Map.copyOf(routes);this.timeout=timeout;this.accessToken=accessToken;
        this.execution=execution;
        http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).followRedirects(HttpClient.Redirect.NEVER).build();
    }
    private static ExecutorService executor() {
        // This slot bridges worker handoff after completion; active still bounds unfinished attempts to one.
        return new ThreadPoolExecutor(1,1,0,TimeUnit.SECONDS,new ArrayBlockingQueue<>(1),r->{var t=new Thread(r,"push-provider");t.setDaemon(true);return t;});
    }
    private static Supplier<String> credentials() throws java.io.IOException {
        var credentials=com.google.auth.oauth2.GoogleCredentials.getApplicationDefault().createScoped("https://www.googleapis.com/auth/firebase.messaging");
        return ()->{try {credentials.refreshIfExpired();return credentials.getAccessToken().getTokenValue();}
            catch(java.io.IOException unavailable) {throw new CredentialUnavailable();}};
    }
    @Override public Result send(String token,Map<String,String> data,Duration ttl) {
        if(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()) throw new IllegalStateException("FCM cannot run in a DB transaction");
        var app=data.getOrDefault("applicationId","");
        var endpoint=routes.get(app);
        PushEventType event;
        try {event=PushEventType.valueOf(data.getOrDefault("eventType",""));}
        catch(IllegalArgumentException invalid) {return result(Outcome.INVALID_PAYLOAD);}
        if(ttl.toSeconds()<1 || endpoint==null || event.customer()!=app.startsWith("eu.taxido.customer"))
            return result(Outcome.INVALID_PAYLOAD);
        Duration limit=timeout.compareTo(ttl)<0?timeout:ttl;
        FutureTask<Result> pending;
        synchronized(admission) {
            // Cancellation completes a Future before its attempt stops; keep that slot until run exits.
            if(active!=null && (!active.isDone() || active.isCancelled())) return result(Outcome.UNAVAILABLE);
            pending=new FutureTask<Result>(()->attempt(endpoint,app,event,token,data,ttl,limit)) {
                @Override public void run() {try {super.run();} finally {release(this);}}
            };
            active=pending;
        }
        try {execution.execute(pending);}
        catch(RejectedExecutionException busy) {release(pending);return result(Outcome.UNAVAILABLE);}
        try {return pending.get(limit.toNanos(),TimeUnit.NANOSECONDS);}
        catch(InterruptedException interrupted) {Thread.currentThread().interrupt();return result(Outcome.UNKNOWN);}
        catch(TimeoutException unknown) {return result(Outcome.UNKNOWN);}
        catch(CancellationException cancelled) {return result(Outcome.UNKNOWN);}
        catch(ExecutionException failure) {return result(failure.getCause() instanceof CredentialUnavailable?Outcome.CREDENTIAL_FAILURE:Outcome.UNKNOWN);}
        finally {if(!pending.isDone()) pending.cancel(true);}
    }
    private void release(FutureTask<Result> task) {synchronized(admission) {if(active==task) active=null;}}
    private Result attempt(URI endpoint,String app,PushEventType event,String token,Map<String,String> data,Duration ttl,Duration limit) throws Exception {
        long start=System.nanoTime();String credential=accessToken.get();
        long remaining=limit.toNanos()-(System.nanoTime()-start);
        long seconds=Math.min(ttl.toSeconds(),Duration.between(Instant.now(),Instant.parse(data.get("expiresAt"))).toSeconds());
        if(Thread.currentThread().isInterrupted() || remaining<=0 || seconds<1) return result(Outcome.UNKNOWN);
        byte[] body=mapper.writeValueAsBytes(Map.of("message",Map.of("fid",token,"data",data,
                "android",Map.of("priority",event.visible()?"HIGH":"NORMAL","ttl",seconds+"s","restricted_package_name",app))));
        var request=HttpRequest.newBuilder(endpoint).timeout(Duration.ofNanos(remaining)).header("Authorization","Bearer "+credential)
                .header("Content-Type","application/json").header("Accept","application/json").POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
        var future=http.sendAsync(request,info->new LimitedBody());
        try {
            var response=future.get(remaining,TimeUnit.NANOSECONDS);
            int status=response.statusCode();
            if(status==200) {
                var name=mapper.readTree(response.body()).path("name").asString("");
                return result(name.startsWith("projects/") && name.contains("/messages/")?Outcome.ACCEPTED:Outcome.UNKNOWN);
            }
            if(status==401 || status==403) return result(Outcome.CREDENTIAL_FAILURE);
            if(status==429) return new Result(Outcome.QUOTA,retryAfter(response));
            if(status>=500) return new Result(Outcome.UNAVAILABLE,retryAfter(response));
            if(status==404) {
                var details=mapper.readTree(response.body()).path("error").path("details");
                if(details.isArray()) for(var detail:details) if(detail.path("@type").asString("").equals("type.googleapis.com/google.firebase.fcm.v1.FcmError")
                        && detail.path("errorCode").asString("").equals("UNREGISTERED")) return result(Outcome.UNREGISTERED);
            }
            // INVALID_ARGUMENT can describe payload errors: never revoke from a generic 400.
            return result(Outcome.INVALID_PAYLOAD);
        } finally {if(!future.isDone()) future.cancel(true);}
    }
    private Duration retryAfter(HttpResponse<?> response) {
        String value=response.headers().firstValue("Retry-After").orElse("");
        try {return Duration.ofSeconds(Math.max(0,Math.min(86400,Long.parseLong(value))));}
        catch(NumberFormatException invalid) {
            try {return Duration.ofSeconds(Math.max(0,Math.min(86400,Duration.between(Instant.now(),ZonedDateTime.parse(value,DateTimeFormatter.RFC_1123_DATE_TIME).toInstant()).toSeconds())));}
            catch(java.time.DateTimeException ignored) {return Duration.ZERO;}
        }
    }
    private Result result(Outcome outcome) {return new Result(outcome,Duration.ZERO);}
    private static final class CredentialUnavailable extends RuntimeException { }
    private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final CompletableFuture<byte[]> result=new CompletableFuture<>();
        private final ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        private Flow.Subscription subscription;
        public CompletionStage<byte[]> getBody() {return result;}
        public void onSubscribe(Flow.Subscription subscription) {this.subscription=subscription;subscription.request(1);}
        public void onNext(List<ByteBuffer> buffers) {
            for(var buffer:buffers) {
                if(bytes.size()+buffer.remaining()>16384) {subscription.cancel();result.completeExceptionally(new java.io.IOException("Provider response limit"));return;}
                byte[] part=new byte[buffer.remaining()];buffer.get(part);bytes.writeBytes(part);
            }
            subscription.request(1);
        }
        public void onError(Throwable error) {result.completeExceptionally(new java.io.IOException("Provider unavailable"));}
        public void onComplete() {result.complete(bytes.toByteArray());}
    }
    @Override public void close() {
        for(var task:execution.shutdownNow()) {
            ((Future<?>)task).cancel(false);
            task.run(); // A cancelled handoff still needs its admission cleanup, without provider I/O.
        }
        http.shutdownNow();
    }
}
