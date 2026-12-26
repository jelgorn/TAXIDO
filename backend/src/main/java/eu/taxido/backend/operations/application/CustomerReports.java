package eu.taxido.backend.operations.application;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import eu.taxido.backend.bookings.application.BookingService;
import eu.taxido.backend.bookings.application.BookingView;
import eu.taxido.backend.customers.application.CustomerService;
import eu.taxido.backend.operations.repository.OperationsRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** What the customer can say about a running ride. Neither call changes the ride, its price or its payment. */
@Service
public class CustomerReports {
    private final OperationsRepository repository;
    private final BookingService bookings;
    private final CustomerService customers;
    private final Clock clock;
    public CustomerReports(OperationsRepository repository,BookingService bookings,CustomerService customers,Clock clock) {
        this.repository=repository;this.bookings=bookings;this.customers=customers;this.clock=clock;
    }
    /** Asks the driver to stop early. The driver completes the ride as usual. Repeating it changes nothing. */
    @Transactional
    public BookingView requestEnd(UUID id) {
        var facts=own(id);
        if(!facts.status().equals("IN_PROGRESS")) throw conflict("Only a started ride can be asked to end early.");
        repository.open(id,facts.attempt(),"CUSTOMER_END_REQUESTED","CUSTOMER",null,now());
        return bookings.get(id);
    }
    @Transactional
    public BookingView reportProblem(UUID id,String category,String note) {
        var facts=own(id);
        if(!facts.status().equals("ASSIGNED") && !facts.status().equals("ARRIVED") && !facts.status().equals("IN_PROGRESS"))
            throw conflict("A problem can be reported for a ride with a driver.");
        String text=note==null || note.isBlank()?category:category+": "+note.strip();
        repository.open(id,facts.attempt(),"CUSTOMER_PROBLEM","CUSTOMER",text,now());
        return bookings.get(id);
    }
    private BookingService.RecoveryFacts own(UUID id) {
        UUID owner=customers.currentAccountId();
        return bookings.recoveryFacts(id).filter(f->f.ownerAccountId().equals(owner))
                .orElseThrow(()->new OperationsException(HttpStatus.NOT_FOUND,"BOOKING_NOT_FOUND","Booking was not found."));
    }
    private OperationsException conflict(String message) {return new OperationsException(HttpStatus.CONFLICT,"BOOKING_STATE_CONFLICT",message);}
    private java.time.Instant now() {return clock.instant().truncatedTo(ChronoUnit.MICROS);}
}
