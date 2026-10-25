package eu.taxido.backend.bookings.domain;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record Booking(UUID id,UUID customerId,UUID ownerAccountId,UUID quoteId,BookingStatus status,String paymentMethod,
                      Instant createdAt,String contactName,String contactPhone,BookingPriceSnapshot price,List<BookingStop> stops,Instant searchDeadline) {
    public Booking {stops=List.copyOf(stops);}
    @Override public String toString() {return "Booking[id="+id+"]";}
}
