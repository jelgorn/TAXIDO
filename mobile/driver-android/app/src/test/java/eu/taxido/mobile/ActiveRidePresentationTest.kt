package eu.taxido.mobile

import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.offers.*
import eu.taxido.mobile.feature.ride.*
import org.junit.Assert.*
import org.junit.Test

class ActiveRidePresentationTest {
    private val f = DriverFixtures
    private val ride = ActiveRideJson.ride(RideFixtures.ride(), f.driver)
    private val profile = DriverJson.driver(f.profile, f.account)
    private val ready = DriverState(section = DriverSection.ACTIVE, profile = profile, fresh = true,
        rideFresh = true, ride = ride, contact = ActiveRideJson.contact(RideFixtures.contact(), ride))

    @Test fun phasesAllowOnlyTheirCorrespondingOperation() {
        assertEquals(listOf(DriverOperation.ARRIVE, DriverOperation.START, DriverOperation.COMPLETE),
            RideStatus.entries.map { it.nextRideOperation() })
        RideStatus.entries.forEach {
            val r = ActiveRideJson.ride(RideFixtures.ride(it.name), f.driver)
            val s = ready.copy(ride = r, rideDecision = RideDecision(r, it.nextRideOperation()))
            assertTrue(s.canConfirmRide())
            DriverOperation.entries.filter { op -> op != it.nextRideOperation() }.forEach { wrong ->
                assertFalse(s.copy(rideDecision = RideDecision(r, wrong)).canConfirmRide())
            }
        }
    }
    @Test fun staleFailureSectionIdentityAndApprovalGuardsRemoveContactAndBlockActions() {
        assertNotNull(ready.visibleRideContact()); assertTrue(ready.canPrepareRide())
        for (s in listOf(ready.copy(fresh = false), ready.copy(rideFresh = false), ready.copy(refreshing = true), ready.copy(busy = true),
            ready.copy(pending = RideFixtures.intent()), ready.copy(contactFailure = Failure.NOT_FOUND),
            ready.copy(failure = Failure.NETWORK), ready.copy(section = DriverSection.PROFILE),
            ready.copy(profile = profile.copy(driverId = f.booking)), ready.copy(ride = null),
            ready.copy(rideDecision = RideDecision(ride, DriverOperation.ARRIVE))) +
            Approval.entries.filter { it != Approval.APPROVED }.map { ready.copy(profile = profile.copy(approvalStatus = it)) }) {
            assertNull(s.visibleRideContact()); assertFalse(s.canPrepareRide())
        }
        assertNull(ready.copy(contact = CustomerContact(RideFixtures.nextBooking, "Synthetic", "+421900000000")).visibleRideContact())
    }
    @Test fun confirmationRequiresExactOriginalRideAndFreshApprovedIdentity() {
        val s = ready.copy(rideDecision = RideDecision(ride, DriverOperation.ARRIVE))
        assertTrue(s.canConfirmRide())
        for (blocked in listOf(s.copy(busy = true), s.copy(fresh = false), s.copy(rideFresh = false),
            s.copy(contactFailure = Failure.NOT_FOUND), s.copy(pending = RideFixtures.intent()),
            s.copy(ride = ride.copy(bookingId = RideFixtures.nextBooking)), s.copy(ride = ride.copy(vehicleId = f.booking)),
            s.copy(section = DriverSection.OFFERS), s.copy(profile = profile.copy(approvalStatus = Approval.SUSPENDED))))
            assertFalse(blocked.canConfirmRide())
    }
    @Test fun allReadStatesArePresentationOnlyAndContact404NeverMeansAbsentOrCompleted() {
        val completion = ActiveRideJson.completion(RideFixtures.completion(), RideFixtures.intent())
        val cases = listOf(DriverState() to ActiveRidePresentation.INITIAL_LOADING,
            ready to ActiveRidePresentation.FRESH_ACTIVE,
            ready.copy(refreshing = true, rideFresh = false) to ActiveRidePresentation.REFRESHING,
            ready.copy(fresh = false) to ActiveRidePresentation.STALE,
            ready.copy(failure = Failure.NETWORK) to ActiveRidePresentation.NETWORK_ERROR,
            ready.copy(contactFailure = Failure.UNAVAILABLE) to ActiveRidePresentation.SERVER_ERROR,
            ready.copy(contactFailure = Failure.NOT_FOUND) to ActiveRidePresentation.SERVER_ERROR,
            ready.copy(ride = null) to ActiveRidePresentation.ABSENT,
            ready.copy(profile = profile.copy(approvalStatus = Approval.SUSPENDED)) to ActiveRidePresentation.SUSPENDED,
            ready.copy(pending = RideFixtures.intent(), ride = null) to ActiveRidePresentation.PENDING_UNKNOWN,
            ready.copy(ride = null, completion = completion) to ActiveRidePresentation.CONFIRMED_RECEIPT)
        cases.forEach { (state, expected) -> assertEquals(expected, state.activeRidePresentation()) }
    }
    @Test fun originalCompletionADoesNotReplaceCurrentBOrAuthorizePendingActions() {
        val completion = ActiveRideJson.completion(RideFixtures.completion(), RideFixtures.intent())
        val b = ride.copy(bookingId = RideFixtures.nextBooking)
        val s = ready.copy(ride = b, completion = completion)
        assertEquals(f.booking, s.completion!!.bookingId)
        assertEquals(RideFixtures.nextBooking, s.ride!!.bookingId)
        assertEquals(ActiveRidePresentation.FRESH_ACTIVE, s.activeRidePresentation())
        assertNull(s.visibleRideContact())
        assertEquals(ActiveRidePresentation.PENDING_UNKNOWN, s.copy(pending = RideFixtures.intent()).activeRidePresentation())
        assertFalse(s.copy(pending = RideFixtures.intent()).canPrepareRide())
    }
}
