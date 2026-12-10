package eu.taxido.backend.bookings.domain;

import java.util.UUID;

public record BookingStop(UUID id,int position,String kind) {
    @Override public String toString() {return "BookingStop[id="+id+"]";}
}
