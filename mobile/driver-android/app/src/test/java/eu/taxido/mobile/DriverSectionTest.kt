package eu.taxido.mobile

import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.driver.DriverDestination.*
import java.time.Instant
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class DriverSectionTest {
    private val now = Instant.EPOCH
    private val ready = DriverState(fresh = true, profile = DriverView(UUID(0, 1), UUID(0, 2), Approval.APPROVED, false, now, now, now))
    private val ride = ActiveBooking(UUID(0, 3), "ASSIGNED", null, null, UUID(0, 1), UUID(0, 4))

    @Test fun pillPolicyCoversEveryDestination() {
        val expected = mapOf(HOME to HOME, HISTORY to HISTORY, EARNINGS to EARNINGS, PROFILE to PROFILE,
            OFFER_LIST to null, VEHICLE to null, SETTINGS to null, HELP to null, OFFERS to null, ACTIVE_RIDE to null, RECOVERY to null)
        for (destination in DriverDestination.entries) {
            assertTrue("$destination", destination in expected)
            assertEquals("$destination", expected[destination], ready.navigationSection(destination))
        }
    }
    @Test fun rideDetailDialogAndKeyboardHideThePillEverywhere() {
        for (destination in DriverDestination.entries) {
            assertNull("$destination", ready.copy(active = ride).navigationSection(destination))
            assertNull("$destination", ready.navigationSection(destination, dialogOpen = true))
            assertNull("$destination", ready.navigationSection(destination, keyboardOpen = true))
            assertNull("$destination", ready.navigationSection(destination, detailOpen = true))
        }
    }
    @Test fun unverifiedStartHidesThePillButALaterFailureKeepsItReachable() {
        assertNull(DriverState().navigationSection(HOME))
        assertNull(DriverState(failure = Failure.NETWORK).navigationSection(HOME))
        assertEquals(HOME, ready.copy(fresh = false, failure = Failure.NETWORK).navigationSection(HOME))
        assertEquals(PROFILE, DriverState(fresh = true).navigationSection(HOME))
    }
    @Test fun accountRefreshNeedsNoRideAndNoRunningCommand() {
        assertTrue(ready.canPullAccount())
        assertTrue(ready.copy(fresh = false, failure = Failure.NETWORK).canPullAccount())
        assertFalse(ready.copy(active = ride).canPullAccount())
        assertFalse(ready.copy(busy = true).canPullAccount())
    }
}
