package eu.taxido.backend;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import eu.taxido.backend.pricing.application.PricingException;
import eu.taxido.backend.pricing.application.GoogleQuoteAdmission;
import eu.taxido.backend.pricing.application.GoogleUsageTelemetry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import eu.taxido.backend.pricing.domain.RouteRequest;
import eu.taxido.backend.pricing.infrastructure.GoogleRoutesRoutingProvider;
import eu.taxido.backend.pricing.infrastructure.GoogleRoutesSettings;
import eu.taxido.backend.pricing.infrastructure.PilotCoverage;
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
        return provider(settings,mapper,new eu.taxido.backend.pricing.application.GoogleCallBudget(120,20));
    }
    private GoogleRoutesRoutingProvider provider(GoogleRoutesSettings settings,ObjectMapper mapper,
            eu.taxido.backend.pricing.application.GoogleCallBudget local) {
        var usage=org.mockito.Mockito.mock(eu.taxido.backend.pricing.application.GoogleUsageBudget.class);
        org.mockito.Mockito.when(usage.routesConfigured()).thenReturn(true);
        var month=java.time.LocalDate.of(2026,1,1);
        org.mockito.Mockito.when(usage.reserveRoute(org.mockito.Mockito.any())).thenReturn(month);
        org.mockito.Mockito.when(usage.currentMonth(month)).thenReturn(true);
        return new GoogleRoutesRoutingProvider(settings,mapper,local,usage,org.mockito.Mockito.mock(GoogleQuoteAdmission.class),new GoogleUsageTelemetry(new SimpleMeterRegistry()));
    }

    @Test void unconfirmedCommitPreventsEvenTheFirstSend() throws Exception {
        var usage=org.mockito.Mockito.mock(eu.taxido.backend.pricing.application.GoogleUsageBudget.class);
        org.mockito.Mockito.when(usage.routesConfigured()).thenReturn(true);
        org.mockito.Mockito.doThrow(new org.springframework.transaction.TransactionSystemException("synthetic unknown commit"))
                .when(usage).reserveRoute(eu.taxido.backend.pricing.application.GoogleUsageBudget.RoutePurpose.DEMO);
        try(var mock=new GoogleRoutesMock();var provider=new GoogleRoutesRoutingProvider(settings(mock.endpoint(),1,60,4),
                mapper,new eu.taxido.backend.pricing.application.GoogleCallBudget(120,20),usage,org.mockito.Mockito.mock(GoogleQuoteAdmission.class),new GoogleUsageTelemetry(new SimpleMeterRegistry()))) {
            assertThatThrownBy(()->provider.route(request())).isInstanceOfSatisfying(PricingException.class,
                    failure->assertThat(failure.code()).isEqualTo("ROUTING_UNAVAILABLE"));
            assertThat(mock.calls.get()).isZero();
        }
    }

    @Test void historicalSnapshotsWithoutGeometryRemainReadable() {
        var original=new eu.taxido.backend.pricing.domain.RoutingProvider.VerifiedRoute(request(),new BigDecimal("1000"),new BigDecimal("60"),"TEST","TEST_CITY","TEST_CITY","google_historical");
        var json=(tools.jackson.databind.node.ObjectNode)mapper.valueToTree(original);json.remove("encodedPolyline");
        var restored=mapper.treeToValue(json,eu.taxido.backend.pricing.domain.RoutingProvider.VerifiedRoute.class);
        assertThat(restored).isEqualTo(original);assertThat(restored.validFor(request())).isTrue();
    }
    @ParameterizedTest @ValueSource(ints={0,1,2,3,4,5,6,7,8})
    void preservesPointOrderAndRequestsOnlyEssentialFields(int count) throws Exception {
        try(var mock=new GoogleRoutesMock();var provider=provider(settings(mock.endpoint(),0,60,4),mapper)) {
            var stops=new ArrayList<RouteRequest.Point>();for(int i=0;i<count;i++) stops.add(point("48."+(20+i),"17.2"));
            var request=new RouteRequest(point("48.1","17.1"),point("48.4","17.4"),stops);
            var route=provider.route(request);assertThat(route.validFor(request)).isTrue();assertThat(route.distanceMeters()).isEqualByComparingTo(BigDecimal.valueOf(1000L*(count+1)));
            assertThat(route.encodedPolyline()).isNotBlank();assertThat(route.provider()).isEqualTo("fixture_google_nationwide");
            var body=mock.requests.getFirst();assertThat(body.get("travelMode").asString()).isEqualTo("DRIVE");
            assertThat(body.get("routingPreference").asString()).isEqualTo("TRAFFIC_UNAWARE");
            assertThat(body.get("computeAlternativeRoutes").asBoolean()).isFalse();assertThat(body.get("optimizeWaypointOrder").asBoolean()).isFalse();
            assertThat(body.get("intermediates").size()).isEqualTo(count);
            for(int i=0;i<count;i++) assertThat(body.get("intermediates").get(i).get("location").get("latLng").get("latitude").asDecimal()).isEqualByComparingTo(stops.get(i).latitude());
            assertThat(body.has("routeModifiers")).isFalse();assertThat(mock.masks).containsExactly(GoogleRoutesRoutingProvider.FIELD_MASK);assertThat(mock.keys).containsExactly(KEY);
        }
    }
    @Test void absentGeometryRetainsVerifiedRoadMetrics() throws Exception {
        try(var mock=new GoogleRoutesMock();var provider=provider(settings(mock.endpoint(),0,60,4),mapper)) {
            mock.mode="POLYLINE_MISSING";
            var route=provider.route(request());
            assertThat(route.validFor(request())).isTrue();
            assertThat(route.encodedPolyline()).isNull();
        }
    }
    @ParameterizedTest @ValueSource(strings={"POLYLINE_INVALID","POLYLINE_WRONG_ROUTE","ZERO","NEGATIVE","STRING_METRIC","DISTANCE_LIMIT","DURATION_LIMIT","DURATION_FORMAT","DURATION_ZERO","TOTAL","TIME_TOTAL","LEGS","MULTIPLE","SNAP","STOP_SNAP","ORDER","INVALID_LOCATION","MISSING_LOCATION","MISSING_METRIC","ZERO_LEG","JSON","DUPLICATE","TRAILING","FALLBACK","OVERSIZE","HTML","ENCODING"})
    void rejectsInvalidProviderResponsesWithoutFallback(String mode) throws Exception {
        try(var mock=new GoogleRoutesMock();var provider=provider(settings(mock.endpoint(),1,60,4),mapper)) {
            mock.mode=mode;
            var request=new RouteRequest(point("48.1","17.1"),point("48.4","17.4"),java.util.List.of(point("48.2","17.2")));
            assertThatThrownBy(()->provider.route(request)).isInstanceOf(PricingException.class)
                    .satisfies(error->assertThat(((PricingException)error).code()).isEqualTo("ROUTING_INVALID"));assertThat(mock.calls.get()).isEqualTo(1);
        }
    }
    @ParameterizedTest @ValueSource(strings={"EMPTY","NO_ROUTE"})
    void noRouteIsAControlled422(String mode) throws Exception {
        try(var mock=new GoogleRoutesMock();var provider=provider(settings(mock.endpoint(),1,60,4),mapper)) {
            mock.mode=mode;assertThatThrownBy(()->provider.route(request())).isInstanceOf(PricingException.class)
                    .satisfies(error->assertThat(((PricingException)error).code()).isEqualTo("ROUTE_NOT_FOUND"));assertThat(mock.calls.get()).isEqualTo(1);
        }
    }
    @Test void normalizesDocumentedNanosecondDurationsToVerifiedMilliseconds() throws Exception {
        try(var mock=new GoogleRoutesMock();var provider=provider(settings(mock.endpoint(),0,60,4),mapper)) {
            mock.mode="FRACTION";assertThat(provider.route(request()).durationSeconds()).isEqualByComparingTo("60.123");
        }
    }
    @Test void retryIsBoundedAndConsumesTheBudget() throws Exception {
        try(var mock=new GoogleRoutesMock();var provider=provider(settings(mock.endpoint(),1,2,4),mapper)) {
            mock.mode="RETRY";assertThat(provider.route(request()).validFor(request())).isTrue();assertThat(mock.calls.get()).isEqualTo(2);
            assertThatThrownBy(()->provider.route(request())).isInstanceOf(PricingException.class).satisfies(error->assertThat(((PricingException)error).code()).isEqualTo("ROUTING_RATE_LIMITED"));
        }
    }
    @Test void anonymousRetriesCannotConsumeAuthenticatedPricingReserve() throws Exception {
        var budget=new eu.taxido.backend.pricing.application.GoogleCallBudget(3,1);
        try(var mock=new GoogleRoutesMock();var provider=provider(settings(mock.endpoint(),1,60,4),mapper,budget)) {
            mock.mode="HTTP503";
            assertThatThrownBy(()->provider.publicRoute(request())).isInstanceOf(PricingException.class);
            assertThat(mock.calls.get()).isEqualTo(2);
            assertThatThrownBy(()->provider.publicRoute(request())).isInstanceOf(PricingException.class);
            assertThat(mock.calls.get()).isEqualTo(2);
            mock.mode="OK";assertThat(provider.ownedQuoteRoute(request(), java.util.UUID.randomUUID()).validFor(request())).isTrue();assertThat(mock.calls.get()).isEqualTo(3);
        }
    }
    @ParameterizedTest @ValueSource(strings={"HTTP429","HTTP403","HTTP400","REDIRECT","HTTP503"})
    void onlyTransientServerErrorsRetry(String mode) throws Exception {
        try(var mock=new GoogleRoutesMock();var provider=provider(settings(mock.endpoint(),1,60,4),mapper)) {
            mock.mode=mode;assertThatThrownBy(()->provider.route(request())).isInstanceOf(PricingException.class);
            assertThat(mock.calls.get()).isEqualTo(mode.equals("HTTP503")?2:1);
        }
    }
    @ParameterizedTest @ValueSource(strings={"HEADERS","BODY_TIMEOUT"})
    void deadlineIncludesBody(String mode) throws Exception {
        try(var mock=new GoogleRoutesMock();var provider=provider(new GoogleRoutesSettings(KEY,mock.endpoint(),true,"test",
                Duration.ofMillis(100),Duration.ofMillis(350),0,262144,4,60,100),mapper)) {
            mock.mode=mode;if(mode.equals("HEADERS")) mock.delayMillis=1000;
            assertThatThrownBy(()->provider.route(request())).isInstanceOf(PricingException.class).satisfies(error->assertThat(((PricingException)error).code()).isEqualTo("ROUTING_TIMEOUT"));
        }
    }
    @Test void concurrencyRejectsInsteadOfQueuing() throws Exception {
        try(var mock=new GoogleRoutesMock();var provider=provider(settings(mock.endpoint(),0,60,1),mapper);var pool=Executors.newSingleThreadExecutor()) {
            mock.delayMillis=150;var pending=pool.submit(()->provider.route(request()));
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(2);while(mock.calls.get()==0 && System.nanoTime()<deadline) Thread.sleep(5);
            assertThatThrownBy(()->provider.route(request())).isInstanceOf(PricingException.class).satisfies(error->assertThat(((PricingException)error).code()).isEqualTo("ROUTING_BUSY"));pending.get(2,TimeUnit.SECONDS);
        }
    }
    @Test void pointsOutsideTheFormerCoverageAndNearbySnapsAreAccepted() throws Exception {
        try(var mock=new GoogleRoutesMock();var provider=provider(settings(mock.endpoint(),0,60,4),mapper)) {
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
    @Test void directPlacesAndCoordinatesPreserveWaypointOrder() throws Exception {
        try(var mock=new GoogleRoutesMock();var provider=provider(settings(mock.endpoint(),0,60,4),mapper)) {
            mock.placeLocations=java.util.Map.of("pickup-id",request().pickup(),"via-id",point("48.2","17.2"),"destination-id",request().dropoff());
            var route=new RouteRequest(request().pickup(),request().dropoff(),java.util.List.of(point("48.2","17.2")));
            assertThat(provider.publicRoute(route,java.util.Map.of(0,"pickup-id",1,"via-id",2,"destination-id")).validFor(route)).isTrue();
            var input=mock.requests.getFirst();
            assertThat(input.at("/origin/placeId").asString()).isEqualTo("pickup-id");
            assertThat(input.at("/intermediates/0/placeId").asString()).isEqualTo("via-id");
            assertThat(input.at("/destination/placeId").asString()).isEqualTo("destination-id");
            assertThat(input.get("origin").has("location")).isFalse();
            assertThat(provider.ownedQuoteRoute(route,java.util.UUID.randomUUID(),java.util.Map.of(2,"destination-id")).validFor(route)).isTrue();
            assertThat(mock.requests.getLast().get("origin").has("location")).isTrue();
            assertThatThrownBy(()->provider.publicRoute(route,java.util.Map.of(2,"unknown-id")))
                    .isInstanceOfSatisfying(PricingException.class,error->assertThat(error.code()).isEqualTo("ROUTE_NOT_FOUND"));
            assertThatThrownBy(()->provider.publicRoute(route,java.util.Map.of(2,"pickup-id")))
                    .isInstanceOfSatisfying(PricingException.class,error->assertThat(error.code()).isEqualTo("ROUTING_INVALID"));
        }
    }
    @ParameterizedTest @ValueSource(strings={"","short","key with whitespace and sensitive data"})
    void missingOrInvalidKeysFailWithoutDisclosure(String key) throws Exception {
        var settings=new GoogleRoutesSettings(key,GoogleRoutesRoutingProvider.ENDPOINT,false,"test",Duration.ofMillis(100),Duration.ofSeconds(2),0,262144,4,60,100);
        assertThat(settings.toString()).doesNotContain(key.isEmpty()?"apiKey":key);
        assertThatThrownBy(()->provider(settings,mapper)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage("A restricted server Google Routes key is required.");
    }
    @Test void loopbackRequiresIsolatedModeAndUnavailableTransportNeverFallsBack() throws Exception {
        String endpoint;try(var mock=new GoogleRoutesMock()) {endpoint=mock.endpoint();}
        var production=new GoogleRoutesSettings(KEY,endpoint,false,"test",Duration.ofMillis(100),Duration.ofSeconds(2),0,262144,4,60,100);
        assertThatThrownBy(()->provider(production,mapper)).isInstanceOf(IllegalArgumentException.class);
        try(var provider=provider(settings(endpoint,0,60,4),mapper)) {
            assertThatThrownBy(()->provider.route(request())).isInstanceOf(PricingException.class)
                    .satisfies(error->assertThat(((PricingException)error).code()).isEqualTo("ROUTING_UNAVAILABLE"));
        }
    }
    @ParameterizedTest @ValueSource(strings={"http://routes.googleapis.com/directions/v2:computeRoutes","https://evil.test/directions/v2:computeRoutes","http://169.254.169.254/directions/v2:computeRoutes","https://routes.googleapis.com/directions/v2:computeRoutes?key=secret","http://localhost:1234/directions/v2:computeRoutes"})
    void rejectsUnapprovedEndpoints(String endpoint) throws Exception {
        assertThatThrownBy(()->provider(settings(endpoint,0,60,4),mapper)).isInstanceOf(IllegalArgumentException.class);
    }
    private GoogleRoutesSettings settings(String endpoint,int retries,int budget,int concurrent) {
        return new GoogleRoutesSettings(KEY,endpoint,true,"test",Duration.ofMillis(100),Duration.ofSeconds(2),retries,262144,concurrent,budget,100);
    }
    private PilotCoverage coverage() throws Exception {
        Path file=directory.resolve("coverage.json");Files.writeString(file,"""
                {"approvalReference":"LOCAL_STUB_TEST_ONLY","cells":[{"regionCode":"TEST","municipalityCode":"TEST_CITY",
                "minLatitude":48,"maxLatitude":49,"minLongitude":17,"maxLongitude":18}]}
                """);return new PilotCoverage(file,mapper);
    }
    private RouteRequest request() {return new RouteRequest(point("48.1","17.1"),point("48.4","17.4"));}
    private RouteRequest.Point point(String lat,String lng) {return new RouteRequest.Point(new BigDecimal(lat),new BigDecimal(lng));}
    @Test void unknownCoverageFieldsAndOverlappingCellsCannotBeEnabled() throws Exception {
        var path=directory.resolve("bad.json");Files.writeString(path,"{\"approvalReference\":\"TEST\",\"cells\":[],\"url\":\"http://evil\"}");
        assertThatThrownBy(()->new PilotCoverage(path,mapper)).isInstanceOf(IllegalArgumentException.class);
        var good=directory.resolve("coverage.json");coverage();String data=Files.readString(good);String cell=data.substring(data.indexOf("[{" )+1,data.indexOf("}]" )+1);
        Files.writeString(path,data.replace(cell,cell+","+cell));assertThatThrownBy(()->new PilotCoverage(path,mapper)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void stopsValidateOrderLimitsAndConsecutiveDuplicates() {
        assertThatThrownBy(()->new RouteRequest(request().pickup(),request().dropoff(),java.util.Collections.nCopies(9,point("48.2","17.2")))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->new RouteRequest(request().pickup(),request().dropoff(),java.util.List.of(request().pickup()))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->point("91","17")).isInstanceOf(IllegalArgumentException.class);
    }
}
