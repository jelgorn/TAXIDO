package eu.taxido.backend.notifications.application;

import java.util.UUID;

/** Send-time lookup through the Payment owner. */
public interface PushPaymentAccess {
    boolean hasVerifiedStatus(UUID booking,String status);
}
