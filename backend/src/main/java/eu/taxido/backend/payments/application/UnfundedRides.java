package eu.taxido.backend.payments.application;

import java.util.UUID;

/** Implemented by Dispatch: ends a ride that has not started and no longer has a card reservation. */
public interface UnfundedRides {
    void end(UUID booking);
}
