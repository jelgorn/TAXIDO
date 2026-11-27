package eu.taxido.backend.notifications.application;

import java.util.UUID;

/** Dispatch implements its own eligibility read; Notifications never reads foreign SQL. */
public interface PushOfferAccess {
    boolean actionable(UUID offerId,UUID driverId,UUID accountId);
    boolean unavailable(UUID offerId,UUID driverId,UUID accountId);
    boolean released(UUID bookingId,UUID driverId,UUID accountId,String status);
}
