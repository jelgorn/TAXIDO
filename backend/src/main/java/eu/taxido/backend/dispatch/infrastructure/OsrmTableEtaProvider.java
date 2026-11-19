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
import eu.taxido.backend.dispatch.application.AutomaticDispatchSettings;
import eu.taxido.backend.dispatch.application.DriverPickupEtaProvider;
import io.micrometer.core.instrument.MeterRegistry;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Private OSRM Table ETA adapter. Fare routing and Google quotas remain independent. */
public final class OsrmTableEtaProvider implements DriverPickupEtaProvider,AutoCloseable {
    private final AutomaticDispatchSettings settings;
    private final OsrmDispatchSettings osrm;
    private final Clock clock;
    private final ObjectMapper mapper;
    private final MeterRegistry metrics;
    private final HttpClient client;
    private final URI endpoint;
    private final Semaphore permits;
    private final EtaProviderGuard guard;
    public OsrmTableEtaProvider(AutomaticDispatchSettings settings,OsrmDispatchSettings osrm,Clock clock,ObjectMapper mapper,MeterRegistry metrics) {
        this.settings=settings;this.osrm=osrm;this.clock=clock;this.metrics=metrics;
        var factory=mapper.tokenStreamFactory().rebuild().enable(tools.jackson.core.StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                .streamReadConstraints(tools.jackson.core.StreamReadConstraints.builder().maxNestingDepth(16).maxNumberLength(32).maxStringLength(settings.maxResponseBytes()).build()).build();
        this.mapper=new ObjectMapper(factory).rebuild().enable(tools.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
        endpoint=osrm.origin();
        permits=new Semaphore(settings.concurrentRequests());guard=new EtaProviderGuard(settings,null,clock);
        client=HttpClient.newBuilder().connectTimeout(settings.connectTimeout()).followRedirects(HttpClient.Redirect.NEVER)
                .proxy(new ProxySelector() {
                    public List<Proxy> select(URI uri) {return List.of(Proxy.NO_PROXY);}
                    public void connectFailed(URI uri,SocketAddress address,IOException failure) { }
                }).build();
    }
    public EtaBatch estimate(DispatchPickup pickup,List<LocationSnapshot> candidates,Instant deadline) {
        return estimate(pickup,candidates,deadline,(elements,round)->true);
    }
    public EtaBatch estimate(DispatchPickup pickup,List<LocationSnapshot> candidates,Instant deadline,AttemptBudget budget) {
        if(pickup==null || deadline==null || candidates==null || candidates.isEmpty() || candidates.size()>settings.candidates()
                || candidates.stream().map(LocationSnapshot::driverId).distinct().count()!=candidates.size()) throw new IllegalArgumentException("Invalid ETA batch");
        if(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()) throw new IllegalStateException("ETA HTTP must run outside a DB transaction");
        candidates=List.copyOf(candidates);
        if(pickup.latitude()==null || pickup.longitude()==null || !coordinate(pickup.latitude().doubleValue(),90)
                || !coordinate(pickup.longitude().doubleValue(),180)) throw new IllegalArgumentException("Invalid pickup coordinates");
        Instant now=clock.instant(),end=min(deadline,now.plus(settings.roundDeadline()));
        if(pickup.searchDeadline()!=null) end=min(end,pickup.searchDeadline());
        for(var candidate:candidates) {
            if(!coordinate(candidate.latitude(),90) || !coordinate(candidate.longitude(),180) || !Double.isFinite(candidate.accuracyMeters())
                    || candidate.accuracyMeters()<=0 || candidate.observedAt()==null || candidate.receivedAt()==null
                    || candidate.expiresAt()==null || !now.isBefore(candidate.expiresAt())) return failed(Outcome.STALE_SNAPSHOT);
        }
        if(!now.isBefore(end)) return failed(Outcome.TIMEOUT);
        if(!permits.tryAcquire()) return failed(Outcome.BUDGET_EXHAUSTED);
        EtaProviderGuard.Permit circuit=EtaProviderGuard.Permit.DENIED;Boolean outage=null;long started=System.nanoTime();
        long hardEnd=started+Duration.between(now,end).toNanos();
        try {
            circuit=guard.circuitPermit();if(circuit==EtaProviderGuard.Permit.DENIED) return failed(Outcome.PROVIDER_FAILURE);
            String coordinates=candidates.stream().map(c->Double.toString(c.longitude())+","+Double.toString(c.latitude()))
                    .collect(java.util.stream.Collectors.joining(";"))+";"+pickup.longitude().toPlainString()+","+pickup.latitude().toPlainString();
            String sources=java.util.stream.IntStream.range(0,candidates.size()).mapToObj(Integer::toString).collect(java.util.stream.Collectors.joining(";"));
            URI url=endpoint.resolve("/table/v1/driving/"+coordinates+"?sources="+sources+"&destinations="+candidates.size()+"&annotations=duration,distance&generate_hints=false");
            for(int attempt=0;attempt<=settings.retries();attempt++) {
                long left=Math.min(hardEnd-System.nanoTime(),Duration.between(clock.instant(),end).toNanos());
                if(left<TimeUnit.MILLISECONDS.toNanos(50)) return failed(Outcome.TIMEOUT);
                if(!guard.budget(pickup,candidates.size(),attempt==0)) return failed(Outcome.BUDGET_EXHAUSTED);
                if(!budget.reserve(candidates.size(),attempt==0)) return failed(Outcome.BUDGET_EXHAUSTED);
                left=Math.min(hardEnd-System.nanoTime(),Duration.between(clock.instant(),end).toNanos());
                if(left<TimeUnit.MILLISECONDS.toNanos(50)) return failed(Outcome.TIMEOUT);
                metrics.counter("taxido.dispatch.eta.requests").increment();metrics.counter("taxido.dispatch.eta.elements").increment(candidates.size());
                Outcome failure;
                try {
                    var response=send(url,Duration.ofNanos(Math.min(left,settings.responseTimeout().toNanos())));
                    int status=response.statusCode();
                    if(status==429) {outage=true;return failed(Outcome.BUDGET_EXHAUSTED);}
                    if(status==500 || status==502 || status==503 || status==504) {failure=Outcome.PROVIDER_FAILURE;}
                    else if(status!=200 && status!=400) {outage=true;return failed(Outcome.PROVIDER_FAILURE);}
                    else {
                        String type=response.headers().firstValue("content-type").orElse("").split(";",2)[0].strip();
                        if(!type.equalsIgnoreCase("application/json") || !response.headers().firstValue("content-encoding").orElse("identity").equalsIgnoreCase("identity")) throw new InvalidResponse();
                        var batch=parse(response.body(),pickup,candidates,status==400);outage=batch.results().stream().anyMatch(e->e.outcome()==Outcome.PROVIDER_FAILURE);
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
    private HttpResponse<byte[]> send(URI url,Duration timeout) {
        var subscriber=new AtomicReference<LimitedBody>();
        var request=HttpRequest.newBuilder(url).timeout(timeout).header("Accept","application/json")
                .header("Accept-Encoding","identity").GET().build();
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
    private EtaBatch parse(byte[] bytes,DispatchPickup pickup,List<LocationSnapshot> origins,boolean noTableOnly) {
        try {
            JsonNode root=mapper.readTree(bytes);
            if(root==null || !root.isObject()) throw new InvalidResponse();
            String code=root.path("code").asString("");
            Instant computed=clock.instant();var results=new ArrayList<Eta>();
            if(noTableOnly && !code.equals("NoTable")) throw new InvalidResponse();
            if(!code.equals("Ok") && !code.equals("NoTable")) throw new InvalidResponse();
            if(root.has("fallback_speed_cells") && (!root.get("fallback_speed_cells").isArray() || !root.get("fallback_speed_cells").isEmpty())) throw new InvalidResponse();
            if(code.equals("Ok")) {
                matrix(root.get("durations"),origins.size());matrix(root.get("distances"),origins.size());
                var sources=root.get("sources");var destinations=root.get("destinations");
                if(sources==null || !sources.isArray() || sources.size()!=origins.size() || destinations==null || !destinations.isArray() || destinations.size()!=1) throw new InvalidResponse();
                for(int i=0;i<origins.size();i++) snapped(sources.get(i),origins.get(i).latitude(),origins.get(i).longitude());
                snapped(destinations.get(0),pickup.latitude().doubleValue(),pickup.longitude().doubleValue());
            }
            for(int i=0;i<origins.size();i++) {
                var origin=origins.get(i);Outcome outcome=Outcome.NO_ROUTE;BigDecimal seconds=null;long meters=-1;
                if(code.equals("Ok")) {
                    var duration=root.get("durations").get(i).get(0);var distance=root.get("distances").get(i).get(0);
                    if(duration.isNull()!=distance.isNull()) throw new InvalidResponse();
                    if(!duration.isNull()) {
                        seconds=number(duration,604800);var length=number(distance,10000000);
                        meters=length.setScale(0,java.math.RoundingMode.HALF_UP).longValueExact();
                        boolean same=Double.compare(origin.latitude(),pickup.latitude().doubleValue())==0 && Double.compare(origin.longitude(),pickup.longitude().doubleValue())==0;
                        if((length.signum()==0 || seconds.signum()==0) && !(same && length.signum()==0 && seconds.signum()==0)) throw new InvalidResponse();
                        outcome=Outcome.SUCCESS;
                    }
                }
                Instant valid=min(origin.expiresAt(),computed.plus(settings.etaTtl()));
                if(pickup.searchDeadline()!=null) valid=min(valid,pickup.searchDeadline());
                results.add(new Eta(pickup,origin,"OSRM_TABLE",outcome,seconds,meters,computed,valid));
                metrics.counter("taxido.dispatch.eta.results","outcome",outcome.name()).increment();
            }
            return new EtaBatch(results.stream().allMatch(e->e.outcome()==Outcome.SUCCESS)?Outcome.SUCCESS:
                    results.stream().anyMatch(e->e.outcome()==Outcome.SUCCESS)?Outcome.PARTIAL_FAILURE:Outcome.NO_ROUTE,results);
        } catch(InvalidResponse invalid) {throw invalid;} catch(RuntimeException malformed) {throw new InvalidResponse();}
    }
    private void matrix(JsonNode value,int rows) {
        if(value==null || !value.isArray() || value.size()!=rows) throw new InvalidResponse();
        for(var row:value) if(!row.isArray() || row.size()!=1) throw new InvalidResponse();
    }
    private BigDecimal number(JsonNode value,int maximum) {
        if(value==null || !value.isNumber()) throw new InvalidResponse();
        BigDecimal number=value.decimalValue();if(number.signum()<0 || number.compareTo(BigDecimal.valueOf(maximum))>0) throw new InvalidResponse();return number;
    }
    private void snapped(JsonNode waypoint,double latitude,double longitude) {
        var point=waypoint==null?null:waypoint.get("location");
        if(point==null || !point.isArray() || point.size()!=2 || !point.get(0).isNumber() || !point.get(1).isNumber()) throw new InvalidResponse();
        double lng=point.get(0).doubleValue(),lat=point.get(1).doubleValue();
        if(!coordinate(lat,90) || !coordinate(lng,180)) throw new InvalidResponse();
        double a=Math.pow(Math.sin(Math.toRadians(lat-latitude)/2),2)+Math.cos(Math.toRadians(latitude))*Math.cos(Math.toRadians(lat))*Math.pow(Math.sin(Math.toRadians(lng-longitude)/2),2);
        if(6371000*2*Math.asin(Math.sqrt(Math.min(1,a)))>osrm.maxSnapMeters()) throw new InvalidResponse();
    }
    private boolean coordinate(double value,int max) {return Double.isFinite(value) && Math.abs(value)<=max;}
    private static Instant min(Instant a,Instant b) {return a.isBefore(b)?a:b;}
    private EtaBatch failed(Outcome outcome) {metrics.counter("taxido.dispatch.eta.results","outcome",outcome.name()).increment();return new EtaBatch(outcome,List.of());}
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
