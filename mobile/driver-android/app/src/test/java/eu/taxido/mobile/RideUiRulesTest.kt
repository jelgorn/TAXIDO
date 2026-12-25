package eu.taxido.mobile

import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.offers.*
import eu.taxido.mobile.feature.ride.*
import org.junit.Assert.*
import org.junit.Test

class RideUiRulesTest {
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
            val s = ready.copy(ride = r)
            assertTrue(s.canSubmitRide(r, it.nextRideOperation()))
            DriverOperation.entries.filter { op -> op != it.nextRideOperation() }.forEach { wrong ->
                assertFalse(s.canSubmitRide(r, wrong))
            }
        }
    }
    @Test fun outagesAndPendingCommandsKeepTheConfirmedContactButBlockActions() {
        assertNotNull(ready.visibleRideContact()); assertTrue(ready.canPrepareRide())
        for (s in listOf(ready.copy(fresh = false), ready.copy(rideFresh = false), ready.copy(busy = true),
            ready.copy(pending = RideFixtures.intent()), ready.copy(fresh = false, failure = Failure.NETWORK))) {
            assertNotNull(s.visibleRideContact()); assertFalse(s.canPrepareRide())
        }
    }
    @Test fun sectionIdentityAndApprovalGuardsRemoveContactAndBlockActions() {
        for (s in listOf(ready.copy(section = DriverSection.PROFILE),
            ready.copy(profile = profile.copy(driverId = f.booking)), ready.copy(ride = null),
            ready.copy(rideDecision = RideDecision(ride, DriverOperation.ARRIVE))) +
            Approval.entries.filter { it != Approval.APPROVED }.map { ready.copy(profile = profile.copy(approvalStatus = it)) }) {
            assertNull(s.visibleRideContact()); assertFalse(s.canPrepareRide())
        }
        assertFalse(ready.copy(refreshing = true).canPrepareRide())
        assertNull(ready.copy(contact = CustomerContact(RideFixtures.nextBooking, "Synthetic", "+421900000000")).visibleRideContact())
    }
    @Test fun confirmationRequiresExactOriginalRideAndFreshApprovedIdentity() {
        val s = ready
        assertTrue(s.canSubmitRide(ride, DriverOperation.ARRIVE))
        for (blocked in listOf(s.copy(busy = true), s.copy(fresh = false), s.copy(rideFresh = false),
            s.copy(pending = RideFixtures.intent()),
            s.copy(ride = ride.copy(bookingId = RideFixtures.nextBooking)), s.copy(ride = ride.copy(vehicleId = f.booking)),
            s.copy(section = DriverSection.OFFERS), s.copy(profile = profile.copy(approvalStatus = Approval.SUSPENDED))))
            assertFalse(blocked.canSubmitRide(ride, DriverOperation.ARRIVE))
    }
    @Test fun contactFailuresOnlyAffectContact() {
        for (failure in listOf(Failure.NETWORK, Failure.UNAVAILABLE, Failure.NOT_FOUND)) {
            val state = ready.copy(contactFailure = failure)
            val ui = state.toDriverUiState(DriverDestination.ACTIVE_RIDE, f.identity, f.time, ride.bookingId)
            assertEquals(DriverPage.PICKUP, ui.page)
            assertTrue(ui.enabled)
            assertNull(ui.customer)
            assertEquals("Kontakt je nedostupný.", ui.contactStatus)
            assertEquals("", ui.feedback)
            assertTrue(state.canSubmitRide(ride, DriverOperation.ARRIVE))
        }
    }
    @Test fun originalCompletionADoesNotReplaceCurrentBOrAuthorizePendingActions() {
        val completion = ActiveRideJson.completion(RideFixtures.completion(), RideFixtures.intent())
        val b = ride.copy(bookingId = RideFixtures.nextBooking)
        val s = ready.copy(ride = b, completion = completion)
        assertEquals(f.booking, s.completion!!.bookingId)
        assertEquals(RideFixtures.nextBooking, s.ride!!.bookingId)
        assertEquals(DriverPage.PICKUP, s.toDriverUiState(DriverDestination.ACTIVE_RIDE, f.identity, f.time, b.bookingId).page)
        assertNull(s.visibleRideContact())
        assertEquals("pending", s.copy(pending = RideFixtures.intent()).toDriverUiState(DriverDestination.ACTIVE_RIDE, f.identity, f.time, b.bookingId).feedback)
        assertFalse(s.copy(pending = RideFixtures.intent()).canPrepareRide())
    }
}
