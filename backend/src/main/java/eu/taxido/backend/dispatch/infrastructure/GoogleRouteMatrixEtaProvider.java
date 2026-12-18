package eu.taxido.backend.dispatch.infrastructure;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import eu.taxido.backend.bookings.application.DispatchPickup;
import eu.taxido.backend.dispatch.application.AutomaticDispatchClaim;
import eu.taxido.backend.dispatch.application.AutomaticDispatchCoordination;
import eu.taxido.backend.dispatch.application.AutomaticDispatchSettings;
import eu.taxido.backend.dispatch.application.DispatchException;
import eu.taxido.backend.dispatch.application.DriverPickupEtaProvider;
import eu.taxido.backend.pricing.application.GoogleCallBudget;
import eu.taxido.backend.pricing.application.GoogleUsageBudget;
import eu.taxido.backend.pricing.application.GoogleUsageTelemetry;
import static eu.taxido.backend.pricing.application.GoogleUsageTelemetry.Unit.MATRIX_ELEMENT;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.TransactionException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Compute Route Matrix REST adapter. No fare quotes, fallback, payload logging or external calls under DB locks. */
public final class GoogleRouteMatrixEtaProvider implements DriverPickupEtaProvider,AutoCloseable {
    public static final String ENDPOINT="https://routes.googleapis.com/distanceMatrix/v2:computeRouteMatrix";
    public static final String FIELD_MASK="originIndex,destinationIndex,status,condition,distanceMeters,duration,fallbackInfo";
    private final AutomaticDispatchSettings settings;
    private final Clock clock;
    private final ObjectMapper mapper;
    private final MeterRegistry metrics;
    private final HttpClient client;
    private final URI endpoint;
    private final Semaphore permits;
    private final EtaProviderGuard guard;
    private final GoogleUsageBudget usage;
    private final GoogleUsageTelemetry telemetry;
    private final boolean localDevelopment;

    public GoogleRouteMatrixEtaProvider(AutomaticDispatchSettings settings,Clock clock,ObjectMapper mapper,GoogleCallBudget budget,
            MeterRegistry metrics,GoogleUsageBudget usage,GoogleUsageTelemetry telemetry) {
        this(settings,clock,mapper,budget,metrics,usage,telemetry,false);
    }
    GoogleRouteMatrixEtaProvider(AutomaticDispatchSettings settings,Clock clock,ObjectMapper mapper,GoogleCallBudget budget,
            MeterRegistry metrics,GoogleUsageBudget usage,GoogleUsageTelemetry telemetry,boolean localDevelopment) {
        this.localDevelopment=localDevelopment;
        this.settings=settings;this.clock=clock;this.metrics=metrics;this.usage=usage;this.telemetry=telemetry;
        var factory=mapper.tokenStreamFactory().rebuild().enable(tools.jackson.core.StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                .streamReadConstraints(tools.jackson.core.StreamReadConstraints.builder().maxNestingDepth(16).maxNumberLength(32).maxStringLength(settings.maxResponseBytes()).build()).build();
        this.mapper=new ObjectMapper(factory).rebuild().enable(tools.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
        endpoint=endpoint(settings);
        if(settings.apiKey()==null || !settings.apiKey().matches("[A-Za-z0-9_-]{20,200}")) throw new IllegalArgumentException("A restricted server Matrix key is required");
        permits=new Semaphore(settings.concurrentRequests());guard=new EtaProviderGuard(settings,localDevelopment?null:budget,clock);
        // HTTP/2 can replay a refused stream outside the per-attempt reservation.
        client=HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(settings.connectTimeout()).followRedirects(HttpClient.Redirect.NEVER)
                .proxy(new ProxySelector() {
                    public List<Proxy> select(URI uri) {return List.of(Proxy.NO_PROXY);}
                    public void connectFailed(URI uri,SocketAddress address,IOException failure) { }
                }).build();
    }
    @Override public boolean dispatchEnabled() {return localDevelopment || usage.matrixConfigured();}
    public EtaBatch estimate(DispatchPickup pickup,List<LocationSnapshot> candidates,Instant deadline) {
        return rejected("claim",Outcome.PROVIDER_DISABLED);
    }
    @Override public EtaBatch estimate(DispatchPickup pickup,List<LocationSnapshot> candidates,Instant deadline,AttemptBudget budget) {
        return rejected("claim",Outcome.PROVIDER_DISABLED);
    }
    @Override public EtaBatch estimateClaimed(DispatchPickup pickup,List<LocationSnapshot> candidates,Instant deadline,
            AutomaticDispatchClaim claim,AutomaticDispatchCoordination coordination) {
        if(!dispatchEnabled()) return rejected("disabled",Outcome.PROVIDER_DISABLED);
        if(pickup==null || claim==null || !pickup.bookingId().equals(claim.bookingId())) return rejected("claim",Outcome.PROVIDER_DISABLED);
        if(pickup==null || deadline==null || candidates==null || candidates.isEmpty() || candidates.size()>settings.candidates()
                || candidates.stream().map(LocationSnapshot::driverId).distinct().count()!=candidates.size()) throw new IllegalArgumentException("Invalid ETA batch");
        if(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()) throw new IllegalStateException("ETA HTTP must run outside a DB transaction");
        candidates=List.copyOf(candidates);
        Instant now=clock.instant(),end=min(deadline,now.plus(settings.roundDeadline()));
        if(pickup.searchDeadline()!=null) end=min(end,pickup.searchDeadline());
        for(var candidate:candidates) {
            if(!coordinate(candidate.latitude(),90) || !coordinate(candidate.longitude(),180) || !Double.isFinite(candidate.accuracyMeters())
                    || candidate.accuracyMeters()<=0 || candidate.observedAt()==null || candidate.receivedAt()==null
                    || candidate.expiresAt()==null || !now.isBefore(candidate.expiresAt())) return failed(Outcome.STALE_SNAPSHOT);
        }
        if(!now.isBefore(end)) return rejected("deadline",Outcome.TIMEOUT);
        if(!permits.tryAcquire()) return rejected("concurrency",Outcome.BUDGET_EXHAUSTED);
        EtaProviderGuard.Permit circuit=EtaProviderGuard.Permit.DENIED;Boolean outage=null;long started=System.nanoTime();
        long hardEnd=started+Duration.between(now,end).toNanos();
        try {
            circuit=guard.circuitPermit();if(circuit==EtaProviderGuard.Permit.DENIED) return rejected("circuit",Outcome.PROVIDER_FAILURE);
            var origins=candidates.stream().map(c->waypoint(c.latitude(),c.longitude())).toList();
            var destinations=List.of(waypoint(pickup.latitude().doubleValue(),pickup.longitude().doubleValue()));
            int elements=Math.multiplyExact(origins.size(),destinations.size());
            byte[] body=mapper.writeValueAsBytes(Map.of("origins",origins,"destinations",destinations,
                    "travelMode","DRIVE","routingPreference",settings.routingPreference()));
            for(int attempt=0;attempt<=settings.retries();attempt++) {
                long left=Math.min(hardEnd-System.nanoTime(),Duration.between(clock.instant(),end).toNanos());
                if(left<TimeUnit.MILLISECONDS.toNanos(50)) return rejected("deadline",Outcome.TIMEOUT);
                if(!guard.budget(pickup,elements,attempt==0)) return rejected("local_limit",Outcome.BUDGET_EXHAUSTED);
                try {
                    if(localDevelopment && !usage.matrixConfigured()) {
                        if(!coordination.canSendLocalMatrix(claim)) return rejected("dispatch_fence",Outcome.STALE_SNAPSHOT);
                    } else {
                        var reservation=coordination.reserveEta(claim,elements,attempt==0);
                        if(!reservation.allowed()) return rejected("dispatch_admission",Outcome.BUDGET_EXHAUSTED);
                        if(!coordination.canSendGoogle(claim,reservation.billingMonth())) return rejected("dispatch_fence",Outcome.STALE_SNAPSHOT);
                    }
                } catch(GoogleUsageBudget.Exhausted exhausted) {
                    return rejected("usage_limit",Outcome.BUDGET_EXHAUSTED);
                } catch(GoogleUsageBudget.PolicyMismatch mismatch) {
                    return rejected("policy_mismatch",Outcome.PROVIDER_FAILURE);
                } catch(DispatchException fenced) {
                    return rejected("claim",Outcome.STALE_SNAPSHOT);
                } catch(DataAccessException | TransactionException unavailable) {
                    return rejected("storage",Outcome.PROVIDER_FAILURE);
                }
                left=Math.min(hardEnd-System.nanoTime(),Duration.between(clock.instant(),end).toNanos());
                if(left<TimeUnit.MILLISECONDS.toNanos(50)) return rejected("deadline",Outcome.TIMEOUT);
                metrics.counter("taxido.dispatch.eta.requests").increment();metrics.counter("taxido.dispatch.eta.elements").increment(elements);
                Outcome failure;
                try {
                    var timeout=Duration.ofNanos(Math.min(left,settings.responseTimeout().toNanos()));
                    var response=telemetry.attempt(MATRIX_ELEMENT,attempt,elements,()->send(body,timeout),
                            error->error instanceof ProviderFailure failed && failed.outcome==Outcome.TIMEOUT?"timeout":"transport");
                    int status=response.statusCode();
                    if(status==429) {outage=true;return failed(Outcome.BUDGET_EXHAUSTED);}
                    if(status==500 || status==502 || status==503 || status==504) {failure=Outcome.PROVIDER_FAILURE;}
                    else if(status!=200) {outage=true;return failed(Outcome.PROVIDER_FAILURE);}
                    else {
                        String type=response.headers().firstValue("content-type").orElse("").split(";",2)[0].strip();
                        if(!type.equalsIgnoreCase("application/json") || !response.headers().firstValue("content-encoding").orElse("identity").equalsIgnoreCase("identity")) throw new InvalidResponse();
                        var batch=parse(response.body(),pickup,candidates);outage=batch.results().stream().anyMatch(e->e.outcome()==Outcome.PROVIDER_FAILURE);
                        if(System.nanoTime()>=hardEnd || !clock.instant().isBefore(end)) return failed(Outcome.TIMEOUT);
                        return batch;
                    }
                } catch(InvalidResponse invalid) {outage=true;return failed(Outcome.PROVIDER_FAILURE);}
                catch(ProviderFailure failed) {failure=failed.outcome;}
                outage=true;
                if(attempt==settings.retries() || Thread.currentThread().isInterrupted()) return failed(failure);
            }
            return failed(Outcome.PROVIDER_FAILURE);
        } finally {
            if(circuit!=EtaProviderGuard.Permit.DENIED) guard.circuitResult(circuit,outage);permits.release();
            metrics.timer("taxido.dispatch.eta.duration").record(System.nanoTime()-started,TimeUnit.NANOSECONDS);
        }
    }
    private EtaBatch rejected(String reason,Outcome outcome) {
        telemetry.rejected(MATRIX_ELEMENT,reason);
        return failed(outcome);
    }
    private HttpResponse<byte[]> send(byte[] body,Duration timeout) {
        var subscriber=new AtomicReference<LimitedBody>();
        var request=HttpRequest.newBuilder(endpoint).timeout(timeout).header("Content-Type","application/json")
                .header("Accept","application/json").header("Accept-Encoding","identity").header("X-Goog-Api-Key",settings.apiKey())
                .header("X-Goog-FieldMask",FIELD_MASK).POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
        var pending=client.sendAsync(request,info->{var limited=new LimitedBody(settings.maxResponseBytes());subscriber.set(limited);return limited;});
        try {return pending.get(timeout.toNanos(),TimeUnit.NANOSECONDS);}
        catch(java.util.concurrent.TimeoutException timeoutFailure) {throw new ProviderFailure(Outcome.TIMEOUT);}
        catch(InterruptedException interrupted) {Thread.currentThread().interrupt();throw new ProviderFailure(Outcome.TRANSPORT_FAILURE);}
        catch(java.util.concurrent.ExecutionException failure) {
            if(failure.getCause() instanceof java.net.http.HttpTimeoutException) throw new ProviderFailure(Outcome.TIMEOUT);
            if(failure.getCause() instanceof IOException) throw new ProviderFailure(Outcome.TRANSPORT_FAILURE);
            throw new InvalidResponse();
        } finally {if(!pending.isDone()) {pending.cancel(true);var current=subscriber.get();if(current!=null) current.cancel();}}
    }
    private EtaBatch parse(byte[] bytes,DispatchPickup pickup,List<LocationSnapshot> origins) {
        try {
            JsonNode array=mapper.readTree(bytes);
            if(array==null || !array.isArray() || array.size()>origins.size()) throw new InvalidResponse();
            var results=new Eta[origins.size()];Instant computed=clock.instant();
            for(var element:array) {
                int origin=index(element.get("originIndex"),origins.size()),destination=index(element.get("destinationIndex"),1);
                if(destination!=0 || results[origin]!=null) throw new InvalidResponse();
                var status=element.get("status");if(status==null || !status.isObject()) throw new InvalidResponse();
                var code=status.get("code");if(code!=null && (!code.isIntegralNumber() || !code.canConvertToInt() || code.intValue()<0)) throw new InvalidResponse();
                String condition=element.path("condition").asString("");
                Outcome outcome=code!=null && code.intValue()!=0?Outcome.PROVIDER_FAILURE:
                        condition.equals("ROUTE_NOT_FOUND")?Outcome.NO_ROUTE:condition.equals("ROUTE_EXISTS")?Outcome.SUCCESS:Outcome.PROVIDER_FAILURE;
                BigDecimal seconds=null;long meters=-1;
                var location=origins.get(origin);
                if(outcome==Outcome.SUCCESS) {
                    if(element.has("fallbackInfo")) throw new InvalidResponse();
                    var distance=element.get("distanceMeters");var duration=element.get("duration");
                    if((distance!=null && (!distance.isIntegralNumber() || !distance.canConvertToLong() || distance.longValue()<0 || distance.longValue()>10000000))
                            || duration==null || !duration.isString() || !duration.asString().matches("[0-9]{1,6}(?:\\.[0-9]{1,9})?s")) throw new InvalidResponse();
                    // Google can omit a default-valued distance; the zero route checks still apply.
                    meters=distance==null?0:distance.longValue();
                    String raw=duration.asString();seconds=new BigDecimal(raw.substring(0,raw.length()-1));
                    if(seconds.compareTo(new BigDecimal("604800"))>0) throw new InvalidResponse();
                    // ROUTE_EXISTS plus exact identical coordinates is the only permitted zero route.
                    boolean same=Double.compare(location.latitude(),pickup.latitude().doubleValue())==0 && Double.compare(location.longitude(),pickup.longitude().doubleValue())==0;
                    if((meters==0 || seconds.signum()==0) && !(same && meters==0 && seconds.signum()==0)) throw new InvalidResponse();
                }
                Instant valid=min(location.expiresAt(),computed.plus(settings.etaTtl()));
                if(pickup.searchDeadline()!=null) valid=min(valid,pickup.searchDeadline());
                results[origin]=new Eta(pickup,location,"GOOGLE_MATRIX_"+settings.routingPreference(),outcome,seconds,meters,computed,valid);
            }
            var complete=new ArrayList<Eta>();
            for(int i=0;i<results.length;i++) complete.add(results[i]==null?new Eta(pickup,origins.get(i),"GOOGLE_MATRIX",Outcome.PROVIDER_FAILURE,null,-1,computed,computed):results[i]);
            for(var result:complete) metrics.counter("taxido.dispatch.eta.results","outcome",result.outcome().name()).increment();
            return new EtaBatch(complete.stream().allMatch(e->e.outcome()==Outcome.SUCCESS)?Outcome.SUCCESS:
                    complete.stream().anyMatch(e->e.outcome()==Outcome.SUCCESS)?Outcome.PARTIAL_FAILURE:
                    complete.stream().allMatch(e->e.outcome()==Outcome.NO_ROUTE)?Outcome.NO_ROUTE:Outcome.PROVIDER_FAILURE,complete);
        } catch(InvalidResponse invalid) {throw invalid;} catch(RuntimeException malformed) {throw new InvalidResponse();}
    }
    private int index(JsonNode value,int size) {if(value==null || !value.isIntegralNumber() || !value.canConvertToInt() || value.intValue()<0 || value.intValue()>=size) throw new InvalidResponse();return value.intValue();}
    private Map<String,Object> waypoint(double lat,double lng) {return Map.of("waypoint",Map.of("location",Map.of("latLng",Map.of("latitude",lat,"longitude",lng))));}
    private boolean coordinate(double value,int max) {return Double.isFinite(value) && Math.abs(value)<=max;}
    private static Instant min(Instant a,Instant b) {return a.isBefore(b)?a:b;}
    private EtaBatch failed(Outcome outcome) {metrics.counter("taxido.dispatch.eta.results","outcome",outcome.name()).increment();return new EtaBatch(outcome,List.of());}
    private static URI endpoint(AutomaticDispatchSettings settings) {
        try {
            var uri=URI.create(settings.endpoint());if(!settings.isolatedTest() && ENDPOINT.equals(settings.endpoint())) return uri;
            if(settings.isolatedTest() && "http".equals(uri.getScheme()) && "127.0.0.1".equals(uri.getHost()) && uri.getPort()>0 && uri.getPort()<=65535
                    && uri.getUserInfo()==null && uri.getRawQuery()==null && uri.getRawFragment()==null && "/distanceMatrix/v2:computeRouteMatrix".equals(uri.getRawPath())) return uri;
        } catch(RuntimeException invalid) { /* Never disclose configuration or credentials. */ }
        throw new IllegalArgumentException("Matrix requires the approved HTTPS endpoint or isolated loopback test endpoint");
    }
    public void close() {client.close();}
    private static final class InvalidResponse extends RuntimeException { }
    private static final class ProviderFailure extends RuntimeException {final Outcome outcome;ProviderFailure(Outcome outcome) {this.outcome=outcome;}}
    private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final int maximum;private final ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        private final CompletableFuture<byte[]> result=new CompletableFuture<>();private Flow.Subscription subscription;
        LimitedBody(int maximum) {this.maximum=maximum;}
        public CompletionStage<byte[]> getBody() {return result;}
        public void onSubscribe(Flow.Subscription subscription) {this.subscription=subscription;subscription.request(1);}
        public void onNext(List<ByteBuffer> buffers) {
            for(var buffer:buffers) {if(buffer.remaining()>maximum-bytes.size()) {cancel();result.completeExceptionally(new InvalidResponse());return;}
                var block=new byte[buffer.remaining()];buffer.get(block);bytes.writeBytes(block);}
            subscription.request(1);
        }
        public void onError(Throwable failure) {result.completeExceptionally(failure);}
        public void onComplete() {result.complete(bytes.toByteArray());}
        void cancel() {if(subscription!=null) subscription.cancel();}
    }
}
