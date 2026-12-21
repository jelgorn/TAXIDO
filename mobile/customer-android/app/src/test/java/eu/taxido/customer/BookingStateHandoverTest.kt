package eu.taxido.customer

import eu.taxido.customer.core.network.Failure
import eu.taxido.customer.feature.booking.BookingState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BookingStateHandoverTest {
    @Test fun aBackgroundRestoreNeverHandsTheRouteOverToTheCheckout() {
        // Rotation re-emits the session and runs restore(): busy while ready, but nothing is being committed.
        assertFalse(BookingState(epoch = 2, ready = true, busy = true).paymentInProgress(2))
        assertFalse(BookingState(epoch = 2, ready = true).paymentInProgress(2))
    }
    @Test fun aCommittingCreateOrAFailedUnreadyStateStillHandsOver() {
        assertTrue(BookingState(epoch = 2, ready = true, busy = true, committing = true).paymentInProgress(2))
        assertTrue(BookingState(epoch = 2, ready = false, failure = Failure.NETWORK).paymentInProgress(2))
    }
    @Test fun anotherSessionEpochNeverHandsOver() {
        assertFalse(BookingState(epoch = 1, ready = true, busy = true, committing = true).paymentInProgress(2))
    }
}
