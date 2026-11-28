package eu.taxido.backend.payments.application;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.*;
import eu.taxido.backend.payments.infrastructure.GoPayConfiguration;
import eu.taxido.backend.payments.repository.PaymentIntentRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class NativeCheckoutAdmissionTest {
    @TempDir Path directory;
    final UUID owner=UUID.randomUUID();final Instant now=Instant.parse("2026-11-26T10:00:00Z");
    final ObjectMapper json=new ObjectMapper();final PaymentIntentRepository intents=mock(PaymentIntentRepository.class);
    MockEnvironment environment() {
        return new MockEnvironment().withProperty("taxido.payments.gopay.enabled","true")
            .withProperty("taxido.payments.gopay.checkout-enabled","true").withProperty("taxido.payments.gopay.worker-enabled","true")
            .withProperty("taxido.payments.gopay.v3-preauthorization-confirmed","true").withProperty("taxido.payments.gopay.verification-reference","CONTROLLED_TEST_ONLY")
            .withProperty("taxido.payments.gopay.sandbox.goid","1234567890").withProperty("taxido.payments.gopay.sandbox.client-id","fixture-client")
            .withProperty("taxido.payments.gopay.sandbox.client-secret","fixture-secret").withProperty("taxido.payments.gopay.return-url","https://taxido.example/return")
            .withProperty("taxido.payments.gopay.notification-url","https://taxido.example/notify");
    }
    Path file() {return directory.resolve("native-admission.json");}
    Map<String,Object> approval() {
        return new HashMap<>(Map.of("accounts",List.of(owner),"maxAmountCents",738,"maxIntentsPerAccount",2,
            "opensAt",now.toString(),"closesAt",now.plusSeconds(60).toString(),"approvalReference","CONTROLLED_TEST_ONLY",
            "operations",List.of("CREATE","CAPTURE","VOID")));
    }
    NativeCheckoutAdmission admission(Map<String,Object> value,Instant at) throws Exception {
        Files.writeString(file(),json.writeValueAsString(value));
        var config=new GoPayConfiguration(environment().withProperty("taxido.payments.gopay.native-admission-file",file().toString()));
        return new NativeCheckoutAdmission(config,intents,json,Clock.fixed(at,ZoneOffset.UTC));
    }
    @Test void generalSandboxWithoutExplicitNativeAdmissionRemainsClosed() {
        var gate=new NativeCheckoutAdmission(new GoPayConfiguration(environment()),intents,json,Clock.fixed(now,ZoneOffset.UTC));
        assertThat(gate.available(owner)).isFalse();assertThatThrownBy(()->gate.require(owner,new BigDecimal("7.38"),"EUR")).isInstanceOf(PaymentException.class);
        verifyNoInteractions(intents);
    }
    @Test void exactOwnerAuthoritativeCentsCountAndHalfOpenWindowAreRequired() throws Exception {
        var gate=admission(approval(),now);
        assertThat(gate.available(owner)).isTrue();assertThat(gate.available(UUID.randomUUID())).isFalse();
        assertThat(gate.require(owner,new BigDecimal("7.38"),"EUR")).matches("CONTROLLED_TEST_ONLY:[0-9a-f]{64}");
        for(var amount:List.of(new BigDecimal("7.39"),BigDecimal.ZERO))assertThatThrownBy(()->gate.require(owner,amount,"EUR")).isInstanceOf(PaymentException.class);
        assertThatThrownBy(()->gate.require(owner,new BigDecimal("7.38"),"CZK")).isInstanceOf(PaymentException.class);
        assertThat(admission(approval(),now.minusNanos(1)).available(owner)).isFalse();
        assertThat(admission(approval(),now.plusSeconds(60)).available(owner)).isFalse();
        when(intents.recent(owner,now)).thenReturn(2);assertThat(gate.available(owner)).isFalse();
        assertThatThrownBy(()->gate.require(owner,new BigDecimal("7.38"),"EUR")).isInstanceOf(PaymentException.class);
    }
    @Test void malformedMissingChangedOrRemovedApprovalFailsClosed() throws Exception {
        var value=approval();var gate=admission(value,now);
        Files.writeString(file(),"{");assertThat(gate.available(owner)).isFalse();
        for(String key:List.of("accounts","maxAmountCents","maxIntentsPerAccount","opensAt","closesAt","approvalReference","operations")) {
            value=approval();value.remove(key);assertThat(admission(value,now).available(owner)).isFalse();
        }
        value=approval();value.put("operations",List.of("CREATE","CAPTURE","REFUND"));assertThat(admission(value,now).available(owner)).isFalse();
        value=approval();value.put("accounts",List.of(owner,owner));assertThat(admission(value,now).available(owner)).isFalse();
        value=approval();value.put("maxAmountCents","738");assertThat(admission(value,now).available(owner)).isFalse();
        gate=admission(approval(),now);Files.delete(file());assertThat(gate.available(owner)).isFalse();
    }
    @Test void nativeAdmissionCannotMixWithJournalsApprovedQuoteOrProduction() {
        var env=environment().withProperty("taxido.payments.gopay.native-admission-file",file().toString());
        for(String key:List.of("scenario-a-journal","scenario-b-journal","approved-quote-id")) {
            String value=key.equals("approved-quote-id")?owner.toString():directory.resolve(key.equals("scenario-a-journal")?"scenario-a-intent.json":"scenario-b-intent.json").toString();
            env.setProperty("taxido.payments.gopay."+key,value);
            assertThatThrownBy(()->new GoPayConfiguration(env)).isInstanceOf(IllegalArgumentException.class);
            env.setProperty("taxido.payments.gopay."+key,"");
        }
        env.setActiveProfiles("production");assertThatThrownBy(()->new GoPayConfiguration(env)).isInstanceOf(IllegalArgumentException.class);
        env.setActiveProfiles("local");env.setProperty("taxido.payments.gopay.environment","PRODUCTION");
        assertThatThrownBy(()->new GoPayConfiguration(env)).isInstanceOf(IllegalArgumentException.class);
    }
}
