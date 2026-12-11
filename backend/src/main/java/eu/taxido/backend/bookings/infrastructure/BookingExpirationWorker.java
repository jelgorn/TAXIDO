package eu.taxido.backend.bookings.infrastructure;

import eu.taxido.backend.bookings.application.BookingSearchPolicy;
import eu.taxido.backend.bookings.application.BookingService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name="taxido.bookings.search.worker-enabled",havingValue="true")
public class BookingExpirationWorker {
    private final BookingService bookings;
    public BookingExpirationWorker(BookingService bookings,BookingSearchPolicy policy) {
        if(!policy.enabled()) throw new IllegalArgumentException("Booking expiration worker requires enabled search policy");
        this.bookings=bookings;
    }
    @Scheduled(fixedDelayString="${taxido.bookings.search.poll-delay:PT30S}",scheduler="taskScheduler")
    public void expire() {bookings.expireDueBatch();}
}
