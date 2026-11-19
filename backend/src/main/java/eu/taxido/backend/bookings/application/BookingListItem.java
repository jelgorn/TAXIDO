package eu.taxido.backend.bookings.application;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record BookingListItem(UUID bookingId,UUID quoteId,String status,Instant createdAt,
                              String paymentMethod,String vehicleCategory,String currency,BigDecimal grossTotal,java.util.List<Stop> stops) {
    public record Stop(int position,String kind,String name,String formattedAddress){@Override public String toString(){return "Stop[position="+position+"]";}}
    public BookingListItem(UUID bookingId,UUID quoteId,String status,Instant createdAt,String paymentMethod,String vehicleCategory,String currency,BigDecimal grossTotal){this(bookingId,quoteId,status,createdAt,paymentMethod,vehicleCategory,currency,grossTotal,java.util.List.of());}
}
