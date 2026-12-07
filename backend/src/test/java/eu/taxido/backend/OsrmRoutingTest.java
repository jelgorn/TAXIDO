package eu.taxido.backend;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import eu.taxido.backend.pricing.application.PricingException;
import eu.taxido.backend.pricing.domain.RouteRequest;
import eu.taxido.backend.pricing.infrastructure.OsrmRoutingProvider;
import eu.taxido.backend.pricing.infrastructure.OsrmSettings;
import eu.taxido.backend.pricing.infrastructure.PilotCoverage;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OsrmRoutingTest {
    @TempDir Path directory;
    private final ObjectMapper mapper=new ObjectMapper();
    private final SimpleMeterRegistry metrics=new SimpleMeterRegistry();
    private RouteRequest.Point point(String lat,String lon) {return new RouteRequest.Point(new BigDecimal(lat),new BigDecimal(lon));}
    private RouteRequest request() {return new RouteRequest(point("48.1","17.1"),point("48.4","17.4"));}
    private PilotCoverage coverage() throws Exception {
        Path path=directory.resolve("coverage.json");Files.writeString(path,"""
                {"approvalReference":"ISOLATED_TEST_ONLY","cells":[{"regionCode":"TEST","municipalityCode":"TEST_CITY",
                "minLatitude":48,"maxLatitude":49,"minLongitude":17,"maxLongitude":18}]}
                """);return new PilotCoverage(path,mapper);
    }
    private OsrmSettings settings(String url,int retries,int budget,int concurrent) {
        return new OsrmSettings(true,url,"127.0.0.1",true,Duration.ofMillis(100),Duration.ofSeconds(2),retries,262144,concurrent,budget,100,"test");
    }
    @Test void realHttpAdapterUsesDrivingLonLatAndPreservesStopsAndUnits() throws Exception {
        try(var mock=new OsrmMock();var provider=new OsrmRoutingProvider(settings(mock.origin(),0,60,4),coverage(),mapper,metrics)) {
            var request=new RouteRequest(point("48.1","17.1"),point("48.4","17.4"),List.of(point("48.2","17.2"),point("48.3","17.3")));
            var result=provider.route(request);assertThat(result.validFor(request)).isTrue();
            assertThat(result.distanceMeters()).isEqualByComparingTo("3000");assertThat(result.durationSeconds()).isEqualByComparingTo("180");
            assertThat(mock.paths.getFirst()).startsWith("/route/v1/driving/17.1,48.1;17.2,48.2;17.3,48.3;17.4,48.4?");
            assertThat(result.request().stops()).containsExactlyElementsOf(request.stops());assertThat(result.pickupRegionCode()).isEqualTo("TEST");
        }
    }
    @ParameterizedTest @ValueSource(strings={"JSON","NO_ROUTES","ZERO","NEGATIVE","DURATION","STRING_METRIC","WAYPOINTS","SNAP","LEGS","HTML","OVERSIZE",
            "HTTP200_NO_ROUTE","DUPLICATE_CODE","TRAILING_JSON","MISSING_METRIC","NON_FINITE"})
    void invalidResponsesAreRejectedWithoutRetry(String mode) throws Exception {
        try(var mock=new OsrmMock();var provider=new OsrmRoutingProvider(settings(mock.origin(),1,60,4),coverage(),mapper,metrics)) {
            mock.mode=mode;assertThatThrownBy(()->provider.route(request())).isInstanceOf(PricingException.class)
                    .satisfies(error->assertThat(((PricingException)error).code()).isEqualTo("ROUTING_INVALID"));
            assertThat(mock.calls.get()).isEqualTo(1);
        }
    }
    @ParameterizedTest @ValueSource(strings={"HTTP400_NO_ROUTE","NO_SEGMENT"})
    void noRouteAndNoSegmentAreStable422WithoutRetry(String mode) throws Exception {
        try(var mock=new OsrmMock();var provider=new OsrmRoutingProvider(settings(mock.origin(),1,60,4),coverage(),mapper,metrics)) {
            mock.mode=mode;assertThatThrownBy(()->provider.route(request())).isInstanceOf(PricingException.class)
                    .satisfies(error->assertThat(((PricingException)error).status().value()).isEqualTo(422));assertThat(mock.calls.get()).isEqualTo(1);
        }
    }
    @Test void temporary503CanRetryOnceButPersistentFailureIsBounded() throws Exception {
        try(var mock=new OsrmMock();var provider=new OsrmRoutingProvider(settings(mock.origin(),1,60,4),coverage(),mapper,metrics)) {
            mock.mode="RETRY";assertThat(provider.route(request()).distanceMeters()).isEqualByComparingTo("1000");assertThat(mock.calls.get()).isEqualTo(2);
            mock.reset();mock.mode="HTTP503";assertThatThrownBy(()->provider.route(request())).isInstanceOf(PricingException.class);assertThat(mock.calls.get()).isEqualTo(2);
            mock.reset();provider.route(request());
            assertThat(metrics.get("taxido.pricing.routing.duration").tags("provider","osrm","outcome","OK").timer().count()).isEqualTo(2);
            assertThat(metrics.get("taxido.pricing.routing.duration").tags("provider","osrm","outcome","ROUTING_UNAVAILABLE").timer().count()).isEqualTo(1);
        }
    }
    @ParameterizedTest @ValueSource(strings={"HTTP400","HTTP404","REDIRECT","RATE_LIMIT"})
    void redirectsAndPermanentFailuresAreNeverFollowedOrRetried(String mode) throws Exception {
        try(var mock=new OsrmMock();var provider=new OsrmRoutingProvider(settings(mock.origin(),1,60,4),coverage(),mapper,metrics)) {
            mock.mode=mode;assertThatThrownBy(()->provider.route(request())).isInstanceOf(PricingException.class);assertThat(mock.calls.get()).isEqualTo(1);
        }
    }
    @ParameterizedTest @ValueSource(strings={"HEADERS","BODY_TIMEOUT"})
    void responseDeadlineIncludesBodyAndCancellationIsBounded(String mode) throws Exception {
        try(var mock=new OsrmMock();var provider=new OsrmRoutingProvider(new OsrmSettings(true,mock.origin(),"127.0.0.1",true,
                Duration.ofMillis(100),Duration.ofMillis(350),0,262144,4,60,100,"test"),coverage(),mapper,metrics)) {
            mock.mode=mode;if(mode.equals("HEADERS")) mock.delayMillis=1000;
            long start=System.nanoTime();assertThatThrownBy(()->provider.route(request())).isInstanceOf(PricingException.class)
                    .satisfies(error->assertThat(((PricingException)error).code()).isEqualTo("ROUTING_TIMEOUT"));
            assertThat(Duration.ofNanos(System.nanoTime()-start)).isLessThan(Duration.ofSeconds(2));
            assertThat(metrics.get("taxido.pricing.routing.duration").tags("provider","osrm","outcome","ROUTING_TIMEOUT").timer().count()).isEqualTo(1);
        }
    }
    @Test void unavailableLoopbackServiceFailsWithoutGeometricFallback() throws Exception {
        String url;try(var mock=new OsrmMock()) {url=mock.origin();}
        try(var provider=new OsrmRoutingProvider(settings(url,0,60,4),coverage(),mapper,metrics)) {
            assertThatThrownBy(()->provider.route(request())).isInstanceOf(PricingException.class);
        }
    }
    @Test void upstreamBudgetIncludesRetriesAndRejectsUnboundedTraffic() throws Exception {
        try(var mock=new OsrmMock();var provider=new OsrmRoutingProvider(settings(mock.origin(),0,2,4),coverage(),mapper,metrics)) {
            provider.route(request());provider.route(request());assertThatThrownBy(()->provider.route(request())).isInstanceOf(PricingException.class)
                    .satisfies(error->assertThat(((PricingException)error).code()).isEqualTo("ROUTING_RATE_LIMITED"));assertThat(mock.calls.get()).isEqualTo(2);
        }
    }
    @Test void concurrencyLimitRejectsInsteadOfQueuing() throws Exception {
        try(var mock=new OsrmMock();var provider=new OsrmRoutingProvider(settings(mock.origin(),0,60,1),coverage(),mapper,metrics);var pool=Executors.newSingleThreadExecutor()) {
            mock.delayMillis=150;var pending=pool.submit(()->provider.route(request()));
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(2);while(mock.calls.get()==0 && System.nanoTime()<deadline) Thread.sleep(5);
            assertThatThrownBy(()->provider.route(request())).isInstanceOf(PricingException.class)
                    .satisfies(error->assertThat(((PricingException)error).code()).isEqualTo("ROUTING_BUSY"));pending.get(2,TimeUnit.SECONDS);
        }
    }
    @ParameterizedTest @ValueSource(strings={"http://router.project-osrm.org:80","http://169.254.169.254:80","http://0.0.0.0:5000","http://2130706433:5000",
            "http://127.0.0.1:5000/evil","http://127.0.0.1:5000?x=1","http://user@127.0.0.1:5000","http://127.0.0.2:5000","file:///etc/passwd"})
    void unsafeConfiguredOriginsFailStartupWithoutNetwork(String origin) throws Exception {
        assertThatThrownBy(()->new OsrmRoutingProvider(settings(origin,0,60,4),coverage(),mapper,metrics)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void unknownGeographyAndBoundaryPointsFailBeforeHttp() throws Exception {
        try(var mock=new OsrmMock();var provider=new OsrmRoutingProvider(settings(mock.origin(),0,60,4),coverage(),mapper,metrics)) {
            assertThatThrownBy(()->provider.route(new RouteRequest(point("47","17.1"),request().dropoff()))).isInstanceOf(PricingException.class);
            assertThatThrownBy(()->provider.route(new RouteRequest(point("48","17.1"),request().dropoff()))).isInstanceOf(PricingException.class);
            assertThat(mock.calls.get()).isZero();
        }
    }
    @Test void unknownCoverageFieldsAndOverlappingCellsCannotBeEnabled() throws Exception {
        var path=directory.resolve("bad.json");Files.writeString(path,"{\"approvalReference\":\"TEST\",\"cells\":[],\"url\":\"http://evil\"}");
        assertThatThrownBy(()->new PilotCoverage(path,mapper)).isInstanceOf(IllegalArgumentException.class);
        var good=directory.resolve("coverage.json");coverage();String data=Files.readString(good);String cell=data.substring(data.indexOf("[{" )+1,data.indexOf("}]" )+1);
        Files.writeString(path,data.replace(cell,cell+","+cell));assertThatThrownBy(()->new PilotCoverage(path,mapper)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void stopsValidateOrderLimitsAndConsecutiveDuplicates() {
        assertThatThrownBy(()->new RouteRequest(request().pickup(),request().dropoff(),java.util.Collections.nCopies(9,point("48.2","17.2")))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->new RouteRequest(request().pickup(),request().dropoff(),List.of(request().pickup()))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->point("91","17")).isInstanceOf(IllegalArgumentException.class);
    }
}
