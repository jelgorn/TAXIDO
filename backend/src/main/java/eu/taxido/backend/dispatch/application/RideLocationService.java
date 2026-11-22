package eu.taxido.backend.dispatch.application;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import eu.taxido.backend.bookings.application.BookingService;
import eu.taxido.backend.dispatch.repository.DispatchRepository;
import eu.taxido.backend.dispatch.repository.RideLocationRepository;
import eu.taxido.backend.drivers.application.DriverService;
import eu.taxido.backend.identity.application.IdentityAccountAccess;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RideLocationService {
    private final BookingService bookings;
    private final DriverService drivers;
    private final IdentityAccountAccess accounts;
    private final DispatchRepository dispatch;
    private final RideLocationRepository locations;
    private final RideLocationPolicy policy;
    public RideLocationService(BookingService bookings,DriverService drivers,IdentityAccountAccess accounts,DispatchRepository dispatch,
                               RideLocationRepository locations,RideLocationPolicy policy) {
        this.bookings=bookings;this.drivers=drivers;this.accounts=accounts;this.dispatch=dispatch;this.locations=locations;this.policy=policy;
    }
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Receipt update(UUID booking,double latitude,double longitude,double accuracy,Instant observedAt) {
        UUID actor=accounts.requireAuthenticatedAccount();
        UUID driver=drivers.currentApprovedDriver().orElseThrow(this::missing);
        dispatch.ownReservation(booking,driver).orElseThrow(this::missing);
        dispatch.commandLockTimeout();
        accounts.lockExistingAccountForDispatch(actor);
        String status=bookings.lockRideTrackingStatus(booking).orElseThrow(this::missing);
        drivers.lockForBookingAction(driver);
        accounts.requireAuthenticatedAccount();accounts.requireActiveDriver(actor);
        if(!active(status)) throw inactive();
        var reservation=dispatch.activeReservation(booking,driver).orElseThrow(this::inactive);
        verify(reservation);
        Instant now=locations.now(),observed=observedAt==null?null:observedAt.truncatedTo(ChronoUnit.MICROS);
        var rules=policy.values();rules.validate(latitude,longitude,accuracy,observed,now);
        var previous=locations.current(booking);
        if(previous.isPresent()) {
            var old=previous.get();
            if(!old.reservationId().equals(reservation.id()) || !old.driverId().equals(driver)) throw inactive();
            if(observed.equals(old.observedAt()) && latitude==old.latitude() && longitude==old.longitude() && accuracy==old.accuracyMeters()) return receipt(old);
            if(!observed.isAfter(old.observedAt())) throw new DispatchException(HttpStatus.CONFLICT,"LOCATION_OUT_OF_ORDER","A newer location has already been received.");
            if(now.isBefore(old.receivedAt().plus(rules.minInterval()))) throw new DispatchException(HttpStatus.TOO_MANY_REQUESTS,"LOCATION_RATE_LIMITED","Location updates are too frequent.");
        }
        var sample=new RideLocationRepository.Sample(booking,reservation.id(),driver,accounts.currentSessionId(),latitude,longitude,accuracy,observed,now);
        if(!locations.upsert(sample,rules.minInterval())) throw new DispatchException(HttpStatus.CONFLICT,"LOCATION_OUT_OF_ORDER","Location ordering conflict.");
        return receipt(sample);
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Optional<Snapshot> read(UUID booking) {
        String status=bookings.ownRideTrackingStatus(booking).orElseThrow(this::missing);
        if(!active(status)) throw inactive();
        var reservation=dispatch.activeBookingReservation(booking).orElseThrow(this::inactive);
        verify(reservation);
        var found=locations.current(booking);
        if(found.isEmpty()) return Optional.empty();
        var sample=found.get();
        if(!sample.reservationId().equals(reservation.id()) || !sample.driverId().equals(reservation.driverId())
                || !drivers.authorizedRideLocationSource(sample.driverId(),sample.sourceSessionId())) return Optional.empty();
        Instant now=locations.now(),expiry=policy.values().expiresAt(sample.observedAt(),sample.receivedAt());
        if(!expiry.isAfter(now) || sample.receivedAt().isAfter(now) || sample.observedAt().isAfter(now.plus(policy.values().futureSkew()))
                || sample.accuracyMeters()>policy.values().maxAccuracyMeters()) return Optional.empty();
        return Optional.of(new Snapshot(sample.latitude(),sample.longitude(),sample.accuracyMeters(),sample.observedAt(),expiry));
    }
    private void verify(DispatchRepository.Reservation r) {
        if(!dispatch.acceptedReceipt(r) || !bookings.confirmedAssignment(r.bookingId(),r.driverId(),r.id(),r.createdAt())) throw inactive();
    }
    private boolean active(String status) {return List.of("ASSIGNED","ARRIVED","IN_PROGRESS").contains(status);}
    private DispatchException missing() {return new DispatchException(HttpStatus.NOT_FOUND,"BOOKING_NOT_FOUND","Booking was not found.");}
    private DispatchException inactive() {return new DispatchException(HttpStatus.CONFLICT,"RIDE_TRACKING_INACTIVE","Ride tracking is unavailable for this booking.");}
    private Receipt receipt(RideLocationRepository.Sample s) {return new Receipt(s.observedAt(),s.receivedAt(),policy.values().expiresAt(s.observedAt(),s.receivedAt()));}
    @Transactional
    public int removeExpiredBatch() {return locations.removeBefore(locations.now().minus(policy.values().retention()));}
    public record Receipt(Instant observedAt,Instant receivedAt,Instant expiresAt) { }
    public record Snapshot(double latitude,double longitude,double accuracyMeters,Instant observedAt,Instant expiresAt) {
        @Override public String toString() {return "RideLocationSnapshot[redacted]";}
    }
}
