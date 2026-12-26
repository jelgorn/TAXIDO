package eu.taxido.backend.payments.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import eu.taxido.backend.payments.repository.GoPayOperationRepository;
import eu.taxido.backend.payments.repository.PaymentHoldRepository;
import eu.taxido.backend.payments.repository.PaymentRepository;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

class PaymentHoldsTest {
    @ParameterizedTest @ValueSource(strings={"CANCELED","TIMEOUTED"})
    void aReservationTheProviderDroppedCannotBeCharged(String state) {
        var holds=mock(PaymentHoldRepository.class);var payments=mock(PaymentRepository.class);var operations=mock(GoPayOperationRepository.class);
        UUID booking=UUID.randomUUID(),intent=UUID.randomUUID();
        when(holds.find(booking)).thenReturn(Optional.of(new PaymentHoldRepository.Hold(booking,"NO_MOVEMENT",Instant.now().plusSeconds(3600),null)));
        when(payments.boundIntent(booking)).thenReturn(Optional.of(intent));
        var provider=mock(GoPayOperationRepository.Provider.class);
        when(provider.state()).thenReturn(state);
        when(operations.provider(intent,true)).thenReturn(provider);
        var service=new PaymentHolds(holds,payments,operations,Clock.systemUTC(),Duration.ofHours(72));
        assertThatThrownBy(()->service.decide(booking,true,UUID.randomUUID(),"Synthetic")).isInstanceOfSatisfying(PaymentException.class,
                e->org.assertj.core.api.Assertions.assertThat(e.code()).isEqualTo("PAYMENT_AUTHORIZATION_INVALID"));
        verify(holds,never()).decide(any(),any(),any(),any(),any());
        verify(operations,never()).enqueue(any(),any(),anyLong(),any(),any(),any());
    }
}
