package eu.taxido.backend.dispatch.application;

import java.util.UUID;
import eu.taxido.backend.bookings.application.BookingService;
import eu.taxido.backend.bookings.application.BookingView;
import eu.taxido.backend.dispatch.repository.DispatchRepository;
import eu.taxido.backend.drivers.application.DriverService;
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
    public BookingFulfillmentReads(DispatchRepository dispatch,BookingService bookings,DriverService drivers,VehicleService vehicles) {
        this.dispatch=dispatch;this.bookings=bookings;this.drivers=drivers;this.vehicles=vehicles;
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
    private DispatchException missing() {return new DispatchException(HttpStatus.NOT_FOUND,"FULFILLMENT_NOT_FOUND","Fulfillment details were not found.");}
    public record Assignment(UUID bookingId,String status,UUID driverId,VehicleIdentification vehicle) {
        @Override public String toString() {return "Assignment[bookingId="+bookingId+"]";}
    }
    public record CustomerContact(UUID bookingId,BookingView.Contact customer) {
        @Override public String toString() {return "CustomerContact[bookingId="+bookingId+"]";}
    }
}
