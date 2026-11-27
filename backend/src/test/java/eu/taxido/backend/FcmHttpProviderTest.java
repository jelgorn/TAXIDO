package eu.taxido.backend;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import eu.taxido.backend.notifications.application.PushProvider;
import eu.taxido.backend.notifications.infrastructure.FcmContractAdapter;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class FcmHttpProviderTest {
    Map<String,String> payload() {return Map.of("eventType","OFFER_AVAILABLE","version","1","eventId",UUID.randomUUID().toString(),"offerId",UUID.randomUUID().toString(),
            "contextId",UUID.randomUUID().toString(),"expiresAt",Instant.now().plusSeconds(20).toString(),"applicationId","eu.taxido.mobile.debug","environment","test");}
    @Test void currentFidContractAndProviderAcceptedAreDistinctFromDelivery() throws Exception {
        try(var stub=new FcmHttpStub();var adapter=FcmContractAdapter.create(stub.endpoint(),Duration.ofSeconds(2))) {
            assertThat(adapter.send("c"+"a".repeat(21),payload(),Duration.ofSeconds(19)).outcome()).isEqualTo(PushProvider.Outcome.ACCEPTED);
            assertThat(stub.requests).hasSize(1);assertThat(stub.requests.getFirst().get("message").has("token")).isFalse();
        }
    }
    @Test void errorsNeverInferInvalidRoutingFromInvalidArgument() throws Exception {
        try(var stub=new FcmHttpStub();var adapter=FcmContractAdapter.create(stub.endpoint(),Duration.ofSeconds(2))) {
            for(var pair:Map.of(400,PushProvider.Outcome.INVALID_PAYLOAD,401,PushProvider.Outcome.CREDENTIAL_FAILURE,403,PushProvider.Outcome.CREDENTIAL_FAILURE,
                    404,PushProvider.Outcome.UNREGISTERED,429,PushProvider.Outcome.QUOTA,503,PushProvider.Outcome.UNAVAILABLE).entrySet()) {
                stub.status=pair.getKey();stub.retryAfter="61";
                var result=adapter.send("c"+"a".repeat(21),payload(),Duration.ofSeconds(19));assertThat(result.outcome()).isEqualTo(pair.getValue());
                if(pair.getKey()==429 || pair.getKey()==503) assertThat(result.retryAfter()).isEqualTo(Duration.ofSeconds(61));
            }
            stub.status=404;stub.error="NOT_FOUND";
            assertThat(adapter.send("c"+"a".repeat(21),payload(),Duration.ofSeconds(19)).outcome()).isEqualTo(PushProvider.Outcome.INVALID_PAYLOAD);
        }
    }
    @Test void distinctProjectsAndPackageRestrictionsAreEnforcedBeforeNetworkIo() throws Exception {
        try(var stub=new FcmHttpStub();var adapter=FcmContractAdapter.pair(stub.endpoint(),stub.customerEndpoint(),Duration.ofSeconds(2))) {
            var customer=new java.util.HashMap<>(payload());
            customer.remove("offerId");
            customer.put("bookingId",UUID.randomUUID().toString());
            customer.put("eventType","ASSIGNED");
            assertThat(adapter.send("c"+"a".repeat(21),customer,Duration.ofSeconds(19)).outcome()).isEqualTo(PushProvider.Outcome.INVALID_PAYLOAD);
            assertThat(stub.requests).isEmpty();
            customer.put("applicationId","eu.taxido.customer.debug");
            assertThat(adapter.send("c"+"a".repeat(21),customer,Duration.ofSeconds(19)).outcome()).isEqualTo(PushProvider.Outcome.ACCEPTED);
            assertThat(stub.requests).hasSize(1);
        }
    }
    @Test void timeoutIsUnknownAndNeverRetriesInsideAdapter() throws Exception {
        try(var stub=new FcmHttpStub();var adapter=FcmContractAdapter.create(stub.endpoint(),Duration.ofMillis(100))) {
            stub.delay=1000;
            assertThat(adapter.send("c"+"a".repeat(21),payload(),Duration.ofSeconds(19)).outcome()).isEqualTo(PushProvider.Outcome.UNKNOWN);
            assertThat(stub.requests).hasSize(1);
        }
    }
}
