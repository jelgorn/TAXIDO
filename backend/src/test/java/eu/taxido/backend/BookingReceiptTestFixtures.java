package eu.taxido.backend;

import java.util.List;
import java.util.Optional;
import eu.taxido.backend.bookings.domain.Booking;
import eu.taxido.backend.bookings.domain.BookingStatus;
import eu.taxido.backend.dispatch.repository.DispatchRepository;

/** Read-boundary fault injection for legacy/corrupt states V18 now refuses to persist.
 * Does not disable constraints or replace database results in valid-flow tests. */
final class BookingReceiptTestFixtures {
    private BookingReceiptTestFixtures() { }
    private static Booking status(Booking b,String state) {
        return new Booking(b.id(),b.customerId(),b.ownerAccountId(),b.quoteId(),BookingStatus.valueOf(state),b.paymentMethod(),b.createdAt(),
                b.contactName(),b.contactPhone(),b.price(),b.stops(),b.searchDeadline());
    }
    @SuppressWarnings("unchecked")
    static Optional<Booking> status(Object result,String state) {return ((Optional<Booking>)result).map(b->status(b,state));}
    @SuppressWarnings("unchecked")
    static List<Booking> states(Object result,String state) {return ((List<Booking>)result).stream().map(b->status(b,state)).toList();}
    @SuppressWarnings("unchecked")
    static Optional<DispatchRepository.Reservation> legacyReleased(Object result) {
        return ((Optional<DispatchRepository.Reservation>)result).map(r->new DispatchRepository.Reservation(r.id(),r.bookingId(),r.driverId(),r.vehicleId(),
                r.acceptedOfferId(),"RELEASED",r.createdAt(),r.createdAt().plusSeconds(30),null));
    }
}
