package eu.taxido.backend.dispatch.application;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import eu.taxido.backend.bookings.application.BookingRideData;
import eu.taxido.backend.bookings.application.BookingService;
import eu.taxido.backend.bookings.application.BookingView;
import eu.taxido.backend.dispatch.repository.DispatchRepository;
import eu.taxido.backend.drivers.application.DriverService;
import eu.taxido.backend.payments.application.PaymentService;
import eu.taxido.backend.vehicles.application.VehicleService;
import eu.taxido.backend.vehicles.application.VehicleIdentification;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
public class BookingFulfillmentReads {
    private final DispatchRepository dispatch;
    private final BookingService bookings;
    private final DriverService drivers;
    private final VehicleService vehicles;
    private final PaymentService payments;
    public BookingFulfillmentReads(DispatchRepository dispatch,BookingService bookings,DriverService drivers,VehicleService vehicles,
            PaymentService payments) {
        this.dispatch=dispatch;this.bookings=bookings;this.drivers=drivers;this.vehicles=vehicles;this.payments=payments;
    }
    public Assignment assignment(UUID id) {
        String status=bookings.ownFulfillmentStatus(id).orElseThrow(this::missing);
        var reservation=dispatch.activeBookingReservation(id).orElseThrow(this::missing);
        if(!dispatch.acceptedReceipt(reservation) || !bookings.confirmedAssignment(id,reservation.driverId(),reservation.id(),reservation.createdAt())) throw missing();
        var vehicle=vehicles.fulfillmentIdentification(reservation.vehicleId()).orElseThrow(this::missing);
        return new Assignment(id,status,reservation.driverId(),vehicle);
    }
    public CustomerContact customerContact() {
        UUID driver=drivers.currentApprovedDriver().orElseThrow(this::missing);
        var reservation=dispatch.activeReservation(null,driver).orElseThrow(this::missing);
        if(!dispatch.acceptedReceipt(reservation)) throw missing();
        var contact=bookings.fulfillmentContact(reservation.bookingId(),driver,reservation.id(),reservation.createdAt()).orElseThrow(this::missing);
        return new CustomerContact(reservation.bookingId(),contact);
    }
    public History history(int page,int size) {
        if(page<0 || page>10000 || size<1 || size>10)
            throw new DispatchException(HttpStatus.BAD_REQUEST,"INVALID_REQUEST","Ride history pagination is invalid.");
        var rows=dispatch.history(historyDriver(),page*size,size+1);
        var rides=rows.stream().limit(size).map(row->historicalRide(row,false)).flatMap(Optional::stream).toList();
        return new History(rides,page,size,page<10000 && rows.size()>size);
    }
    public HistoryDetail historyDetail(UUID booking) {
        var reservation=dispatch.history(historyDriver(),booking).orElseThrow(this::missingHistory);
        var ride=historicalRide(reservation,true).orElseThrow(this::missingHistory);
        return new HistoryDetail(ride,dispatch.rideSnapshot(reservation).map(BookingRideData.Snapshot::vehicle).orElse(null),
                payments.historyReceipt(booking));
    }
    /** Driver payment projection follows the same accepted reservation as the active ride. */
    public PaymentService.HistoryReceipt activeRidePayment(UUID booking) {
        var reservation=dispatch.activeReservation(booking,drivers.currentDriverId()).orElseThrow(this::missing);
        if(!dispatch.acceptedReceipt(reservation) || !bookings.confirmedAssignment(
                booking,reservation.driverId(),reservation.id(),reservation.createdAt())) throw missing();
        return payments.historyReceipt(booking);
    }
    public boolean ownsRide(UUID booking,boolean terminalOnly) {
        if(!terminalOnly && dispatch.activeReservation(booking,drivers.currentDriverId())
                .filter(dispatch::acceptedReceipt)
                .filter(r->bookings.confirmedAssignment(booking,r.driverId(),r.id(),r.createdAt())).isPresent()) return true;
        return drivers.currentApprovedDriver().flatMap(driver->dispatch.history(driver,booking))
                .flatMap(r->historicalRide(r,false)).isPresent();
    }
    List<UUID> recoveryRides(int limit) {
        return drivers.currentApprovedDriver().map(driver->dispatch.recoveryRides(driver,limit)).orElseGet(List::of);
    }
    public boolean driverHistoryAvailable() {return drivers.currentApprovedDriver().isPresent();}
    private UUID historyDriver() {
        return drivers.currentApprovedDriver().orElseThrow(()->new DispatchException(HttpStatus.FORBIDDEN,
                "DRIVER_NOT_ELIGIBLE","An approved driver is required."));
    }
    private Optional<BookingService.HistoricalRide> historicalRide(DispatchRepository.Reservation reservation,boolean detail) {
        if(!dispatch.acceptedReceipt(reservation)) return Optional.empty();
        String status=reservation.releaseReason().equals("RIDE_COMPLETED")?"COMPLETED":"ABORTED";
        return bookings.historicalRide(reservation.bookingId(),reservation.driverId(),reservation.id(),reservation.createdAt(),
                status,reservation.releasedAt(),detail);
    }
    private DispatchException missingHistory() {
        return new DispatchException(HttpStatus.NOT_FOUND,"BOOKING_NOT_FOUND","Historical ride was not found.");
    }
    public record History(List<BookingService.HistoricalRide> items,int page,int size,boolean hasMore) { }
    public record HistoryDetail(BookingService.HistoricalRide ride,BookingRideData.Vehicle vehicle,PaymentService.HistoryReceipt payment) { }
    private DispatchException missing() {return new DispatchException(HttpStatus.NOT_FOUND,"FULFILLMENT_NOT_FOUND","Fulfillment details were not found.");}
    public record Assignment(UUID bookingId,String status,UUID driverId,VehicleIdentification vehicle) {
        @Override public String toString() {return "Assignment[bookingId="+bookingId+"]";}
    }
    public record CustomerContact(UUID bookingId,BookingView.Contact customer) {
        @Override public String toString() {return "CustomerContact[bookingId="+bookingId+"]";}
    }
}
