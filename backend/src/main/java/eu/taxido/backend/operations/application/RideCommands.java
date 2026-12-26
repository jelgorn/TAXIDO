package eu.taxido.backend.operations.application;

import java.util.UUID;
import java.util.function.BooleanSupplier;

/** The only ride mutations recovery and operators may request. Dispatch implements them with its own locks and checks. */
public interface RideCommands {
    void cancel(UUID bookingId,String expectedStatus);
    void releaseAssignment(UUID bookingId,String expectedStatus);
    void resumeSearch(UUID bookingId);
    void decideHeldPayment(UUID bookingId,boolean capture,String note);
    void endStuckRide(UUID bookingId,String expectedStatus,String reason,String note,String idempotencyKey);
    /** Returns false when the ride changed in the meantime. */
    boolean releaseUnreachableDriver(UUID bookingId,boolean suspended,BooleanSupplier stillTrue);
}
