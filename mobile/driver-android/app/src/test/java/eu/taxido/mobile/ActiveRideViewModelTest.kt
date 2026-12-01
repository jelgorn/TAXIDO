package eu.taxido.mobile

import androidx.lifecycle.viewModelScope
import eu.taxido.mobile.core.location.*
import eu.taxido.mobile.core.network.*
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.offers.*
import eu.taxido.mobile.feature.ride.RideStatus
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ActiveRideViewModelTest {
    private val models = mutableListOf<DriverViewModel>()
    private val f = DriverFixtures; private val r = RideFixtures
    private fun model(repo: DriverRepository, store: DriverFixtures.Store = DriverFixtures.Store()) = DriverViewModel(repo, DriverCommands(store, Dispatchers.Main),
        object : ForegroundLocationSource { override fun events() = emptyFlow<LocationEvent>() }, DriverLocationTest.Clock()).also(models::add)
    private suspend fun fixture(): Pair<DriverRepository, DriverFixtures.Api> = f.repository().also {
        it.second.hasActive = true; it.second.activeBody = r.ride(); it.second.contactBody = r.contact()
    }
    @Test fun onlyActiveScreenReadsContactAndDepartureClearsSensitiveData() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val (repo, api) = fixture(); val m = model(repo)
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
            val (repo, api) = fixture(); val m = model(repo); val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
            api.onRequest = { if (it.path.endsWith("/customer-contact")) withContext(NonCancellable) { entered.complete(Unit); release.await() } }
            m.foreground(true, false, false); runCurrent(); m.section(DriverSection.ACTIVE); runCurrent(); entered.await()
            m.section(DriverSection.OFFERS); api.onRequest = null; api.activeBody = r.ride(booking = r.nextBooking); api.contactBody = r.contact(r.nextBooking, "New snapshot")
            m.section(DriverSection.ACTIVE); runCurrent(); assertEquals(r.nextBooking, m.state.value.contact!!.bookingId)
            release.complete(Unit); runCurrent(); assertEquals(r.nextBooking, m.state.value.contact!!.bookingId)
            m.foreground(false, false, false); assertNull(m.state.value.contact); assertNull(m.state.value.ride)
        } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }
    @Test fun mismatch404AndFailedRefreshRemoveContactAndDisableFreshActions() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val (repo, api) = fixture(); val m = model(repo)
            m.foreground(true, false, false); m.section(DriverSection.ACTIVE); runCurrent(); assertNotNull(m.state.value.contact)
            api.contactBody = r.contact(r.nextBooking); m.refresh(); assertNull(m.state.value.contact); runCurrent()
            assertEquals(Failure.PROTOCOL, m.state.value.contactFailure); assertNull(m.state.value.contact); assertFalse(m.state.value.rideFresh)
            m.prepareRide(DriverOperation.ARRIVE); runCurrent(); assertNull(m.state.value.rideDecision)
            api.hasActive = false; m.refresh(); runCurrent(); assertNull(m.state.value.ride); assertTrue(m.state.value.rideFresh)
            api.failure = Failure.NETWORK; m.refresh(); runCurrent(); assertFalse(m.state.value.rideFresh); assertNull(m.state.value.contact)
            m.foreground(false, false, false)
        } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }
    @Test fun commandIsExplicitDoubleTapIsBlockedAndCompletionReceiptDoesNotReplaceB() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val (repo, api) = fixture(); api.activeBody = r.ride("IN_PROGRESS"); val m = model(repo)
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
            val m = model(repo); m.foreground(true, false, false); m.section(DriverSection.ACTIVE); runCurrent()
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
            val m = model(repo)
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
