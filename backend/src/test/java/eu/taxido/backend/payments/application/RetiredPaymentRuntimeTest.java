package eu.taxido.backend.payments.application;

import java.util.UUID;
import eu.taxido.backend.bookings.application.BookingPaymentAccess;
import eu.taxido.backend.customers.application.CustomerService;
import eu.taxido.backend.identity.application.IdentityAccountAccess;
import eu.taxido.backend.payments.repository.PaymentIntentRepository;
import eu.taxido.backend.payments.repository.PaymentRepository;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class RetiredPaymentRuntimeTest {
    @Test void disabledCheckoutCannotWriteAnIntentOrCreateABooking() {
        var repository=mock(PaymentIntentRepository.class);var customers=mock(CustomerService.class);var accounts=mock(IdentityAccountAccess.class);
        var service=new PaymentIntentService(repository,customers,accounts,null,null,mock(PaymentService.class),null,null,null,null,null,null);
        assertThatThrownBy(()->service.create(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID().toString()))
                .isInstanceOfSatisfying(PaymentException.class,e->assertThat(e.code()).isEqualTo("GOPAY_CHECKOUT_DISABLED"));
        verifyNoInteractions(repository,accounts);
    }
    @Test void noNewDispatchOrBindingCanImportHistoricalSyntheticAuthorization() {
        var repository=mock(PaymentRepository.class);var bookings=mock(BookingPaymentAccess.class);var accounts=mock(IdentityAccountAccess.class);
        var service=new PaymentService(repository,bookings,accounts,mock(eu.taxido.backend.payments.repository.GoPayOperationRepository.class),mock(eu.taxido.backend.payments.infrastructure.GoPayConfiguration.class),mock(NativeCheckoutAdmission.class),mock(eu.taxido.backend.payments.repository.PaymentHoldRepository.class));
        assertThat(service.cardEnabled()).isFalse();assertThat(service.dispatchAuthorized(UUID.randomUUID())).isFalse();
        assertThatThrownBy(()->service.bindAuthorized(UUID.randomUUID(),new AuthorizedIntentAccess.Authorization(UUID.randomUUID(),java.time.Instant.now(),UUID.randomUUID())))
                .isInstanceOf(PaymentException.class);
        verify(repository,never()).bind(any(),any(),any());verify(repository,never()).financial(any(),any(),any(),any(),any());
        verify(repository,never()).restoreCapture(any(),any(),any());verifyNoInteractions(bookings,accounts);
        assertThat(PaymentRepository.authorizedBookingsSql()).contains("mode='GOPAY'");
    }
    @Test void historicalProjectionStillRequiresTheLiveCustomerAndOwnedBooking() {
        var repository=mock(PaymentRepository.class);var bookings=mock(BookingPaymentAccess.class);var accounts=mock(IdentityAccountAccess.class);
        var service=new PaymentService(repository,bookings,accounts,mock(eu.taxido.backend.payments.repository.GoPayOperationRepository.class),mock(eu.taxido.backend.payments.infrastructure.GoPayConfiguration.class),mock(NativeCheckoutAdmission.class),mock(eu.taxido.backend.payments.repository.PaymentHoldRepository.class));var owner=UUID.randomUUID();var booking=UUID.randomUUID();
        when(accounts.requireAuthenticatedAccount()).thenReturn(owner);
        doThrow(new IllegalStateException("inactive")).when(accounts).requireActiveCustomer(owner);
        assertThatThrownBy(()->service.own(booking)).isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(bookings,repository);
    }
}
