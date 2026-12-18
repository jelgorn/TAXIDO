package eu.taxido.backend.pricing.infrastructure;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import eu.taxido.backend.pricing.application.PricingException;
import eu.taxido.backend.pricing.application.GoogleCallBudget;
import eu.taxido.backend.pricing.application.GoogleUsageBudget;
import eu.taxido.backend.pricing.application.GoogleUsageBudget.RoutePurpose;
import eu.taxido.backend.pricing.application.GoogleQuoteAdmission;
import eu.taxido.backend.pricing.application.GoogleUsageTelemetry;
import static eu.taxido.backend.pricing.application.GoogleUsageTelemetry.Unit.ROUTES_HTTP_ATTEMPT;
import eu.taxido.backend.pricing.domain.RouteRequest;
import eu.taxido.backend.pricing.domain.RoutingProvider;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Requests and validates Google road metrics and geometry. */
public final class GoogleRoutesRoutingProvider implements RoutingProvider,AutoCloseable {
    public static final String ENDPOINT="https://routes.googleapis.com/directions/v2:computeRoutes";
    public static final String FIELD_MASK="routes.distanceMeters,routes.duration,routes.polyline.encodedPolyline,routes.legs.distanceMeters,routes.legs.duration,routes.legs.startLocation,routes.legs.endLocation,fallbackInfo";
    private final GoogleRoutesSettings settings;
    private final ObjectMapper mapper;
    private final HttpClient client;
    private final URI endpoint;
    private final Semaphore permits;
    private long windowStart=System.nanoTime();
    private int attempts;
    private final GoogleCallBudget sharedBudget;
    private final GoogleUsageBudget usage;
    private final GoogleQuoteAdmission admission;
    private final GoogleUsageTelemetry telemetry;
    private final boolean localDevelopment;
    private final boolean placesEnabled;
    private final java.util.function.Function<RouteRequest,RouteValidation> validation;
    public GoogleRoutesRoutingProvider(GoogleRoutesSettings settings,ObjectMapper mapper,
            GoogleCallBudget sharedBudget,GoogleUsageBudget usage,GoogleQuoteAdmission admission,GoogleUsageTelemetry telemetry) {
        this(settings,mapper,sharedBudget,usage,admission,telemetry,false,settings.isolatedTest(),request->null);
    }

    GoogleRoutesRoutingProvider(GoogleRoutesSettings settings,ObjectMapper mapper,
            GoogleCallBudget sharedBudget,GoogleUsageBudget usage,GoogleQuoteAdmission admission,GoogleUsageTelemetry telemetry,
            boolean localDevelopment,boolean placesEnabled,java.util.function.Function<RouteRequest,RouteValidation> validation) {
        this.localDevelopment=localDevelopment;
        this.placesEnabled=placesEnabled;
        this.validation=validation;
        this.sharedBudget=sharedBudget;this.usage=usage;this.admission=admission;this.telemetry=telemetry;
        this.settings=settings;
        var factory=mapper.tokenStreamFactory().rebuild().enable(tools.jackson.core.StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();
        this.mapper=new ObjectMapper(factory).rebuild()
                .enable(tools.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                .enable(tools.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();
        endpoint=validateEndpoint(settings);
        if(settings.apiKey()==null || !settings.apiKey().matches("[A-Za-z0-9_-]{20,200}")) throw new IllegalArgumentException("A restricted server Google Routes key is required.");
        permits=new Semaphore(settings.maxConcurrent());
        // HTTP/2 can replay a refused stream outside the per-attempt reservation.
        client=HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(settings.connectTimeout()).followRedirects(HttpClient.Redirect.NEVER)
                .proxy(new ProxySelector() {
                    public List<Proxy> select(URI uri) {return List.of(Proxy.NO_PROXY);}
                    public void connectFailed(URI uri,SocketAddress address,IOException failure) { }
                }).build();
    }
    public VerifiedRoute route(RouteRequest request) {
        return route(request,RoutePurpose.DEMO,null,Map.of());
    }
    @Override public boolean supportsPlaces() {return placesEnabled;}
    @Override public VerifiedRoute publicRoute(RouteRequest request) {return publicRoute(request,Map.of());}
    @Override public VerifiedRoute publicRoute(RouteRequest request,Map<Integer,String> placeIds) {
        return route(request,RoutePurpose.PUBLIC,null,placeIds);
    }
    @Override public VerifiedRoute ownedQuoteRoute(RouteRequest request,UUID owner) {return ownedQuoteRoute(request,owner,Map.of());}
    @Override public VerifiedRoute ownedQuoteRoute(RouteRequest request,UUID owner,Map<Integer,String> placeIds) {
        return route(request,RoutePurpose.OWNED,owner,placeIds);
    }
    private VerifiedRoute route(RouteRequest request,RoutePurpose purpose,UUID owner,Map<Integer,String> placeIds) {
        if(purpose==RoutePurpose.OWNED && !settings.isolatedTest() && !localDevelopment) {
            telemetry.rejected(ROUTES_HTTP_ATTEMPT,"owned_quotes_disabled");
            throw unavailable("ROUTING_UNAVAILABLE");
        }
        if(!localDevelopment && !usage.routesConfigured()) {
            telemetry.rejected(ROUTES_HTTP_ATTEMPT,"disabled");
            throw unavailable("ROUTING_UNAVAILABLE");
        }
        if(TransactionSynchronizationManager.isActualTransactionActive()) throw new IllegalStateException("Routes HTTP must run outside a DB transaction");
        if(request==null) throw invalid();
        if(!placesEnabled && !placeIds.isEmpty()) throw invalid();
        var points=request.orderedPoints();
        var routeValidation=validation.apply(request);
        if(!permits.tryAcquire()) {
            telemetry.rejected(ROUTES_HTTP_ATTEMPT,"concurrency");
            throw limited("ROUTING_BUSY");
        }
        try {
            if(!localDevelopment && purpose==RoutePurpose.OWNED) admission.admit(owner);
            var waypoints=java.util.stream.IntStream.range(0,points.size())
                    .mapToObj(i->waypoint(points.get(i),placeIds.get(i))).toList();
            var body=mapper.writeValueAsBytes(Map.of("origin",waypoints.getFirst(),"destination",waypoints.getLast(),
                    "intermediates",waypoints.subList(1,waypoints.size()-1),"travelMode","DRIVE",
                    "routingPreference","TRAFFIC_UNAWARE","computeAlternativeRoutes",false,"optimizeWaypointOrder",false,"polylineQuality","HIGH_QUALITY"));
            for(int attempt=0;attempt<=settings.retries();attempt++) {
                enforceUsage(purpose);
                HttpResponse<byte[]> response;
                try {response=telemetry.attempt(ROUTES_HTTP_ATTEMPT,attempt,1,()->send(body),
                        failure->failure instanceof Retryable retry && retry.timeout?"timeout":"transport");}
                catch(Retryable failure) {
                    if(attempt<settings.retries()) {pause();continue;}
                    throw unavailable(failure.timeout?"ROUTING_TIMEOUT":"ROUTING_UNAVAILABLE");
                }
                int status=response.statusCode();
                if(status==502 || status==503 || status==504) {if(attempt<settings.retries()) {pause();continue;}throw unavailable("ROUTING_UNAVAILABLE");}
                if(status==429) throw unavailable("ROUTING_UPSTREAM_LIMITED");
                if(!placeIds.isEmpty() && (status==400 || status==404))
                    throw new PricingException(HttpStatus.UNPROCESSABLE_CONTENT,"ROUTE_NOT_FOUND","No trusted road route was found.");
                if(status!=200) throw unavailable("ROUTING_UPSTREAM_ERROR");
                String type=response.headers().firstValue("content-type").orElse("");
                String encoding=response.headers().firstValue("content-encoding").orElse("identity");
                if(!type.split(";",2)[0].strip().equalsIgnoreCase("application/json") || !encoding.equalsIgnoreCase("identity")) throw invalid();
                return parse(response.body(),request,routeValidation,placeIds);
            }
            throw unavailable("ROUTING_UNAVAILABLE");
        } finally {permits.release();}
    }
    private void enforceUsage(RoutePurpose purpose) {
        try {
            budget(purpose!=RoutePurpose.OWNED);
        } catch(PricingException limited) {
            telemetry.rejected(ROUTES_HTTP_ATTEMPT,"local_limit");
            throw limited;
        }
        if(localDevelopment && !usage.routesConfigured()) return;
        try {
            var billingMonth = usage.reserveRoute(purpose);
            if (!usage.currentMonth(billingMonth)) {
                telemetry.rejected(ROUTES_HTTP_ATTEMPT,"billing_period");
                throw unavailable("ROUTING_UNAVAILABLE");
            }
        } catch(GoogleUsageBudget.Exhausted exhausted) {
            telemetry.rejected(ROUTES_HTTP_ATTEMPT,"usage_limit");
            throw limited(purpose==RoutePurpose.PUBLIC?"PUBLIC_BUDGET_EXHAUSTED":"ROUTING_RATE_LIMITED");
        } catch(GoogleUsageBudget.PolicyMismatch mismatch) {
            telemetry.rejected(ROUTES_HTTP_ATTEMPT,"policy_mismatch");
            throw unavailable("ROUTING_UNAVAILABLE");
        } catch(org.springframework.dao.DataAccessException | org.springframework.transaction.TransactionException unavailable) {
            telemetry.rejected(ROUTES_HTTP_ATTEMPT,"storage");
            throw unavailable("ROUTING_UNAVAILABLE");
        }
    }
    private Map<String,Object> waypoint(RouteRequest.Point point,String placeId) {
        if(placeId!=null) return Map.of("placeId",placeId,"via",false);
        return Map.of("location",Map.of("latLng",Map.of("latitude",point.latitude(),"longitude",point.longitude())),"via",false);
    }
    private HttpResponse<byte[]> send(byte[] body) {
        var subscriber=new AtomicReference<LimitedBody>();
        var request=HttpRequest.newBuilder(endpoint).timeout(settings.responseTimeout()).header("Accept","application/json")
                .header("Accept-Encoding","identity").header("Content-Type","application/json")
                .header("X-Goog-Api-Key",settings.apiKey()).header("X-Goog-FieldMask",FIELD_MASK)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
        var pending=client.sendAsync(request,info->{var limited=new LimitedBody(settings.maxResponseBytes());subscriber.set(limited);return limited;});
        try {return pending.get(settings.responseTimeout().toMillis(),TimeUnit.MILLISECONDS);}
        catch(TimeoutException timeout) {throw new Retryable(true);}
        catch(InterruptedException interrupted) {Thread.currentThread().interrupt();throw unavailable("ROUTING_UNAVAILABLE");}
        catch(ExecutionException failed) {
            Throwable cause=failed.getCause();
            if(cause instanceof java.net.http.HttpTimeoutException) throw new Retryable(true);
            if(cause instanceof IOException) throw new Retryable(false);
            throw invalid();
        } finally {
            if(!pending.isDone()) {pending.cancel(true);var limited=subscriber.get();if(limited!=null) limited.cancel();}
        }
    }
    private VerifiedRoute parse(byte[] bytes,RouteRequest request,RouteValidation routeValidation,Map<Integer,String> placeIds) {
        try {
            JsonNode root=mapper.readTree(bytes);
            if(root==null || !root.isObject() || root.has("fallbackInfo")) throw invalid();
            var routes=root.get("routes");
            if(root.isEmpty() || (routes!=null && routes.isArray() && routes.isEmpty())) {
                throw new PricingException(HttpStatus.UNPROCESSABLE_CONTENT,"ROUTE_NOT_FOUND","No trusted road route was found.");
            }
            if(routes==null || !routes.isArray() || routes.size()!=1) throw invalid();
            var result=routes.get(0);var distance=distance(result.get("distanceMeters"));var duration=duration(result.get("duration"));
            var points=request.orderedPoints();var legs=result.get("legs");
            if(legs==null || !legs.isArray() || legs.size()!=points.size()-1) throw invalid();
            var operational=new java.util.ArrayList<>(points);
            BigDecimal legDistance=BigDecimal.ZERO,legDuration=BigDecimal.ZERO;
            for(int i=0;i<legs.size();i++) {
                var leg=legs.get(i);legDistance=legDistance.add(distance(leg.get("distanceMeters")));legDuration=legDuration.add(duration(leg.get("duration")));
                var start=snap(leg.get("startLocation"),points.get(i),routeValidation);
                var end=snap(leg.get("endLocation"),points.get(i+1),routeValidation);
                // A VIA is reached on its incoming leg. The outgoing leg is separately validated.
                if(i==0 && placeIds.containsKey(0)) operational.set(0,start);
                if(placeIds.containsKey(i+1)) operational.set(i+1,end);
            }
            var operationalRequest=new RouteRequest(operational.getFirst(),operational.getLast(),
                    operational.subList(1,operational.size()-1));
            if(distance.subtract(legDistance).abs().compareTo(BigDecimal.ONE)>0 || duration.subtract(legDuration).abs().compareTo(BigDecimal.ONE)>0) throw invalid();
            String geometry=null;
            if(result.has("polyline")) {
                var polyline=result.path("polyline").path("encodedPolyline");
                if(!polyline.isString()) throw invalid();
                geometry=polyline.asString();
                validatePolyline(geometry,operationalRequest,routeValidation);
            }
            var verified=routeValidation==null?new VerifiedRoute(request,distance,duration,"SK","UNCLASSIFIED","UNCLASSIFIED",
                    settings.isolatedTest()?"fixture_google_nationwide":"google_nationwide",geometry)
                    : routeValidation.result(request,distance,duration,geometry);
            if(!verified.validFor(request)) throw invalid();
            return operationalRequest.equals(request)?verified:verified.withOperationalRequest(operationalRequest);
        } catch(PricingException expected) {throw expected;}
        catch(RuntimeException malformed) {throw invalid();}
    }
    private void validatePolyline(String encoded,RouteRequest request,RouteValidation routeValidation) {
        if(encoded.isEmpty() || encoded.length()>100000) throw invalid();
        var decoded=new java.util.ArrayList<RouteRequest.Point>();
        int index=0;long latitude=0,longitude=0;
        while(index<encoded.length()) {
            long[] delta=new long[2];
            for(int axis=0;axis<2;axis++) {
                long value=0;int shift=0,part;
                do {
                    if(index>=encoded.length() || shift>25) throw invalid();
                    part=encoded.charAt(index++)-63;if(part<0 || part>63) throw invalid();
                    value|=(long)(part&31)<<shift;shift+=5;
                } while(part>=32);
                delta[axis]=(value&1)==0?value>>1:~(value>>1);
            }
            latitude+=delta[0];longitude+=delta[1];
            if(Math.abs(latitude)>9000000 || Math.abs(longitude)>18000000) throw invalid();
            decoded.add(new RouteRequest.Point(BigDecimal.valueOf(latitude,5),BigDecimal.valueOf(longitude,5)));
        }
        if(decoded.size()<2) throw invalid();
        var points=request.orderedPoints();
        snap(polylineLocation(decoded.getFirst()),points.getFirst(),routeValidation);
        snap(polylineLocation(decoded.getLast()),points.getLast(),routeValidation);
        int cursor=0;
        for(int stop=1;stop<points.size()-1;stop++) {
            boolean found=false;
            while(cursor<decoded.size()) {
                if(separation(points.get(stop),decoded.get(cursor++))<=settings.maxSnapMeters()+2) {found=true;break;}
            }
            if(!found) throw invalid();
        }
    }
    private JsonNode polylineLocation(RouteRequest.Point point) {
        return mapper.valueToTree(Map.of("latLng",Map.of("latitude",point.latitude(),"longitude",point.longitude())));
    }
    private double separation(RouteRequest.Point a,RouteRequest.Point b) {
        double lat1=Math.toRadians(a.latitude().doubleValue()),lat2=Math.toRadians(b.latitude().doubleValue());
        double dlat=lat2-lat1,dlon=Math.toRadians(b.longitude().subtract(a.longitude()).doubleValue());
        double h=Math.pow(Math.sin(dlat/2),2)+Math.cos(lat1)*Math.cos(lat2)*Math.pow(Math.sin(dlon/2),2);
        return 6371000*2*Math.asin(Math.sqrt(Math.min(1,h)));
    }
    private RouteRequest.Point snap(JsonNode location,RouteRequest.Point requested,RouteValidation routeValidation) {
        var coordinates=location==null?null:location.get("latLng");
        if(coordinates==null) throw invalid();
        var lat=coordinate(coordinates.get("latitude"),90);var lng=coordinate(coordinates.get("longitude"),180);
        var point=new RouteRequest.Point(lat.setScale(7,RoundingMode.HALF_UP),lng.setScale(7,RoundingMode.HALF_UP));
        if(separation(requested,point)>settings.maxSnapMeters()+2) throw invalid();
        if(routeValidation!=null && !routeValidation.acceptSnap(requested,lat,lng)) throw invalid();
        return point;
    }
    private BigDecimal coordinate(JsonNode node,int limit) {
        if(node==null || !node.isNumber()) throw invalid();var value=node.asDecimal();
        if(value.abs().compareTo(BigDecimal.valueOf(limit))>0) throw invalid();return value;
    }
    private BigDecimal distance(JsonNode node) {
        if(node==null || !node.isIntegralNumber()) throw invalid();var value=node.asDecimal();
        if(value.signum()<=0 || value.compareTo(new BigDecimal("10000000"))>0) throw invalid();return value;
    }
    private BigDecimal duration(JsonNode node) {
        if(node==null || !node.isString() || !node.asString().matches("[0-9]{1,6}(?:\\.[0-9]{1,9})?s")) throw invalid();
        String text=node.asString();var raw=new BigDecimal(text.substring(0,text.length()-1));
        if(raw.signum()<=0 || raw.compareTo(new BigDecimal("604800"))>0) throw invalid();
        var value=raw.setScale(3,RoundingMode.HALF_UP).stripTrailingZeros();if(value.signum()<=0) throw invalid();
        return value.scale()<0?value.setScale(0):value;
    }
    private synchronized void budget(boolean anonymous) {
        long now=System.nanoTime();if(now-windowStart>=TimeUnit.MINUTES.toNanos(1)) {windowStart=now;attempts=0;}
        if(attempts>=settings.requestsPerMinute() || !sharedBudget.acquire(!anonymous)) throw limited("ROUTING_RATE_LIMITED");attempts++;
    }
    private void pause() {
        try {Thread.sleep(50);} catch(InterruptedException interrupted) {Thread.currentThread().interrupt();throw unavailable("ROUTING_UNAVAILABLE");}
    }
    private URI validateEndpoint(GoogleRoutesSettings settings) {
        try {
            var uri=URI.create(settings.endpoint());
            if(!settings.isolatedTest() && ENDPOINT.equals(settings.endpoint())) return uri;
            if(settings.isolatedTest() && "http".equals(uri.getScheme()) && "127.0.0.1".equals(uri.getHost())
                    && uri.getPort()>0 && uri.getPort()<=65535 && uri.getUserInfo()==null && uri.getRawQuery()==null && uri.getRawFragment()==null
                    && "/directions/v2:computeRoutes".equals(uri.getRawPath())) return uri;
        } catch(RuntimeException invalid) { /* Reject without disclosing endpoint configuration. */ }
        throw new IllegalArgumentException("Google Routes requires the approved HTTPS endpoint or an isolated loopback test endpoint.");
    }
    public void close() {client.close();}
    interface RouteValidation {
        boolean acceptSnap(RouteRequest.Point requested,BigDecimal latitude,BigDecimal longitude);
        VerifiedRoute result(RouteRequest request,BigDecimal distance,BigDecimal duration,String geometry);
    }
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
