package eu.taxido.mobile

import eu.taxido.mobile.feature.ride.scope
import eu.taxido.mobile.feature.ride.visibleRideContact
import androidx.lifecycle.viewModelScope
import eu.taxido.mobile.core.location.*
import eu.taxido.mobile.core.navigation.DriverNavigationOwner
import eu.taxido.mobile.core.navigation.NavigationStatus
import eu.taxido.mobile.core.network.*
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.offers.*
import eu.taxido.mobile.feature.recovery.*
import eu.taxido.mobile.feature.ride.AbortReason
import eu.taxido.mobile.navigation.FakeDriverNavigationEngine
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DriverViewModelTest {
    private val models = mutableListOf<DriverViewModel>()
    private val f = DriverFixtures
    private fun model(repo: DriverRepository, store: DriverFixtures.Store = DriverFixtures.Store(),
        clock: DriverLocationTest.Clock = DriverLocationTest.Clock()) = DriverViewModel(repo, DriverCommands(store, Dispatchers.Main),
        object : ForegroundLocationSource { override fun events() = emptyFlow<LocationEvent>() }, clock).also(models::add)
    @Test fun slowAcceptedRecoveryCompletesAcrossReadinessTicksWhileOffline() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val (repo, api) = f.repository()
            val store = DriverFixtures.Store().also { it.value = f.intent() }
            api.profile = api.profile.replace("\"online\":true", "\"online\":false")
            api.status = "ACCEPTED"
            api.hasActive = true
            api.onRequest = { if (it.path.endsWith("/offers/" + f.offer)) delay(6_000) }
            val model = model(repo, store)
            model.foreground(true, false, false)
            runCurrent()
            advanceTimeBy(6_001)
            runCurrent()
            assertEquals(f.booking, model.state.value.active?.bookingId)
            assertEquals(DecisionOutcome.CONFIRMED_COMMITTED, model.state.value.decisionOutcome)
            assertNull(store.value)
            assertEquals(1, api.calls.count { it.path.endsWith("/offers/" + f.offer) })
            assertTrue(api.calls.none { it.path.endsWith("/offers") || it.method != "GET" })
        } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }

    @Test fun pendingAcceptCanBeVerifiedWithoutGpsOrNewReadiness() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val (repo, api) = f.repository()
            val intent = f.intent()
            val store = DriverFixtures.Store().apply { value = intent }
            val model = model(repo, store)
            model.foreground(true, false, false)
            runCurrent()
            assertEquals(intent, model.state.value.pending)
            assertFalse(model.state.value.canRetryRecovery(f.account))
            api.readinessProfileFailure = Failure.UNAVAILABLE
            api.offerResponse = f.offer("EXPIRED")
            model.reconcile()
            runCurrent()
            assertEquals(RecoveryPresentation.NOT_COMMITTED, model.state.value.recoveryPresentation(f.account))
            assertNull(model.state.value.active)
            assertNull(store.value)
            assertTrue(api.calls.all { it.method == "GET" })
        } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }

    @Test fun terminalRecoveryReportsOriginalOperationAndKeepsRideBDisplayed() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val (repo, api) = f.repository()
            val intent = RideFixtures.intent(DriverOperation.START)
            val store = DriverFixtures.Store().apply { value = intent }
            api.hasActive = true
            api.activeBody = RideFixtures.ride("IN_PROGRESS", RideFixtures.nextBooking)
            api.lifecycleBody = """{"bookingId":"${f.booking}","driverId":"${f.driver}","vehicleId":"${f.vehicle}","status":"ABORTED","arrivalConfirmed":true,"startConfirmed":false}"""
            val model = model(repo, store)
            model.section(DriverSection.ACTIVE)
            model.foreground(true, false, false)
            runCurrent()
            val result = model.state.value
            assertEquals(RideFixtures.nextBooking, result.ride?.bookingId)
            assertEquals(intent, result.recoveredRideCommand)
            assertEquals(RecoveryPresentation.RIDE_ENDED, result.recoveryPresentation(f.account))
            assertNull(result.lifecycleReceipt)
            assertNull(store.value)
            assertTrue(api.calls.all { it.method == "GET" })
        } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }

    @Test fun confirmedAbortStopsGuidanceAndClearsTheActiveDetail() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val (repo, api) = f.repository()
        val engine = FakeDriverNavigationEngine()
        val owner = DriverNavigationOwner(engine, backgroundScope, { true }, { testScheduler.currentTime })
        val m = DriverViewModel(repo, DriverCommands(DriverFixtures.Store(), Dispatchers.Main),
            object : ForegroundLocationSource { override fun events() = emptyFlow<LocationEvent>() },
            DriverLocationTest.Clock(), navigation = owner).also(models::add)
        try {
            api.hasActive = true
            api.activeBody = RideFixtures.ride()
            api.contactBody = RideFixtures.contact()
            m.section(DriverSection.ACTIVE)
            m.foreground(true, true, false)
            runCurrent()
            m.navigate()
            runCurrent()
            assertEquals(NavigationStatus.GUIDING, owner.state.value.status)
            m.prepareRide(DriverOperation.ABORT)
            assertNotNull(m.state.value.rideDecision)
            assertEquals(NavigationStatus.GUIDING, owner.state.value.status)
            api.lifecycleBody = """{"bookingId":"${f.booking}","driverId":"${f.driver}","vehicleId":"${f.vehicle}","status":"ABORTED","reason":"VEHICLE_BREAKDOWN","abortedAt":"${f.time}"}"""
            api.onMutation = { api.hasActive = false }
            m.confirmRide(AbortReason.VEHICLE_BREAKDOWN)
            runCurrent()
            assertEquals(f.booking, m.state.value.aborted?.bookingId)
            assertNull(m.state.value.ride)
            assertNull(m.state.value.contact)
            assertNull(owner.state.value.plan)
            assertEquals(1, api.calls.count { it.method == "POST" })
        } finally { m.foreground(false, false, false); models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }
    @Test fun confirmedContactSurvivesOutageAndBackgroundButNotDeniedAccessOrTheNextRide() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            for (phase in listOf("ASSIGNED", "ARRIVED", "IN_PROGRESS")) {
                val (repo, api) = f.repository(); val m = model(repo)
                try {
                    api.hasActive = true; api.activeBody = RideFixtures.ride(phase); api.contactBody = RideFixtures.contact()
                    m.section(DriverSection.ACTIVE); m.foreground(true, true, false); runCurrent()
                    val phone = m.state.value.visibleRideContact()!!.phoneNumber
                    val ride = m.state.value.ride!!
                    api.failure = Failure.NETWORK; m.refresh(); runCurrent(); advanceTimeBy(60_000); runCurrent()
                    assertEquals(phone, m.visibleContact(ride.scope)?.phoneNumber)
                    assertEquals(ride, m.state.value.ride)
                    m.foreground(false, false, false); assertNull(m.state.value.contact)
                    m.foreground(true, true, false); runCurrent()
                    assertEquals(phone, m.state.value.visibleRideContact()?.phoneNumber)
                    api.failure = Failure.FORBIDDEN; m.refresh(); runCurrent()
                    assertNull(m.state.value.contact)
                    m.foreground(false, false, false); m.foreground(true, true, false); runCurrent()
                    assertNull(m.state.value.contact)
                } finally { m.foreground(false, false, false) }
            }
        } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }
    @Test fun offerSelectionMovesFromHomeAndReusesTheSameVerifiedDetail() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val (repo, api) = f.repository()
        val m = model(repo)
        try {
            m.foreground(true, false, false); runCurrent()
            api.calls.clear()
            m.selectOffer(f.offer); runCurrent()
            assertEquals(DriverSection.OFFERS, m.state.value.section)
            assertEquals(f.offer, m.state.value.detail?.offerId)
            assertEquals(0, api.calls.count { it.path.endsWith("/readiness") })
            assertEquals(1, api.calls.count { it.path.endsWith("/offers/${f.offer}") })
            val previous = m.state.value.detail
            api.calls.clear()
            m.selectOffer(f.offer); runCurrent()
            assertSame(previous, m.state.value.detail)
            assertTrue(api.calls.isEmpty())

            val other = java.util.UUID.randomUUID()
            api.offerResponse = f.offer().replace(f.offer.toString(), other.toString())
            m.selectOffer(other); runCurrent()
            assertEquals(other, m.state.value.selectedId)
            assertEquals(other, m.state.value.detail?.offerId)
            assertEquals(0, api.calls.count { it.path.endsWith("/readiness") })
            assertEquals(1, api.calls.count { it.path.endsWith("/offers/$other") })
            assertTrue(api.calls.all { it.method == "GET" })
        } finally { m.foreground(false, false, false); models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }
    @Test fun staleOfferCannotSuppressAnActiveRideOnSuccessivePolls() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            for (phase in listOf("ASSIGNED", "ARRIVED", "IN_PROGRESS")) {
                val (repo, api) = f.repository()
                val m = model(repo)
                try {
                    m.foreground(true, false, false); runCurrent()
                    m.section(DriverSection.OFFERS); m.selectOffer(f.offer); runCurrent()
                    assertEquals(f.offer, m.state.value.detail?.offerId)
                    api.hasActive = true; api.activeBody = RideFixtures.ride(phase); api.contactBody = RideFixtures.contact()
                    api.onRequest = { if (it.path.endsWith("/offers/${f.offer}")) throw AuthException(Failure.NOT_FOUND) }
                    val reads = api.calls.count { it.path.endsWith("/offers/${f.offer}") }
                    repeat(2) { advanceTimeBy(5000); runCurrent() }
                    assertEquals(phase, m.state.value.active?.status)
                    assertNull(m.state.value.selectedId)
                    assertEquals(reads, api.calls.count { it.path.endsWith("/offers/${f.offer}") })
                    m.section(DriverSection.ACTIVE); runCurrent()
                    assertEquals(phase, m.state.value.ride?.status?.name)
                    assertTrue(m.state.value.rideFresh)
                    assertTrue(api.calls.all { it.method == "GET" })
                } finally { m.foreground(false, false, false) }
            }
        } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }
    @Test fun missingSelectedOfferLeavesAUsableListAndStopsRetryingItsDetail() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val (repo, api) = f.repository()
        val m = model(repo)
        try {
            m.foreground(true, false, false); runCurrent()
            api.onRequest = { if (it.path.endsWith("/offers/${f.offer}")) throw AuthException(Failure.NOT_FOUND) }
            m.section(DriverSection.OFFERS); m.selectOffer(f.offer); runCurrent()
            assertNull(m.state.value.selectedId)
            assertNull(m.state.value.detail)
            assertEquals(Failure.NOT_FOUND, m.state.value.failure)
            assertTrue(m.state.value.fresh)
            assertNotNull(m.state.value.offers)
            advanceTimeBy(5000); runCurrent()
            assertEquals(1, api.calls.count { it.path.endsWith("/offers/${f.offer}") })
            assertNull(m.state.value.failure)
            assertTrue(api.calls.all { it.method == "GET" })
        } finally { m.foreground(false, false, false); models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }
    @Test fun lateOfferFailureCannotOverwriteANewerVerifiedRide() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val (repo, api) = f.repository()
        val m = model(repo)
        val release = CompletableDeferred<Unit>()
        try {
            m.foreground(true, false, false); runCurrent()
            val entered = CompletableDeferred<Unit>()
            api.onRequest = {
                if (it.path.endsWith("/offers/${f.offer}")) {
                    withContext(NonCancellable) { entered.complete(Unit); release.await() }
                    throw AuthException(Failure.NOT_FOUND)
                }
            }
            m.section(DriverSection.OFFERS); m.selectOffer(f.offer); runCurrent()
            assertTrue(entered.isCompleted)
            api.hasActive = true; api.activeBody = RideFixtures.ride("IN_PROGRESS"); api.contactBody = RideFixtures.contact()
            m.section(DriverSection.ACTIVE); runCurrent()
            assertTrue(m.state.value.rideFresh)
            val ride = m.state.value.ride
            release.complete(Unit); runCurrent()
            assertEquals(ride, m.state.value.ride)
            assertTrue(m.state.value.rideFresh)
            assertNull(m.state.value.failure)
        } finally { release.complete(Unit); m.foreground(false, false, false); models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }
    @Test fun offerTransportFailureRemainsANetworkFailure() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val (repo, api) = f.repository()
        val m = model(repo)
        try {
            m.foreground(true, false, false); runCurrent()
            api.onRequest = { if (it.path.endsWith("/offers/${f.offer}")) throw AuthException(Failure.NETWORK) }
            m.section(DriverSection.OFFERS); m.selectOffer(f.offer); runCurrent()
            assertEquals(Failure.NETWORK, m.state.value.failure)
            assertFalse(m.state.value.fresh)
            assertEquals(f.offer, m.state.value.selectedId)
            assertNull(m.state.value.detail)
        } finally { m.foreground(false, false, false); models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }
    @Test fun failedOfferListPollDoesNotMaskReadinessAndClearsOnItsNextSuccess() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val (repo, api) = f.repository()
        val m = model(repo)
        try {
            var offline = true
            api.onRequest = { if (offline && it.path.endsWith("/offers")) throw AuthException(Failure.NETWORK) }
            m.foreground(true, false, false)
            runCurrent()
            val failed = m.state.value
            assertTrue(failed.fresh)
            assertNull(failed.failure)
            assertEquals(Failure.NETWORK, failed.offerFailure)
            assertNull(failed.toDriverUiState(DriverDestination.HOME, f.identity, f.time).homeReadinessIssue)
            offline = false
            advanceTimeBy(16_000)
            runCurrent()
            assertNull(m.state.value.offerFailure)
            assertNotNull(m.state.value.offers)
            assertTrue(api.calls.all { it.method == "GET" })
        } finally { m.foreground(false, false, false); models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }

    @Test fun repeatedReadFailureDoesNotLeaveManualRefreshInProgress() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val (repo, api) = f.repository()
        val m = model(repo)
        try {
            api.readinessProfileFailure = Failure.UNAVAILABLE
            m.foreground(true, false, false)
            runCurrent()
            assertEquals(Failure.UNAVAILABLE, m.state.value.failure)
            m.refresh()
            runCurrent()
            assertEquals(Failure.UNAVAILABLE, m.state.value.failure)
            assertFalse(m.state.value.refreshing)
            api.readinessProfileFailure = null
            m.refresh()
            runCurrent()
            assertTrue(m.state.value.fresh)
            assertNull(m.state.value.failure)
        } finally { m.foreground(false, false, false); models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }
    @Test fun activeReadFromThePreviousAccountCannotPublishAfterLogin() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val (repo, api) = f.repository()
        val m = model(repo)
        val release = CompletableDeferred<Unit>()
        try {
            m.foreground(true, false, false); runCurrent()
            api.hasActive = true; api.activeBody = RideFixtures.ride("ARRIVED")
            val entered = CompletableDeferred<Unit>()
            api.onRequest = {
                if (it.path.endsWith("/readiness")) withContext(NonCancellable) {
                    entered.complete(Unit); release.await()
                }
            }
            m.refresh(); runCurrent()
            assertTrue(entered.isCompleted)
            api.identity = api.identity.copy(accountId = f.vehicle)
            repo.auth.login("other@example.test", "test-only")
            assertEquals(f.vehicle, repo.auth.state.value.identity?.accountId)
            release.complete(Unit); runCurrent()
            assertNull(m.state.value.active)
            assertNull(m.state.value.ride)
        } finally { release.complete(Unit); m.foreground(false, false, false); models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }
    @Test fun notificationCannotDisplaceAnActiveReadInFlight() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val (repo, api) = f.repository(); val m = model(repo)
        try {
            m.foreground(true, false, false); runCurrent()
            api.hasActive = true; api.activeBody = RideFixtures.ride()
            val release = CompletableDeferred<Unit>()
            api.onRequest = { if (it.path.endsWith("/readiness")) release.await() }
            m.refresh(); runCurrent()
            assertTrue(m.state.value.refreshing)
            // The actual Workspace tap path, using its real ViewModel and session guard.
            if (m.state.value.canOpenOfferFromPush(repo.auth.state.value, repo.identity, repo.epoch)) {
                m.section(DriverSection.OFFERS); m.selectOffer(f.offer)
            }
            assertNull("An unfinished active read must defer notification selection", m.state.value.selectedId)
            release.complete(Unit); runCurrent()
            assertEquals(f.booking, m.state.value.active!!.bookingId)
            assertTrue(api.calls.all { it.method == "GET" })
        } finally { m.foreground(false, false, false); models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }
    @Test fun selectingTheCurrentRideSectionDoesNotDestroyItsVerifiedDetail() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val (repo, api) = f.repository(); val m = model(repo)
        try {
            api.hasActive = true; api.activeBody = RideFixtures.ride(); api.contactBody = RideFixtures.contact()
            m.section(DriverSection.ACTIVE); m.foreground(true, false, false); runCurrent()
            val before = m.state.value
            assertNotNull(before.ride); assertTrue(before.rideFresh)
            val reads = api.calls.size
            m.section(DriverSection.ACTIVE); runCurrent()
            assertEquals(before.ride, m.state.value.ride)
            assertTrue(m.state.value.rideFresh); assertEquals(reads, api.calls.size)
        } finally { m.foreground(false, false, false); models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }
    @Test fun delayedAndRepeatedOfferSelectionLeavesAllLoadedRidePhasesUntouched() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            for (phase in listOf("ASSIGNED", "ARRIVED", "IN_PROGRESS")) {
                val (repo, api) = f.repository(); val m = model(repo)
                try {
                    api.hasActive = true; api.activeBody = RideFixtures.ride(phase); api.contactBody = RideFixtures.contact()
                    m.section(DriverSection.ACTIVE); m.foreground(true, false, false); runCurrent()
                    val ride = m.state.value.ride
                    val reads = api.calls.size
                    repeat(2) {
                        if (m.state.value.canOpenOfferFromPush(repo.auth.state.value, repo.identity, repo.epoch)) {
                            m.section(DriverSection.OFFERS); m.selectOffer(f.offer)
                        }
                    }
                    assertEquals(DriverSection.ACTIVE, m.state.value.section)
                    assertEquals(ride, m.state.value.ride); assertTrue(m.state.value.rideFresh)
                    assertEquals(reads, api.calls.size)
                    advanceTimeBy(5000); runCurrent()
                    assertEquals(ride, m.state.value.ride); assertTrue(m.state.value.rideFresh)
                    assertTrue(api.calls.all { it.method == "GET" })
                } finally { m.foreground(false, false, false) }
            }
        } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }
    @Test fun repeatedNotificationSelectionUsesOneDetailReadAndNoMutationEvenForClosedOffers() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            for (status in listOf("OFFERED", "EXPIRED", "REVOKED")) {
                val (repo, api) = f.repository(); val m = model(repo)
                try {
                    api.status = status
                    m.foreground(true, false, false); runCurrent()
                    assertTrue(m.state.value.canOpenOfferFromPush(repo.auth.state.value, repo.identity, repo.epoch))
                    m.section(DriverSection.OFFERS); m.selectOffer(f.offer); runCurrent()
                    val reads = api.calls.size
                    repeat(2) { m.selectOffer(f.offer); runCurrent() }
                    assertEquals(reads, api.calls.size)
                    assertEquals(OfferStatus.valueOf(status), m.state.value.detail!!.status)
                    assertTrue(api.calls.all { it.method == "GET" })
                    assertEquals(status != "OFFERED", m.state.value.hasFinishedSelectedOffer())
                } finally { m.foreground(false, false, false) }
            }
        } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }
    @Test fun inconsistentWarningSurvivesSuccessfulGeneralReadsAndClearsOnlyOnResolution() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            for (operation in listOf(DriverOperation.ACCEPT, DriverOperation.DECLINE)) {
                val (repo, api) = f.repository(); val intent = f.intent(operation)
                val store = DriverFixtures.Store().apply { value = intent }; val m = model(repo, store)
                try {
                    api.offerResponse = f.offer("EXPIRED", reasonCode = "DRIVER_ACCEPTED")
                    val release = CompletableDeferred<Unit>()
                    api.onRequest = { if (it.path.endsWith("/readiness")) release.await() }
                    m.foreground(true, false, false); runCurrent()
                    assertEquals(DecisionOutcome.INCONSISTENT, m.state.value.decisionOutcome)
                    assertEquals(RecoveryPresentation.PROTOCOL_FAILURE, m.state.value.recoveryPresentation(f.account))
                    release.complete(Unit); runCurrent()
                    assertNull(m.state.value.failure); assertTrue(m.state.value.fresh)
                    assertEquals(RecoveryPresentation.PROTOCOL_FAILURE, m.state.value.recoveryPresentation(f.account))
                    assertEquals(intent, m.state.value.pending); assertEquals(intent, store.value)
                    assertFalse(m.state.value.canChangePresence())
                    assertNull(m.state.value.accepted); assertNull(m.state.value.declined)
                    // A transient unrelated GET problem must not turn the command into a receipt.
                    api.onRequest = { if (it.path.endsWith("/readiness")) throw AuthException(Failure.NETWORK) }
                    m.refresh(); runCurrent()
                    assertEquals(RecoveryPresentation.NETWORK, m.state.value.recoveryPresentation(f.account))
                    assertEquals(DecisionOutcome.INCONSISTENT, m.state.value.decisionOutcome)
                    assertEquals(intent, store.value)
                    api.onRequest = { if (it.path.endsWith("/offers/${f.offer}")) throw AuthException(Failure.NETWORK) }
                    m.refresh(); runCurrent()
                    // Recovery's GET failed, then unrelated reads succeeded and cleared only failure.
                    assertNull(m.state.value.failure)
                    assertEquals(RecoveryPresentation.PROTOCOL_FAILURE, m.state.value.recoveryPresentation(f.account))
                    assertEquals(DecisionOutcome.INCONSISTENT, m.state.value.decisionOutcome)
                    api.onRequest = null; api.offerResponse = f.offer()
                    m.refresh(); runCurrent()
                    assertEquals(intent, m.state.value.pending)
                    assertEquals(RecoveryPresentation.PROTOCOL_FAILURE, m.state.value.recoveryPresentation(f.account))
                    api.onRequest = null; api.offerResponse = f.offer("EXPIRED")
                    m.reconcile(); runCurrent()
                    assertEquals(RecoveryPresentation.NOT_COMMITTED, m.state.value.recoveryPresentation(f.account))
                    assertNull(m.state.value.pending); assertNull(store.value)
                    assertTrue(api.calls.all { it.method == "GET" })
                } finally { m.foreground(false, false, false) }
            }
        } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }
    @Test fun onlyVerifiedResolutionReleasesOfflineAndRemovesThePendingDecision() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            for (operation in listOf(DriverOperation.ACCEPT, DriverOperation.DECLINE)) {
                val (repo, api) = f.repository(); val intent = f.intent(operation)
                val store = DriverFixtures.Store().apply { value = intent }; val m = model(repo, store)
                m.foreground(true, false, false); runCurrent()
                assertEquals(DecisionOutcome.UNKNOWN, m.state.value.decisionOutcome)
                assertEquals(intent, m.state.value.pending)
                m.presence(false); runCurrent()
                assertTrue(api.calls.none { it.method == "PATCH" || it.method == "POST" })
                api.offerResponse = f.offer("EXPIRED")
                m.reconcile(); runCurrent()
                assertNull(m.state.value.pending); assertNull(store.value)
                assertEquals(DecisionOutcome.CONFIRMED_NOT_COMMITTED, m.state.value.decisionOutcome)
                assertNull(m.state.value.accepted); assertNull(m.state.value.declined)
                assertTrue(m.state.value.fresh); assertTrue(m.state.value.canChangePresence())
                m.presence(false); runCurrent()
                assertFalse(m.state.value.profile!!.online)
                assertEquals(1, api.calls.count { it.method == "PATCH" })
                assertTrue(api.calls.none { it.method == "POST" })
                m.foreground(false, false, false)
            }
        } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }
    @Test fun pollBackoffForegroundRefreshAndPaginationUseOneReadFlight() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val (repo, api) = f.repository(); val m = model(repo)
            m.foreground(true, false, false); runCurrent()
            assertTrue(m.state.value.fresh); assertEquals(1, api.calls.count { it.path.endsWith("/offers") })
            advanceTimeBy(5000); runCurrent(); assertEquals(2, api.calls.count { it.path.endsWith("/offers") })
            m.page(1); runCurrent(); assertEquals(OfferQuery(1, 20), api.calls.last { it.path.endsWith("/offers") }.query)
            api.failure = Failure.UNAVAILABLE; advanceTimeBy(5000); runCurrent(); val count = api.calls.size
            advanceTimeBy(9999); runCurrent(); assertEquals(count, api.calls.size)
            advanceTimeBy(1); runCurrent(); assertEquals(count + 1, api.calls.size)
            m.foreground(false, false, false); val stopped = api.calls.size; advanceTimeBy(60000); runCurrent(); assertEquals(stopped, api.calls.size)
            api.failure = null; m.foreground(true, false, false); runCurrent(); assertTrue(m.state.value.fresh)
            m.foreground(false, false, false)
        } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }
    @Test fun acceptSavesBeforeItsOnlyRequestAndIgnoresDuplicateGestures() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val (repo, api) = f.repository(); val store = DriverFixtures.Store(); val m = model(repo, store)
            m.foreground(true, false, false); runCurrent(); m.selectOffer(f.offer); runCurrent()
            api.calls.clear()
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            api.onMutation = {
                assertEquals(f.offer, store.value?.offerId)
                assertEquals(f.booking, store.value?.bookingId)
                assertEquals(f.driver, store.value?.driverId)
                assertEquals(f.vehicle, store.value?.vehicleId)
                entered.complete(Unit)
                release.await()
            }
            m.decideOffer(f.offer, DriverOperation.ACCEPT)
            m.decideOffer(f.offer, DriverOperation.ACCEPT)
            m.decideOffer(f.offer, DriverOperation.DECLINE)
            runCurrent(); entered.await()
            assertTrue(m.state.value.busy)
            assertEquals(listOf(DriverFixtures.Api.Call("POST", "/api/v1/drivers/me/offers/${f.offer}/accept", null, null)), api.calls.toList())
            release.complete(Unit); runCurrent(); assertEquals("ASSIGNED", m.state.value.accepted!!.status)
            assertNull(m.state.value.pending); m.foreground(false, false, false)
        } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }
    @Test fun offerDecisionsDoNotWaitForOverlappingReadinessOrItsTransportFailure() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            for (operation in listOf(DriverOperation.ACCEPT, DriverOperation.DECLINE)) {
                for (eofBeforeSend in listOf(false, true)) {
                    val readEntered = CompletableDeferred<Unit>()
                    val readRelease = CompletableDeferred<Unit>()
                    val readFailed = CompletableDeferred<Unit>()
                    val atWire = CompletableDeferred<Unit>()
                    val api = object : DriverFixtures.Api() {
                        override suspend fun requestChecked(method: String, path: String, body: String?, access: String,
                            epoch: Long, query: OfferQuery?, admit: () -> Unit): String {
                            atWire.complete(Unit)
                            if (eofBeforeSend) {
                                readRelease.complete(Unit)
                                readFailed.await()
                                yield()
                            }
                            admit()
                            return request(method, path, body, access, epoch, query)
                        }
                    }
                    val (repo, _) = f.repository(api)
                    val store = DriverFixtures.Store()
                    val clock = DriverLocationTest.Clock()
                    val coordinator = DriverSessionCoordinator(repo, clock, backgroundScope, realtimeEnabled = false)
                    val m = DriverViewModel(repo, DriverCommands(store, Dispatchers.Main),
                        object : ForegroundLocationSource { override fun events() = emptyFlow<LocationEvent>() },
                        clock, sessionCoordinator = coordinator).also(models::add)
                    m.foreground(true, false, false); runCurrent(); m.selectOffer(f.offer); runCurrent()
                    api.calls.clear()
                    api.onRequest = {
                        if (it.path.endsWith("/readiness") && !readFailed.isCompleted) {
                            readEntered.complete(Unit)
                            readRelease.await()
                            readFailed.complete(Unit)
                            throw AuthException(Failure.NETWORK).apply { initCause(java.io.EOFException()) }
                        }
                    }
                    coordinator.requestRefresh()
                    runCurrent()
                    assertTrue(readEntered.isCompleted)
                    api.onMutation = {
                        assertNotNull(coordinator.authority())
                        assertEquals(operation, store.value?.operation)
                        assertEquals(f.offer, store.value?.offerId)
                        assertEquals(f.booking, store.value?.bookingId)
                        assertEquals(f.driver, store.value?.driverId)
                        assertEquals(f.vehicle, store.value?.vehicleId)
                        assertEquals(listOf("GET", "POST"), api.calls.map { it.method })
                    }
                    m.decideOffer(f.offer, operation)
                    runCurrent()
                    assertTrue(atWire.isCompleted)
                    assertEquals(eofBeforeSend, readFailed.isCompleted)
                    assertEquals(DecisionOutcome.CONFIRMED_COMMITTED, m.state.value.decisionOutcome)
                    if (operation == DriverOperation.ACCEPT) assertEquals(f.offer, m.state.value.accepted?.acceptedOfferId)
                    else assertEquals(f.offer, m.state.value.declined?.offerId)
                    assertEquals(1, api.calls.count { it.method == "POST" })
                    assertNull(store.value)
                    readRelease.complete(Unit)
                    m.foreground(false, false, false)
                    coordinator.close()
                    runCurrent()
                }
            }
        } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }

    @Test fun expiredProjectionCannotSendAccept() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val (repo, api) = f.repository(); val clock = DriverLocationTest.Clock(); val m = model(repo, clock = clock)
            m.foreground(true, false, false); runCurrent(); m.selectOffer(f.offer); runCurrent()
            clock.elapsed += 15_000_000_000L; clock.time = clock.time.plusSeconds(15)
            m.decideOffer(f.offer, DriverOperation.ACCEPT); runCurrent()
            assertEquals(0, api.calls.count { it.method == "POST" }); assertNull(m.state.value.accepted)
            m.foreground(false, false, false)
        } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }
    @Test fun offerDeadlineIsRecheckedAfterSavingEitherDecision() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            for (operation in listOf(DriverOperation.ACCEPT, DriverOperation.DECLINE)) {
                val (repo, api) = f.repository()
                val clock = DriverLocationTest.Clock()
                val saved = DriverFixtures.Store()
                val store = object : PendingCommandStore by saved {
                    override fun save(value: PendingCommand) {
                        saved.save(value)
                        clock.elapsed += 15_000_000_000L
                        clock.time = clock.time.plusSeconds(15)
                    }
                }
                val m = DriverViewModel(repo, DriverCommands(store, Dispatchers.Main),
                    object : ForegroundLocationSource { override fun events() = emptyFlow<LocationEvent>() },
                    clock).also(models::add)
                m.foreground(true, false, false); runCurrent(); m.selectOffer(f.offer); runCurrent()
                m.decideOffer(f.offer, operation)
                runCurrent()
                assertTrue(api.calls.none { it.method == "POST" })
                assertNull(saved.value)
                assertNull(m.state.value.accepted)
                assertNull(m.state.value.declined)
                m.foreground(false, false, false)
            }
        } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }

    @Test fun staleSuspendedReadCannotRepopulateAfterPauseAndLogout() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val (repo, api) = f.repository(); val m = model(repo); val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            api.onRequest = { withContext(NonCancellable) { entered.complete(Unit); release.await() } }
            m.foreground(true, false, false); runCurrent(); entered.await()
            m.foreground(false, false, false); repo.auth.logout(); release.complete(Unit); runCurrent()
            assertNull(m.state.value.profile); assertFalse(m.state.value.fresh); assertFalse(m.location.state.value.consent)
        } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }
    @Test fun notificationSelectionCannotBypassPendingAcceptDeclineOrComplete() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            for (operation in listOf(DriverOperation.ACCEPT, DriverOperation.DECLINE, DriverOperation.COMPLETE)) {
                val (repo, api) = f.repository(); val store = DriverFixtures.Store(); store.value = f.intent(operation)
                val m = model(repo, store); m.foreground(true, false, false); runCurrent()
                assertEquals(operation, m.state.value.pending!!.operation)
                val unrelatedOffer = java.util.UUID.randomUUID()
                m.selectOffer(unrelatedOffer)
                assertEquals(DriverSection.PROFILE, m.state.value.section)
                m.decideOffer(unrelatedOffer, DriverOperation.ACCEPT); m.refresh(); runCurrent()
                assertEquals(operation, store.value!!.operation)
                assertNull(m.state.value.selectedId)
                assertFalse(api.calls.any { it.path.endsWith("/offers/$unrelatedOffer") })
                assertEquals(0, api.calls.count { it.method == "POST" }); m.foreground(false, false, false)
            }
        } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }
    @Test fun mismatchedOfferAndFirstReadFailureBlockBothDecisions() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val (repo, api) = f.repository(); val m = model(repo)
            m.foreground(true, false, false); runCurrent(); m.selectOffer(f.offer); runCurrent()
            for (operation in listOf(DriverOperation.ACCEPT, DriverOperation.DECLINE)) {
                m.decideOffer(f.booking, operation); runCurrent()
                assertEquals(0, api.calls.count { it.method == "POST" })
            }
            api.failure = Failure.UNAVAILABLE
            m.refresh(); runCurrent()
            assertFalse(m.state.value.fresh); assertNull(m.state.value.detail)
            m.decideOffer(f.offer, DriverOperation.ACCEPT)
            m.decideOffer(f.offer, DriverOperation.DECLINE)
            runCurrent(); assertEquals(0, api.calls.count { it.method == "POST" })
            m.foreground(false, false, false)
        } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }
    @Test fun doubleDeclineAndOppositeClickProduceOneConfirmedReceipt() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val (repo, api) = f.repository(); val m = model(repo)
            m.foreground(true, false, false); runCurrent(); m.selectOffer(f.offer); runCurrent()
            val release = CompletableDeferred<Unit>(); api.onMutation = { release.await() }
            m.decideOffer(f.offer, DriverOperation.DECLINE)
            m.decideOffer(f.offer, DriverOperation.DECLINE)
            m.decideOffer(f.offer, DriverOperation.ACCEPT)
            runCurrent()
            assertTrue(m.state.value.busy); assertNull(m.state.value.declined)
            assertEquals(1, api.calls.count { it.method == "POST" })
            release.complete(Unit); runCurrent()
            assertEquals(OfferStatus.DECLINED, m.state.value.declined!!.status)
            assertNull(m.state.value.accepted); m.foreground(false, false, false)
        } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }
    @Test fun notificationIdSelectionReadsExactDetailAndDoesNotAuthorizeAccept() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val (repo, api) = f.repository(); val m = model(repo)
            m.foreground(true, false, false); runCurrent()
            m.section(DriverSection.OFFERS); m.selectOffer(f.offer); runCurrent()
            assertEquals(f.offer, m.state.value.detail!!.offerId)
            assertTrue(api.calls.any { it.method == "GET" && it.path.endsWith("/offers/${f.offer}") })
            runCurrent()
            assertEquals(0, api.calls.count { it.method == "POST" }); m.foreground(false, false, false)
        } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }
}
