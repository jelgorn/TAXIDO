package eu.taxido.backend;

import java.net.URI;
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
    // Provider facts survive application restarts, as they do outside the test JVM.
    private static final ConcurrentHashMap<String,GoPayPaymentGateway.Payment> payments=new ConcurrentHashMap<>();
    private static final AtomicLong ids=new AtomicLong(4000000000L);
    @Bean @Primary GoPayConfiguration verifiedSandboxFixture() {
        var config=mock(GoPayConfiguration.class);
        when(config.enabled()).thenReturn(true);when(config.checkoutEnabled()).thenReturn(true);
        when(config.environment()).thenReturn("SANDBOX");when(config.merchantGoId()).thenReturn(1234567890L);
        return config;
    }
    @Bean @Primary GoPayPaymentGateway goPayFixtureProvider() {
        var gateway=mock(GoPayPaymentGateway.class);
        when(gateway.create(any(),anyLong(),anyString())).thenAnswer(call->{
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            String id=Long.toString(ids.incrementAndGet());
            var p=new GoPayPaymentGateway.Payment(id,call.getArgument(0),call.getArgument(1),"EUR",GoPayPaymentGateway.State.AUTHORIZED,URI.create("https://gw.sandbox.gopay.com/gw/v3/checkout?token=isolated-fixture"));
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
                payments.compute(id,(key,p)->new GoPayPaymentGateway.Payment(p.id(),p.order(),p.amountCents(),p.currency(),state,p.checkoutUrl()));
                return new GoPayPaymentGateway.Receipt(id,GoPayPaymentGateway.Result.ACCEPTED);
            };
            if(state==GoPayPaymentGateway.State.PAID)when(gateway.capture(anyString())).thenAnswer(answer);
            else if(state==GoPayPaymentGateway.State.CANCELED)when(gateway.voidAuthorization(anyString())).thenAnswer(answer);
            else when(gateway.refund(anyString(),anyLong())).thenAnswer(answer);
        }
        return gateway;
    }
}
