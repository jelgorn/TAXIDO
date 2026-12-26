package eu.taxido.backend;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import eu.taxido.backend.pricing.application.PricingException;
import eu.taxido.backend.pricing.application.QuoteRateLimiter;
import eu.taxido.backend.pricing.application.GoogleUsageTelemetry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import eu.taxido.backend.pricing.domain.RouteRequest;
import eu.taxido.backend.pricing.infrastructure.GoogleRoutesRoutingProvider;
import eu.taxido.backend.pricing.infrastructure.GoogleRoutesSettings;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GoogleRoutesRoutingTest {
    @TempDir Path directory;
    private final ObjectMapper mapper=new ObjectMapper();
    private static final String KEY="isolated-test-server-key-no-access";
    private GoogleRoutesRoutingProvider provider(GoogleRoutesSettings settings,ObjectMapper mapper) {
        return new GoogleRoutesRoutingProvider(settings,mapper,org.mockito.Mockito.mock(QuoteRateLimiter.class),
                new GoogleUsageTelemetry(new SimpleMeterRegistry()),true);
    }

    @Test void historicalSnapshotsWithoutGeometryRemainReadable() {
        var original=new eu.taxido.backend.pricing.domain.RoutingProvider.VerifiedRoute(request(),new BigDecimal("1000"),new BigDecimal("60"),"TEST","TEST_CITY","TEST_CITY","google_historical");
        var json=(tools.jackson.databind.node.ObjectNode)mapper.valueToTree(original);json.remove("encodedPolyline");
        var restored=mapper.treeToValue(json,eu.taxido.backend.pricing.domain.RoutingProvider.VerifiedRoute.class);
        assertThat(restored).isEqualTo(original);assertThat(restored.validFor(request())).isTrue();
    }
    @Test
    void preservesPointOrderAndRequestsOnlyEssentialFields() throws Exception {
        final int count=0;
        try(var mock=new GoogleRoutesMock();var provider=provider(settings(mock.endpoint(),0,4),mapper)) {
            var request=new RouteRequest(point("48.1","17.1"),point("48.4","17.4"));
            var route=provider.route(request);assertThat(route.validFor(request)).isTrue();assertThat(route.distanceMeters()).isEqualByComparingTo(BigDecimal.valueOf(1000L*(count+1)));
            assertThat(route.encodedPolyline()).isNotBlank();assertThat(route.provider()).isEqualTo("fixture_google_nationwide");
            var body=mock.requests.getFirst();assertThat(body.get("travelMode").asString()).isEqualTo("DRIVE");
            assertThat(body.get("routingPreference").asString()).isEqualTo("TRAFFIC_UNAWARE");
            assertThat(body.get("computeAlternativeRoutes").asBoolean()).isFalse();assertThat(body.get("optimizeWaypointOrder").asBoolean()).isFalse();
            assertThat(body.has("intermediates")).isFalse();
            assertThat(body.has("routeModifiers")).isFalse();assertThat(mock.masks).containsExactly(GoogleRoutesRoutingProvider.FIELD_MASK);assertThat(mock.keys).containsExactly(KEY);
        }
    }
    @Test void absentGeometryRetainsVerifiedRoadMetrics() throws Exception {
        try(var mock=new GoogleRoutesMock();var provider=provider(settings(mock.endpoint(),0,4),mapper)) {
            mock.mode="POLYLINE_MISSING";
            var route=provider.route(request());
            assertThat(route.validFor(request())).isTrue();
            assertThat(route.encodedPolyline()).isNull();
        }
    }
    @ParameterizedTest @ValueSource(strings={"POLYLINE_INVALID","POLYLINE_WRONG_ROUTE","ZERO","NEGATIVE","STRING_METRIC","DISTANCE_LIMIT","DURATION_LIMIT","DURATION_FORMAT","DURATION_ZERO","TOTAL","TIME_TOTAL","LEGS","MULTIPLE","SNAP","ORDER","INVALID_LOCATION","MISSING_LOCATION","MISSING_METRIC","ZERO_LEG","JSON","DUPLICATE","TRAILING","FALLBACK","OVERSIZE","HTML","ENCODING"})
    void rejectsInvalidProviderResponsesWithoutFallback(String mode) throws Exception {
        try(var mock=new GoogleRoutesMock();var provider=provider(settings(mock.endpoint(),1,4),mapper)) {
            mock.mode=mode;
            var request=new RouteRequest(point("48.1","17.1"),point("48.4","17.4"));
            assertThatThrownBy(()->provider.route(request)).isInstanceOf(PricingException.class)
                    .satisfies(error->assertThat(((PricingException)error).code()).isEqualTo("ROUTING_INVALID"));assertThat(mock.calls.get()).isEqualTo(1);
        }
    }
    @ParameterizedTest @ValueSource(strings={"EMPTY","NO_ROUTE"})
    void noRouteIsAControlled422(String mode) throws Exception {
        try(var mock=new GoogleRoutesMock();var provider=provider(settings(mock.endpoint(),1,4),mapper)) {
            mock.mode=mode;assertThatThrownBy(()->provider.route(request())).isInstanceOf(PricingException.class)
                    .satisfies(error->assertThat(((PricingException)error).code()).isEqualTo("ROUTE_NOT_FOUND"));assertThat(mock.calls.get()).isEqualTo(1);
        }
    }
    @Test void normalizesDocumentedNanosecondDurationsToVerifiedMilliseconds() throws Exception {
        try(var mock=new GoogleRoutesMock();var provider=provider(settings(mock.endpoint(),0,4),mapper)) {
            mock.mode="FRACTION";assertThat(provider.route(request()).durationSeconds()).isEqualByComparingTo("60.123");
        }
    }
    @Test void transientFailureIsRetriedOnce() throws Exception {
        try(var mock=new GoogleRoutesMock();var provider=provider(settings(mock.endpoint(),1,4),mapper)) {
            mock.mode="RETRY";assertThat(provider.route(request()).validFor(request())).isTrue();assertThat(mock.calls.get()).isEqualTo(2);
        }
    }
    @ParameterizedTest @ValueSource(strings={"HTTP429","HTTP503"})
    void quotaAndOutageRecoverAutomaticallyOnTheNextRequest(String mode) throws Exception {
        try(var mock=new GoogleRoutesMock();var provider=provider(settings(mock.endpoint(),0,4),mapper)) {
            mock.mode=mode;
            assertThatThrownBy(()->provider.publicRoute(request())).isInstanceOfSatisfying(PricingException.class,
                    failure->assertThat(failure.code()).isEqualTo(mode.equals("HTTP429")?"ROUTING_UPSTREAM_LIMITED":"ROUTING_UNAVAILABLE"));
            mock.mode="OK";assertThat(provider.publicRoute(request()).validFor(request())).isTrue();
            assertThat(mock.calls.get()).isEqualTo(2);
        }
    }
    @ParameterizedTest @ValueSource(strings={"HTTP429","HTTP403","HTTP400","REDIRECT","HTTP503"})
    void onlyTransientServerErrorsRetry(String mode) throws Exception {
        try(var mock=new GoogleRoutesMock();var provider=provider(settings(mock.endpoint(),1,4),mapper)) {
            mock.mode=mode;assertThatThrownBy(()->provider.route(request())).isInstanceOf(PricingException.class);
            assertThat(mock.calls.get()).isEqualTo(mode.equals("HTTP503")?2:1);
        }
    }
    @ParameterizedTest @ValueSource(strings={"HEADERS","BODY_TIMEOUT"})
    void deadlineIncludesBody(String mode) throws Exception {
        try(var mock=new GoogleRoutesMock();var provider=provider(new GoogleRoutesSettings(KEY,mock.endpoint(),true,
                Duration.ofMillis(100),Duration.ofMillis(350),0,262144,4,100),mapper)) {
            mock.mode=mode;if(mode.equals("HEADERS")) mock.delayMillis=1000;
            assertThatThrownBy(()->provider.route(request())).isInstanceOf(PricingException.class).satisfies(error->assertThat(((PricingException)error).code()).isEqualTo("ROUTING_TIMEOUT"));
        }
    }
    @Test void concurrencyRejectsInsteadOfQueuing() throws Exception {
        try(var mock=new GoogleRoutesMock();var provider=provider(settings(mock.endpoint(),0,1),mapper);var pool=Executors.newSingleThreadExecutor()) {
            mock.delayMillis=150;var pending=pool.submit(()->provider.route(request()));
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(2);while(mock.calls.get()==0 && System.nanoTime()<deadline) Thread.sleep(5);
            assertThatThrownBy(()->provider.route(request())).isInstanceOf(PricingException.class).satisfies(error->assertThat(((PricingException)error).code()).isEqualTo("ROUTING_BUSY"));pending.get(2,TimeUnit.SECONDS);
        }
    }
    @Test void overlappingIdenticalRequestsShareOneGoogleCallPerCallerScope() throws Exception {
        var meters=new SimpleMeterRegistry();
        try(var mock=new GoogleRoutesMock();var provider=new GoogleRoutesRoutingProvider(settings(mock.endpoint(),0,4),mapper,
                org.mockito.Mockito.mock(QuoteRateLimiter.class),new GoogleUsageTelemetry(meters),true);var pool=Executors.newFixedThreadPool(8)) {
            var release=new java.util.concurrent.CountDownLatch(1);
            mock.beforeResponse=()->{try {release.await(1500,TimeUnit.MILLISECONDS);} catch(InterruptedException stop) {Thread.currentThread().interrupt();}};
            var pending=new java.util.ArrayList<java.util.concurrent.Future<?>>();
            for(int i=0;i<6;i++) pending.add(pool.submit(()->provider.publicRoute(request())));
            await(()->deduplicated(meters,"PUBLIC_ESTIMATE")==5);release.countDown();
            for(var result:pending) assertThat(result.get(2,TimeUnit.SECONDS)).isEqualTo(pending.getFirst().get());
            assertThat(mock.calls.get()).isOne();
            // Nothing is kept once the call has ended, and another account never shares a quote route.
            provider.publicRoute(request());provider.ownedQuoteRoute(request(),java.util.UUID.randomUUID());provider.ownedQuoteRoute(request(),java.util.UUID.randomUUID());
            assertThat(mock.calls.get()).isEqualTo(4);
            assertThat(meters.get("taxido.google.sku.units").tags("sku","COMPUTE_ROUTES_ESSENTIALS","purpose","QUOTE").counter().count()).isEqualTo(2);
            assertThat(meters.get("taxido.google.sku.list.cost.usd").tags("purpose","PUBLIC_ESTIMATE").counter().count()).isEqualTo(0.01);
        }
    }
    @Test void overlappingRequestsShareAFailureAndTheNextRequestRecovers() throws Exception {
        var meters=new SimpleMeterRegistry();
        try(var mock=new GoogleRoutesMock();var provider=new GoogleRoutesRoutingProvider(settings(mock.endpoint(),0,4),mapper,
                org.mockito.Mockito.mock(QuoteRateLimiter.class),new GoogleUsageTelemetry(meters),true);var pool=Executors.newFixedThreadPool(2)) {
            var release=new java.util.concurrent.CountDownLatch(1);mock.mode="HTTP503";
            mock.beforeResponse=()->{try {release.await(1500,TimeUnit.MILLISECONDS);} catch(InterruptedException stop) {Thread.currentThread().interrupt();}};
            var pending=java.util.List.of(pool.submit(()->provider.publicRoute(request())),pool.submit(()->provider.publicRoute(request())));
            await(()->deduplicated(meters,"PUBLIC_ESTIMATE")==1);release.countDown();
            for(var result:pending) assertThatThrownBy(()->result.get(2,TimeUnit.SECONDS)).cause()
                    .isInstanceOfSatisfying(PricingException.class,error->assertThat(error.code()).isEqualTo("ROUTING_UNAVAILABLE"));
            assertThat(mock.calls.get()).isOne();
            mock.mode="OK";assertThat(provider.publicRoute(request()).validFor(request())).isTrue();
        }
    }
    private static double deduplicated(SimpleMeterRegistry meters,String purpose) {
        var counter=meters.find("taxido.google.deduplicated").tags("purpose",purpose).counter();return counter==null?0:counter.count();
    }
    private static void await(java.util.function.BooleanSupplier condition) throws InterruptedException {
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(1);
        while(!condition.getAsBoolean() && System.nanoTime()<deadline) Thread.sleep(5);
        assertThat(condition.getAsBoolean()).isTrue();
    }
    @Test void pointsOutsideTheFormerCoverageAndNearbySnapsAreAccepted() throws Exception {
        try(var mock=new GoogleRoutesMock();var provider=provider(settings(mock.endpoint(),0,4),mapper)) {
            var route=new RouteRequest(point("49.0794","19.3075"),point("49.086","19.310"));
            assertThat(provider.route(route).validFor(route)).isTrue();
            mock.mode="BOUNDARY";
            var nearEdge=new RouteRequest(point("48.00001","17.1"),point("48.4","17.4"));
            assertThat(provider.route(nearEdge).validFor(nearEdge)).isTrue();
            mock.mode="PRECISION";
            assertThat(provider.route(request()).validFor(request())).isTrue();
            assertThat(mock.calls.get()).isEqualTo(3);
        }
    }
    @Test void directPlacesAndCoordinatesPreservePointOrder() throws Exception {
        try(var mock=new GoogleRoutesMock();var provider=provider(settings(mock.endpoint(),0,4),mapper)) {
            mock.placeLocations=java.util.Map.of("pickup-id",request().pickup(),"destination-id",request().dropoff());
            var route=new RouteRequest(request().pickup(),request().dropoff());
            assertThat(provider.publicRoute(route,java.util.Map.of(0,"pickup-id",1,"destination-id")).validFor(route)).isTrue();
            var input=mock.requests.getFirst();
            assertThat(input.at("/origin/placeId").asString()).isEqualTo("pickup-id");
            assertThat(input.has("intermediates")).isFalse();
            assertThat(input.at("/destination/placeId").asString()).isEqualTo("destination-id");
            assertThat(input.get("origin").has("location")).isFalse();
            assertThat(provider.ownedQuoteRoute(route,java.util.UUID.randomUUID(),java.util.Map.of(1,"destination-id")).validFor(route)).isTrue();
            assertThat(mock.requests.getLast().get("origin").has("location")).isTrue();
            assertThatThrownBy(()->provider.publicRoute(route,java.util.Map.of(1,"unknown-id")))
                    .isInstanceOfSatisfying(PricingException.class,error->assertThat(error.code()).isEqualTo("ROUTE_NOT_FOUND"));
            assertThatThrownBy(()->provider.publicRoute(route,java.util.Map.of(1,"pickup-id")))
                    .isInstanceOfSatisfying(PricingException.class,error->assertThat(error.code()).isEqualTo("ROUTING_INVALID"));
        }
    }
    @ParameterizedTest @ValueSource(strings={"","short","key with whitespace and sensitive data"})
    void missingOrInvalidKeysFailWithoutDisclosure(String key) throws Exception {
        var settings=new GoogleRoutesSettings(key,GoogleRoutesRoutingProvider.ENDPOINT,false,Duration.ofMillis(100),Duration.ofSeconds(2),0,262144,4,100);
        assertThat(settings.toString()).doesNotContain(key.isEmpty()?"apiKey":key);
        assertThatThrownBy(()->provider(settings,mapper)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage("A restricted server Google Routes key is required.");
    }
    @Test void loopbackRequiresIsolatedModeAndUnavailableTransportNeverFallsBack() throws Exception {
        String endpoint;try(var mock=new GoogleRoutesMock()) {endpoint=mock.endpoint();}
        var production=new GoogleRoutesSettings(KEY,endpoint,false,Duration.ofMillis(100),Duration.ofSeconds(2),0,262144,4,100);
        assertThatThrownBy(()->provider(production,mapper)).isInstanceOf(IllegalArgumentException.class);
        try(var provider=provider(settings(endpoint,0,4),mapper)) {
            assertThatThrownBy(()->provider.route(request())).isInstanceOf(PricingException.class)
                    .satisfies(error->assertThat(((PricingException)error).code()).isEqualTo("ROUTING_UNAVAILABLE"));
        }
    }
    @ParameterizedTest @ValueSource(strings={"http://routes.googleapis.com/directions/v2:computeRoutes","https://evil.test/directions/v2:computeRoutes","http://169.254.169.254/directions/v2:computeRoutes","https://routes.googleapis.com/directions/v2:computeRoutes?key=secret","http://localhost:1234/directions/v2:computeRoutes"})
    void rejectsUnapprovedEndpoints(String endpoint) throws Exception {
        assertThatThrownBy(()->provider(settings(endpoint,0,4),mapper)).isInstanceOf(IllegalArgumentException.class);
    }
    private GoogleRoutesSettings settings(String endpoint,int retries,int concurrent) {
        return new GoogleRoutesSettings(KEY,endpoint,true,Duration.ofMillis(100),Duration.ofSeconds(2),retries,262144,concurrent,100);
    }
    private RouteRequest request() {return new RouteRequest(point("48.1","17.1"),point("48.4","17.4"));}
    private RouteRequest.Point point(String lat,String lng) {return new RouteRequest.Point(new BigDecimal(lat),new BigDecimal(lng));}
    @Test void aRideIsOneTransferAndIdenticalEndsAreRejected() {
        assertThatThrownBy(()->new RouteRequest(request().pickup(),request().pickup())).isInstanceOf(IllegalArgumentException.class);
        assertThat(new RouteRequest(request().pickup(),request().dropoff()).orderedPoints()).hasSize(2);
        assertThatThrownBy(()->point("91","17")).isInstanceOf(IllegalArgumentException.class);
    }
}
