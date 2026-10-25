package eu.taxido.backend.bookings.domain;

import java.math.BigDecimal;
import java.util.UUID;

public record BookingStop(UUID id,int position,String kind,BigDecimal latitude,BigDecimal longitude) {
    @Override public String toString() {return "BookingStop[id="+id+"]";}
}
