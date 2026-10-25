package eu.taxido.backend.dispatch.application;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import eu.taxido.backend.bookings.application.BookingView;

public record DriverBookingView(UUID bookingId,String status,Instant arrivedAt,Instant startedAt,UUID driverId,UUID vehicleId,List<BookingView.Stop> stops) {
    public DriverBookingView {stops=List.copyOf(stops);}
    @Override public String toString() {return "DriverBookingView[bookingId="+bookingId+"]";}
}
