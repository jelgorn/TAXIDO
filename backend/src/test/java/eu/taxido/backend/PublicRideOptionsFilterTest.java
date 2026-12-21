package eu.taxido.backend;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import eu.taxido.backend.pricing.api.PublicRideOptionsFilter;
import eu.taxido.backend.pricing.application.PublicEstimateAdmission;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.*;

class PublicRideOptionsFilterTest {
    static final String BODY="{\"pickup\":{\"latitude\":48.1,\"longitude\":17.1},\"dropoff\":{\"latitude\":48.2,\"longitude\":17.2}}";
    final AtomicInteger calls=new AtomicInteger();
    PublicEstimateAdmission admission=new PublicEstimateAdmission(true,1,10,3,1);
    MockHttpServletResponse run(String body,boolean chunked) throws Exception {
        var request=new MockHttpServletRequest() {@Override public long getContentLengthLong() {return chunked?-1:super.getContentLengthLong();}};
        request.setMethod("POST");request.setServletPath(PublicRideOptionsFilter.PATH);request.setContentType("application/json");
        request.setContent(body.getBytes(StandardCharsets.UTF_8));request.setRemoteAddr("127.0.0.1");
        var response=new MockHttpServletResponse();
        new PublicRideOptionsFilter(admission,new ObjectMapper()).doFilter(request,response,(req,res)->{
            assertThat(req.getAttribute("publicRoute")).isNotNull();calls.incrementAndGet();
        });
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");return response;
    }
    @Test void validRouteAndIndependentClientBudget() throws Exception {
        for(int i=0;i<3;i++) assertThat(run(BODY,false).getStatus()).isEqualTo(200);
        assertThat(run(BODY,false).getStatus()).isEqualTo(429);assertThat(calls.get()).isEqualTo(3);
    }
    @ParameterizedTest @ValueSource(booleans={true,false})
    void oversizedRawBodyNeverReachesProvider(boolean chunked) throws Exception {
        assertThat(run(" ".repeat(4097),chunked).getStatus()).isEqualTo(413);assertThat(calls.get()).isZero();
    }
    @ParameterizedTest @ValueSource(strings={"null","{}","[]","{","NaN"})
    void malformedPayloadsNeverReachProvider(String body) throws Exception {
        assertThat(run(body,true).getStatus()).isEqualTo(400);assertThat(calls.get()).isZero();
    }
    @ParameterizedTest @ValueSource(strings={"price","provider","accountId","driverId","vehicleId","tariffId","serviceType"})
    void internalHintsAreRejected(String field) throws Exception {
        assertThat(run(BODY.substring(0,BODY.length()-1)+",\""+field+"\":1}",true).getStatus()).isEqualTo(400);assertThat(calls.get()).isZero();
    }
    @ParameterizedTest @ValueSource(strings={"91","-91","1.12345678","\"NaN\"","null","1e999"})
    void invalidCoordinatesAreRejected(String value) throws Exception {
        assertThat(run(BODY.replace("48.1",value),false).getStatus()).isEqualTo(400);assertThat(calls.get()).isZero();
    }
    @Test void invalidLongitudeAndConsecutivePointsAndTooManyStopsAreRejected() throws Exception {
        assertThat(run(BODY.replace("17.1","181"),false).getStatus()).isEqualTo(400);
        assertThat(run(BODY.replace("48.2","48.1").replace("17.2","17.1"),false).getStatus()).isEqualTo(400);
        String stops=String.join(",",java.util.Collections.nCopies(9,"{\"latitude\":48.15,\"longitude\":17.15}"));
        assertThat(run(BODY.substring(0,BODY.length()-1)+",\"stops\":["+stops+"]}",false).getStatus()).isEqualTo(400);
    }
    @Test void trailingJsonIsRejected() throws Exception {assertThat(run(BODY+BODY,false).getStatus()).isEqualTo(400);}
    @Test void queryParametersCannotSupplyInternalHints() throws Exception {
        var request=new MockHttpServletRequest("POST",PublicRideOptionsFilter.PATH);request.setQueryString("tariffId=1");
        request.setContentType("application/json");request.setContent(BODY.getBytes(StandardCharsets.UTF_8));var response=new MockHttpServletResponse();
        new PublicRideOptionsFilter(admission,new ObjectMapper()).doFilter(request,response,(req,res)->calls.incrementAndGet());
        assertThat(response.getStatus()).isEqualTo(400);assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");assertThat(calls.get()).isZero();
    }
    @Test void intermediateStopsAreNotSupportedAndOnlyAnEmptyLegacyListIsAccepted() throws Exception {
        assertThat(run(BODY.substring(0,BODY.length()-1)+",\"stops\":[]}",true).getStatus()).isEqualTo(200);
        assertThat(run(BODY.substring(0,BODY.length()-1)+",\"stops\":[{\"latitude\":48.15,\"longitude\":17.15}]}",true).getStatus()).isEqualTo(400);
        assertThat(run(BODY.substring(0,BODY.length()-1)+",\"stops\":[null]}",true).getStatus()).isEqualTo(400);
    }
    @Test void disabledAndUnverifiedMultiInstanceConfigurationFailClosed() throws Exception {
        assertThatThrownBy(()->new PublicEstimateAdmission(true,2,10,3,1)).isInstanceOf(IllegalArgumentException.class);
        admission=new PublicEstimateAdmission(false,0,10,3,1);assertThat(run(BODY,false).getStatus()).isEqualTo(503);assertThat(calls.get()).isZero();
    }
    @Test void aggregateAndConcurrencyLimitsAndFailureCircuitAreBounded() {
        var limiter=new PublicEstimateAdmission(true,1,3,3,1);
        limiter.acquire("a");assertThatThrownBy(()->limiter.acquire("b")).hasMessageContaining("limit");limiter.release(true);
        limiter.acquire("b");limiter.release(true);limiter.acquire("c");limiter.release(true);
        assertThatThrownBy(()->limiter.acquire("d")).hasMessageContaining("temporarily unavailable");
        var aggregate=new PublicEstimateAdmission(true,1,2,2,1);
        aggregate.acquire("a");aggregate.release(false);aggregate.acquire("b");aggregate.release(false);
        assertThatThrownBy(()->aggregate.acquire("c")).hasMessageContaining("limit");
    }
}
