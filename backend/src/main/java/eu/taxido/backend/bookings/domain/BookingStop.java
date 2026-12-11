package eu.taxido.backend.bookings.domain;

import java.math.BigDecimal;
import java.util.UUID;

public record BookingStop(UUID id,int position,String kind,BigDecimal latitude,BigDecimal longitude,
                          String name,String formattedAddress,String source) {
    public BookingStop(UUID id,int position,String kind) {
        this(id,position,kind,null,null,null,null,"UNKNOWN");
    }
    @Override public String toString() {return "BookingStop[id="+id+"]";}
}
