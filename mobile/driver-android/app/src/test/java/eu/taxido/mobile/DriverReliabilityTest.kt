package eu.taxido.mobile

import androidx.lifecycle.viewModelScope
import eu.taxido.mobile.core.location.*
import eu.taxido.mobile.core.network.*
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.offers.*
import eu.taxido.mobile.feature.ride.RideStatus
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

/** DRIVER-RELIABILITY-01: resuming location, operation errors that survive reads, and one journal per account. */
@OptIn(ExperimentalCoroutinesApi::class)
class DriverReliabilityTest {
    private val f = DriverFixtures; private val r = RideFixtures
    private val otherAccount = UUID.fromString("23e4567e-e89b-12d3-a456-4266141740a0")
    private val otherDriver = UUID.fromString("23e4567e-e89b-12d3-a456-4266141740a1")
    private val source = object : ForegroundLocationSource { override fun events() = emptyFlow<LocationEvent>() }
    private fun clock(scheduler: TestCoroutineScheduler): LocationClock = object : LocationClock {
        override fun elapsedNanos() = 100_000_000_000L + scheduler.currentTime * 1_000_000L
        override fun now() = f.time.plusMillis(scheduler.currentTime)
    }

    /** The files of one device, shared by every account that signs in on it. */
    private class Device {
        val shared = DriverFixtures.Store()
        val own = mutableMapOf<UUID, DriverFixtures.Store>()
        fun journal(account: UUID) = AccountCommandStore(account, shared, own.getOrPut(account) { DriverFixtures.Store() })
    }
    private fun presence(account: UUID, driver: UUID) =
        f.intent(DriverOperation.PRESENCE).copy(accountId = account, driverId = driver)

    @Test fun anotherAccountsUnfinishedCommandIsKeptAndDoesNotBlockTheSecondAccount() {
        val device = Device()
        val first = device.journal(f.account); val second = device.journal(otherAccount)
        val unfinished = r.intent(DriverOperation.COMPLETE)
        first.save(unfinished)
        assertNull(second.load())
        second.clear() // Nothing of its own: the first account's intent stays.
        assertEquals(unfinished, first.load())

        val mine = presence(otherAccount, otherDriver)
        second.save(mine)
        assertEquals(mine, second.load()); assertEquals(unfinished, first.load())
        second.clear()
        assertNull(second.load()); assertEquals(unfinished, first.load())
        first.clear()
        assertNull(first.load()); assertNull(device.shared.value)
    }

    @Test fun anOverflowIntentStaysInItsOwnFileUntilResolvedAndIsNeverDuplicated() {
        val device = Device()
        val first = device.journal(f.account); val second = device.journal(otherAccount)
        first.save(r.intent(DriverOperation.COMPLETE))
        val mine = presence(otherAccount, otherDriver)
        second.save(mine)
        first.clear() // The shared file is free again, but the second account already has its file.
        second.save(mine)
        assertNull(device.shared.value)
        assertEquals(mine, device.own.getValue(otherAccount).value)
        second.clear()
        assertNull(second.load())
    }

    @Test fun anIntentStoredBeforeAccountIsolationStaysReadableByItsOwnerOnly() {
        val device = Device()
        val stored = r.intent(DriverOperation.START)
        device.shared.value = stored
        assertNull(device.journal(otherAccount).load())
        assertEquals(stored, device.journal(f.account).load())
        assertEquals(stored, device.shared.value) // Never moved, so no crash window can lose it.
    }

    @Test fun aForeignRecordInAnAccountsOwnFileFailsClosed() {
        val device = Device()
        device.journal(otherAccount)
        device.own.getValue(otherAccount).value = r.intent() // The first account's record.
        try { device.journal(otherAccount).load(); fail() }
        catch (error: AuthException) { assertEquals(Failure.STORAGE, error.failure) }
    }

    @Test fun secondAccountCommandsRunWhileTheFirstOutcomeIsUnknownAndNothingIsReplayed() = runTest {
        val device = Device()
        val commands = DriverCommands(device::journal, StandardTestDispatcher(testScheduler))
        val (firstRepo, firstApi) = f.repository()
        firstApi.mutateFailure = Failure.NETWORK
        firstApi.activeBody = r.ride("IN_PROGRESS"); firstApi.hasActive = true
        val unfinished = r.intent(DriverOperation.COMPLETE)
        assertEquals(unfinished, commands.execute(firstRepo, unfinished).pending)

        val secondApi = DriverFixtures.Api().apply {
            identity = f.identity.copy(accountId = otherAccount)
            profile = f.profile.replace(f.account.toString(), otherAccount.toString()).replace(f.driver.toString(), otherDriver.toString())
        }
        val (secondRepo) = f.repository(secondApi)
        assertFalse(commands.hasPending(secondRepo))
        assertEquals(CommandResult(), commands.restore(secondRepo))
        val result = commands.execute(secondRepo, presence(otherAccount, otherDriver))
        assertNull(result.pending); assertEquals(false, result.profile?.online)
        assertTrue(secondApi.calls.none { it.path.endsWith("/complete") })

        // The first account signs in again: the intent is offered back, and only reads happen.
        val posts = firstApi.calls.count { it.method == "POST" }
        assertEquals(unfinished, commands.restore(firstRepo).pending)
        assertEquals(posts, firstApi.calls.count { it.method == "POST" })
    }

    private suspend fun TestScope.model(api: DriverFixtures.Api, status: String,
        store: PendingCommandStore = DriverFixtures.Store()): DriverViewModel {
        api.hasActive = true; api.activeBody = r.ride(status); api.contactBody = r.contact()
        val (repo) = f.repository(api)
        val model = DriverViewModel(repo, DriverCommands(store, Dispatchers.Main), source, clock(testScheduler))
        model.section(DriverSection.ACTIVE); model.foreground(true, false, false); runCurrent()
        return model
    }
    private fun modelTest(status: String, store: PendingCommandStore = DriverFixtures.Store(),
        block: suspend TestScope.(DriverViewModel, DriverFixtures.Api) -> Unit) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val api = DriverFixtures.Api()
        var model: DriverViewModel? = null
        try {
            val created = model(api, status, store).also { model = it }
            block(created, api)
            created.foreground(false, false, false)
        } finally { model?.viewModelScope?.cancel(); runCurrent(); Dispatchers.resetMain() }
    }

    @Test fun rejectedCompleteStaysVisibleThroughLaterSuccessfulReads() = modelTest("IN_PROGRESS") { m, api ->
        api.mutateFailure = Failure.CONFLICT
        m.submitRide(f.booking, DriverOperation.COMPLETE); runCurrent()
        api.mutateFailure = null
        advanceTimeBy(30_000); runCurrent()
        assertNull(m.state.value.failure) // The reads succeed again...
        assertNull(m.state.value.pending)
        val error = m.state.value.operationError // ...and the rejected write is still reported.
        assertEquals(DriverOperation.COMPLETE, error?.operation); assertEquals(Failure.CONFLICT, error?.failure)
        val ui = m.state.value.toDriverUiState(DriverDestination.ACTIVE_RIDE, f.identity, f.time, f.booking)
        assertEquals("operation", ui.feedback)
        assertTrue(ui.feedbackMessage.orEmpty().contains("Dokončiť jazdu"))
        assertTrue(ui.enabled) // The driver can repeat the action.

        api.lifecycleBody = r.completion(); api.onMutation = { api.hasActive = false }
        m.submitRide(f.booking, DriverOperation.COMPLETE); runCurrent(); advanceTimeBy(10_000); runCurrent()
        assertNull(m.state.value.operationError)
        assertEquals(f.booking, m.state.value.completion?.bookingId)
    }

    @Test fun operationErrorClearsWhenTheServerShowsItsCauseIsGone() = modelTest("ARRIVED") { m, api ->
        api.mutateFailure = Failure.CONFLICT
        m.submitRide(f.booking, DriverOperation.START); runCurrent(); advanceTimeBy(10_000); runCurrent()
        assertEquals(DriverOperation.START, m.state.value.operationError?.operation)
        api.activeBody = r.ride("IN_PROGRESS") // Started elsewhere, for example by an earlier lost request.
        m.refresh(); advanceTimeBy(10_000); runCurrent()
        assertEquals(RideStatus.IN_PROGRESS, m.state.value.ride?.status)
        assertNull(m.state.value.operationError)
    }

    @Test fun unreadableJournalStaysReportedUntilItCanBeReadAgain() {
        val backing = DriverFixtures.Store()
        var broken = true
        val store = object : PendingCommandStore by backing {
            override fun load() = if (broken) throw AuthException(Failure.STORAGE) else backing.load()
        }
        modelTest("ASSIGNED", store) { m, _ ->
            advanceTimeBy(30_000); runCurrent()
            assertTrue(m.state.value.failure == Failure.STORAGE || m.state.value.operationError?.failure == Failure.STORAGE)
            broken = false
            m.refresh(); advanceTimeBy(30_000); runCurrent()
            assertNull(m.state.value.operationError)
            assertNull(m.state.value.failure)
        }
    }

    @Test fun onlyAnOnlineDriverWithoutTrackingIsOfferedToResumeIt() {
        val online = DriverState(profile = DriverJson.driver(f.profile, f.account), active = DriverJson.active(f.active, f.driver), fresh = true)
        for (status in ShiftStatus.entries) {
            val shift = ShiftState(status)
            assertEquals(status.name, !shift.active, online.needsLocationResume(true, shift))
            assertFalse(online.needsLocationResume(false, shift))
            assertFalse(online.copy(profile = online.profile?.copy(online = false)).needsLocationResume(true, shift))
        }
        assertFalse(online.abandonsLocationStart()) // A ride does not drop the explicit start.
        assertFalse(online.copy(pending = r.intent()).abandonsLocationStart()) // Nor does that ride's own unconfirmed command.
        assertTrue(online.copy(pending = f.intent()).abandonsLocationStart())
        assertTrue(online.copy(failure = Failure.NETWORK).abandonsLocationStart())
        assertTrue(online.copy(profile = online.profile?.copy(online = false)).abandonsLocationStart())
        assertFalse(online.copy(busy = true, failure = Failure.NETWORK).abandonsLocationStart())
    }

    @Test fun locationResumesByItselfUnlessTheDriverStoppedItOrNeverStartedIt() {
        val ready = DriverState(profile = DriverJson.driver(f.profile, f.account), vehicle = DriverJson.vehicle(f.car), fresh = true)
        for (status in listOf(ShiftStatus.STOPPED, ShiftStatus.SERVICE_INTERRUPTED))
            assertTrue(ready.canAutoResumeLocation(true, false, ShiftState(status)))
        assertFalse(ready.canAutoResumeLocation(false, false, ShiftState()))
        assertFalse(ready.canAutoResumeLocation(true, true, ShiftState()))
        assertFalse(ready.canAutoResumeLocation(true, false, ShiftState(ShiftStatus.RUNNING)))
        assertFalse(ready.copy(fresh = false).canAutoResumeLocation(true, false, ShiftState()))
        assertFalse(ready.copy(pending = r.intent()).canAutoResumeLocation(true, false, ShiftState()))
        assertFalse(ready.copy(profile = ready.profile?.copy(online = false)).canAutoResumeLocation(true, false, ShiftState()))
    }

    /** A new process has a stopped shift; an explicit start during any ride phase runs one listener. */
    @Test fun explicitStartAfterRestartResumesTrackingInEveryRidePhase() = runTest {
        for (status in listOf("ASSIGNED", "ARRIVED", "IN_PROGRESS")) {
            val (repo, api) = f.repository()
            api.hasActive = true; api.activeBody = r.ride(status)
            var listeners = 0; var started = 0
            val counting = object : ForegroundLocationSource {
                override fun events() = kotlinx.coroutines.flow.flow<LocationEvent> {
                    listeners++; started++
                    try { awaitCancellation() } finally { listeners-- }
                }
            }
            val shift = DriverShift(repo, counting, clock(testScheduler), DriverCommands(DriverFixtures.Store(),
                StandardTestDispatcher(testScheduler)), backgroundScope)
            try {
                assertEquals(ShiftStatus.STOPPED, shift.state.value.status)
                assertEquals(0, started) // Nothing starts by itself.
                shift.configureUi(DriverState(profile = DriverJson.driver(f.profile, f.account), vehicle = DriverJson.vehicle(f.car),
                    active = eu.taxido.mobile.feature.ride.ActiveRideJson.ride(r.ride(status), f.driver).summary(), fresh = true), true, true, false)
                assertTrue(status, shift.requestStart(true)); assertTrue(shift.activate()); runCurrent()
                assertFalse(shift.requestStart(true)); assertFalse(shift.activate()) // No second service.
                advanceTimeBy(12_000); runCurrent()
                assertEquals(status, ShiftStatus.RUNNING, shift.state.value.status)
                assertTrue(listeners <= 1)
                // The ride ends: the same shift returns to dispatch with exactly one listener.
                api.hasActive = false
                shift.coordinator.invalidate(); advanceTimeBy(12_000); runCurrent()
                assertEquals(status, ShiftStatus.RUNNING, shift.state.value.status)
                assertEquals(status, 1, listeners)
            } finally { shift.close(); runCurrent() }
            assertEquals(0, listeners)
        }
    }
}
