package eu.taxido.mobile

import eu.taxido.mobile.core.navigation.*
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.navigation.*
import eu.taxido.mobile.feature.offers.*
import eu.taxido.mobile.feature.recovery.*
import eu.taxido.mobile.feature.ride.*
import org.junit.Assert.*
import org.junit.Test

class NavigationRecoveryPresentationTest {
    private val f = DriverFixtures
    @Test fun nonCommitAndUnknownNeverPresentAnOlderAcceptanceAsTheRecoveredResult() {
        val old = AcceptanceView(f.booking, f.offer, "ASSIGNED", f.driver, f.vehicle, f.time)
        val resolved = DriverState(accepted = old, decisionOutcome = DecisionOutcome.CONFIRMED_NOT_COMMITTED)
        assertEquals(RecoveryPresentation.NOT_COMMITTED, resolved.recoveryPresentation(f.account))
        assertEquals(RecoveryPresentation.PENDING, resolved.copy(pending = f.intent(),
            decisionOutcome = DecisionOutcome.UNKNOWN).recoveryPresentation(f.account))
        assertEquals(RecoveryPresentation.PROTOCOL_FAILURE, resolved.copy(pending = f.intent(), failure = Failure.PROTOCOL,
            decisionOutcome = DecisionOutcome.INCONSISTENT).recoveryPresentation(f.account))
        assertEquals(RecoveryPresentation.CONFIRMED_RESULT, DriverState(
            decisionOutcome = DecisionOutcome.CONFIRMED_COMMITTED).recoveryPresentation(f.account))
    }
    @Test fun everyNavigationStatusHasDistinctHonestPresentationAndOnlyIdleStatesCanStart() {
        assertEquals(NavigationStatus.entries.size, NavigationStatus.entries.map { navigationPresentation(it).title }.toSet().size)
        for (status in NavigationStatus.entries) {
            val s = NavigationState(status)
            val p = navigationPresentation(status)
            assertTrue(p.message.isNotBlank())
            assertFalse(s.canExplicitlyStart(RideStatus.ARRIVED))
            assertFalse(s.canExplicitlyStart(null))
            if (p.loading || status in setOf(NavigationStatus.NOT_CONFIGURED, NavigationStatus.GUIDING, NavigationStatus.ARRIVED_AT_WAYPOINT))
                assertFalse(s.canExplicitlyStart(RideStatus.ASSIGNED))
        }
        assertTrue(NavigationState().canExplicitlyStart(RideStatus.ASSIGNED))
        assertTrue(NavigationState(NavigationStatus.NETWORK_UNAVAILABLE).canExplicitlyStart(RideStatus.IN_PROGRESS))
    }
    @Test fun activePlanNeverOffersAnotherStartAndTargetsFollowServerPhase() {
        val ride = ActiveRideJson.ride(RideFixtures.ride("IN_PROGRESS"), f.driver)
        val plan = NavigationPlan.from(ride, f.account, 1, 1, f.booking, f.driver, f.vehicle)
        val s = NavigationState(NavigationStatus.GUIDING, plan)
        assertFalse(s.canExplicitlyStart(RideStatus.IN_PROGRESS))
        assertEquals("Medzizastávka 1", navigationTarget(s, RideStatus.IN_PROGRESS))
        assertEquals("Cieľ jazdy", navigationTarget(s.copy(waypointIndex = 1), RideStatus.IN_PROGRESS))
    }
    @Test fun eachOriginalOperationHasHumanLabelWithoutChangingItsIdentity() {
        for (op in DriverOperation.entries) {
            val intent = f.intent(op)
            assertTrue(recoveryOperation(intent).isNotBlank())
            val s = DriverState(pending = intent)
            assertEquals(RecoveryPresentation.PENDING, s.recoveryPresentation(f.account))
            assertEquals(op !in listOf(DriverOperation.ACCEPT, DriverOperation.DECLINE), s.canRetryRecovery(f.account))
            assertEquals(intent, s.pending)
        }
    }
    @Test fun securityAndAccountBlockersHideIntentAndNeverAuthorizeRetry() {
        val original = f.intent()
        for (failure in listOf(Failure.STORAGE, Failure.UNAUTHORIZED, Failure.FORBIDDEN, Failure.STALE)) {
            val s = DriverState(pending = original, failure = failure)
            assertFalse(s.canShowRecoveryIntent(f.account)); assertFalse(s.canRetryRecovery(f.account))
        }
        val s = DriverState(pending = original)
        assertEquals(RecoveryPresentation.ACCOUNT_MISMATCH, s.recoveryPresentation(f.vehicle))
        assertFalse(s.canShowRecoveryIntent(f.vehicle)); assertFalse(s.canRetryRecovery(f.vehicle))
        val mismatched = s.copy(profile = DriverJson.driver(f.profile, f.account).copy(driverId = f.vehicle))
        assertEquals(RecoveryPresentation.PROTOCOL_FAILURE, mismatched.recoveryPresentation(f.account))
        assertFalse(mismatched.canShowRecoveryIntent(f.account))
    }
    @Test fun completeAWithAbsentOrNewBAndHistoricalReceiptNeverBecomesConfirmed() {
        val pending = f.intent(DriverOperation.COMPLETE)
        for (active in listOf(null, ActiveRideJson.ride(RideFixtures.ride(booking = f.vehicle), f.driver).summary())) {
            val s = DriverState(pending = pending, active = active, fresh = true,
                completion = ActiveRideJson.completion(RideFixtures.completion(), pending))
            assertEquals(RecoveryPresentation.STILL_PENDING, s.recoveryPresentation(f.account))
            assertEquals(f.booking, s.pending!!.bookingId)
            assertEquals(active, s.active)
        }
    }
    @Test fun failureLabelsDoNotTurnUnknownOutcomeIntoSuccessAndBusyBlocksRetry() {
        val s = DriverState(pending = f.intent())
        for ((failure, label) in listOf(Failure.NETWORK to RecoveryPresentation.NETWORK,
            Failure.UNAVAILABLE to RecoveryPresentation.SERVER_UNAVAILABLE, Failure.PROTOCOL to RecoveryPresentation.PROTOCOL_FAILURE)) {
            assertEquals(label, s.copy(failure = failure).recoveryPresentation(f.account))
        }
        assertEquals(RecoveryPresentation.VERIFYING, s.copy(busy = true).recoveryPresentation(f.account))
        assertFalse(s.copy(busy = true).canRetryRecovery(f.account))
        assertEquals(RecoveryPresentation.EMPTY, DriverState().recoveryPresentation(f.account))
    }
}
