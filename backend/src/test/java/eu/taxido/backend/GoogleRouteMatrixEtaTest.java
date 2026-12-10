package eu.taxido.backend;

import java.math.BigDecimal;
import java.time.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import eu.taxido.backend.bookings.application.DispatchPickup;
import eu.taxido.backend.dispatch.application.DriverPickupEtaProvider.*;
import eu.taxido.backend.dispatch.application.AutomaticDispatchClaim;
import eu.taxido.backend.dispatch.application.AutomaticDispatchCoordination;
import eu.taxido.backend.pricing.application.GoogleUsageBudget;
import eu.taxido.backend.pricing.application.GoogleUsageTelemetry;
import eu.taxido.backend.dispatch.infrastructure.GoogleRouteMatrixEtaProvider;
import eu.taxido.backend.pricing.application.GoogleCallBudget;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class GoogleRouteMatrixEtaTest {
    final Clock clock=Clock.systemUTC();
    DispatchPickup pickup() {return new DispatchPickup(UUID.randomUUID(),"ECONOMY",0,new BigDecimal("48"),new BigDecimal("17"),clock.instant().plusSeconds(600));}
    LocationSnapshot location() {var now=clock.instant();return new LocationSnapshot(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),48.001,17.001,10,now,now,now.plusSeconds(30));}
    GoogleRouteMatrixEtaProvider provider(MatrixHttpStub stub,Map<String,String> overrides,GoogleCallBudget budget) {
        var values=new java.util.HashMap<>(overrides);values.put("endpoint",stub.endpoint());
        return new GoogleRouteMatrixEtaProvider(Ad02Settings.settings(values),clock,new ObjectMapper(),budget,new SimpleMeterRegistry(),usage(),new GoogleUsageTelemetry(new SimpleMeterRegistry()));
    }
    private GoogleUsageBudget usage() {
        var usage=mock(GoogleUsageBudget.class);when(usage.matrixConfigured()).thenReturn(true);return usage;
    }
    private EtaBatch estimate(GoogleRouteMatrixEtaProvider provider,DispatchPickup pickup,List<LocationSnapshot> candidates,Instant deadline) {
        return estimate(provider,pickup,candidates,deadline,(elements,round)->true);
    }
    private EtaBatch estimate(GoogleRouteMatrixEtaProvider provider,DispatchPickup pickup,List<LocationSnapshot> candidates,Instant deadline,AttemptBudget budget) {
        var claim=new AutomaticDispatchClaim(pickup.bookingId(),UUID.randomUUID(),1,deadline);
        var coordination=mock(AutomaticDispatchCoordination.class);
        var month=LocalDate.of(2026,1,1);
        when(coordination.reserveEta(eq(claim),anyInt(),anyBoolean())).thenAnswer(call->
                new AutomaticDispatchCoordination.EtaReservation(budget.reserve(call.getArgument(1),call.getArgument(2)),month));
        when(coordination.canSendGoogle(claim,month)).thenReturn(true);
        return provider.estimateClaimed(pickup,candidates,deadline,claim,coordination);
    }

    @Test void unorderedMatrixCorrelatesIdentityAndUsesOneTrustedDestination() {
        try(var stub=new MatrixHttpStub();var provider=provider(stub,Map.of(),new GoogleCallBudget(120,20))) {
            var pickup=pickup();var origins=List.of(location(),location());var batch=estimate(provider,pickup,origins,clock.instant().plusSeconds(4));
            assertThat(batch.outcome()).isEqualTo(Outcome.SUCCESS);assertThat(batch.results()).hasSize(2);
            for(int i=0;i<2;i++) {assertThat(batch.results().get(i).origin()).isEqualTo(origins.get(i));assertThat(batch.results().get(i).pickup()).isEqualTo(pickup);}
            assertThat(batch.results().get(1).durationSeconds()).isEqualByComparingTo("90");
            var request=stub.requests.getFirst();assertThat(request.get("origins")).hasSize(2);assertThat(request.get("destinations")).hasSize(1);
            assertThat(request.get("routingPreference").asString()).isEqualTo("TRAFFIC_AWARE");assertThat(request.get("travelMode").asString()).isEqualTo("DRIVE");
            assertThat(request.get("destinations").get(0).path("waypoint").path("location").path("latLng").get("latitude").asDouble()).isEqualTo(48);
            assertThat(stub.masks).containsExactly(GoogleRouteMatrixEtaProvider.FIELD_MASK);
            assertThat(batch.results().getFirst().validUntil()).isBeforeOrEqualTo(batch.results().getFirst().computedAt().plusSeconds(5));
        }
    }
    @ParameterizedTest
    @EnumSource(value=Outcome.class,names={"SUCCESS","TRANSPORT_FAILURE","TIMEOUT","PROVIDER_FAILURE","BUDGET_EXHAUSTED"})
    void controlledMatrixDoesNotReplayPost(Outcome expected) {
        var meters=new SimpleMeterRegistry();
        try(var stub=new MatrixHttpStub();
                var provider=new GoogleRouteMatrixEtaProvider(Ad02Settings.settings(Map.of(
                        "endpoint",stub.endpoint(),"retries","0","candidates","2","minimum-candidates","2","booking-elements","2",
                        "response-timeout","PT1S")),clock,new ObjectMapper(),new GoogleCallBudget(120,20),
                        meters,usage(),new GoogleUsageTelemetry(meters))) {
            stub.disconnect=expected==Outcome.TRANSPORT_FAILURE;
            if(expected==Outcome.TIMEOUT) stub.delayMillis=2000;
            if(expected==Outcome.PROVIDER_FAILURE) stub.status=503;
            boolean allowed=expected!=Outcome.BUDGET_EXHAUSTED;
            var reservations=new ArrayList<Integer>();
            var result=estimate(provider,pickup(),List.of(location(),location()),clock.instant().plusSeconds(4),(elements,initial)->{
                assertThat(initial).isTrue();
                assertThat(stub.calls.get()).isZero();
                reservations.add(elements);
                return allowed;
            });

            assertThat(result.outcome()).isEqualTo(expected);
            assertThat(reservations).containsExactly(2);
            assertThat(stub.calls.get()).isEqualTo(allowed?1:0);
            assertThat(stub.upgradeRequests.get()).isZero();
            assertThat(meters.find("taxido.google.provider.attempts").tag("attempt","retry").counters()).isEmpty();
            int sends=meters.find("taxido.google.provider.attempts").tag("attempt","initial").counters()
                    .stream().mapToInt(counter->(int)counter.count()).sum();
            assertThat(sends).isEqualTo(allowed?1:0);
            if(allowed) {
                assertThat(stub.requestLines).containsExactly("POST HTTP/1.1");
                assertThat(stub.requests.getFirst().get("origins")).hasSize(2);
                assertThat(stub.requests.getFirst().get("destinations")).hasSize(1);
            }
        }
    }

    @Test void slowPersistentReservationCannotExtendTheHttpRoundDeadline() {
        try(var stub=new MatrixHttpStub();var provider=provider(stub,Map.of("connect-timeout","PT0.05S","response-timeout","PT0.1S","round-deadline","PT0.2S"),new GoogleCallBudget(120,20))) {
            var reservations=new java.util.concurrent.atomic.AtomicInteger();
            var result=estimate(provider,pickup(),List.of(location()),clock.instant().plusSeconds(4),(elements,round)->{
                reservations.incrementAndGet();try {Thread.sleep(250);} catch(InterruptedException interrupted) {Thread.currentThread().interrupt();}return true;
            });
            assertThat(result.outcome()).isEqualTo(Outcome.TIMEOUT);assertThat(reservations.get()).isEqualTo(1);assertThat(stub.calls.get()).isZero();
        }
    }
    @Test void providerRetryCannotBypassThePersistentAttemptReservation() {
        try(var stub=new MatrixHttpStub();var provider=provider(stub,Map.of(),new GoogleCallBudget(120,20))) {
            stub.status=503;var rounds=new java.util.ArrayList<Boolean>();
            var result=estimate(provider,pickup(),List.of(location()),clock.instant().plusSeconds(4),(elements,round)->{assertThat(elements).isEqualTo(1);rounds.add(round);return rounds.size()==1;});
            assertThat(result.outcome()).isEqualTo(Outcome.BUDGET_EXHAUSTED);assertThat(rounds).containsExactly(true,false);assertThat(stub.calls.get()).isEqualTo(1);
        }
    }
    @ParameterizedTest @ValueSource(strings={"{broken","{}","[] true","[{\"originIndex\":0,\"destinationIndex\":1,\"status\":{}}]",
            "[{\"originIndex\":-1,\"destinationIndex\":0,\"status\":{}}]","[{\"originIndex\":2,\"destinationIndex\":0,\"status\":{}}]",
            "[{\"originIndex\":0,\"destinationIndex\":0,\"status\":{}},{\"originIndex\":0,\"destinationIndex\":0,\"status\":{}}]",
            "[{\"destinationIndex\":0,\"status\":{}}]"})
    void malformedOrInvalidIndicesCannotAuthorizeAnOffer(String response) {
        try(var stub=new MatrixHttpStub();var provider=provider(stub,Map.of(),new GoogleCallBudget(120,20))) {
            stub.response=response;assertThat(estimate(provider,pickup(),List.of(location()),clock.instant().plusSeconds(4)).outcome()).isEqualTo(Outcome.PROVIDER_FAILURE);
        }
    }
    @ParameterizedTest @ValueSource(strings={"\"-1s\"","\"NaNs\"","\"604801s\"","\"1e3s\"","null","0","\"0s\""})
    void invalidDurationDoesNotBecomeZero(String duration) {
        try(var stub=new MatrixHttpStub();var provider=provider(stub,Map.of(),new GoogleCallBudget(120,20))) {
            stub.response=element("100",duration,"{}");assertThat(estimate(provider,pickup(),List.of(location()),clock.instant().plusSeconds(4)).outcome()).isEqualTo(Outcome.PROVIDER_FAILURE);
        }
    }
    @ParameterizedTest @ValueSource(strings={"null","\"100\"","-1","0","10000001","1.5","9223372036854775808"})
    void invalidRoadDistanceIsRejected(String distance) {
        try(var stub=new MatrixHttpStub();var provider=provider(stub,Map.of(),new GoogleCallBudget(120,20))) {
            stub.response=element(distance,"\"1s\"","{}");assertThat(estimate(provider,pickup(),List.of(location()),clock.instant().plusSeconds(4)).outcome()).isEqualTo(Outcome.PROVIDER_FAILURE);
        }
    }
    @Test void missingAndElementErrorsRemainFailuresWhileValidOtherOriginSurvives() {
        try(var stub=new MatrixHttpStub();var provider=provider(stub,Map.of(),new GoogleCallBudget(120,20))) {
            stub.response=element("100","\"1s\"","{}");var batch=estimate(provider,pickup(),List.of(location(),location()),clock.instant().plusSeconds(4));
            assertThat(batch.outcome()).isEqualTo(Outcome.PARTIAL_FAILURE);assertThat(batch.results().get(1).outcome()).isEqualTo(Outcome.PROVIDER_FAILURE);
            stub.response=element("100","\"1s\"","{\"code\":13}");assertThat(estimate(provider,pickup(),List.of(location()),clock.instant().plusSeconds(4)).outcome()).isEqualTo(Outcome.PROVIDER_FAILURE);
        }
    }
    @Test void noRouteIsNotOutageAndZeroRequiresExactProviderConfirmedOrigin() {
        try(var stub=new MatrixHttpStub();var provider=provider(stub,Map.of(),new GoogleCallBudget(120,20))) {
            stub.response="[{\"originIndex\":0,\"destinationIndex\":0,\"status\":{},\"condition\":\"ROUTE_NOT_FOUND\"}]";
            for(int i=0;i<6;i++) assertThat(estimate(provider,pickup(),List.of(location()),clock.instant().plusSeconds(4)).outcome()).isEqualTo(Outcome.NO_ROUTE);
            stub.response=element("0","\"0s\"","{}");var now=clock.instant();
            var same=new LocationSnapshot(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),48,17,10,now,now,now.plusSeconds(30));
            assertThat(estimate(provider,pickup(),List.of(same),clock.instant().plusSeconds(4)).outcome()).isEqualTo(Outcome.SUCCESS);
        }
    }
    @ParameterizedTest @ValueSource(ints={429,500,502,503,302,403})
    void transportStatusesHaveBoundedRetryAndNoRedirect(int status) {
        try(var stub=new MatrixHttpStub();var provider=provider(stub,Map.of(),new GoogleCallBudget(120,20))) {
            stub.status=status;var batch=estimate(provider,pickup(),List.of(location()),clock.instant().plusSeconds(4));
            assertThat(batch.outcome()).isEqualTo(status==429?Outcome.BUDGET_EXHAUSTED:Outcome.PROVIDER_FAILURE);
            assertThat(stub.calls.get()).isEqualTo(status>=500?2:1);
        }
    }
    @Test void bodySizeContentTypeEncodingAndCredentialsAreConservative() {
        try(var stub=new MatrixHttpStub();var provider=provider(stub,Map.of(),new GoogleCallBudget(120,20))) {
            stub.response="x".repeat(70000);assertThat(estimate(provider,pickup(),List.of(location()),clock.instant().plusSeconds(4)).outcome()).isEqualTo(Outcome.PROVIDER_FAILURE);
            stub.response=null;stub.contentType="text/html";assertThat(estimate(provider,pickup(),List.of(location()),clock.instant().plusSeconds(4)).outcome()).isEqualTo(Outcome.PROVIDER_FAILURE);
            stub.contentType="application/json";stub.encoding="gzip";assertThat(estimate(provider,pickup(),List.of(location()),clock.instant().plusSeconds(4)).outcome()).isEqualTo(Outcome.PROVIDER_FAILURE);
            assertThat(Ad02Settings.settings(Map.of()).toString()).doesNotContain("isolated-ad02-key");
        }
    }
    @Test void timeoutAndExpiredDeadlineDoNotProduceFallback() {
        try(var stub=new MatrixHttpStub();var provider=provider(stub,Map.of("connect-timeout","PT0.05S","response-timeout","PT0.1S","round-deadline","PT0.2S"),new GoogleCallBudget(120,20))) {
            stub.delayMillis=300;assertThat(estimate(provider,pickup(),List.of(location()),clock.instant().plusMillis(200)).outcome()).isEqualTo(Outcome.TIMEOUT);
            int count=stub.calls.get();assertThat(estimate(provider,pickup(),List.of(location()),clock.instant().minusSeconds(1)).outcome()).isEqualTo(Outcome.TIMEOUT);assertThat(stub.calls.get()).isEqualTo(count);
        }
    }
    @Test void bookingElementsAndSharedPricingReservePreventFurtherCalls() {
        var shared=new GoogleCallBudget(3,1);assertThat(shared.acquire(true)).isTrue();
        try(var stub=new MatrixHttpStub();var provider=provider(stub,Map.of(),shared)) {
            assertThat(estimate(provider,pickup(),List.of(location()),clock.instant().plusSeconds(4)).outcome()).isEqualTo(Outcome.SUCCESS);
            assertThat(estimate(provider,pickup(),List.of(location()),clock.instant().plusSeconds(4)).outcome()).isEqualTo(Outcome.BUDGET_EXHAUSTED);
            assertThat(shared.acquire(true)).isTrue();assertThat(stub.calls.get()).isEqualTo(1);
        }
        try(var stub=new MatrixHttpStub();var provider=provider(stub,Map.of("booking-elements","1"),new GoogleCallBudget(120,20))) {
            var pickup=pickup();assertThat(estimate(provider,pickup,List.of(location()),clock.instant().plusSeconds(4)).outcome()).isEqualTo(Outcome.SUCCESS);
            assertThat(estimate(provider,pickup,List.of(location()),clock.instant().plusSeconds(4)).outcome()).isEqualTo(Outcome.BUDGET_EXHAUSTED);assertThat(stub.calls.get()).isEqualTo(1);
        }
    }
    @ParameterizedTest @ValueSource(strings={"http://routes.googleapis.com/distanceMatrix/v2:computeRouteMatrix","https://evil.example/distanceMatrix/v2:computeRouteMatrix","http://localhost:8080/distanceMatrix/v2:computeRouteMatrix","http://127.0.0.1:8080/distanceMatrix/v2:computeRouteMatrix?key=secret"})
    void endpointAllowlistRejectsUntrustedHosts(String endpoint) {
        assertThatThrownBy(()->new GoogleRouteMatrixEtaProvider(Ad02Settings.settings(Map.of("endpoint",endpoint)),clock,new ObjectMapper(),new GoogleCallBudget(120,20),new SimpleMeterRegistry(),usage(),new GoogleUsageTelemetry(new SimpleMeterRegistry())))
                .isInstanceOf(IllegalArgumentException.class).hasMessageNotContaining("secret");
    }
    static String element(String distance,String duration,String status) {return "[{\"originIndex\":0,\"destinationIndex\":0,\"status\":"+status+",\"condition\":\"ROUTE_EXISTS\",\"distanceMeters\":"+distance+",\"duration\":"+duration+"}]";}
    @Test void duplicateKeysAndProviderFallbackCannotBeMisreadAsSuccess() {
        try(var stub=new MatrixHttpStub();var provider=provider(stub,Map.of(),new GoogleCallBudget(120,20))) {
            stub.response=element("100","\"1s\"","{}").replace("\"originIndex\":0","\"originIndex\":1,\"originIndex\":0");
            assertThat(estimate(provider,pickup(),List.of(location()),clock.instant().plusSeconds(4)).outcome()).isEqualTo(Outcome.PROVIDER_FAILURE);
            stub.response=element("100","\"1s\"","{}").replace("\"condition\"","\"fallbackInfo\":{},\"condition\"");
            assertThat(estimate(provider,pickup(),List.of(location()),clock.instant().plusSeconds(4)).outcome()).isEqualTo(Outcome.PROVIDER_FAILURE);
        }
    }
    @Test void concurrencyLimitDoesNotQueueAnotherProviderRequest() throws Exception {
        try(var stub=new MatrixHttpStub();var provider=provider(stub,Map.of("concurrent-requests","1"),new GoogleCallBudget(120,20));
                var pool=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var entered=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);
            stub.beforeResponse=()->{entered.countDown();try {release.await(2,java.util.concurrent.TimeUnit.SECONDS);} catch(InterruptedException interrupted) {Thread.currentThread().interrupt();}};
            var first=pool.submit(()->estimate(provider,pickup(),List.of(location()),clock.instant().plusSeconds(4)));
            try {assertThat(entered.await(2,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                assertThat(estimate(provider,pickup(),List.of(location()),clock.instant().plusSeconds(4)).outcome()).isEqualTo(Outcome.BUDGET_EXHAUSTED);
                assertThat(stub.calls.get()).isEqualTo(1);
            } finally {release.countDown();}
            assertThat(first.get(2,java.util.concurrent.TimeUnit.SECONDS).outcome()).isEqualTo(Outcome.SUCCESS);
        }
    }
}
