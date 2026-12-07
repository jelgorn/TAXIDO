package eu.taxido.backend.pricing.infrastructure;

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
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import eu.taxido.backend.pricing.application.PricingException;
import eu.taxido.backend.pricing.domain.RouteRequest;
import eu.taxido.backend.pricing.domain.RoutingProvider;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

public final class OsrmRoutingProvider implements RoutingProvider,AutoCloseable {
    private final OsrmSettings settings;
    private final PilotCoverage coverage;
    private final ObjectMapper mapper;
    private final HttpClient client;
    private final URI origin;
    private final Semaphore permits;
    private final MeterRegistry metrics;
    private long windowStart=System.nanoTime();
    private int attempts;
    public OsrmRoutingProvider(OsrmSettings settings,PilotCoverage coverage,ObjectMapper mapper,MeterRegistry metrics) {
        this.settings=settings;this.coverage=coverage;this.metrics=metrics;
        this.mapper=mapper.rebuild().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS,
                DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY,DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
        this.origin=validateOrigin(settings);
        this.permits=new Semaphore(settings.maxConcurrent());
        client=HttpClient.newBuilder().connectTimeout(settings.connectTimeout()).followRedirects(HttpClient.Redirect.NEVER)
                .proxy(new ProxySelector() {
                    public List<Proxy> select(URI uri) {return List.of(Proxy.NO_PROXY);}
                    public void connectFailed(URI uri,SocketAddress address,IOException failure) { }
                }).build();
    }
    public VerifiedRoute route(RouteRequest request) {
        var timer=Timer.start(metrics);
        String outcome="ERROR";
        try {
            var result=verifiedRoute(request);
            outcome="OK";
            return result;
        } catch(PricingException failure) {
            outcome=failure.code();
            throw failure;
        } finally {
            timer.stop(metrics.timer("taxido.pricing.routing.duration","provider","osrm","outcome",outcome));
        }
    }
    private VerifiedRoute verifiedRoute(RouteRequest request) {
        if(request==null) throw invalid();
        var points=request.orderedPoints();var cells=points.stream().map(coverage::resolve).toList();
        if(!permits.tryAcquire()) throw limited("ROUTING_BUSY");
        try {
            String coordinates=points.stream().map(p->p.longitude().toPlainString()+","+p.latitude().toPlainString()).collect(Collectors.joining(";"));
            var url=origin.resolve("/route/v1/driving/"+coordinates+"?alternatives=false&overview=false&steps=false&generate_hints=false");
            for(int attempt=0;attempt<=settings.retries();attempt++) {
                budget();
                HttpResponse<byte[]> response;
                try {response=send(url);}
                catch(Retryable failure) {
                    if(attempt<settings.retries()) continue;
                    throw unavailable(failure.timeout?"ROUTING_TIMEOUT":"ROUTING_UNAVAILABLE");
                }
                int status=response.statusCode();
                if(status==502 || status==503 || status==504) {if(attempt<settings.retries()) continue;throw unavailable("ROUTING_UNAVAILABLE");}
                // Redirects, permanent HTTP failures and provider rate limits are never retried.
                if(status==429) throw unavailable("ROUTING_UPSTREAM_LIMITED");
                if(status!=200 && status!=400) throw unavailable("ROUTING_UPSTREAM_ERROR");
                String type=response.headers().firstValue("content-type").orElse("");
                String encoding=response.headers().firstValue("content-encoding").orElse("identity");
                if(!type.split(";",2)[0].strip().equalsIgnoreCase("application/json") || !encoding.equalsIgnoreCase("identity")) throw invalid();
                return parse(response.body(),request,cells,status==200);
            }
            throw unavailable("ROUTING_UNAVAILABLE");
        } finally {permits.release();}
    }
    private HttpResponse<byte[]> send(URI uri) {
        var subscriber=new AtomicReference<LimitedBody>();
        var request=HttpRequest.newBuilder(uri).timeout(settings.responseTimeout()).header("Accept","application/json")
                .header("Accept-Encoding","identity").GET().build();
        var pending=client.sendAsync(request,info->{var body=new LimitedBody(settings.maxResponseBytes());subscriber.set(body);return body;});
        try {return pending.get(settings.responseTimeout().toMillis(),TimeUnit.MILLISECONDS);}
        catch(TimeoutException timeout) {throw new Retryable(true);}
        catch(InterruptedException interrupted) {Thread.currentThread().interrupt();throw unavailable("ROUTING_UNAVAILABLE");}
        catch(ExecutionException failed) {
            Throwable cause=failed.getCause();
            if(cause instanceof java.net.http.HttpTimeoutException) throw new Retryable(true);
            if(cause instanceof IOException) throw new Retryable(false);
            throw invalid();
        } finally {
            if(!pending.isDone()) {pending.cancel(true);var body=subscriber.get();if(body!=null) body.cancel();}
        }
    }
    private VerifiedRoute parse(byte[] bytes,RouteRequest request,List<PilotCoverage.Cell> cells,boolean success) {
        try {
            JsonNode root=mapper.readTree(bytes);var code=root.get("code");
            if(code==null || !code.isString()) throw invalid();
            if(!success && (code.asString().equals("NoRoute") || code.asString().equals("NoSegment"))) {
                throw new PricingException(HttpStatus.UNPROCESSABLE_CONTENT,"ROUTE_NOT_FOUND","No trusted road route was found.");
            }
            if(!success || !code.asString().equals("Ok")) throw invalid();
            var routes=root.get("routes");var waypoints=root.get("waypoints");var points=request.orderedPoints();
            if(routes==null || !routes.isArray() || routes.size()!=1 || waypoints==null || !waypoints.isArray() || waypoints.size()!=points.size()) throw invalid();
            var result=routes.get(0);var distance=number(result.get("distance"));var duration=number(result.get("duration"));
            var legs=result.get("legs");if(legs==null || !legs.isArray() || legs.size()!=points.size()-1) throw invalid();
            BigDecimal legDistance=BigDecimal.ZERO,legDuration=BigDecimal.ZERO;
            for(var leg:legs) {legDistance=legDistance.add(number(leg.get("distance")));legDuration=legDuration.add(number(leg.get("duration")));}
            if(distance.subtract(legDistance).abs().compareTo(BigDecimal.ONE)>0 || duration.subtract(legDuration).abs().compareTo(BigDecimal.ONE)>0) throw invalid();
            for(int i=0;i<points.size();i++) {
                var waypoint=waypoints.get(i);var location=waypoint.get("location");
                if(location==null || !location.isArray() || location.size()!=2) throw invalid();
                var snapped=new RouteRequest.Point(coordinate(location.get(1)),coordinate(location.get(0)));
                var snapDistance=coordinate(waypoint.get("distance"));
                if(snapDistance.signum()<0 || snapDistance.compareTo(BigDecimal.valueOf(settings.maxSnapMeters()))>0
                        || separation(points.get(i),snapped)>settings.maxSnapMeters()+2) throw invalid();
                var cell=coverage.resolve(snapped);
                if(!cell.regionCode().equals(cells.get(i).regionCode()) || !cell.municipalityCode().equals(cells.get(i).municipalityCode())) throw invalid();
            }
            var first=cells.getFirst();var last=cells.getLast();
            var verified=new VerifiedRoute(request,distance,duration,first.regionCode(),first.municipalityCode(),last.municipalityCode(),coverage.providerTag());
            if(!verified.validFor(request)) throw invalid();return verified;
        } catch(PricingException expected) {throw expected;}
        catch(RuntimeException malformed) {throw invalid();}
    }
    private BigDecimal number(JsonNode node) {
        if(node==null || !node.isNumber()) throw invalid();var value=node.asDecimal();
        if(value.signum()<0 || value.stripTrailingZeros().scale()>3 || value.compareTo(new BigDecimal("10000000"))>0) throw invalid();return value;
    }
    private BigDecimal coordinate(JsonNode node) {if(node==null || !node.isNumber()) throw invalid();return node.asDecimal();}
    // Aerial distance is used only to reject excessive snapping, never to compute a quote or routing fallback.
    private double separation(RouteRequest.Point a,RouteRequest.Point b) {
        double lat1=Math.toRadians(a.latitude().doubleValue()),lat2=Math.toRadians(b.latitude().doubleValue());
        double dlat=lat2-lat1,dlon=Math.toRadians(b.longitude().subtract(a.longitude()).doubleValue());
        double h=Math.pow(Math.sin(dlat/2),2)+Math.cos(lat1)*Math.cos(lat2)*Math.pow(Math.sin(dlon/2),2);
        return 6371000*2*Math.asin(Math.sqrt(Math.min(1,h)));
    }
    private synchronized void budget() {
        long now=System.nanoTime();if(now-windowStart>=TimeUnit.MINUTES.toNanos(1)) {windowStart=now;attempts=0;}
        if(attempts>=settings.requestsPerMinute()) throw limited("ROUTING_RATE_LIMITED");attempts++;
    }
    private URI validateOrigin(OsrmSettings settings) {
        try {
            var uri=URI.create(settings.baseUrl());String host=uri.getHost();
            if(host==null || !host.matches("(?:0|[1-9][0-9]{0,2})(?:\\.(?:0|[1-9][0-9]{0,2})){3}")
                    || !List.of("http","https").contains(uri.getScheme()) || uri.getUserInfo()!=null || uri.getRawQuery()!=null || uri.getRawFragment()!=null
                    || !(uri.getRawPath().isEmpty() || uri.getRawPath().equals("/")) || uri.getPort()<1 || uri.getPort()>65535
                    || !Arrays.stream(settings.allowedAddresses().split(",")).map(String::strip).toList().contains(host)) throw new IllegalArgumentException();
            int[] ip=Arrays.stream(host.split("\\.")).mapToInt(Integer::parseInt).toArray();for(int octet:ip) if(octet>255) throw new IllegalArgumentException();
            boolean privateAddress=ip[0]==10 || (ip[0]==172 && ip[1]>=16 && ip[1]<=31) || (ip[0]==192 && ip[1]==168);
            boolean loopback=settings.allowLoopback() && host.equals("127.0.0.1");
            if(!privateAddress && !loopback) throw new IllegalArgumentException();return uri;
        } catch(RuntimeException invalid) {throw new IllegalArgumentException("OSRM origin must be an explicitly allowed private IPv4 service origin.");}
    }
    public void close() {client.close();}
    private PricingException invalid() {return unavailable("ROUTING_INVALID");}
    private PricingException unavailable(String code) {return new PricingException(HttpStatus.SERVICE_UNAVAILABLE,code,"Trusted routing is unavailable or returned invalid data.");}
    private PricingException limited(String code) {return new PricingException(HttpStatus.TOO_MANY_REQUESTS,code,"Routing request limit reached. Try again later.");}
    private static final class Retryable extends RuntimeException {
        final boolean timeout;Retryable(boolean timeout) {this.timeout=timeout;}
    }
    private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final int maximum;
        private final ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        private final CompletableFuture<byte[]> result=new CompletableFuture<>();
        private Flow.Subscription subscription;
        LimitedBody(int maximum) {this.maximum=maximum;}
        public CompletionStage<byte[]> getBody() {return result;}
        public void onSubscribe(Flow.Subscription subscription) {this.subscription=subscription;subscription.request(1);}
        public void onNext(List<ByteBuffer> buffers) {
            for(var buffer:buffers) {
                if(buffer.remaining()>maximum-bytes.size()) {cancel();result.completeExceptionally(new IllegalArgumentException("Routing response is too large."));return;}
                byte[] block=new byte[buffer.remaining()];buffer.get(block);bytes.writeBytes(block);
            }
            subscription.request(1);
        }
        public void onError(Throwable failure) {result.completeExceptionally(failure);}
        public void onComplete() {result.complete(bytes.toByteArray());}
        void cancel() {if(subscription!=null) subscription.cancel();}
    }
}
