package eu.taxido.backend.notifications.application;

import java.util.UUID;

/** Dispatch implements its own eligibility read; Notifications never reads foreign SQL. */
public interface PushOfferAccess {
    boolean actionable(UUID offerId,UUID driverId,UUID accountId);
}
