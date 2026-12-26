package eu.taxido.mobile

import eu.taxido.mobile.core.ui.*
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.login.*
import eu.taxido.mobile.feature.session.*
import eu.taxido.mobile.feature.settings.*
import eu.taxido.mobile.feature.driver.DriverDestination
import eu.taxido.mobile.feature.ride.*
import eu.taxido.mobile.feature.offers.OfferPage
import org.junit.Assert.*
import org.junit.Test

class DriverUiMapperTest {
    private val f = DriverFixtures
    private fun state(): DriverState {
        val ride=ActiveRideJson.ride(RideFixtures.ride(),f.driver)
        return DriverState(section=DriverSection.ACTIVE,profile=DriverJson.driver(f.profile,f.account),fresh=true,rideFresh=true,
            ride=ride,contact=ActiveRideJson.contact(RideFixtures.contact(),ride))
    }
    @Test fun staleWrongAndBusyDataNeverExposeCustomerOrEnableActions() {
        val s=state();val ui=s.toDriverUiState(DriverDestination.ACTIVE_RIDE,f.identity,f.time)
        assertEquals(DriverPage.PICKUP,ui.page);assertNotEquals("—",ui.pickup);assertNotNull(ui.customer);assertTrue(ui.enabled)
        for(blocked in listOf(s.copy(fresh=false),s.copy(rideFresh=false),s.copy(busy=true),s.copy(pending=f.intent()))) {
            val next=blocked.toDriverUiState(DriverDestination.ACTIVE_RIDE,f.identity,f.time)
            assertEquals(ui.customer,next.customer);assertFalse(next.enabled)
        }
        val stale = s.copy(fresh = false, rideFresh = false).toDriverUiState(DriverDestination.ACTIVE_RIDE, f.identity, f.time)
        assertTrue(stale.rideStale)
        assertEquals(ui.pickup, stale.pickup)
        assertEquals(ui.destination, stale.destination)
    }
    @Test fun countdownUsesServerDurationAndNeverContainsPreviewIdentity() {
        val offer=DriverJson.offer(f.offer(expires=f.time.plusSeconds(27)),f.offer)
        val ui=DriverState(profile=DriverJson.driver(f.profile,f.account),fresh=true,selectedId=f.offer,detail=offer).toDriverUiState(DriverDestination.OFFERS,f.identity,f.time.plusSeconds(4))
        assertEquals(23L,ui.seconds);assertEquals(27L,ui.lifetime);assertEquals("—",ui.name);assertEquals(f.identity.email,ui.email)
        assertFalse(ui.pickup.contains("Šancová"))
    }
    @Test fun absentDriverProfileCannotClaimConfirmedOfflineAvailability() {
        val ui=DriverState(fresh=true).toDriverUiState(DriverDestination.HOME,f.identity,f.time)
        assertEquals(DriverPage.PROFILE,ui.page);assertFalse(ui.enabled);assertEquals("Profil zatiaľ nie je dostupný",ui.approval)
        assertEquals("—",ui.vehicle.category)
    }
    @Test fun onlyVerifiedTerminalOfferCanReturnToMap() {
        val actionable=DriverJson.offer(f.offer(),f.offer)
        val terminal=actionable.copy(actionable=false)
        val confirmed=DriverState(fresh=true,selectedId=f.offer,detail=terminal)
        assertTrue(confirmed.hasFinishedSelectedOffer())
        for(blocked in listOf(confirmed.copy(fresh=false),confirmed.copy(busy=true),confirmed.copy(pending=f.intent()),
            confirmed.copy(detail=actionable),confirmed.copy(detail=null),confirmed.copy(selectedId=null),
            confirmed.copy(selectedId=java.util.UUID.randomUUID()))) assertFalse(blocked.hasFinishedSelectedOffer())
    }
    @Test fun settledPrepareMustNotReenterTheSameRideAndClearConfirmation() {
        val s=state().copy(active=DriverJson.active(f.active,f.driver))
        assertTrue(s.shouldOpenActiveRide(DriverDestination.HOME))
        assertFalse(s.shouldOpenActiveRide(DriverDestination.ACTIVE_RIDE))
        assertFalse(s.copy(busy=true).shouldOpenActiveRide(DriverDestination.HOME))
        assertFalse(s.copy(pending=f.intent()).shouldOpenActiveRide(DriverDestination.HOME))
    }
    @Test fun unconfirmedRideCommandStillOpensTheRideButNotOverItsOwnCheck() {
        val s=state().copy(active=DriverJson.active(f.active,f.driver),pending=RideFixtures.intent())
        assertTrue(s.shouldOpenActiveRide(DriverDestination.HOME))
        assertFalse(s.shouldOpenActiveRide(DriverDestination.RECOVERY))
    }
    @Test fun completionIsCorrelatedToTheDisplayedBookingAndNeverReplacesNewActiveB() {
        val completed=ActiveRideJson.completion(RideFixtures.completion(),RideFixtures.intent())
        val s=state().copy(ride=null,active=null,completion=completed)
        assertEquals(DriverPage.COMPLETED,s.toDriverUiState(DriverDestination.ACTIVE_RIDE,f.identity,f.time,f.booking).page)
        assertNotEquals(DriverPage.COMPLETED,s.toDriverUiState(DriverDestination.ACTIVE_RIDE,f.identity,f.time,RideFixtures.nextBooking).page)
        assertNotEquals(DriverPage.COMPLETED,s.copy(pending=f.intent()).toDriverUiState(DriverDestination.ACTIVE_RIDE,f.identity,f.time,f.booking).page)
        val next=DriverJson.active(f.active.replace(f.booking.toString(),RideFixtures.nextBooking.toString()),f.driver)
        assertEquals(DriverPage.PICKUP,s.copy(active=next).toDriverUiState(DriverDestination.ACTIVE_RIDE,f.identity,f.time,f.booking).page)
        val oldOffer=DriverJson.offer(f.offer(),f.offer)
        assertEquals("—",s.copy(active=next,selectedId=f.offer,detail=oldOffer).toDriverUiState(DriverDestination.ACTIVE_RIDE,f.identity,f.time,RideFixtures.nextBooking).pickup)
    }
    @Test fun eligibleOfferInterruptsOnlyTheVerifiedReceiptAndNeverReopensTheCompletedBooking() {
        val completed = ActiveRideJson.completion(RideFixtures.completion(), RideFixtures.intent())
        val old = DriverJson.offer(f.offer(), f.offer)
        val nextId = java.util.UUID.randomUUID()
        val next = old.copy(offerId = nextId, bookingId = RideFixtures.nextBooking)
        val ready = state().copy(ride = null, active = null, completion = completed,
            offers = OfferPage(listOf(old, next), 0, 20, false))
        fun incoming(s: DriverState, id: java.util.UUID) = s.incomingOfferId(DriverDestination.ACTIVE_RIDE, f.time, 0, id)
        assertTrue(ready.canReturnAfterCompletion(f.booking))
        assertEquals(nextId, incoming(ready, f.booking))
        assertNull(incoming(ready, RideFixtures.nextBooking))
        assertNull(incoming(ready.copy(fresh = false), f.booking))
        assertNull(incoming(ready.copy(pending = f.intent()), f.booking))
    }
    @Test fun approvalAndContactFailureAreNotHiddenByTheNewPresentation() {
        val s=state();val ui=s.copy(profile=s.profile!!.copy(approvalStatus=Approval.SUSPENDED,online=false))
            .toDriverUiState(DriverDestination.HOME,f.identity,f.time)
        assertFalse(ui.enabled);assertEquals("Účet je pozastavený.",ui.homeReadinessIssue?.message)
        assertEquals(ReadinessAction.PROFILE, ui.homeReadinessIssue?.action)
        val failed=s.copy(contactFailure=eu.taxido.mobile.core.network.Failure.NETWORK)
            .toDriverUiState(DriverDestination.ACTIVE_RIDE,f.identity,f.time)
        assertNull(failed.customer);assertEquals("Kontakt je nedostupný.",failed.contactStatus);assertTrue(failed.enabled)
        assertEquals("pending",s.copy(pending=f.intent()).toDriverUiState(DriverDestination.ACTIVE_RIDE,f.identity,f.time).feedback)
        val conflict=s.copy(failure=eu.taxido.mobile.core.network.Failure.CONFLICT).toDriverUiState(DriverDestination.HOME,f.identity,f.time)
        assertEquals(driverFailure(eu.taxido.mobile.core.network.Failure.CONFLICT),conflict.feedbackMessage)
    }
}
