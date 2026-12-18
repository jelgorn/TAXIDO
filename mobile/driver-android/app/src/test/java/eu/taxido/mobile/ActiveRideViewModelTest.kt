package eu.taxido.mobile

import androidx.lifecycle.viewModelScope
import eu.taxido.mobile.core.location.*
import eu.taxido.mobile.core.network.*
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.offers.*
import eu.taxido.mobile.feature.ride.ArrivalMode
import eu.taxido.mobile.feature.ride.ArrivalOutcome
import eu.taxido.mobile.feature.ride.RideStatus
import eu.taxido.mobile.feature.ride.canPrepareRide
import eu.taxido.mobile.core.auth.SessionStatus
import eu.taxido.mobile.core.navigation.google.RideStopMarkers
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

    @Test fun standardRejectionRequiresASecondExplicitConfirmationAndNeverReplaysThePost() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            fun assigned(outcome: ArrivalOutcome) =
                r.ride().dropLast(1) + ""","arrival":{"outcome":"$outcome","radiusMeters":100}}"""
            val (repo, api) = fixture()
            val store = DriverFixtures.Store()
            val m = model(testScheduler, repo, DriverCommands(store, Dispatchers.Main))
            api.activeBody = assigned(ArrivalOutcome.INSIDE_ZONE)
            api.onRequest = {
                if (it.path.endsWith("/arrive") && it.body == """{"mode":"STANDARD"}""") {
                    api.activeBody = assigned(ArrivalOutcome.OUTSIDE_ZONE)
                    throw AuthException(Failure.CONFLICT, arrivalRejectionCode = "ARRIVAL_OUTSIDE_ZONE")
                }
            }
            m.foreground(true, false, false); runCurrent()
            m.section(DriverSection.ACTIVE); runCurrent()
            assertFalse(api.calls.any { it.path.endsWith("/arrive") })
            m.confirmArrival(f.booking, ArrivalMode.STANDARD)
            m.confirmArrival(f.booking, ArrivalMode.STANDARD)
            runCurrent()
            assertEquals(listOf("""{"mode":"STANDARD"}"""), api.calls.filter { it.path.endsWith("/arrive") }.map { it.body })
            assertNull(store.load())
            assertNull(m.state.value.pending)
            assertEquals(ArrivalOutcome.OUTSIDE_ZONE, m.state.value.ride!!.arrival!!.outcome)
            m.confirmArrival(r.nextBooking, ArrivalMode.MANUAL)
            m.confirmArrival(f.booking, ArrivalMode.STANDARD)
            runCurrent()
            assertEquals(1, api.calls.count { it.path.endsWith("/arrive") })
            api.lifecycleBody = r.ride("ARRIVED")
            api.onMutation = { api.activeBody = api.lifecycleBody }
            m.confirmArrival(f.booking, ArrivalMode.MANUAL)
            runCurrent()
            assertEquals(listOf("""{"mode":"STANDARD"}""", """{"mode":"MANUAL"}"""),
                api.calls.filter { it.path.endsWith("/arrive") }.map { it.body })
            assertEquals(RideStatus.ARRIVED, m.state.value.ride!!.status)
        } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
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
            api.mutateFailure = Failure.FORBIDDEN
            api.onMutation = { api.readinessProfileFailure = Failure.NETWORK }
            m.confirmRide(); runCurrent()
            assertEquals(1, api.calls.count { it.method == "POST" })
            assertNull(m.state.value.active)
            assertNull(m.state.value.ride)
            assertNull(m.state.value.contact)
        } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }

    @Test fun opaqueArrivalPostNotFoundRetainsTheOriginalPendingRide() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val (repo, api) = fixture(); val m = model(testScheduler, repo)
            m.section(DriverSection.ACTIVE); m.foreground(true, false, false); runCurrent()
            m.prepareRide(DriverOperation.ARRIVE); runCurrent()
            api.mutateFailure = Failure.NOT_FOUND
            api.onRequest = { if (it.path.endsWith("/arrival-start-status")) throw AuthException(Failure.NOT_FOUND) }
            m.confirmRide(); runCurrent()
            assertEquals(DriverOperation.ARRIVE, m.state.value.pending?.operation)
            assertEquals(f.booking, m.state.value.pending?.bookingId)
            assertEquals(f.booking, m.state.value.ride?.bookingId)
            assertEquals(1, api.calls.count { it.method == "POST" })
        } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }

    @Test fun confirmedArriveSurvivesFailedReadiness() = confirmedPhaseSurvivesFailedReadiness(
        RideStatus.ASSIGNED, DriverOperation.ARRIVE, RideStatus.ARRIVED, DriverPage.ARRIVED)

    @Test fun confirmedStartSurvivesFailedReadiness() = confirmedPhaseSurvivesFailedReadiness(
        RideStatus.ARRIVED, DriverOperation.START, RideStatus.IN_PROGRESS, DriverPage.ACTIVE)

    private fun confirmedPhaseSurvivesFailedReadiness(before: RideStatus, operation: DriverOperation,
        after: RideStatus, page: DriverPage) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val (repo, api) = fixture()
            val m = model(testScheduler, repo)
            api.activeBody = r.ride(before.name)
            m.section(DriverSection.ACTIVE); m.foreground(true, false, false); runCurrent()
            m.prepareRide(operation); runCurrent()
            assertNotNull(m.state.value.rideDecision)
            api.onMutation = {
                api.lifecycleBody = r.ride(after.name)
                api.activeBody = api.lifecycleBody
                api.readinessProfileFailure = Failure.NETWORK
            }
            m.confirmRide(); runCurrent()

            val state = m.state.value
            val ui = state.toDriverUiState(DriverDestination.ACTIVE_RIDE, repo.identity, f.time, f.booking)
            assertEquals(after, state.ride?.status)
            assertEquals(after.name, state.active?.status)
            assertEquals(page, ui.page)
            assertTrue(ui.rideStale)
            assertFalse(ui.enabled)
            assertEquals(Failure.NETWORK, state.failure)
            m.prepareRide(if (after == RideStatus.ARRIVED) DriverOperation.START else DriverOperation.COMPLETE)
            m.confirmRide(); runCurrent()
            assertNull(m.state.value.rideDecision)
            assertEquals(1, api.calls.count { it.method == "POST" })
        } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }

    @Test fun completeLossWithConfirmedAbsenceClearsDisplayDuringReadinessFailure() =
        completeLossDuringReadinessFailure(replacement = false)

    @Test fun completeLossWithReplacementClearsOldDisplayDuringReadinessFailure() =
        completeLossDuringReadinessFailure(replacement = true)

    private fun completeLossDuringReadinessFailure(replacement: Boolean) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val (repo, api) = fixture()
            val store = DriverFixtures.Store()
            val m = model(testScheduler, repo, DriverCommands(store, Dispatchers.Main))
            val pins = mutableSetOf<Any>()
            val markers = RideStopMarkers({ Any().also(pins::add) }, { _, _, _ -> }, { pins.remove(it) })
            api.activeBody = r.ride("IN_PROGRESS").replace("48.123456", "48.555555")
            m.section(DriverSection.ACTIVE); m.foreground(true, false, false); runCurrent()
            val oldAddress = m.state.value.ride!!.stops.first().address()
            assertNotNull(m.state.value.contact)
            markers.render(m.state.value.ride)
            val oldPins = pins.toSet()
            assertTrue(oldPins.isNotEmpty())
            m.prepareRide(DriverOperation.COMPLETE); runCurrent()
            assertNotNull(m.state.value.rideDecision)
            api.mutateFailure = Failure.NETWORK
            api.onMutation = {
                api.hasActive = replacement
                api.activeBody = r.ride(booking = r.nextBooking)
                api.contactBody = r.contact(r.nextBooking)
                api.readinessProfileFailure = Failure.NETWORK
            }
            m.confirmRide(); runCurrent()

            val state = m.state.value
            val ui = state.toDriverUiState(DriverDestination.ACTIVE_RIDE, repo.identity, f.time, f.booking)
            assertEquals(r.nextBooking.takeIf { replacement }, state.ride?.bookingId)
            assertEquals(state.ride?.bookingId, state.active?.bookingId)
            assertNotEquals(oldAddress, ui.pickup)
            markers.render(state.ride)
            assertTrue(pins.none { it in oldPins })
            assertEquals(if (replacement) 3 else 0, pins.size)
            assertNull(state.contact)
            assertNull(state.completion)
            assertFalse(ui.enabled)
            assertEquals(r.intent().copy(createdAt = state.pending!!.createdAt), state.pending)
            assertEquals(state.pending, store.value)
            advanceTimeBy(15_000); runCurrent()
            assertEquals(1, api.calls.count { it.method == "POST" && it.path.endsWith("/complete") })
            assertEquals(state.pending, store.value)
            assertEquals(state.ride?.bookingId, m.state.value.ride?.bookingId)
        } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }

    @Test fun delayedReadCannotOverwriteConfirmedArrive() =
        delayedReadCannotOverwrite(DriverOperation.ARRIVE, replacement = false)

    @Test fun recoveryAbsenceClearsCurrentBWhileCompleteAIsPending() =
        recoveryReplacesCurrentB(replacement = null)

    @Test fun recoveryPresentCReplacesCurrentBWhileCompleteAIsPending() =
        recoveryReplacesCurrentB(replacement = UUID.fromString("23e4567e-e89b-12d3-a456-426614174012"))

    @Test fun readinessInFlightCannotRestoreBWhenReadOnlyRecoveryConfirmsAbsence() =
        recoveryReplacesCurrentB(replacement = null, holdReadiness = true)

    private fun recoveryReplacesCurrentB(replacement: UUID?, holdReadiness: Boolean = false) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val release = CompletableDeferred<Unit>()
        val releaseReadiness = CompletableDeferred<Unit>()
        try {
            val (repo, api) = fixture()
            val intent = r.intent()
            val store = DriverFixtures.Store().apply { value = intent }
            val commands = DriverCommands(store, Dispatchers.Main)
            val shift = DriverShift(repo, source, clock(testScheduler), commands, backgroundScope)
            val m = model(testScheduler, repo, commands, shift)
            api.activeBody = r.ride(booking = r.nextBooking).replace("48.123456", "48.555555")
            m.section(DriverSection.ACTIVE); m.foreground(true, false, false); runCurrent()
            assertEquals(r.nextBooking, m.state.value.ride?.bookingId)
            assertEquals(intent, m.state.value.pending)
            assertEquals(r.nextBooking, shift.coordinator.authority()?.snapshot?.ride?.bookingId)
            val oldAddress = m.state.value.ride!!.stops.first().address()
            val pins = mutableSetOf<Any>()
            val markers = RideStopMarkers({ Any().also(pins::add) }, { _, _, _ -> }, { pins.remove(it) })
            markers.render(m.state.value.ride)
            val oldPins = pins.toSet()
            assertTrue(oldPins.isNotEmpty())
            val entered = CompletableDeferred<Unit>()
            api.onRequest = { if (it.path.endsWith("/active-booking") && !entered.isCompleted) {
                entered.complete(Unit)
                release.await()
            } }
            m.refresh(); runCurrent()
            assertTrue(entered.isCompleted)
            val olderRead = if (holdReadiness) {
                val oldBody = """{"profile":${api.profile},"activeVehicle":${api.readinessVehicle},"activeBooking":${api.activeBody}}"""
                val readinessEntered = CompletableDeferred<Unit>()
                api.responseFor = { call ->
                    if (call.path.endsWith("/readiness") && !readinessEntered.isCompleted) {
                        readinessEntered.complete(Unit); releaseReadiness.await(); oldBody
                    } else null
                }
                async { runCatching { shift.coordinator.refresh() } }.also {
                    runCurrent()
                    assertTrue(readinessEntered.isCompleted)
                }
            } else null
            api.hasActive = replacement != null
            if (replacement != null) api.activeBody = r.ride(booking = replacement)
            api.readinessProfileFailure = Failure.NETWORK
            release.complete(Unit); runCurrent()
            releaseReadiness.complete(Unit); runCurrent()
            if (olderRead != null) assertEquals(Failure.STALE, (olderRead.await().exceptionOrNull() as AuthException).failure)
            val state = m.state.value
            val ui = state.toDriverUiState(DriverDestination.ACTIVE_RIDE, repo.identity, f.time, f.booking)
            assertEquals(replacement, state.ride?.bookingId)
            assertEquals(replacement, state.active?.bookingId)
            assertNotEquals(oldAddress, ui.pickup)
            markers.render(state.ride)
            assertTrue(pins.none { it in oldPins })
            assertEquals(if (replacement == null) 0 else 3, pins.size)
            assertEquals(replacement != null, ui.rideStale)
            assertFalse(ui.enabled)
            assertNull(shift.coordinator.authority())
            assertNull(shift.coordinator.gpsAuthority())
            assertNull(state.contact)
            assertNull(state.completion)
            assertEquals(intent, state.pending)
            assertEquals(intent, store.value)
            api.readinessProfileFailure = null
            val readinessCount = api.calls.count { it.path.endsWith("/readiness") }
            val recoveryCount = api.calls.count { it.path.endsWith("/active-booking") }
            repeat(2) { m.refresh(); runCurrent() }
            assertEquals(readinessCount + 2, api.calls.count { it.path.endsWith("/readiness") })
            assertEquals(recoveryCount + 2, api.calls.count { it.path.endsWith("/active-booking") })
            assertEquals(replacement, m.state.value.ride?.bookingId)
            assertEquals(intent, m.state.value.pending)
            assertEquals(intent, store.value)
            assertFalse(api.calls.any { it.method == "POST" })
            shift.close()
        } finally {
            release.complete(Unit); releaseReadiness.complete(Unit)
            models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain()
        }
    }

    @Test fun lateRecoveryAbsenceCannotClearNewlyVerifiedC() = lateRecoveryKeepsNewRead(absent = true)

    @Test fun lateRecoveryBDoesNotReplaceNewlyVerifiedC() = lateRecoveryKeepsNewRead(absent = false)

    @Test fun lateRecoveryCannotRepublishRideAfterDefinitiveReadinessDenial() =
        lateRecoveryKeepsNewRead(absent = false, denied = true)

    private fun lateRecoveryKeepsNewRead(absent: Boolean, denied: Boolean = false) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val release = CompletableDeferred<Unit>()
        try {
            val (repo, api) = fixture()
            val intent = r.intent()
            val store = DriverFixtures.Store().apply { value = intent }
            val commands = DriverCommands(store, Dispatchers.Main)
            val shift = DriverShift(repo, source, clock(testScheduler), commands, backgroundScope)
            val m = model(testScheduler, repo, commands, shift)
            api.activeBody = r.ride(booking = r.nextBooking).replace("48.123456", "48.555555")
            m.section(DriverSection.ACTIVE); m.foreground(true, false, false); runCurrent()
            val oldAddress = m.state.value.ride!!.stops.first().address()
            val pins = mutableSetOf<Any>()
            val markers = RideStopMarkers({ Any().also(pins::add) }, { _, _, _ -> }, { pins.remove(it) })
            markers.render(m.state.value.ride)
            val oldPins = pins.toSet()
            val oldBody = api.activeBody
            val entered = CompletableDeferred<Unit>()
            api.responseFor = { call ->
                if (call.path.endsWith("/active-booking") && !entered.isCompleted) {
                    entered.complete(Unit); release.await()
                    if (absent) throw AuthException(Failure.NOT_FOUND, activeBookingAbsent = true)
                    oldBody
                } else null
            }
            m.refresh(); runCurrent()
            assertTrue(entered.isCompleted)
            val next = UUID.fromString("23e4567e-e89b-12d3-a456-426614174012")
            api.activeBody = r.ride(booking = next)
            if (denied) api.readinessProfileFailure = Failure.FORBIDDEN
            val confirmed = async { runCatching { shift.coordinator.refresh() } }
            runCurrent()
            if (denied) assertEquals(Failure.FORBIDDEN, (confirmed.await().exceptionOrNull() as AuthException).failure)
            else assertEquals(next, confirmed.await().getOrThrow().snapshot.ride?.bookingId)
            api.readinessProfileFailure = Failure.NETWORK
            release.complete(Unit); runCurrent()
            val state = m.state.value
            val ui = state.toDriverUiState(DriverDestination.ACTIVE_RIDE, repo.identity, f.time, f.booking)
            assertEquals(next.takeUnless { denied }, state.ride?.bookingId)
            assertEquals(state.ride?.bookingId, state.active?.bookingId)
            assertEquals(!denied, ui.rideStale)
            assertNotEquals(oldAddress, ui.pickup)
            markers.render(state.ride)
            assertTrue(pins.none { it in oldPins })
            assertEquals(if (denied) 0 else 3, pins.size)
            assertFalse(ui.enabled)
            assertNull(shift.coordinator.authority())
            assertNull(shift.coordinator.gpsAuthority())
            assertNull(state.contact)
            assertNull(state.completion)
            assertEquals(intent, state.pending)
            assertEquals(intent, store.value)
            assertFalse(api.calls.any { it.method == "POST" })
            shift.close()
        } finally {
            release.complete(Unit)
            models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain()
        }
    }

    @Test fun delayedReadCannotRestoreAAfterConfirmedAbsence() =
        delayedReadCannotOverwrite(DriverOperation.COMPLETE, replacement = false)

    @Test fun delayedReadCannotRestoreAAfterConfirmedReplacement() =
        delayedReadCannotOverwrite(DriverOperation.COMPLETE, replacement = true)

    private fun delayedReadCannotOverwrite(operation: DriverOperation, replacement: Boolean) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val releaseRead = CompletableDeferred<Unit>()
        val releasePost = CompletableDeferred<Unit>()
        try {
            val (repo, api) = fixture()
            val store = DriverFixtures.Store()
            val commands = DriverCommands(store, Dispatchers.Main)
            val shift = DriverShift(repo, source, clock(testScheduler), commands, backgroundScope)
            val m = model(testScheduler, repo, commands, shift)
            val completing = operation == DriverOperation.COMPLETE
            api.activeBody = r.ride(if (completing) "IN_PROGRESS" else "ASSIGNED")
            m.section(DriverSection.ACTIVE); m.foreground(true, false, false); runCurrent()
            val oldReadiness = """{"profile":${api.profile},"activeVehicle":${api.readinessVehicle},"activeBooking":${api.activeBody}}"""
            m.prepareRide(operation); runCurrent()
            assertNotNull(m.state.value.rideDecision)
            val postEntered = CompletableDeferred<Unit>()
            api.onMutation = {
                postEntered.complete(Unit)
                releasePost.await()
                api.lifecycleBody = r.ride("ARRIVED")
                api.activeBody = if (completing) r.ride(booking = r.nextBooking) else api.lifecycleBody
                api.hasActive = !completing || replacement
                api.readinessProfileFailure = Failure.NETWORK
            }
            if (completing) api.mutateFailure = Failure.NETWORK
            m.confirmRide(); runCurrent()
            assertTrue(postEntered.isCompleted)
            val readEntered = CompletableDeferred<Unit>()
            api.responseFor = { call ->
                if (call.path.endsWith("/readiness") && !readEntered.isCompleted) {
                    readEntered.complete(Unit)
                    releaseRead.await()
                    oldReadiness
                } else null
            }
            val oldRead = async { runCatching { shift.coordinator.refresh() } }
            runCurrent()
            assertTrue(readEntered.isCompleted)
            releasePost.complete(Unit); runCurrent()
            val expectedBooking = if (!completing) f.booking else r.nextBooking.takeIf { replacement }
            val expectedPhase = if (!completing) RideStatus.ARRIVED else RideStatus.ASSIGNED.takeIf { replacement }
            assertEquals(expectedBooking, m.state.value.ride?.bookingId)
            assertEquals(expectedPhase, m.state.value.ride?.status)
            assertNull(shift.coordinator.authority())
            assertNull(shift.coordinator.gpsAuthority())
            releaseRead.complete(Unit); runCurrent()
            assertEquals(Failure.STALE, (oldRead.await().exceptionOrNull() as AuthException).failure)
            assertEquals(expectedBooking, m.state.value.active?.bookingId)
            assertEquals(expectedBooking, m.state.value.ride?.bookingId)
            assertEquals(expectedPhase, m.state.value.ride?.status)
            assertFalse(m.state.value.canPrepareRide())
            assertNull(m.state.value.contact)
            assertEquals(completing, store.value != null)
            assertEquals(store.value, m.state.value.pending)
            assertEquals(1, api.calls.count { it.method == "POST" })
            shift.close()
        } finally {
            releaseRead.complete(Unit); releasePost.complete(Unit)
            models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain()
        }
    }

    @Test fun recoveryTransportFailureKeepsTheLastDisplay() = unverifiedRecoveryKeepsDisplay(Failure.NETWORK)

    @Test fun generic404DoesNotConfirmAbsence() = unverifiedRecoveryKeepsDisplay(Failure.NOT_FOUND)

    private fun unverifiedRecoveryKeepsDisplay(recoveryFailure: Failure) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val (repo, api) = fixture()
            val store = DriverFixtures.Store()
            val m = model(testScheduler, repo, DriverCommands(store, Dispatchers.Main))
            api.activeBody = r.ride("IN_PROGRESS")
            m.section(DriverSection.ACTIVE); m.foreground(true, false, false); runCurrent()
            val ride = m.state.value.ride
            m.prepareRide(DriverOperation.COMPLETE); runCurrent()
            api.mutateFailure = Failure.NETWORK
            api.onMutation = { api.readinessProfileFailure = Failure.NETWORK }
            api.onRequest = { if (it.path.endsWith("/active-booking")) throw AuthException(recoveryFailure) }
            m.confirmRide(); runCurrent()
            assertNotNull(ride)
            assertEquals(ride, m.state.value.ride)
            assertEquals(f.booking, m.state.value.active?.bookingId)
            assertFalse(m.state.value.rideFresh)
            assertFalse(m.state.value.canPrepareRide())
            assertNull(m.state.value.contact)
            assertNull(m.state.value.completion)
            assertEquals(f.booking, m.state.value.pending?.bookingId)
            assertEquals(m.state.value.pending, store.value)
            assertEquals(1, api.calls.count { it.method == "POST" })
        } finally { models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }

    @Test fun lateRecoveryCannotPublishAfterLogoutAndAccountSwitch() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val release = CompletableDeferred<Unit>()
        try {
            val (repo, api) = fixture()
            val store = DriverFixtures.Store()
            val commands = DriverCommands(store, Dispatchers.Main)
            val old = model(testScheduler, repo, commands)
            api.activeBody = r.ride("IN_PROGRESS")
            old.section(DriverSection.ACTIVE); old.foreground(true, false, false); runCurrent()
            old.prepareRide(DriverOperation.COMPLETE); runCurrent()
            val entered = CompletableDeferred<Unit>()
            api.mutateFailure = Failure.NETWORK
            api.responseFor = { call ->
                if (call.path.endsWith("/active-booking")) withContext(NonCancellable) {
                    entered.complete(Unit); release.await(); r.ride(booking = r.nextBooking)
                } else null
            }
            old.confirmRide(); runCurrent()
            assertTrue(entered.isCompleted)
            val pending = store.value
            assertEquals(f.booking, pending?.bookingId)
            repo.auth.logout()
            runCurrent()
            assertNull(old.state.value.contact)
            assertNull(old.state.value.ride)
            val nextAccount = UUID.fromString("23e4567e-e89b-12d3-a456-426614174010")
            val nextBooking = UUID.fromString("23e4567e-e89b-12d3-a456-426614174011")
            api.identity = api.identity.copy(accountId = nextAccount)
            api.profile = api.profile.replace(f.account.toString(), nextAccount.toString())
            api.activeBody = r.ride(booking = nextBooking)
            api.contactBody = r.contact(nextBooking)
            api.responseFor = null
            repo.auth.login("next@example.test", "synthetic")
            val next = model(testScheduler, DriverRepository(repo.auth, api.identity, repo.auth.state.value.epoch), commands)
            next.section(DriverSection.ACTIVE); next.foreground(true, false, false); runCurrent()
            release.complete(Unit); runCurrent()
            assertNull(old.state.value.ride)
            assertNull(old.state.value.contact)
            assertEquals(nextBooking, next.state.value.ride?.bookingId)
            assertEquals(nextBooking, next.state.value.contact?.bookingId)
            assertNull(next.state.value.pending)
            assertEquals(pending, store.value)
            assertEquals(1, api.calls.count { it.method == "POST" })
        } finally { release.complete(Unit); models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
    }

    @Test fun sameBookingWithDifferentDriverDropsTheOldContact() = changedRideOwnerDropsContact(changeDriver = true)

    @Test fun sameBookingWithDifferentVehicleDropsTheOldContact() = changedRideOwnerDropsContact(changeDriver = false)

    private fun changedRideOwnerDropsContact(changeDriver: Boolean) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val release = CompletableDeferred<Unit>()
        try {
            val (repo, api) = fixture()
            val m = model(testScheduler, repo)
            val entered = CompletableDeferred<Unit>()
            api.responseFor = { call ->
                if (call.path.endsWith("/customer-contact") && !entered.isCompleted) withContext(NonCancellable) {
                    entered.complete(Unit); release.await(); r.contact(name = "Old contact")
                } else null
            }
            m.section(DriverSection.ACTIVE); m.foreground(true, false, false); runCurrent()
            assertTrue(entered.isCompleted)
            assertTrue(m.state.value.contactLoading)
            val changedId = if (changeDriver) f.driver else f.vehicle
            api.activeBody = api.activeBody.replace(changedId.toString(), r.nextBooking.toString())
            if (changeDriver) api.profile = api.profile.replace(changedId.toString(), r.nextBooking.toString())
            api.contactBody = r.contact(name = "Current contact")
            m.refresh(); runCurrent()
            assertEquals(f.booking, m.state.value.ride?.bookingId)
            assertEquals(r.nextBooking, m.state.value.ride?.let { if (changeDriver) it.driverId else it.vehicleId })
            assertEquals("Current contact", m.state.value.contact?.name)
            release.complete(Unit); runCurrent()
            assertEquals("Current contact", m.state.value.contact?.name)
            assertEquals(2, api.calls.count { it.path.endsWith("/customer-contact") })
        } finally { release.complete(Unit); models.forEach { it.viewModelScope.cancel() }; runCurrent(); Dispatchers.resetMain() }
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
            api.activeBody = r.ride("IN_PROGRESS")
            m.refresh(); runCurrent()
            assertFalse(m.state.value.ride?.bookingId == f.booking)
            assertFalse(m.state.value.contact?.bookingId == f.booking)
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
