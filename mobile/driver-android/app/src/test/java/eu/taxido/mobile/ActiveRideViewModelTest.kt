package eu.taxido.mobile

import androidx.lifecycle.viewModelScope
import eu.taxido.mobile.core.location.*
import eu.taxido.mobile.core.network.*
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.offers.*
import eu.taxido.mobile.feature.ride.RideStatus
import eu.taxido.mobile.feature.ride.canPrepareRide
import eu.taxido.mobile.core.auth.SessionStatus
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ActiveRideViewModelTest {
    private val models = mutableListOf<DriverViewModel>()
    private val f = DriverFixtures; private val r = RideFixtures
    private val source = object : ForegroundLocationSource { override fun events() = emptyFlow<LocationEvent>() }
    private fun clock(scheduler: TestCoroutineScheduler): LocationClock = object : LocationClock {
        override fun elapsedNanos() = scheduler.currentTime * 1_000_000L
        override fun now() = f.time.plusMillis(scheduler.currentTime)
    }
    private fun model(scheduler: TestCoroutineScheduler, repo: DriverRepository,
        commands: DriverCommands = DriverCommands(DriverFixtures.Store(), Dispatchers.Main), shift: DriverShift? = null) =
        DriverViewModel(repo, commands, source, clock(scheduler), shift = shift).also(models::add)
    private suspend fun fixture(): Pair<DriverRepository, DriverFixtures.Api> = f.repository().also {
        it.second.hasActive = true; it.second.activeBody = r.ride(); it.second.contactBody = r.contact()
    }
    @Test fun onlyActiveScreenReadsContactAndDepartureClearsSensitiveData() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val (repo, api) = fixture(); val m = model(testScheduler, repo)
            m.foreground(true, false, false); runCurrent(); assertNull(m.state.value.contact)
            assertFalse(api.calls.any { it.path.endsWith("/customer-contact") })
            m.section(DriverSection.ACTIVE); runCurrent(); assertEquals(f.booking, m.state.value.contact!!.bookingId)
            assertEquals(1, api.calls.count { it.path.endsWith("/customer-contact") })
            m.section(DriverSection.OFFERS); assertNull(m.state.value.contact); assertNull(m.state.value.ride); runCurrent()
            m.foreground(false, false, false)
        } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }
    @Test fun lateContactCannotPopulateNewBookingOrHiddenScreenEvenWhenTransportIgnoresCancellation() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val (repo, api) = fixture(); val m = model(testScheduler, repo); val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            api.onRequest = { if (it.path.endsWith("/customer-contact")) withContext(NonCancellable) { entered.complete(Unit); release.await() } }
            m.foreground(true, false, false); runCurrent(); m.section(DriverSection.ACTIVE); runCurrent(); entered.await()
            m.section(DriverSection.OFFERS); api.onRequest = null; api.activeBody = r.ride(booking = r.nextBooking); api.contactBody = r.contact(r.nextBooking, "New snapshot")
            m.section(DriverSection.ACTIVE); runCurrent(); assertEquals(r.nextBooking, m.state.value.contact!!.bookingId)
            release.complete(Unit); runCurrent(); assertEquals(r.nextBooking, m.state.value.contact!!.bookingId)
            m.foreground(false, false, false); assertNull(m.state.value.contact); assertNull(m.state.value.ride)
        } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }
    @Test fun slowAndFailedReadinessRetainLastDisplayWithoutGrantingAuthority() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val (repo, api) = fixture(); val m = model(testScheduler, repo)
            m.foreground(true, false, false); m.section(DriverSection.ACTIVE); runCurrent(); assertNotNull(m.state.value.contact)
            val ride = m.state.value.ride
            val release = CompletableDeferred<Unit>()
            api.onRequest = { if (it.path.endsWith("/readiness")) release.await() }
            m.refresh(); runCurrent()
            assertEquals(ride, m.state.value.ride)
            assertNotNull(m.state.value.contact)
            assertFalse(m.state.value.canPrepareRide())
            release.complete(Unit); runCurrent()
            assertEquals(ride, m.state.value.ride)
            assertTrue(m.state.value.canPrepareRide())
            advanceTimeBy(15_000); runCurrent()
            assertEquals(1, api.calls.count { it.path.endsWith("/customer-contact") })
            assertEquals(5, api.calls.count { it.path.endsWith("/readiness") })
            api.onRequest = { if (it.path.endsWith("/readiness")) awaitCancellation() }
            m.refresh(); runCurrent(); advanceTimeBy(8_000); runCurrent()
            assertEquals(Failure.NETWORK, m.state.value.failure)
            assertEquals(ride, m.state.value.ride)
            assertFalse(m.state.value.rideFresh)
            assertNull(m.state.value.contact)
            m.prepareRide(DriverOperation.ARRIVE); runCurrent(); assertNull(m.state.value.rideDecision)
            assertFalse(api.calls.any { it.method == "POST" })
            api.onRequest = null
            api.hasActive = false; m.refresh(); runCurrent()
            assertNull(m.state.value.ride); assertNull(m.state.value.active)
            m.foreground(false, false, false)
        } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }
    @Test fun lifecycleCommandsWorkWhileContactIsSlowOrUnavailable() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            for ((phase, operation, error) in listOf(
                Triple("ASSIGNED", DriverOperation.ARRIVE, Failure.NETWORK),
                Triple("ARRIVED", DriverOperation.START, Failure.FORBIDDEN),
                Triple("IN_PROGRESS", DriverOperation.COMPLETE, Failure.NOT_FOUND)
            )) {
                val (repo, api) = fixture()
                val m = model(testScheduler, repo); api.activeBody = r.ride(phase)
                api.onRequest = { if (it.path.endsWith("/customer-contact")) {
                    if (error == Failure.NETWORK) awaitCancellation()
                    throw AuthException(error)
                } }
                m.section(DriverSection.ACTIVE); m.foreground(true, false, false); runCurrent()
                assertTrue(m.state.value.canPrepareRide())
                if (error == Failure.NETWORK) assertTrue(m.state.value.contactLoading)
                else assertEquals(error, m.state.value.contactFailure)
                assertNull(m.state.value.contact)
                m.prepareRide(operation); runCurrent()
                assertNotNull(m.state.value.rideDecision)
                val before = api.calls.size
                api.onMutation = {
                    if (operation == DriverOperation.COMPLETE) {
                        api.lifecycleBody = r.completion()
                        api.hasActive = false
                    } else {
                        api.lifecycleBody = r.ride(if (operation == DriverOperation.ARRIVE) "ARRIVED" else "IN_PROGRESS")
                        api.activeBody = api.lifecycleBody
                    }
                }
                m.confirmRide(); runCurrent()
                val calls = api.calls.drop(before)
                assertTrue(calls.first().path.endsWith("/readiness"))
                assertEquals(1, calls.count { it.method == "POST" && it.path.endsWith("/${operation.name.lowercase()}") })
                m.foreground(false, false, false)
            }
        } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }

    @Test fun contact401DoesNotRotateCredentialsAndReadiness401StillRevokesSession() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val (repo, api) = fixture(); val m = model(testScheduler, repo)
            var rotations = 0
            api.onRefresh = { rotations++ }
            api.onRequest = { if (it.path.endsWith("/customer-contact")) throw AuthException(Failure.UNAUTHORIZED) }
            m.section(DriverSection.ACTIVE); m.foreground(true, false, false); runCurrent()
            assertEquals(1, api.calls.count { it.path.endsWith("/customer-contact") })
            assertEquals(0, rotations)
            assertEquals(Failure.UNAUTHORIZED, m.state.value.contactFailure)
            assertNull(m.state.value.contact)
            assertTrue(m.state.value.canPrepareRide())
            api.readinessProfileFailure = Failure.UNAUTHORIZED
            m.refresh(); runCurrent()
            assertEquals(1, rotations)
            assertEquals(SessionStatus.SESSION_EXPIRED, repo.auth.state.value.status)
            assertNull(m.state.value.ride)
            assertNull(m.state.value.contact)
        } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }

    @Test fun contactCannotSurviveLogoutAccountSwitchOrViewModelRecreation() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val release = CompletableDeferred<Unit>()
        try {
            val (repo, api) = fixture(); val old = model(testScheduler, repo)
            api.onRequest = { if (it.path.endsWith("/customer-contact")) withContext(NonCancellable) { release.await() } }
            old.section(DriverSection.ACTIVE); old.foreground(true, false, false); runCurrent()
            assertTrue(old.state.value.contactLoading)
            repo.auth.logout()
            val account = UUID.randomUUID()
            api.identity = api.identity.copy(accountId = account)
            api.profile = api.profile.replace(f.account.toString(), account.toString())
            api.activeBody = r.ride(booking = r.nextBooking); api.contactBody = r.contact(r.nextBooking)
            api.onRequest = null
            repo.auth.login("next@example.test", "synthetic")
            val nextRepo = DriverRepository(repo.auth, api.identity, repo.auth.state.value.epoch)
            val next = model(testScheduler, nextRepo)
            next.section(DriverSection.ACTIVE)
            assertNull(next.state.value.contact)
            next.foreground(true, false, false); runCurrent()
            release.complete(Unit); runCurrent()
            assertNull(old.state.value.ride); assertNull(old.state.value.contact)
            assertEquals(r.nextBooking, next.state.value.contact?.bookingId)
            next.foreground(false, false, false); runCurrent()
            assertNull(next.state.value.ride); assertNull(next.state.value.contact)
            next.foreground(true, false, false); runCurrent()
            assertEquals(r.nextBooking, next.state.value.contact?.bookingId)
        } finally { release.complete(Unit); models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }

    @Test fun deniedReadinessClearsBothDisplayAndContact() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val (repo, api) = fixture(); val m = model(testScheduler, repo)
            m.section(DriverSection.ACTIVE); m.foreground(true, false, false); runCurrent()
            assertNotNull(m.state.value.contact)
            api.readinessProfileFailure = Failure.FORBIDDEN
            m.refresh(); runCurrent()
            assertEquals(Failure.FORBIDDEN, m.state.value.failure)
            assertNull(m.state.value.ride); assertNull(m.state.value.active); assertNull(m.state.value.contact)
            assertFalse(m.state.value.canPrepareRide())
        } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }

    @Test fun definitiveMutationDenialClearsTheAffectedRideEvenIfReadinessIsUnavailable() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val (repo, api) = fixture(); val m = model(testScheduler, repo)
            m.section(DriverSection.ACTIVE); m.foreground(true, false, false); runCurrent()
            m.prepareRide(DriverOperation.ARRIVE); runCurrent()
            assertNotNull(m.state.value.rideDecision)
            api.mutateFailure = Failure.NOT_FOUND
            api.onMutation = { api.readinessProfileFailure = Failure.NETWORK }
            m.confirmRide(); runCurrent()
            assertEquals(1, api.calls.count { it.method == "POST" })
            assertNull(m.state.value.active)
            assertNull(m.state.value.ride)
            assertNull(m.state.value.contact)
        } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }

    @Test fun aNewForegroundOwnerCancelsThePreviousModelsPreflight() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val release = CompletableDeferred<Unit>()
        try {
            val (repo, api) = fixture()
            val store = DriverFixtures.Store()
            val commands = DriverCommands(store, Dispatchers.Main)
            val shift = DriverShift(repo, source, clock(testScheduler), commands, backgroundScope)
            val old = model(testScheduler, repo, commands, shift); val next = model(testScheduler, repo, commands, shift)
            old.section(DriverSection.ACTIVE); old.foreground(true, false, false); runCurrent()
            old.prepareRide(DriverOperation.ARRIVE); runCurrent()
            assertNotNull(old.state.value.rideDecision)
            api.onRequest = { if (it.path.endsWith("/readiness")) release.await() }
            old.confirmRide(); runCurrent()
            assertTrue(old.state.value.busy)
            next.section(DriverSection.ACTIVE); next.foreground(true, false, false); runCurrent()
            api.onRequest = null
            release.complete(Unit); runCurrent()
            assertFalse(api.calls.any { it.method == "POST" })
            assertNull(store.value)
            assertNull(old.state.value.ride); assertNull(old.state.value.contact)
            assertEquals(f.booking, next.state.value.ride?.bookingId)
            shift.close()
        } finally { release.complete(Unit); models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }

    @Test fun durableRecoveryCompletesAcrossEquivalentReadinessTicks() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val (repo, api) = fixture()
            val store = DriverFixtures.Store().apply { value = f.intent(DriverOperation.ARRIVE) }
            val m = model(testScheduler, repo, DriverCommands(store, Dispatchers.Main))
            m.section(DriverSection.ACTIVE); m.foreground(true, false, false); runCurrent()
            assertNotNull(m.state.value.pending)
            api.activeBody = r.ride("ARRIVED")
            api.onRequest = { if (it.path.endsWith("/active-booking")) delay(6_000) }
            advanceTimeBy(11_000); runCurrent()
            assertNull(store.value)
            assertNull(m.state.value.pending)
            assertEquals(RideStatus.ARRIVED, m.state.value.ride?.status)
            assertFalse(api.calls.any { it.method == "POST" })
        } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }
    @Test fun commandIsExplicitDoubleTapIsBlockedAndCompletionReceiptDoesNotReplaceB() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val (repo, api) = fixture(); api.activeBody = r.ride("IN_PROGRESS"); val m = model(testScheduler, repo)
            m.foreground(true, false, false); m.section(DriverSection.ACTIVE); runCurrent()
            m.prepareRide(DriverOperation.START); runCurrent(); assertNull(m.state.value.rideDecision)
            m.prepareRide(DriverOperation.COMPLETE); runCurrent(); assertNotNull(m.state.value.rideDecision)
            assertEquals(0, api.calls.count { it.method == "POST" })
            val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            api.lifecycleBody = r.completion(); api.onMutation = { entered.complete(Unit); release.await(); api.activeBody = r.ride(booking = r.nextBooking); api.contactBody = r.contact(r.nextBooking) }
            m.confirmRide(); m.confirmRide(); runCurrent(); entered.await(); assertNull(m.state.value.contact)
            release.complete(Unit); runCurrent()
            assertEquals(f.booking, m.state.value.completion!!.bookingId); assertEquals(r.nextBooking, m.state.value.ride!!.bookingId)
            assertEquals(r.nextBooking, m.state.value.contact!!.bookingId); assertEquals(1, api.calls.count { it.method == "POST" })
            m.foreground(false, false, false)
        } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }
    @Test fun suspendedDriverCanReadRideButCannotLoadContactOrPrepareLifecycle() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val (repo, api) = fixture(); api.profile = f.profile.replace("APPROVED", "SUSPENDED")
            val m = model(testScheduler, repo); m.foreground(true, false, false); m.section(DriverSection.ACTIVE); runCurrent()
            assertNotNull(m.state.value.ride); assertNull(m.state.value.contact)
            assertFalse(api.calls.any { it.path.endsWith("/customer-contact") })
            m.prepareRide(DriverOperation.ARRIVE); runCurrent(); assertNull(m.state.value.rideDecision)
            assertEquals(0, api.calls.count { it.method == "POST" }); m.foreground(false, false, false)
        } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }
    @Test fun explicitConfirmationDuringPollingRevalidatesAndSendsOnce() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val (repo, api) = fixture()
            val m = model(testScheduler, repo)
            m.foreground(true, false, false); m.section(DriverSection.ACTIVE); runCurrent()
            m.prepareRide(DriverOperation.ARRIVE); runCurrent()
            assertNotNull(m.state.value.rideDecision)
            val older = CompletableDeferred<Unit>()
            var holdFirst = true
            api.onRequest = { if (it.path.endsWith("/readiness") && holdFirst) {
                holdFirst = false
                older.await()
            } }
            m.refresh(); runCurrent()
            assertTrue(m.state.value.refreshing)
            assertFalse(m.state.value.rideFresh)
            api.onRequest = null
            api.lifecycleBody = r.ride("ARRIVED")
            api.onMutation = { api.activeBody = r.ride("ARRIVED") }
            m.confirmRide(); m.confirmRide(); runCurrent()
            assertEquals(0, api.calls.count { it.method == "POST" })
            older.complete(Unit); runCurrent()
            assertEquals(1, api.calls.count { it.method == "POST" && it.path.endsWith("/arrive") })
            assertEquals(RideStatus.ARRIVED, m.state.value.ride?.status)
            m.foreground(false, false, false)
        } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }
}
