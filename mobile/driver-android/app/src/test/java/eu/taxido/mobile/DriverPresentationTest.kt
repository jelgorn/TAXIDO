package eu.taxido.mobile

import eu.taxido.mobile.core.auth.*
import eu.taxido.mobile.core.model.Role
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.home.*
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
        assertEquals(DriverHomePriority.PENDING, s.homePriority())
        for (failure in listOf(Failure.FORBIDDEN, Failure.STORAGE, Failure.STALE, Failure.UNAUTHORIZED))
            assertEquals(DriverHomePriority.BLOCKED, s.copy(failure = failure).homePriority())
    }
    @Test fun activeRidePrecedesAvailabilityAndReadinessEvenDuringNetworkFailure() {
        val s = DriverState(active = DriverJson.active(f.active, f.driver), failure = Failure.NETWORK)
        assertEquals(DriverHomePriority.ACTIVE_RIDE, s.homePriority())
        assertEquals(DriverHomePriority.ACTIVE_RIDE, ready().copy(active = s.active, offers = DriverJson.page(f.page(), 0, 20)).homePriority())
    }
    @Test fun onlyFreshActionableOfferHasOfferPriority() {
        val s = ready().copy(offers = DriverJson.page(f.page(), 0, 20))
        assertEquals(DriverHomePriority.OFFER, s.homePriority())
        assertEquals(DriverHomePriority.ONLINE, s.copy(fresh = false, newOffer = true).homePriority())
        assertEquals(DriverHomePriority.ONLINE, s.copy(offers = DriverJson.page(f.page(status = "EXPIRED"), 0, 20)).homePriority())
        assertEquals(DriverHomePriority.ONLINE, ready().copy(newOffer = true).homePriority())
    }
    @Test fun presenceRemainsServerAuthoritative() {
        assertEquals(DriverHomePriority.ONLINE, ready().homePriority())
        assertEquals(DriverHomePriority.OFFLINE, ready().copy(profile = profile.copy(online = false)).homePriority())
        assertEquals(DriverHomePriority.NOT_READY, DriverState().homePriority())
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
    @Test fun shiftRequiresLiveVehicleAssignmentAndNoActiveRide() {
        assertTrue(ready().canStartShift())
        for (s in listOf(ready().copy(active = DriverJson.active(f.active, f.driver)), ready().copy(pending = f.intent()),
            ready().copy(fresh = false), ready().copy(busy = true), ready().copy(vehicle = null),
            ready().copy(vehicle = vehicle.copy(active = false)), ready().copy(vehicle = vehicle.copy(approvalStatus = Approval.PENDING)),
            ready().copy(assignments = emptyList()), ready().copy(profile = profile.copy(online = false))))
            assertFalse(s.canStartShift())
    }
    @Test fun backChangesPresentationWithoutCommandOrImplicitOffline() {
        assertNull(DriverDestination.HOME.back())
        assertEquals(DriverDestination.OFFERS, DriverDestination.OFFERS.back(true))
        DriverDestination.entries.filter { it != DriverDestination.HOME }.forEach { assertEquals(DriverDestination.HOME, it.back()) }
        assertEquals(DriverSection.ACTIVE, DriverDestination.ACTIVE_RIDE.section)
        assertEquals(DriverSection.OFFERS, DriverDestination.OFFERS.section)
    }
}
