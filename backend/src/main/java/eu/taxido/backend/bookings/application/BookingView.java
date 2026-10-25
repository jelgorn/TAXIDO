package eu.taxido.backend.bookings.application;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import com.fasterxml.jackson.annotation.JsonInclude;

public record BookingView(UUID bookingId,UUID customerId,UUID quoteId,String status,String paymentMethod,Instant createdAt,
                          @JsonInclude(JsonInclude.Include.NON_NULL) Instant arrivedAt,
                          @JsonInclude(JsonInclude.Include.NON_NULL) Instant startedAt,
                          @JsonInclude(JsonInclude.Include.NON_NULL) Instant completedAt,
                          @JsonInclude(JsonInclude.Include.NON_NULL) Instant abortedAt,
                          Contact contact,Price price,List<Stop> stops) {
    public BookingView {stops=List.copyOf(stops);}
    public record Contact(String name,String phoneNumber) {@Override public String toString() {return "Contact[redacted]";}}
    public record Price(UUID tariffVersionId,String vehicleCategory,String currency,BigDecimal netTotal,BigDecimal vatTotal,BigDecimal grossTotal) { }
    public record Stop(int position,String kind,BigDecimal latitude,BigDecimal longitude) {@Override public String toString() {return "Stop[position="+position+"]";}}
    @Override public String toString() {return "BookingView[bookingId="+bookingId+"]";}
}
