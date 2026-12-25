package eu.taxido.backend;

import java.net.URI;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import eu.taxido.backend.payments.infrastructure.GoPayConfiguration;
import eu.taxido.backend.payments.infrastructure.GoPayPaymentGateway;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Deterministic provider only; real intent, worker, Booking and PostgreSQL guards remain in use. */
@TestConfiguration(proxyBeanMethods=false)
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name="taxido.test.gopay.fixture",matchIfMissing=true)
class GoPayTestConfiguration {
    // Legacy lifecycle suites provision controlled provider access independently of the native rollout policy.
    // NativeCheckoutAdmissionTest and isolated native HTTP/dual-APK fixtures exercise the real policy.
    @Bean @Primary eu.taxido.backend.payments.application.NativeCheckoutAdmission legacyControlledAdmission() {
        var admission=mock(eu.taxido.backend.payments.application.NativeCheckoutAdmission.class);
        when(admission.available(any(UUID.class))).thenReturn(true);
        when(admission.require(any(UUID.class))).thenReturn(new eu.taxido.backend.payments.application.NativeCheckoutAdmission.Approval(null,"LEGACY_CONTROLLED_TEST_ONLY"));
        return admission;
    }
    /** Provision synthetic approval with the migration owner, then publish its selector. */
    static UUID admit(FullRideTestEnvironment env, java.util.List<UUID> accounts,
                      long maxIntentCents, int perAccount, int count, long totalCents, String reference) throws java.io.IOException {
        return admit(env,accounts,maxIntentCents,perAccount,count,totalCents,reference,null);
    }

    static UUID admit(FullRideTestEnvironment env, java.util.List<UUID> accounts,
                      long maxIntentCents, int perAccount, int count, long totalCents, String reference, Instant closesAt) throws java.io.IOException {
        return admit(env,accounts,maxIntentCents,perAccount,count,totalCents,reference,closesAt,null);
    }

    static UUID admit(FullRideTestEnvironment env, java.util.List<UUID> accounts,
                      long maxIntentCents, int perAccount, int count, long totalCents, String reference, Instant closesAt,
                      Integer dailyLimit) throws java.io.IOException {
        var config=env.app.getBean(GoPayConfiguration.class);
        var file=config.nativeAdmissionFile();
        if(file==null) {
            file=java.nio.file.Files.createTempDirectory("taxido-controlled-admission-").resolve("native-admission.json");
            when(config.nativeAdmissionFile()).thenReturn(file);
        }
        UUID id=UUID.randomUUID();
        String cohort=accounts.stream().map(UUID::toString).collect(java.util.stream.Collectors.joining(","));
        env.sql.update("""
                INSERT INTO taxido.sandbox_financial_budget
                    (id,merchant_goid,approval_reference,accounts,opens_at,closes_at,max_intent_cents,
                     max_intents_per_account,max_intents,max_total_cents,max_intents_per_utc_day)
                VALUES (?,?,?,string_to_array(?,',')::uuid[],clock_timestamp()-interval '1 hour',
                    coalesce(?::timestamptz,clock_timestamp()+interval '1 hour'),?,?,?,?,?)
                """,id,config.merchantGoId(),reference,cohort,closesAt==null?null:Timestamp.from(closesAt),maxIntentCents,perAccount,count,totalCents,dailyLimit);
        java.nio.file.Files.writeString(file,env.mapper.writeValueAsString(java.util.Map.of("budgetId",id,"approvalReference",reference)));
        return id;
    }
    // Provider facts survive application restarts, as they do outside the test JVM.
    private static final ConcurrentHashMap<String,GoPayPaymentGateway.Payment> payments=new ConcurrentHashMap<>();
    private static final AtomicLong ids=new AtomicLong(4000000000L);
    /** Browser-gate faults; the defaults leave every other suite unchanged. */
    static volatile GoPayPaymentGateway.State forcedCreateState;
    static volatile boolean loseCreate,holdCapture;
    private static final java.util.Set<String> heldCaptures=ConcurrentHashMap.newKeySet();
    /** The provider accepted the capture earlier; it now reports the payment as paid. */
    static void releaseCaptures() {
        holdCapture=false;
        heldCaptures.forEach(id->payments.computeIfPresent(id,(key,p)->new GoPayPaymentGateway.Payment(p.id(),p.order(),p.amountCents(),p.currency(),GoPayPaymentGateway.State.PAID,p.checkoutUrl())));
        heldCaptures.clear();
    }
    @Bean @Primary GoPayConfiguration verifiedSandboxFixture() {
        var config=mock(GoPayConfiguration.class);
        when(config.enabled()).thenReturn(true);when(config.checkoutEnabled()).thenReturn(true);
        when(config.environment()).thenReturn("SANDBOX");when(config.merchantGoId()).thenReturn(1234567890L);
        return config;
    }
    @Bean @Primary GoPayPaymentGateway goPayFixtureProvider() {
        return provider(GoPayPaymentGateway.State.AUTHORIZED);
    }
    static void state(UUID order,GoPayPaymentGateway.State state) {
        var payment=payments.values().stream().filter(p->p.order().equals(order)).findFirst().orElseThrow();
        payments.put(payment.id(),new GoPayPaymentGateway.Payment(payment.id(),order,payment.amountCents(),payment.currency(),state,payment.checkoutUrl()));
    }
    static GoPayPaymentGateway provider(GoPayPaymentGateway.State initial) {
        var gateway=mock(GoPayPaymentGateway.class);
        when(gateway.create(any(),anyLong(),anyString())).thenAnswer(call->{
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            if(loseCreate)throw new IllegalStateException("Controlled lost CREATE response");
            String id=Long.toString(ids.incrementAndGet());
            var p=new GoPayPaymentGateway.Payment(id,call.getArgument(0),call.getArgument(1),"EUR",forcedCreateState==null?initial:forcedCreateState,URI.create("https://gw.sandbox.gopay.com/gw/v3/checkout?token=isolated-fixture"));
            payments.put(id,p);return p;
        });
        when(gateway.status(anyString(),any(),anyLong())).thenAnswer(call->{
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            var p=payments.get((String)call.getArgument(0));assertThat(p).isNotNull();
            assertThat((UUID)call.getArgument(1)).isEqualTo(p.order());assertThat((Long)call.getArgument(2)).isEqualTo(p.amountCents());return p;
        });
        for(var state:java.util.List.of(GoPayPaymentGateway.State.PAID,GoPayPaymentGateway.State.CANCELED,GoPayPaymentGateway.State.REFUNDED)) {
            org.mockito.stubbing.Answer<GoPayPaymentGateway.Receipt> answer=call->{
                assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();String id=call.getArgument(0);
                if(holdCapture && state==GoPayPaymentGateway.State.PAID)heldCaptures.add(id);
                else payments.compute(id,(key,p)->new GoPayPaymentGateway.Payment(p.id(),p.order(),p.amountCents(),p.currency(),state,p.checkoutUrl()));
                return new GoPayPaymentGateway.Receipt(id,GoPayPaymentGateway.Result.ACCEPTED);
            };
            if(state==GoPayPaymentGateway.State.PAID)when(gateway.capture(anyString())).thenAnswer(answer);
            else if(state==GoPayPaymentGateway.State.CANCELED)when(gateway.voidAuthorization(anyString())).thenAnswer(answer);
            else when(gateway.refund(anyString(),anyLong())).thenAnswer(answer);
        }
        return gateway;
    }
}
