package eu.taxido.backend.customers.application;

import java.util.UUID;

/** Detached values: a future Booking must persist its own historical snapshot. */
public record BookingCustomerDetails(UUID customerId, UUID accountId, String firstName, String lastName,
                                     String phoneNumber, String preferredLanguage) {
    @Override public String toString() { return "BookingCustomerDetails[customerId=" + customerId + "]"; }
}
