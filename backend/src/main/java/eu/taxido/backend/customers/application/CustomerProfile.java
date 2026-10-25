package eu.taxido.backend.customers.application;

import java.time.Instant;
import java.util.UUID;

public record CustomerProfile(UUID customerId, UUID accountId, String firstName, String lastName,
                              String phoneNumber, String preferredLanguage, Instant createdAt, Instant updatedAt) {
    @Override public String toString() { return "CustomerProfile[customerId=" + customerId + "]"; }
}
