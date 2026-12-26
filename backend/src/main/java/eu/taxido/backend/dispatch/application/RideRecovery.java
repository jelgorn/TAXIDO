package eu.taxido.backend.dispatch.application;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import java.util.stream.Stream;
import eu.taxido.backend.bookings.application.BookingException;
import eu.taxido.backend.bookings.application.BookingService;
import eu.taxido.backend.bookings.application.BookingService.ReleaseActor;
import eu.taxido.backend.bookings.application.BookingService.ReleaseReason;
import eu.taxido.backend.bookings.application.BookingView;
import eu.taxido.backend.customers.application.CustomerService;
import eu.taxido.backend.dispatch.repository.DispatchRepository;
import eu.taxido.backend.drivers.application.DriverService;
import eu.taxido.backend.identity.application.IdentityAccountAccess;
import eu.taxido.backend.vehicles.application.VehicleService;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Every way an unstarted ride ends or changes its driver, for the customer, an operator and the server itself.
 * One lock order for all of them: Account(s) -> Booking -> Driver -> Vehicle -> Reservation.
 */
@Service
public class RideRecovery implements eu.taxido.backend.payments.application.UnfundedRides {
    private final DispatchRepository repository;
    private final DispatchService dispatch;
    private final BookingService bookings;
    private final CustomerService customers;
    private final DriverService drivers;
    private final VehicleService vehicles;
    private final IdentityAccountAccess accounts;
    private final Clock clock;
    public RideRecovery(DispatchRepository repository,DispatchService dispatch,BookingService bookings,CustomerService customers,
            DriverService drivers,VehicleService vehicles,IdentityAccountAccess accounts,Clock clock) {
        this.repository=repository;this.dispatch=dispatch;this.bookings=bookings;this.customers=customers;this.drivers=drivers;
        this.vehicles=vehicles;this.accounts=accounts;this.clock=clock;
    }

    /** Self-service cancellation in SEARCHING, ASSIGNED and ARRIVED. No fee; the card hold is released. */
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public BookingView customerCancel(UUID id) {
        repository.commandLockTimeout();
        UUID owner=customers.currentAccountId();
        var facts=own(id,owner);
        var locked=lock(facts);
        customers.lockCurrentAccountForBooking();
        var status=locked.facts().status();
        if(status.equals("ASSIGNED") || status.equals("ARRIVED"))
            dispatch.releaseAssignment(locked.reservation(),owner,ReleaseActor.CUSTOMER,ReleaseReason.CUSTOMER_CANCELLED,now());
        return bookings.cancel(id);
    }

    /** Ask for another driver: after a release, or while the assigned driver is unreachable. */
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public BookingView customerReplacement(UUID id) {
        repository.commandLockTimeout();
        UUID owner=customers.currentAccountId();
        var locked=lock(own(id,owner));
        customers.lockCurrentAccountForBooking();
        var status=locked.facts().status();
        if(status.equals("ASSIGNED") || status.equals("ARRIVED")) {
            // Not a way to shop for drivers: only an unreachable or suspended driver can be replaced by the customer.
            if(!bookings.openIncidentKinds(id).stream().anyMatch(k->k.equals("DRIVER_UNREACHABLE") || k.equals("DRIVER_SUSPENDED")))
                throw new BookingException(HttpStatus.CONFLICT,"REPLACEMENT_NOT_AVAILABLE","The assigned driver is still connected.");
            dispatch.releaseAssignment(locked.reservation(),owner,ReleaseActor.CUSTOMER,ReleaseReason.CUSTOMER_REPLACEMENT,now());
        }
        bookings.resumeSearch(id,owner,ReleaseActor.CUSTOMER);
        return bookings.get(id);
    }

    /** Operator cancellation of an unstarted booking. */
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public void operatorCancel(UUID id,String expectedStatus) {
        repository.commandLockTimeout();
        UUID operator=accounts.requireAdministrator();
        var locked=lock(expect(id,expectedStatus,"SEARCHING","ASSIGNED","ARRIVED"));
        expectLocked(locked,expectedStatus);
        if(locked.reservation()!=null)
            dispatch.releaseAssignment(locked.reservation(),operator,ReleaseActor.ADMIN,ReleaseReason.OPERATOR_CANCELLED,now());
        bookings.cancelByOperator(id,operator);
    }
    /** Operator removal of an invalid assignment; the customer then decides about a replacement. */
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public void operatorRelease(UUID id,String expectedStatus) {
        repository.commandLockTimeout();
        UUID operator=accounts.requireAdministrator();
        var locked=lock(expect(id,expectedStatus,"ASSIGNED","ARRIVED"));
        expectLocked(locked,expectedStatus);
        dispatch.releaseAssignment(locked.reservation(),operator,ReleaseActor.ADMIN,ReleaseReason.OPERATOR_RELEASED,now());
    }
    /** Operator restart of the search for a booking that is waiting for a replacement. */
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public void operatorResume(UUID id) {
        repository.commandLockTimeout();
        UUID operator=accounts.requireAdministrator();
        lock(expect(id,"SEARCHING","SEARCHING"));
        bookings.resumeSearch(id,operator,ReleaseActor.ADMIN);
    }
    /** Server recovery of an unreachable or suspended driver. Never touches a started ride. */
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public boolean releaseUnreachable(UUID id,ReleaseReason reason,java.util.function.BooleanSupplier stillTrue) {
        repository.commandLockTimeout();
        var facts=bookings.recoveryFacts(id).orElse(null);
        if(facts==null || !facts.status().equals("ASSIGNED") && !facts.status().equals("ARRIVED")) return false;
        var locked=lock(facts);
        var status=locked.facts().status();
        if(!status.equals("ASSIGNED") && !status.equals("ARRIVED") || !stillTrue.getAsBoolean()) return false;
        dispatch.releaseAssignment(locked.reservation(),null,ReleaseActor.SYSTEM,reason,now());
        return true;
    }

    /** GoPay ended the reservation of a ride that has not started. A started ride is never interrupted. */
    @Override
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public void end(UUID id) {
        repository.commandLockTimeout();
        var facts=bookings.recoveryFacts(id).orElseThrow(this::missing);
        var locked=lock(facts);
        var status=locked.facts().status();
        if(!status.equals("SEARCHING") && !status.equals("ASSIGNED") && !status.equals("ARRIVED")) return;
        if(locked.reservation()!=null)
            dispatch.releaseAssignment(locked.reservation(),null,ReleaseActor.SYSTEM,ReleaseReason.PAYMENT_RESERVATION_LOST,now());
        bookings.cancelUnfunded(id);
    }

    private record Locked(BookingService.RecoveryFacts facts,DispatchRepository.Reservation reservation) { }
    private Locked lock(BookingService.RecoveryFacts preliminary) {
        UUID id=preliminary.bookingId();
        var assigned=repository.activeBookingReservation(id).orElse(null);
        Stream.of(preliminary.ownerAccountId(),assigned==null?null:drivers.accountOf(assigned.driverId()))
                .filter(java.util.Objects::nonNull).distinct().sorted().forEach(accounts::lockExistingAccountForDispatch);
        bookings.lockForDispatch(id).orElseThrow(this::missing);
        var facts=bookings.recoveryFacts(id).orElseThrow(this::missing);
        var current=repository.activeBookingReservation(id).orElse(null);
        // Another accept or release won the race; the caller retries with fresh state.
        if((assigned==null)!=(current==null) || assigned!=null && !assigned.id().equals(current.id()))
            throw new BookingException(HttpStatus.CONFLICT,"BOOKING_STATE_CONFLICT","The assignment changed. Please try again.");
        if(current==null) return new Locked(facts,null);
        if(facts.status().equals("IN_PROGRESS") || facts.status().equals("COMPLETED")) return new Locked(facts,null);
        drivers.lockForIncident(current.driverId());
        vehicles.lockForDispatch(current.vehicleId());
        var reservation=repository.lockOwnReservation(id,current.driverId()).orElseThrow(this::missing);
        if(!repository.acceptedReceipt(reservation))
            throw new BookingException(HttpStatus.CONFLICT,"BOOKING_STATE_CONFLICT","The assignment has no accepted offer receipt.");
        return new Locked(facts,reservation);
    }
    private BookingService.RecoveryFacts own(UUID id,UUID owner) {
        return bookings.recoveryFacts(id).filter(f->f.ownerAccountId().equals(owner)).orElseThrow(this::missing);
    }
    private BookingService.RecoveryFacts expect(UUID id,String expectedStatus,String... allowed) {
        var facts=bookings.recoveryFacts(id).orElseThrow(this::missing);
        if(!facts.status().equals(expectedStatus) || !java.util.List.of(allowed).contains(expectedStatus))
            throw new BookingException(HttpStatus.CONFLICT,"BOOKING_STATE_CONFLICT","Booking is no longer in the expected state.");
        return facts;
    }
    private void expectLocked(Locked locked,String expectedStatus) {
        if(!locked.facts().status().equals(expectedStatus))
            throw new BookingException(HttpStatus.CONFLICT,"BOOKING_STATE_CONFLICT","Booking is no longer in the expected state.");
    }
    private java.time.Instant now() {return clock.instant().truncatedTo(ChronoUnit.MICROS);}
    private BookingException missing() {return new BookingException(HttpStatus.NOT_FOUND,"BOOKING_NOT_FOUND","Booking was not found.");}
}
