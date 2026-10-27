package eu.taxido.backend.bookings.application;

import eu.taxido.backend.bookings.repository.BookingRepository;

/** Owning-module read relation, no contact, price, stops or state writer. */
public final class BookingDispatchDiscovery {
    private BookingDispatchDiscovery() { }
    public static String relationSql() {return BookingRepository.automaticDispatchRelationSql();}
}
