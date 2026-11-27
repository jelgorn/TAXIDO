package eu.taxido.backend.bookings.application;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.Optional;
import java.util.UUID;
import eu.taxido.backend.bookings.repository.BookingRepository;
import eu.taxido.backend.customers.application.CustomerService;
import eu.taxido.backend.earnings.application.EarningsService;
import eu.taxido.backend.identity.application.IdentityAccountAccess;
import eu.taxido.backend.notifications.application.PushEvents;
import eu.taxido.backend.payments.application.AuthorizedIntentAccess;
import eu.taxido.backend.payments.application.PaymentService;
import eu.taxido.backend.pricing.application.QuoteService;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class RetiredCardBookingTest {
    @org.junit.jupiter.params.ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(strings={"CASH","CARD"})
    void historicalCardReceiptCanBeReplayedWithoutEnablingNewCardBookings(String method) throws Exception {
        var repository=mock(BookingRepository.class);var customers=mock(CustomerService.class);var quotes=mock(QuoteService.class);
        var payments=mock(PaymentService.class);var intents=mock(AuthorizedIntentAccess.class);var earnings=mock(EarningsService.class);
        var push=mock(PushEvents.class);
        var service=new BookingService(org.mockito.Mockito.mock(eu.taxido.backend.bookings.application.BookingRideData.class),repository,customers,quotes,Clock.systemUTC(),mock(BookingSearchPolicy.class),mock(IdentityAccountAccess.class),payments,intents,earnings,push);
        UUID owner=UUID.randomUUID(),quote=UUID.randomUUID();String key=UUID.randomUUID().toString();
        when(customers.lockCurrentAccountForBooking()).thenReturn(owner);
        var response=mock(BookingView.class);
        byte[] request=MessageDigest.getInstance("SHA-256").digest(("CREATE_BOOKING_V1\n"+quote+"\n"+method).getBytes(StandardCharsets.UTF_8));
        when(repository.completed(eq(owner),any())).thenReturn(Optional.of(new BookingRepository.Completed(request,response)));
        assertThat(service.create(quote,method,key)).isSameAs(response);
        verifyNoInteractions(quotes,payments,intents,earnings,push);
        when(repository.completed(eq(owner),any())).thenReturn(Optional.empty());
        assertThatThrownBy(()->service.create(quote,method,key)).isInstanceOfSatisfying(BookingException.class,e->assertThat(e.code()).isEqualTo(method.equals("CASH")?"CASH_NOT_SUPPORTED":"GOPAY_CHECKOUT_DISABLED"));
        if(method.equals("CARD"))verify(payments).cardEnabled();verifyNoMoreInteractions(payments);verifyNoInteractions(quotes,intents,earnings,push);
    }
}
