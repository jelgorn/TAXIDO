package eu.taxido.backend.bookings.application;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import eu.taxido.backend.bookings.repository.BookingRepository;
import org.springframework.stereotype.Service;

/** Payment reads use the owning Booking repository; mutations take Account -> Booking -> Payment locks. */
@Service
public class BookingPaymentAccess implements eu.taxido.backend.notifications.application.PushBookingAccess {
    private final BookingRepository repository;
    public BookingPaymentAccess(BookingRepository repository) {this.repository=repository;}
    public Snapshot read(UUID id,UUID owner,boolean lock) {return repository.paymentSnapshot(id,owner,lock).orElseThrow(()->new BookingException(org.springframework.http.HttpStatus.NOT_FOUND,"BOOKING_NOT_FOUND","Booking was not found."));}
    @Override public boolean hasStatus(UUID booking,UUID owner,String status) {
        return repository.ownRideTrackingStatus(booking,owner).filter(status::equals).isPresent();
    }
    public void requireUnusedQuote(UUID quote) {if(repository.quoteUsed(quote))throw new BookingException(org.springframework.http.HttpStatus.CONFLICT,"QUOTE_ALREADY_USED","Price quote was already used by a booking.");}
    public record Snapshot(UUID id,UUID owner,String method,String status,UUID quoteId,UUID tariffVersionId,BigDecimal amount,String currency,Instant createdAt,Instant completedAt) { }
}
