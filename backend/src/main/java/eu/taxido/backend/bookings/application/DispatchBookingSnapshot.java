package eu.taxido.backend.bookings.application;

import java.time.Instant;
import java.util.UUID;

/** Minimal owning-module read contract; no contact, quote or route data. */
public record DispatchBookingSnapshot(UUID bookingId,String status,Instant createdAt,Instant searchDeadline,
        String vehicleCategory,String paymentMethod,boolean activeCustomer) {
    public String unavailableReason(Instant now) {return unavailableReason(status,paymentMethod,searchDeadline,activeCustomer,now);}
    public static String unavailableReason(String status,String payment,Instant deadline,boolean customer,Instant now) {
        if(!"SEARCHING".equals(status)) return "BOOKING_NOT_SEARCHING";
        if(!"CASH".equals(payment)) return "PAYMENT_NOT_SUPPORTED";
        if(deadline!=null && !now.isBefore(deadline)) return "SEARCH_DEADLINE_ELAPSED";
        if(!customer) return "CUSTOMER_NOT_ACTIVE";
        return null;
    }
}
