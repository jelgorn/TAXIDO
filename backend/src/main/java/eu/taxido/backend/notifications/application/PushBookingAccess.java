package eu.taxido.backend.notifications.application;

import java.util.UUID;

/** Send-time lookup through the Booking owner. */
public interface PushBookingAccess {
    boolean hasStatus(UUID booking,UUID owner,String status);
}
