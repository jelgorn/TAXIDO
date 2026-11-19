package eu.taxido.backend;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import eu.taxido.backend.bookings.application.DispatchPickup;
import eu.taxido.backend.dispatch.application.DriverPickupEtaProvider.*;
import eu.taxido.backend.dispatch.infrastructure.*;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.*;

class OsrmTableEtaTest {
    final Clock clock=Clock.systemUTC();
    DispatchPickup pickup() {return new DispatchPickup(UUID.randomUUID(),"ECONOMY",0,new BigDecimal("48"),new BigDecimal("17"),clock.instant().plusSeconds(600));}
    LocationSnapshot location() {var now=clock.instant();return new LocationSnapshot(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),48.001,17.001,10,now,now,now.plusSeconds(30));}
    OsrmTableEtaProvider provider(OsrmTableHttpStub stub,Map<String,String> values) {
        return new OsrmTableEtaProvider(Ad02Settings.settings(values),new OsrmDispatchSettings(stub.origin(),"127.0.0.1",true,100),clock,new ObjectMapper(),new SimpleMeterRegistry());
    }
    @Test void correlatedManyToOneMatrixUsesGetWithoutFallbackAndBoundsTtl() {
        try(var stub=new OsrmTableHttpStub();var provider=provider(stub,Map.of())) {
            var origins=List.of(location(),location());var pickup=pickup();var rounds=new ArrayList<Boolean>();
            var result=provider.estimate(pickup,origins,clock.instant().plusSeconds(4),(n,r)->{assertThat(n).isEqualTo(2);rounds.add(r);return true;});
            assertThat(result.outcome()).isEqualTo(Outcome.SUCCESS);assertThat(rounds).containsExactly(true);
            for(int i=0;i<2;i++) {var eta=result.results().get(i);assertThat(eta.origin()).isEqualTo(origins.get(i));assertThat(eta.pickup()).isEqualTo(pickup);
                assertThat(eta.provider()).isEqualTo("OSRM_TABLE");assertThat(eta.distanceMeters()).isEqualTo(501+i);
                assertThat(eta.validUntil()).isBeforeOrEqualTo(eta.computedAt().plusSeconds(5));assertThat(eta.current(clock.instant())).isTrue();}
            assertThat(stub.requests).singleElement().asString().contains("sources=0;1&destinations=2&annotations=duration,distance").doesNotContain("fallback");
        }
    }
    String table(String duration,String distance) {return "{\"code\":\"Ok\",\"sources\":[{\"location\":[17.001,48.001]}],\"destinations\":[{\"location\":[17,48]}],\"durations\":[["+duration+"]],\"distances\":[["+distance+"]]}";}
    @Test void pairedNullAndNoTableDoNotInventZeroRoutes() {
        try(var stub=new OsrmTableHttpStub();var provider=provider(stub,Map.of())) {
            for(String body:List.of(table("null","null"),"{\"code\":\"NoTable\"}")) {
                stub.response=body;var batch=provider.estimate(pickup(),List.of(location()),clock.instant().plusSeconds(4));
                assertThat(batch.outcome()).isEqualTo(Outcome.NO_ROUTE);assertThat(batch.results().getFirst().durationSeconds()).isNull();assertThat(batch.results().getFirst().distanceMeters()).isEqualTo(-1);
            }
        }
    }
    @Test void partialUnreachableMatrixRetainsTheOtherDriverAndHttpNoTableIsNoRoute() {
        try(var stub=new OsrmTableHttpStub();var provider=provider(stub,Map.of())) {
            stub.response=table("60","100").replace("\"sources\":[{\"location\":[17.001,48.001]}]","\"sources\":[{\"location\":[17.001,48.001]},{\"location\":[17.001,48.001]}]")
                    .replace("[[60]]","[[60],[null]]").replace("[[100]]","[[100],[null]]");
            var batch=provider.estimate(pickup(),List.of(location(),location()),clock.instant().plusSeconds(4));
            assertThat(batch.outcome()).isEqualTo(Outcome.PARTIAL_FAILURE);assertThat(batch.results().get(1).outcome()).isEqualTo(Outcome.NO_ROUTE);
            stub.status=400;stub.response="{\"code\":\"NoTable\"}";
            assertThat(provider.estimate(pickup(),List.of(location()),clock.instant().plusSeconds(4)).outcome()).isEqualTo(Outcome.NO_ROUTE);
            stub.response=table("60","100");
            assertThat(provider.estimate(pickup(),List.of(location()),clock.instant().plusSeconds(4)).outcome()).isEqualTo(Outcome.PROVIDER_FAILURE);
        }
    }
    @ParameterizedTest @ValueSource(strings={"null","-1","0","604801","\"NaN\"","{}"})
    void invalidOrUnpairedDurationFailsClosed(String duration) {
        try(var stub=new OsrmTableHttpStub();var provider=provider(stub,Map.of())) {stub.response=table(duration,"100");assertThat(provider.estimate(pickup(),List.of(location()),clock.instant().plusSeconds(4)).outcome()).isEqualTo(Outcome.PROVIDER_FAILURE);}
    }
    @ParameterizedTest @ValueSource(strings={"null","-1","0","10000001","\"NaN\""})
    void invalidDistanceFailsClosed(String distance) {
        try(var stub=new OsrmTableHttpStub();var provider=provider(stub,Map.of())) {stub.response=table("60",distance);assertThat(provider.estimate(pickup(),List.of(location()),clock.instant().plusSeconds(4)).outcome()).isEqualTo(Outcome.PROVIDER_FAILURE);}
    }
    @Test void wrongDimensionsDuplicateKeysTrailingTokensSnapAndOversizeFailClosed() {
        for(String body:List.of("{}","{broken",table("60","100")+" true",table("60","100").replace("[[60]]","[]"),
                table("60","100").replace("[[100]]","[[100,101]]"),table("60","100").replace("17.001,48.001","18,49"),
                table("60","100").replace("\"code\":\"Ok\"","\"code\":\"Ok\",\"code\":\"Ok\"")," ".repeat(1100)+table("60","100"))) {
            try(var stub=new OsrmTableHttpStub();var provider=provider(stub,Map.of("max-response-bytes","1024"))) {
                stub.response=body;assertThat(provider.estimate(pickup(),List.of(location()),clock.instant().plusSeconds(4)).outcome()).isEqualTo(Outcome.PROVIDER_FAILURE);
            }
        }
    }
    @Test void retryReservesDurableBudgetAndTimeoutCannotExtendRound() {
        try(var stub=new OsrmTableHttpStub();var provider=provider(stub,Map.of())) {
            stub.status=503;var rounds=new ArrayList<Boolean>();
            assertThat(provider.estimate(pickup(),List.of(location()),clock.instant().plusSeconds(4),(n,r)->{rounds.add(r);return rounds.size()==1;}).outcome()).isEqualTo(Outcome.BUDGET_EXHAUSTED);
            assertThat(rounds).containsExactly(true,false);assertThat(stub.requests).hasSize(1);
        }
        try(var stub=new OsrmTableHttpStub();var provider=provider(stub,Map.of("connect-timeout","PT0.05S","response-timeout","PT0.1S","round-deadline","PT0.2S","retries","0"))) {
            stub.delayMillis=500;assertThat(provider.estimate(pickup(),List.of(location()),clock.instant().plusSeconds(4)).outcome()).isEqualTo(Outcome.TIMEOUT);
        }
    }
    @ParameterizedTest @ValueSource(ints={302,429,503})
    void httpErrorsNeverFollowRedirects(int status) {
        try(var stub=new OsrmTableHttpStub();var provider=provider(stub,Map.of("retries","0"))) {stub.status=status;
            assertThat(provider.estimate(pickup(),List.of(location()),clock.instant().plusSeconds(4)).outcome()).isEqualTo(status==429?Outcome.BUDGET_EXHAUSTED:Outcome.PROVIDER_FAILURE);assertThat(stub.requests).hasSize(1);}
    }
    @Test void unavailableServerAndStaleOrInvalidCoordinatesCannotAuthorizeOffer() {
        var stub=new OsrmTableHttpStub();try(var provider=provider(stub,Map.of("retries","0"))) {
            var current=location();var stale=new LocationSnapshot(current.driverId(),current.vehicleId(),current.assignmentId(),Double.NaN,17,10,current.observedAt(),current.receivedAt(),current.expiresAt());
            assertThat(provider.estimate(pickup(),List.of(stale),clock.instant().plusSeconds(4)).outcome()).isEqualTo(Outcome.STALE_SNAPSHOT);assertThat(stub.requests).isEmpty();
            stub.close();assertThat(provider.estimate(pickup(),List.of(current),clock.instant().plusSeconds(4)).outcome()).isEqualTo(Outcome.TRANSPORT_FAILURE);
        }
    }
    @ParameterizedTest @ValueSource(strings={"http://example.test:5000","http://169.254.169.254:5000","http://127.0.0.1:5000/path","http://127.0.0.1:5000?x=1","http://user@127.0.0.1:5000","http://127.0.0.1:5000"})
    void unapprovedOriginsAreRejected(String origin) {
        assertThatThrownBy(()->new OsrmTableEtaProvider(Ad02Settings.settings(Map.of()),new OsrmDispatchSettings(origin,"127.0.0.1",false,100),clock,new ObjectMapper(),new SimpleMeterRegistry())).isInstanceOf(IllegalArgumentException.class);
    }
}
