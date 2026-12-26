package eu.taxido.backend.dispatch.application;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import com.fasterxml.jackson.annotation.JsonInclude;
import eu.taxido.backend.bookings.application.ArrivalCheck;
import eu.taxido.backend.bookings.application.BookingView;
import eu.taxido.backend.bookings.application.BookingService.DriverTrip;

public record DriverBookingView(UUID bookingId,String status,Instant arrivedAt,Instant startedAt,UUID driverId,UUID vehicleId,
                                List<BookingView.Stop> stops,@JsonInclude(JsonInclude.Include.NON_NULL) DriverTrip trip,
                                @JsonInclude(JsonInclude.Include.NON_NULL) ArrivalCheck arrival,
                                @JsonInclude(JsonInclude.Include.NON_NULL) Boolean endRequested) {
    public DriverBookingView(UUID bookingId,String status,Instant arrivedAt,Instant startedAt,UUID driverId,UUID vehicleId,List<BookingView.Stop> stops,DriverTrip trip) {
        this(bookingId,status,arrivedAt,startedAt,driverId,vehicleId,stops,trip,null,null);
    }
    public DriverBookingView(UUID bookingId,String status,Instant arrivedAt,Instant startedAt,UUID driverId,UUID vehicleId,List<BookingView.Stop> stops) {
        this(bookingId,status,arrivedAt,startedAt,driverId,vehicleId,stops,null);
    }
    public DriverBookingView {stops=List.copyOf(stops);}
    @Override public String toString() {return "DriverBookingView[bookingId="+bookingId+"]";}
}
