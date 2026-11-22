package eu.taxido.mobile

import eu.taxido.mobile.feature.session.*
import eu.taxido.mobile.core.auth.*
import eu.taxido.mobile.core.model.Role
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.core.auth.*
import eu.taxido.mobile.feature.offers.*
import org.junit.Assert.*
import org.junit.Test

class DriverPresentationTest {
    private val f = DriverFixtures
    private val profile = DriverJson.driver(f.profile, f.account)
    private val vehicle = DriverJson.vehicle(f.car)
    private fun ready() = DriverState(profile = profile, vehicle = vehicle,
        assignments = DriverJson.vehicles(f.assignments), fresh = true)
    @Test fun sessionMappingKeepsAllTransitionalAndUnknownLogoutStates() {
        val expected = mapOf(SessionStatus.BOOTSTRAPPING to DriverSessionPresentation.BOOTSTRAPPING,
            SessionStatus.REFRESHING to DriverSessionPresentation.REFRESHING,
            SessionStatus.ANONYMOUS to DriverSessionPresentation.LOGIN,
            SessionStatus.SESSION_EXPIRED to DriverSessionPresentation.SESSION_EXPIRED,
            SessionStatus.LOGGING_OUT to DriverSessionPresentation.LOGGING_OUT,
            SessionStatus.LOGOUT_UNCONFIRMED to DriverSessionPresentation.LOGOUT_UNCONFIRMED)
        expected.forEach { (status, presentation) -> assertEquals(presentation, SessionState(status).driverPresentation()) }
    }
    @Test fun onlyVerifiedDriverRoleOpensWorkspace() {
        for (roles in listOf(setOf(Role.CUSTOMER), setOf(Role.ADMIN), setOf(Role.ADMIN, Role.CUSTOMER)))
            assertEquals(DriverSessionPresentation.ROLE_DENIED, SessionState(SessionStatus.AUTHENTICATED,
                f.identity.copy(roles = roles)).driverPresentation())
        for (roles in listOf(setOf(Role.DRIVER), Role.entries.toSet()))
            assertEquals(DriverSessionPresentation.AUTHENTICATED, SessionState(SessionStatus.AUTHENTICATED,
                f.identity.copy(roles = roles)).driverPresentation())
        assertEquals(DriverSessionPresentation.ROLE_DENIED, SessionState(SessionStatus.AUTHENTICATED).driverPresentation())
    }
    @Test fun securityAndPendingPrecedeRideAndOffer() {
        val s = ready().copy(pending = f.intent(), active = DriverJson.active(f.active, f.driver), offers = DriverJson.page(f.page(), 0, 20))
        assertEquals("pending",s.toDriverUiState(DriverDestination.HOME,f.identity,f.time).feedback)
        assertFalse(s.toDriverUiState(DriverDestination.HOME,f.identity,f.time).enabled)
        for (failure in listOf(Failure.FORBIDDEN, Failure.STORAGE, Failure.STALE, Failure.UNAUTHORIZED))
            assertFalse(s.copy(failure=failure,fresh=false).toDriverUiState(DriverDestination.HOME,f.identity,f.time).enabled)
    }
    @Test fun activeRidePrecedesAvailabilityAndReadinessEvenDuringNetworkFailure() {
        val s = DriverState(active = DriverJson.active(f.active, f.driver), failure = Failure.NETWORK)
        assertEquals(DriverPage.PICKUP,s.toDriverUiState(DriverDestination.HOME,f.identity,f.time).page)
        assertEquals(DriverPage.PICKUP,ready().copy(active=s.active,offers=DriverJson.page(f.page(),0,20)).toDriverUiState(DriverDestination.HOME,f.identity,f.time).page)
    }
    @Test fun onlyFreshActionableOfferHasOfferPriority() {
        val s = ready().copy(offers = DriverJson.page(f.page(), 0, 20))
        assertEquals(f.offer,s.incomingOfferId(DriverDestination.HOME, f.time, 0))
        assertNull(s.copy(fresh=false,newOffer=true).incomingOfferId(DriverDestination.HOME, f.time, 0))
        assertNull(s.copy(offers=DriverJson.page(f.page(status="EXPIRED"),0,20)).incomingOfferId(DriverDestination.HOME, f.time, 0))
        assertNull(ready().copy(newOffer=true).incomingOfferId(DriverDestination.HOME, f.time, 0))
    }
    @Test fun presenceRemainsServerAuthoritative() {
        assertEquals(DriverPage.ONLINE,ready().toDriverUiState(DriverDestination.HOME,f.identity,f.time).page)
        assertEquals(DriverPage.OFFLINE,ready().copy(profile=profile.copy(online=false)).toDriverUiState(DriverDestination.HOME,f.identity,f.time).page)
        assertFalse(DriverState().toDriverUiState(DriverDestination.HOME,f.identity,f.time).enabled)
    }
    @Test fun pendingBusyAndStaleDisablePresence() {
        assertTrue(ready().canChangePresence())
        for (s in listOf(ready().copy(pending = f.intent()), ready().copy(busy = true), ready().copy(fresh = false), DriverState()))
            assertFalse(s.canChangePresence())
    }
    @Test fun unapprovedCannotGoOnlineButMayRequestOffline() {
        assertFalse(ready().copy(profile = profile.copy(online = false, approvalStatus = Approval.PENDING)).canChangePresence())
        assertTrue(ready().copy(profile = profile.copy(online = true, approvalStatus = Approval.SUSPENDED)).canChangePresence())
    }
    @Test fun onlineRequiresEligibleVehicleButOfflineRemainsAvailable() {
        val offline = ready().copy(profile = profile.copy(online = false))
        assertTrue(offline.canChangePresence())
        for (state in listOf(offline.copy(vehicle = null), offline.copy(assignments = emptyList()),
            offline.copy(vehicle = vehicle.copy(active = false)),
            offline.copy(vehicle = vehicle.copy(approvalStatus = Approval.PENDING)))) {
            assertFalse(state.canChangePresence())
            assertTrue(state.copy(profile = profile.copy(online = true)).canChangePresence())
        }
    }
    @Test fun explicitShiftRecoveryRequiresLiveVehicleAssignment() {
        assertTrue(ready().canStartShift())
        assertTrue(ready().copy(active = DriverJson.active(f.active, f.driver)).canStartShift())
        for (s in listOf(ready().copy(pending = f.intent()),
            ready().copy(fresh = false), ready().copy(busy = true), ready().copy(vehicle = null),
            ready().copy(vehicle = vehicle.copy(active = false)), ready().copy(vehicle = vehicle.copy(approvalStatus = Approval.PENDING)),
            ready().copy(assignments = emptyList()), ready().copy(profile = profile.copy(online = false))))
            assertFalse(s.canStartShift())
    }
    @Test fun destinationsUseOnlyTheExistingFeatureSections() {
        assertEquals(DriverSection.ACTIVE,DriverDestination.ACTIVE_RIDE.section)
        assertEquals(DriverSection.OFFERS,DriverDestination.OFFERS.section)
        assertEquals(DriverSection.LOCATION,DriverDestination.SETTINGS.section)
        assertEquals(DriverSection.PROFILE,DriverDestination.RECOVERY.section)
    }
    @Test fun onlyFreshActionableOffersInterruptIdleDestinations() {
        val offer = DriverJson.offer(f.offer(), f.offer)
        val state = ready().copy(offers = OfferPage(listOf(offer), 0, 20, false))
        for (destination in listOf(DriverDestination.HOME, DriverDestination.PROFILE, DriverDestination.VEHICLE, DriverDestination.EARNINGS))
            assertEquals(offer.offerId, state.incomingOfferId(destination, f.time, 0))
        for (destination in listOf(DriverDestination.OFFERS, DriverDestination.ACTIVE_RIDE, DriverDestination.RECOVERY))
            assertNull(state.incomingOfferId(destination, f.time, 0))
        for (blocked in listOf(state.copy(fresh = false), state.copy(busy = true), state.copy(pending = f.intent()),
            state.copy(offers = OfferPage(listOf(offer.copy(actionable = false)), 0, 20, false))))
            assertNull(blocked.incomingOfferId(DriverDestination.HOME, f.time, 0))
    }
    @Test fun delayedPushNeverTakesPriorityOverAnyActiveRideOrNewerSession() {
        val epoch = 2L
        val session = SessionState(SessionStatus.AUTHENTICATED, f.identity, epoch)
        val idle = ready()
        assertTrue(idle.canOpenOfferFromPush(session, f.identity, epoch))
        for (status in listOf("ASSIGNED", "ARRIVED", "IN_PROGRESS")) {
            val active = DriverJson.active(f.active, f.driver).copy(status = status)
            assertFalse(idle.copy(active = active).canOpenOfferFromPush(session, f.identity, epoch))
        }
        assertFalse(idle.copy(fresh = false).canOpenOfferFromPush(session, f.identity, epoch))
        assertFalse(idle.copy(refreshing = true).canOpenOfferFromPush(session, f.identity, epoch))
        assertFalse(idle.copy(pending = f.intent()).canOpenOfferFromPush(session, f.identity, epoch))
        assertFalse(idle.canOpenOfferFromPush(session.copy(epoch = epoch + 1), f.identity, epoch))
        assertFalse(idle.canOpenOfferFromPush(session.copy(identity = f.identity.copy(accountId = f.vehicle)), f.identity, epoch))
        for (status in SessionStatus.entries.filter { it != SessionStatus.AUTHENTICATED })
            assertFalse(idle.canOpenOfferFromPush(session.copy(status = status), f.identity, epoch))
    }
}
