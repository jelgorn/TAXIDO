package eu.taxido.backend.payments.application;

import java.nio.file.Files;
import java.nio.file.Path;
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
    final UUID owner=UUID.randomUUID();final UUID budget=UUID.randomUUID();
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
        return new HashMap<>(Map.of("budgetId",budget,"approvalReference","CONTROLLED_TEST_ONLY"));
    }
    NativeCheckoutAdmission admission(Map<String,Object> value) throws Exception {
        Files.writeString(file(),json.writeValueAsString(value));
        var config=new GoPayConfiguration(environment().withProperty("taxido.payments.gopay.native-admission-file",file().toString()));
        return new NativeCheckoutAdmission(config,intents,json);
    }
    @Test void generalSandboxWithoutExplicitNativeAdmissionRemainsClosed() {
        var gate=new NativeCheckoutAdmission(new GoPayConfiguration(environment()),intents,json);
        assertThat(gate.available(owner)).isFalse();
        assertThatThrownBy(()->gate.require(owner)).isInstanceOf(PaymentException.class);
        verifyNoInteractions(intents);
    }
    @Test void localCheckoutUsesMerchantBudgetWithoutAFileAndPreservesReservationAndRecovery() {
        var env=environment().withProperty("server.address","127.0.0.1")
                .withProperty("taxido.payments.gopay.verification-reference","");
        env.setActiveProfiles("local");
        var gate=new NativeCheckoutAdmission(new GoPayConfiguration(env),intents,json);
        assertThat(gate.available(owner)).isFalse();
        when(intents.eligibleSandboxBudget(null,null,1234567890L,owner))
                .thenReturn(Optional.of(new PaymentIntentRepository.SandboxBudget(budget,"CONTROLLED_TEST_ONLY")));
        var approval=gate.require(owner);
        var intent=UUID.randomUUID();
        when(intents.reserveSandboxBudget(budget,"CONTROLLED_TEST_ONLY",intent)).thenReturn(true);
        gate.reserve(approval,intent);
        verify(intents,never()).reserveStagingSandboxQuote(any(),any(),any());
        when(intents.unresolvedCheckout(owner)).thenReturn(true);
        assertThatThrownBy(()->gate.require(owner)).isInstanceOfSatisfying(PaymentException.class,
                failure->assertThat(failure.code()).isEqualTo("PAYMENT_RECOVERY_REQUIRED"));
        env.setActiveProfiles("local","test");
        assertThatThrownBy(()->new GoPayConfiguration(env)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void budgetReferenceMerchantAndOwnerArePassedToDatabase() throws Exception {
        var gate=admission(approval());
        when(intents.eligibleSandboxBudget(budget,"CONTROLLED_TEST_ONLY",1234567890L,owner))
                .thenReturn(Optional.of(new PaymentIntentRepository.SandboxBudget(budget,"CONTROLLED_TEST_ONLY")));
        assertThat(gate.available(owner)).isTrue();
        assertThat(gate.available(UUID.randomUUID())).isFalse();
        var authorization=gate.require(owner);
        var intent=UUID.randomUUID();
        assertThatThrownBy(()->gate.reserve(authorization,intent)).isInstanceOf(PaymentException.class);
        when(intents.reserveSandboxBudget(budget,"CONTROLLED_TEST_ONLY",intent)).thenReturn(true);
        gate.reserve(authorization,intent);
    }
    @Test void malformedMissingChangedOrRemovedApprovalFailsClosed() throws Exception {
        var gate=admission(approval());
        for(String invalid:List.of("{","null","{}{}",
                "{\"budgetId\":\""+budget+"\",\"approvalReference\":\"CONTROLLED_TEST_ONLY\",\"approvalReference\":\"OTHER_CONTROLLED_REF\"}")) {
            Files.writeString(file(),invalid);assertThat(gate.available(owner)).isFalse();
        }
        for(String key:List.of("budgetId","approvalReference")) {
            var value=approval();value.remove(key);assertThat(admission(value).available(owner)).isFalse();
        }
        var value=approval();value.put("opensAt","2026-11-28T10:00:00Z");
        assertThat(admission(value).available(owner)).isFalse();
        value=approval();value.put("approvalReference","invalid ref");assertThat(admission(value).available(owner)).isFalse();
        value=approval();value.put("budgetId",budget.toString().toUpperCase(Locale.ROOT));assertThat(admission(value).available(owner)).isFalse();
        gate=admission(approval());Files.delete(file());assertThat(gate.available(owner)).isFalse();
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
