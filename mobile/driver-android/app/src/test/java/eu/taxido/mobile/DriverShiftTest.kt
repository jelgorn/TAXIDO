package eu.taxido.mobile

import eu.taxido.mobile.core.location.*
import eu.taxido.mobile.core.auth.SessionStatus
import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.core.network.MobileHttpApi
import eu.taxido.mobile.core.network.TrackingConflict
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.offers.DriverCommands
import eu.taxido.mobile.feature.offers.DriverOperation
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import java.time.Duration
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DriverShiftTest {
    private val f = DriverFixtures
    private class Source : ForegroundLocationSource {
        val events = MutableSharedFlow<LocationEvent>(extraBufferCapacity = 10)
        var listeners = 0; var maximum = 0; var starts = 0
        override fun events() = flow {
            listeners++; starts++; maximum = maxOf(maximum, listeners)
            try { emitAll(events) } finally { listeners-- }
        }
    }
    private class Harness(val test: TestScope, val repo: DriverRepository, val api: DriverFixtures.Api, immediate: Boolean = false, rideEnabled: Boolean = false,
        grantEnabled: Boolean = false, adaptiveGps: Boolean = false, revalidationMillis: Long = 5_000) {
        val source = Source()
        val store = DriverFixtures.Store()
        var problem: LocationStatus? = null
        var clockOffsetMillis = 0L
        val clock = object : LocationClock {
            override fun now() = DriverFixtures.time.plusMillis(test.testScheduler.currentTime + clockOffsetMillis)
            override fun elapsedNanos() = 100_000_000_000L + (test.testScheduler.currentTime + clockOffsetMillis) * 1_000_000L
        }
        val commands = DriverCommands(store, StandardTestDispatcher(test.testScheduler))
        val shift = DriverShift(repo, source, clock, commands,
            if (immediate) CoroutineScope(test.backgroundScope.coroutineContext + UnconfinedTestDispatcher(test.testScheduler)) else test.backgroundScope,
            { problem }, revalidationMillis = revalidationMillis, rideTrackingEnabled = rideEnabled,
            trackingGrantEnabled = grantEnabled, adaptiveGpsEnabled = adaptiveGps)
        val ready = DriverState(profile = DriverJson.driver(DriverFixtures.profile, DriverFixtures.account),
            vehicle = DriverJson.vehicle(DriverFixtures.car), assignments = DriverJson.vehicles(DriverFixtures.assignments), fresh = true)
        fun ui(value: DriverState = ready, visible: Boolean = true, permission: Boolean = true, approximate: Boolean = false) =
            shift.configureUi(value, visible, permission, approximate)
        suspend fun start() { ui(); assertTrue(shift.requestStart(true)); assertTrue(shift.activate()); test.runCurrent() }
        fun fix() = LocationSample(48.0, 17.0, 15.0, clock.now(), clock.elapsedNanos())
        suspend fun sample(fix: LocationSample = fix()) {
            source.events.emit(LocationEvent.Sample(fix))
            test.runCurrent()
        }
        fun uploads() = api.calls.count { it.method == "PUT" }
    }
    private suspend fun TestScope.harness(): Harness {
        val (repo, api) = f.repository(); return Harness(this, repo, api)
    }
    @Test fun dispatchReceiptSurvivesShortGapsAndRecoversWithOneOwner() = runTest {
        for (seconds in listOf(5L, 10L, 15L, 30L, 60L)) {
            val (repo, api) = f.repository()
            val h = Harness(this, repo, api, rideEnabled = true, grantEnabled = true, adaptiveGps = true)
            try {
                h.start()
                h.sample()
                assertTrue(h.shift.canAcceptOffer())
                advanceTimeBy(seconds * 1000)
                runCurrent()
                assertEquals(seconds < 30, h.shift.canAcceptOffer())
                assertEquals(1, h.uploads())
                assertEquals(ShiftStatus.RUNNING, h.shift.state.value.status)
                if (seconds < 10) { advanceTimeBy(10_000); runCurrent() }
                h.sample()
                assertEquals(2, h.uploads())
                assertTrue(h.shift.canAcceptOffer())
                assertEquals(1, h.source.maximum)
                assertEquals(1, h.source.starts)
            } finally { h.shift.stop(); runCurrent() }
        }
    }
    @Test fun rereadAfterInvalidationKeepsTheProviderAndTheConfirmedPosition() = runTest {
        for (adaptive in listOf(false, true)) {
            val (repo, api) = f.repository()
            val h = Harness(this, repo, api, rideEnabled = true, grantEnabled = true, adaptiveGps = adaptive)
            val release = CompletableDeferred<Unit>()
            try {
                h.start(); h.sample()
                api.onRequest = { if (it.path.endsWith("/readiness")) release.await() }
                h.shift.coordinator.invalidate(); runCurrent()
                h.ui()
                assertEquals(1, h.source.listeners)
                h.sample()
                assertEquals("no upload without current authority", 1, h.uploads())
                assertNotNull(h.shift.location.state.value.receipt)
                assertFalse("ACCEPT still needs authority", h.shift.canAcceptOffer())
                release.complete(Unit); runCurrent()
                assertTrue(h.shift.canAcceptOffer())
                assertEquals(ShiftStatus.RUNNING, h.shift.state.value.status)
                assertEquals(1, h.source.starts)
            } finally { release.complete(Unit); h.shift.stop(); runCurrent() }
        }
    }
    @Test fun invalidationThatIsNeverAnsweredStillReleasesTheProviderAtTheLease() = runTest {
        val h = harness()
        try {
            h.start(); h.sample()
            h.api.onRequest = { if (it.method == "GET") awaitCancellation() }
            h.shift.coordinator.invalidate(); runCurrent()
            advanceTimeBy(15_001); runCurrent()
            // An unanswered read is an outage: nothing may act on the position, which lives to its own expiry.
            assertEquals(ShiftStatus.NETWORK, h.shift.state.value.status)
            assertNull(h.shift.coordinator.authority()); assertNotNull(h.shift.location.state.value.receipt)
            advanceTimeBy(16_000); runCurrent()
            assertEquals(0, h.source.listeners); assertNull(h.shift.location.state.value.receipt)
        } finally { h.shift.stop(); runCurrent() }
    }
    @Test fun commandStoreBusyWithRecoveryDoesNotRestartTheProvider() = runTest {
        val (repo, api) = f.repository()
        val h = Harness(this, repo, api)
        val release = CompletableDeferred<Unit>()
        try {
            h.start(); h.sample()
            h.store.value = f.intent()
            api.onRequest = { if (it.path.endsWith("/drivers/me")) release.await() }
            val restore = async { h.commands.restore(repo) }
            runCurrent()
            advanceTimeBy(10_001); runCurrent()
            assertEquals(1, h.source.listeners)
            assertNotNull(h.shift.location.state.value.receipt)
            restore.cancel()
        } finally { release.complete(Unit); h.shift.stop(); runCurrent() }
    }
    @Test fun newReadinessSeenByTheUiFirstKeepsTheConfirmedPosition() = runTest {
        val h = harness()
        try {
            h.start()
            h.sample()
            // The UI observes each new readiness read before the shift has applied it.
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { h.shift.coordinator.state.collect { h.ui() } }
            repeat(3) {
                advanceTimeBy(5_001); runCurrent()
                assertTrue(h.shift.canAcceptOffer())
            }
            assertEquals(1, h.uploads())
            assertEquals(1, h.source.starts)
        } finally { h.shift.stop(); runCurrent() }
    }
    @Test fun sessionCoordinatorRenewsRideLeaseWithExactlyOneReadEachTick() = runTest {
        val (repo, api) = f.repository(); val h = Harness(this, repo, api, rideEnabled = true)
        runCurrent(); h.ui(); assertTrue(h.shift.requestStart(true, true)); assertTrue(h.shift.activate()); runCurrent()
        api.hasActive = true
        val active = DriverJson.active(f.active, f.driver)
        h.shift.observeActive(h.ready.profile, active); runCurrent()
        advanceTimeBy(10_001); runCurrent(); assertEquals(TrackingPurpose.ACTIVE_RIDE, h.shift.purpose)
        val reads = api.calls.count { it.method == "GET" }
        repeat(4) {
            advanceTimeBy(5_000); runCurrent()
            h.shift.observeActive(h.ready.profile, active); runCurrent()
        }
        assertEquals(reads + 4, api.calls.count { it.method == "GET" })
        // Offers are read only while waiting for one, never during the ride.
        assertTrue(api.calls.filter { it.method == "GET" }.drop(reads).all { it.path.endsWith("/readiness") })
        h.ui(h.ready.copy(active = active), visible = false)
        advanceTimeBy(15_001); runCurrent()
        assertTrue(api.calls.count { it.method == "GET" } > reads)
        assertEquals(1, h.source.maximum); h.shift.stop()
    }
    @Test fun oneExplicitShiftRoutesTwoRidesAndCompletionBackToDispatchWithOneOwner() = runTest {
        val (repo, api) = f.repository(); val h = Harness(this, repo, api, rideEnabled = true)
        var stops = 0; h.shift.onStop = { stops++ }
        runCurrent(); h.ui(); assertTrue(h.shift.requestStart(true, true)); assertTrue(h.shift.activate()); runCurrent()
        val owner = h.shift.location; h.sample(); assertEquals(1, h.uploads())
        repeat(2) { index ->
            val booking = java.util.UUID.randomUUID()
            api.hasActive = true; api.activeBody = RideFixtures.ride(booking = booking)
            val read = CompletableDeferred<Unit>()
            api.onRequest = { if (it.path.endsWith("/readiness")) read.await() }
            h.shift.observeActive(h.ready.profile, DriverJson.active(api.activeBody, f.driver)); runCurrent()
            assertEquals(0, h.source.listeners)
            read.complete(Unit); runCurrent()
            advanceTimeBy(10_001); runCurrent(); advanceTimeBy(1); runCurrent(); h.sample()
            assertEquals(TrackingPurpose.ACTIVE_RIDE, h.shift.purpose)
            assertTrue(api.calls.any { it.method == "PUT" && it.path.contains("/bookings/$booking/location") })
            api.hasActive = false; h.shift.observeActive(h.ready.profile, null); runCurrent()
            advanceTimeBy(10_001); runCurrent()
            assertEquals(TrackingPurpose.DISPATCH, h.shift.purpose); assertTrue(h.shift.state.value.active)
            assertSame(owner, h.shift.location); assertEquals(1, h.source.maximum); assertEquals(0, stops)
        }
        assertTrue(api.calls.none { it.method == "POST" || it.method == "PATCH" })
        h.shift.stop(); runCurrent(); assertEquals(1, stops); assertEquals(0, h.source.listeners)
    }
    @Test fun automaticShiftNeedsServerAssignmentAndStopPreventsAnotherGrant() = runTest {
        val h = sharingShift()
        try {
            assertTrue(h.api.calls.none { it.path.contains("/tracking-grant") })
            h.api.onRequest = { if (it.path.endsWith("/accept")) throw AuthException(Failure.CONFLICT) }
            try {
                h.repo.accept(f.intent())
                fail("Rejected acceptance must leave no assignment")
            } catch (error: AuthException) { assertEquals(Failure.CONFLICT, error.failure) }
            h.shift.coordinator.refresh(); runCurrent()
            assertTrue(h.api.calls.none { it.path.contains("/tracking-grant") })

            h.api.onRequest = null
            val accepted = h.repo.accept(f.intent())
            assertTrue(h.api.calls.none { it.path.contains("/tracking-grant") })
            h.confirmBooking(accepted.bookingId)
            assertEquals(1, h.grants(accepted.bookingId))
            assertEquals(TrackingPurpose.ACTIVE_RIDE, h.shift.purpose)
            h.shift.stop(); runCurrent()
            assertEquals(1, h.revokes(accepted.bookingId))
            val replacement = UUID.randomUUID()
            h.confirmBooking(replacement)
            assertEquals(0, h.grants(replacement))
            assertEquals(0, h.source.listeners)
        } finally { h.shift.stop(); runCurrent() }
    }

    // R01-02's original test forbade any grant for B. FIX-02 permits a fresh grant
    // under the running shift and still requires revocation and ticket isolation.
    @Test fun replacementBookingAutomaticallyGetsASeparateGrantAfterRevocation() = runTest {
        val h = sharingShift()
        val first = UUID.randomUUID()
        val replacement = UUID.randomUUID()
        try {
            h.confirmBooking(first)
            assertEquals(1, h.grants(first))
            h.confirmBooking(replacement)
            val firstConfirm = h.api.calls.single { it.path.endsWith("/$first/tracking-grant/confirm") }
            val replacementConfirm = h.api.calls.single { it.path.endsWith("/$replacement/tracking-grant/confirm") }
            assertNotEquals(firstConfirm.body, replacementConfirm.body)
            val revoke = h.api.calls.single { it.path.endsWith("/$first/tracking-grant/revoke") }
            assertEquals(firstConfirm.body, revoke.body)
            assertTrue(h.api.calls.indexOf(revoke) < h.api.calls.indexOf(replacementConfirm))
            assertTrue(h.shift.state.value.active)
            assertEquals(1, h.source.maximum)
        } finally { h.shift.stop(); runCurrent() }
    }

    private suspend fun TestScope.sharingShift(immediate: Boolean = false): Harness {
        val (repo, api) = f.repository()
        val h = Harness(this, repo, api, immediate = immediate, rideEnabled = true, grantEnabled = true)
        api.responseFor = { call ->
            when {
                call.path.endsWith("/tracking-grant") -> """{"ticket":"${UUID.randomUUID()}"}"""
                call.path.endsWith("/tracking-grant/revoke") -> ""
                call.path.endsWith("/tracking-grant/confirm") || call.path.endsWith("/tracking-grant/renew") -> {
                    val now = h.clock.now()
                    """{"serverNow":"$now","expiresAt":"${now.plusSeconds(45)}","renewAfter":"${now.plusSeconds(15)}"}"""
                }
                else -> null
            }
        }
        runCurrent(); h.ui()
        assertTrue(h.shift.requestStart(true)); assertTrue(h.shift.activate()); runCurrent()
        return h
    }

    private suspend fun Harness.confirmBooking(booking: UUID?) {
        api.hasActive = booking != null
        if (booking != null) api.activeBody = RideFixtures.ride(booking = booking)
        shift.coordinator.refresh()
        test.runCurrent()
    }

    private fun Harness.grants(booking: UUID) = api.calls.count { it.path.endsWith("/$booking/tracking-grant") }
    private fun Harness.revokes(booking: UUID) = api.calls.count { it.path.endsWith("/$booking/tracking-grant/revoke") }

    @Test fun sameBookingReadKeepsGrantAndTerminalAllowsTheNextAutomaticGrant() = runTest {
        val h = sharingShift()
        val first = UUID.randomUUID()
        val next = UUID.randomUUID()
        var stops = 0
        h.shift.onStop = { stops++ }
        try {
            h.confirmBooking(first)
            h.confirmBooking(first)
            assertEquals(1, h.grants(first))
            assertEquals(0, h.revokes(first))
            assertTrue(h.shift.location.rideState.value.active)
            h.shift.bookingEnded(first); runCurrent()
            assertFalse(h.shift.location.rideState.value.active)
            assertEquals(1, h.revokes(first))
            h.confirmBooking(null)
            assertEquals(TrackingPurpose.DISPATCH, h.shift.purpose)
            h.confirmBooking(next)
            assertEquals(1, h.grants(next))
            assertEquals(1, h.grants(first))
            assertTrue(h.shift.location.rideState.value.active)
            assertEquals(0, stops)
        } finally { h.shift.stop(); runCurrent() }
    }

    @Test fun returnToAnEarlierAssignmentCannotRestoreItsRevokedTicket() = runTest {
        val h = sharingShift()
        val first = UUID.randomUUID()
        val next = UUID.randomUUID()
        try {
            h.confirmBooking(first)
            h.confirmBooking(next)
            h.confirmBooking(first)
            assertEquals(1, h.revokes(first))
            assertEquals(1, h.revokes(next))
            assertEquals(1, h.grants(next))
            assertEquals(2, h.grants(first))
            val confirmations = h.api.calls.filter { it.path.endsWith("/$first/tracking-grant/confirm") }
            assertEquals(2, confirmations.size)
            assertNotEquals(confirmations.first().body, confirmations.last().body)
            assertEquals(ShiftStatus.RUNNING, h.shift.state.value.status)
            assertEquals(1, h.source.maximum)
        } finally { h.shift.stop(); runCurrent() }
    }

    @Test fun replacementFencesLateConfirmationRenewalAndLocationResponses() = runTest {
        for (operation in listOf("tracking-grant/confirm", "tracking-grant/renew", "location")) {
            val h = sharingShift()
            val first = UUID.randomUUID()
            val next = UUID.randomUUID()
            val response = CompletableDeferred<Unit>()
            val sent = CompletableDeferred<Unit>()
            h.api.onRequest = {
                if (it.path.endsWith("/$first/$operation")) {
                    sent.complete(Unit)
                    withContext(NonCancellable) { response.await() }
                }
            }
            try {
                h.confirmBooking(first)
                when (operation) {
                    "tracking-grant/renew" -> { advanceTimeBy(1); runCurrent(); h.sample(); advanceTimeBy(16_000); runCurrent() }
                    "location" -> { advanceTimeBy(1); runCurrent(); h.sample() }
                }
                assertTrue(operation, sent.isCompleted)
                val publishedBeforeReplacement = h.shift.location.counters.acceptedUploads
                h.confirmBooking(next)
                assertNull(operation, h.shift.location.rideState.value.receipt)
                assertEquals(operation, 0, h.revokes(first))
                assertEquals("Pending $operation still holds the shared pipeline", 0, h.grants(next))
                response.complete(Unit); runCurrent()
                assertEquals(operation, 1, h.revokes(first))
                assertTrue(h.api.calls.indexOfFirst { it.path.endsWith("/$first/tracking-grant/revoke") } <
                    h.api.calls.indexOfFirst { it.path.endsWith("/$next/tracking-grant") })
                assertEquals(operation, 1, h.grants(next))
                assertTrue(h.shift.location.rideState.value.active)
                assertNull(h.shift.location.rideState.value.receipt)
                assertEquals(publishedBeforeReplacement, h.shift.location.counters.acceptedUploads)
                assertEquals(1, h.source.maximum)
            } finally { response.complete(Unit); h.shift.stop(); runCurrent() }
        }
    }

    @Test fun twoCredentialRotationsKeepOneIdleShiftAndRequireAFreshFixEachTime() = runTest {
        val h = sharingShift()
        val owner = h.shift.location
        var stops = 0
        h.shift.onStop = { stops++ }
        try {
            h.sample()
            assertTrue(h.shift.canAcceptOffer())
            h.ui(DriverState(), visible = false)
            repeat(2) { cycle ->
                val refresh = CompletableDeferred<Unit>()
                val readiness = CompletableDeferred<Unit>()
                var rejectOnce = true
                h.api.onRefresh = { refresh.await() }
                h.api.onRequest = {
                    if (it.path.endsWith("/readiness")) {
                        if (rejectOnce) {
                            rejectOnce = false
                            throw AuthException(Failure.UNAUTHORIZED)
                        }
                        readiness.await()
                    }
                }
                val revision = h.repo.auth.state.value.revision
                h.shift.coordinator.requestRefresh()
                runCurrent()
                assertEquals(SessionStatus.REFRESHING, h.repo.auth.state.value.status)
                h.ui(DriverState(), visible = false) // Auth presentation can tear down the Driver screen.
                runCurrent()
                assertFalse(h.shift.canAcceptOffer())
                assertEquals(1, h.source.listeners)
                assertNull(owner.state.value.receipt)
                val oldFix = h.fix()
                h.sample(oldFix)
                refresh.complete(Unit)
                runCurrent()
                assertTrue(h.repo.auth.state.value.revision > revision)
                assertNull(h.shift.coordinator.gpsAuthority())
                assertEquals(cycle + 1, h.uploads())
                advanceTimeBy(1)
                readiness.complete(Unit)
                runCurrent()
                assertEquals(ShiftStatus.RUNNING, h.shift.state.value.status)
                assertFalse(h.shift.canAcceptOffer())
                advanceTimeBy(5_000)
                runCurrent()
                h.sample(oldFix)
                assertEquals(cycle + 1, h.uploads())
                val fix = h.fix()
                h.sample(fix)
                assertEquals(cycle + 2, h.uploads())
                assertEquals(fix.observedAt, owner.state.value.receipt?.observedAt)
                assertTrue(h.shift.canAcceptOffer())
                assertSame(owner, h.shift.location)
            }
            assertEquals(1, h.source.starts)
            assertEquals(1, h.source.maximum)
            assertEquals(0, stops)
            assertTrue(h.api.calls.none { it.method == "POST" || it.method == "PATCH" })
        } finally { h.shift.stop(); runCurrent() }
    }

    @Test fun activeRideRotationDiscardsParkedPutAndUsesNewGrantForTheSameBooking() = runTest {
        val h = sharingShift()
        val booking = UUID.randomUUID()
        val oldWrite = CompletableDeferred<Unit>()
        var stops = 0
        h.shift.onStop = { stops++ }
        try {
            h.confirmBooking(booking)
            val oldGrant = h.api.calls.single { it.path.endsWith("/tracking-grant/confirm") }.body
            h.api.onMutation = { withContext(NonCancellable) { oldWrite.await() } }
            advanceTimeBy(1)
            val oldFix = h.fix()
            h.sample(oldFix)
            assertEquals(1, h.uploads())
            val before = h.shift.location.counters.acceptedUploads
            var rejectOnce = true
            h.api.onRequest = {
                if (rejectOnce && it.path.endsWith("/readiness")) {
                    rejectOnce = false
                    throw AuthException(Failure.UNAUTHORIZED)
                }
            }
            h.shift.coordinator.requestRefresh()
            runCurrent()
            assertEquals(booking, h.shift.coordinator.gpsAuthority()?.snapshot?.ride?.bookingId)
            assertNull(h.shift.location.rideState.value.receipt)
            assertEquals(1, h.grants(booking))
            h.api.onMutation = null
            oldWrite.complete(Unit)
            runCurrent()
            assertEquals(2, h.grants(booking))
            val newGrant = h.api.calls.last { it.path.endsWith("/tracking-grant/confirm") }.body
            assertNotEquals(oldGrant, newGrant)
            assertEquals(before, h.shift.location.counters.acceptedUploads)
            advanceTimeBy(15_000)
            runCurrent()
            h.sample(oldFix)
            assertEquals(1, h.uploads())
            h.sample()
            val put = h.api.calls.last { it.method == "PUT" }
            assertTrue(put.path.endsWith("/$booking/location"))
            fun ticket(body: String?) = Json.parseToJsonElement(requireNotNull(body)).jsonObject
            assertEquals(ticket(newGrant)["ticket"], ticket(put.body)["trackingGrant"])
            assertEquals(2, h.uploads())
            assertEquals(1, h.source.maximum)
            assertEquals(0, stops)
            assertTrue(h.api.calls.none { it.path.endsWith("/arrive") || it.path.endsWith("/start") ||
                it.path.endsWith("/complete") || it.path.endsWith("/presence") })
            h.repo.auth.logout()
            runCurrent()
            assertEquals(ShiftStatus.SESSION_INVALID, h.shift.state.value.status)
            assertFalse(h.shift.activate())
            assertEquals(0, h.source.listeners)
        } finally { oldWrite.complete(Unit); h.shift.stop(); runCurrent() }
    }

    @Test fun stoppingDuringCredentialRotationCannotRestoreTheShift() = runTest {
        val h = sharingShift()
        val refresh = CompletableDeferred<Unit>()
        var denyOnce = true
        try {
            h.api.onRefresh = { refresh.await() }
            h.api.onRequest = {
                if (denyOnce && it.path.endsWith("/readiness")) {
                    denyOnce = false
                    throw AuthException(Failure.UNAUTHORIZED)
                }
            }
            h.shift.coordinator.requestRefresh()
            runCurrent()
            assertEquals(SessionStatus.REFRESHING, h.repo.auth.state.value.status)
            h.shift.stop()
            refresh.complete(Unit)
            runCurrent()
            assertEquals(SessionStatus.AUTHENTICATED, h.repo.auth.state.value.status)
            assertEquals(ShiftStatus.STOPPED, h.shift.state.value.status)
            assertFalse(h.shift.activate())
            assertEquals(0, h.source.listeners)
            h.sample()
            assertEquals(0, h.uploads())
        } finally { refresh.complete(Unit); h.shift.close(); runCurrent() }
    }

    @Test fun freshShiftOwnerCannotRestoreOperationalAuthorityFromTheSession() = runTest {
        val h = sharingShift()
        val booking = UUID.randomUUID()
        h.confirmBooking(booking)
        assertEquals(1, h.grants(booking))
        h.shift.close(); runCurrent()
        val restarted = Harness(this, h.repo, h.api, rideEnabled = true, grantEnabled = true)
        try {
            restarted.ui()
            assertFalse(restarted.shift.activate())
            restarted.confirmBooking(booking)
            assertFalse(restarted.shift.location.rideState.value.active)
            assertEquals(1, restarted.grants(booking))
        } finally { restarted.shift.close(); runCurrent() }
    }

    @Test fun unexpectedOfflineProfileImmediatelyStopsTheContinuousShift() = runTest {
        val h = sharingShift()
        val booking = UUID.randomUUID()
        val next = UUID.randomUUID()
        try {
            h.confirmBooking(booking)
            h.api.profile = f.profile.replace("\"online\":true", "\"online\":false")
            h.ui(h.ready.copy(profile = h.ready.profile!!.copy(online = false),
                active = DriverJson.active(h.api.activeBody, f.driver)))
            assertFalse(h.shift.state.value.active)
            runCurrent()
            assertEquals(1, h.revokes(booking))
            h.confirmBooking(next)
            assertFalse(h.shift.location.rideState.value.active)
            assertEquals(0, h.grants(next))
        } finally { h.shift.stop(); runCurrent() }
    }

    @Test fun sourceWithoutAUsableFixCannotRenewOrLoopThroughReplacementLeases() = runTest {
        val h = sharingShift()
        val booking = UUID.randomUUID()
        try {
            h.confirmBooking(booking)
            advanceTimeBy(180_000); runCurrent()
            assertTrue(h.api.calls.none { it.path.endsWith("/tracking-grant/renew") })
            assertTrue(h.shift.location.rideState.value.active)
            assertEquals(2, h.grants(booking))
            assertEquals(2, h.revokes(booking))
            assertEquals(ShiftStatus.RUNNING, h.shift.state.value.status)
            assertEquals(1, h.source.listeners)
            h.source.events.emit(LocationEvent.Sample(LocationSample(48.0, 17.0, 101.0, h.clock.now(), h.clock.elapsedNanos())))
            runCurrent()
            assertEquals(2, h.grants(booking))
            h.sample()
            assertEquals(3, h.grants(booking))
            assertEquals(0, h.uploads())
            advanceTimeBy(1); h.sample()
            assertEquals(1, h.uploads())
            assertTrue(h.api.calls.none { it.path.endsWith("/abort") || it.method == "PATCH" })
        } finally { h.shift.stop(); runCurrent() }
    }

    @Test fun reconnectAfterLeaseExpiryUsesNewTicketAndDropsAStoredFix() = runTest {
        val h = sharingShift()
        val booking = UUID.randomUUID()
        try {
            h.confirmBooking(booking)
            val oldFix = LocationSample(48.0, 17.0, 10.0, h.clock.now(), h.clock.elapsedNanos())
            h.api.readinessProfileFailure = Failure.NETWORK
            advanceTimeBy(46_000); runCurrent()
            assertEquals(ShiftStatus.NETWORK, h.shift.state.value.status)
            assertNull(h.shift.location.rideState.value.receipt)
            assertTrue(h.api.calls.none { it.path.endsWith("/tracking-grant/renew") })
            h.api.readinessProfileFailure = null
            h.confirmBooking(booking)
            val confirms = h.api.calls.filter { it.path.endsWith("/$booking/tracking-grant/confirm") }
            assertEquals(2, confirms.size)
            assertNotEquals(confirms[0].body, confirms[1].body)
            assertEquals(1, h.revokes(booking))
            h.source.events.emit(LocationEvent.Sample(oldFix)); runCurrent()
            assertTrue(h.api.calls.none { it.method == "PUT" })
            advanceTimeBy(1); runCurrent(); h.sample()
            assertTrue(h.api.calls.any { it.method == "PUT" && it.path.endsWith("/$booking/location") })
        } finally { h.shift.stop(); runCurrent() }
    }

    @Test fun grantTransportRecoveryPreservesOperationsWithOrWithoutAnAmbiguousCommit() = runTest {
        for (operation in listOf("prepare", "confirm", "renew")) {
            for (committed in listOf(false, true)) {
                val h = sharingShift()
                val booking = UUID.randomUUID()
                val server = GrantServer(h, operation, committed)
                try {
                    h.confirmBooking(booking)
                    if (operation == "renew") {
                        advanceTimeBy(1); runCurrent(); h.sample()
                        assertNotNull(h.shift.location.rideState.value.receipt)
                        advanceTimeBy(15_000); runCurrent()
                    }
                    assertEquals(operation, 1, server.requests(operation).size)
                    assertTrue(operation, h.shift.state.value.active)
                    assertNull(h.shift.location.rideState.value.receipt)
                    assertEquals(0, h.source.listeners)
                    val failed = h.api.calls.indexOf(server.requests(operation).single())
                    val uploads = h.uploads()
                    advanceTimeBy(2_000); runCurrent()
                    assertEquals(uploads, h.uploads())
                    if (operation == "renew") {
                        assertEquals("Even an ambiguous renewal requires a new fix", 1, server.requests(operation).size)
                        h.sample()
                        advanceTimeBy(1_000); runCurrent()
                    }
                    val requests = server.requests(operation)
                    assertEquals(operation, 2, requests.size)
                    assertEquals(operation, requests[0].body, requests[1].body)
                    val retried = h.api.calls.lastIndexOf(requests[1])
                    assertTrue(h.api.calls.subList(failed + 1, retried).any { it.path.endsWith("/readiness") })
                    assertEquals(server.issuedAt!!.plusSeconds(if (operation == "renew") 60 else 45), server.expiresAt)
                    advanceTimeBy(1); runCurrent()
                    if (operation != "renew") h.sample()
                    assertNotNull(h.shift.location.rideState.value.receipt)
                    assertEquals(1, h.source.maximum)
                    assertTrue(h.api.calls.none { it.path.endsWith("/abort") || it.method == "PATCH" })
                } finally { h.shift.stop(); runCurrent() }
            }
        }
    }

    @Test fun leaseExpiresAfterNetworkRecoveryBeforeTheFirstFreshFix() = runTest {
        val h = sharingShift()
        val booking = UUID.randomUUID()
        val server = GrantServer(h, "renew", committed = true)
        var stops = 0
        h.shift.onStop = { stops++ }
        try {
            h.confirmBooking(booking)
            advanceTimeBy(1); runCurrent(); h.sample()
            val oldTicket = server.ticket
            advanceTimeBy(44_999); runCurrent()
            assertEquals(1, server.requests("renew").size)
            assertEquals("Lease expiry must preserve the running service", 0, stops)
            assertTrue(h.shift.state.value.active)
            assertNull(h.shift.location.rideState.value.receipt)
            advanceTimeBy(2_000); runCurrent()
            assertEquals(1, server.requests("revoke").size)
            assertNotEquals(oldTicket, server.ticket)
            assertEquals(1, h.uploads())
            h.sample()
            assertEquals(2, h.uploads())
        } finally { h.shift.stop(); runCurrent() }
    }

    @Test fun pendingTicketExpiresWhileConfirmIsOnTheWire() = runTest {
        val h = sharingShift()
        val booking = UUID.randomUUID()
        val server = GrantServer(h, "none", committed = false)
        try {
            h.api.onRequest = {
                if (it.path.endsWith("/tracking-grant/confirm") && server.requests("confirm").size == 1) delay(15_000)
            }
            h.confirmBooking(booking)
            advanceTimeBy(15_000); runCurrent()
            assertTrue("A naturally expired pending ticket must preserve the running service", h.shift.state.value.active)
            assertNull(h.shift.location.rideState.value.receipt)
            advanceTimeBy(2_000); runCurrent()
            assertEquals(2, server.requests("prepare").size)
            assertEquals(2, server.requests("confirm").size)
            assertNotEquals(server.requests("prepare")[0].body, server.requests("prepare")[1].body)
            assertNotEquals(server.requests("confirm")[0].body, server.requests("confirm")[1].body)
            assertEquals(1, server.requests("revoke").size)
            assertEquals(0, h.uploads())
            h.sample()
            assertEquals(1, h.uploads())
        } finally { h.shift.stop(); runCurrent() }
    }

    @Test fun confirmRetryAfterReusesKnownTicketAcrossPendingDeadlineBoundaries() = runTest {
        for (latency in listOf(999L, 1_000L, 1_001L)) {
            val h = sharingShift()
            val booking = UUID.randomUUID()
            val server = GrantServer(h, "prepare", committed = true)
            try {
                h.api.onRequest = {
                    if (it.path.endsWith("/tracking-grant/confirm")) when (server.requests("confirm").size) {
                        1 -> throw AuthException(Failure.RATE_LIMITED, retryAfterMillis = 13_000)
                        2 -> delay(latency)
                    }
                }
                h.confirmBooking(booking)
                advanceTimeBy(13_999); runCurrent()
                assertEquals(1, server.requests("confirm").size)
                assertEquals(2, server.requests("prepare").size)
                assertEquals(1, server.requests("prepare").map { it.body }.distinct().size)
                advanceTimeBy(1 + latency); runCurrent()
                assertEquals(server.requests("confirm")[0].body, server.requests("confirm")[1].body)
                assertTrue(h.shift.state.value.active)
                assertEquals(0, h.uploads())
                if (latency < 1_000) {
                    assertEquals(0, h.revokes(booking))
                    assertEquals(2, server.requests("confirm").size)
                } else {
                    assertEquals(1, h.revokes(booking))
                    assertEquals(3, server.requests("confirm").size)
                    assertNotEquals(server.requests("confirm")[0].body, server.requests("confirm")[2].body)
                }
                advanceTimeBy(1); h.sample()
                assertEquals(1, h.uploads())
            } finally { h.shift.stop(); runCurrent() }
        }
    }

    @Test fun immediateExpiredConfirmDuringReadinessResumeStillRequestsReplacement() = runTest {
        val h = sharingShift(immediate = true)
        val booking = UUID.randomUUID()
        var confirms = 0
        try {
            h.api.onRequest = {
                if (it.path.endsWith("/$booking/tracking-grant/confirm")) when (++confirms) {
                    1 -> {
                        h.api.readinessProfileFailure = Failure.NETWORK
                        throw AuthException(Failure.NETWORK)
                    }
                    2 -> throw AuthException(Failure.CONFLICT, trackingConflict = TrackingConflict.EXPIRED)
                }
            }
            h.confirmBooking(booking)
            advanceTimeBy(16_000); runCurrent()
            assertEquals(1, confirms)
            assertTrue(h.shift.state.value.active)
            h.api.readinessProfileFailure = null
            h.confirmBooking(booking)
            advanceTimeBy(2_000); runCurrent()
            assertEquals(ShiftStatus.RUNNING, h.shift.state.value.status)
            assertEquals(3, confirms)
            assertEquals(1, h.revokes(booking))
            advanceTimeBy(1); h.sample()
            assertEquals(1, h.uploads())
        } finally { h.shift.stop(); runCurrent() }
    }

    @Test fun expiredOrLateLeaseCannotPublishAnInFlightLocationReceipt() = runTest {
        for (offset in listOf(-1L, 0L, 1L)) {
            val h = sharingShift()
            val booking = UUID.randomUUID()
            try {
                h.confirmBooking(booking)
                advanceTimeBy(40_000); runCurrent()
                h.api.onRequest = {
                    if (it.method == "PUT") withContext(NonCancellable) { delay(5_000 + offset) }
                }
                h.sample()
                advanceTimeBy(4_999); runCurrent()
                assertEquals(if (offset < 0) 1L else 0L, h.shift.location.counters.acceptedUploads)
                advanceTimeBy(1); runCurrent()
                assertNull(h.shift.location.rideState.value.receipt)
                assertTrue(h.shift.state.value.active)
                if (offset > 0) assertEquals(0, h.revokes(booking))
                advanceTimeBy(1); runCurrent()
                assertEquals(if (offset < 0) 1L else 0L, h.shift.location.counters.acceptedUploads)
                assertEquals(1, h.revokes(booking))
                assertEquals(2, h.grants(booking))
                assertEquals(1, h.uploads())
            } finally { h.shift.stop(); runCurrent() }
        }
    }

    @Test fun renewAndPutRecoverOnlyFromTypedTrackingExpiry() = runTest {
        for (operation in listOf("/tracking-grant/renew", "/location")) {
            for (expired in listOf(false, true)) {
                val h = sharingShift()
                val booking = UUID.randomUUID()
                try {
                    h.confirmBooking(booking)
                    h.api.onRequest = {
                        if (it.path.endsWith("/$booking$operation")) {
                            h.api.onRequest = null
                            throw AuthException(Failure.CONFLICT, trackingConflict = TrackingConflict.EXPIRED.takeIf { expired })
                        }
                    }
                    advanceTimeBy(1); h.sample()
                    advanceTimeBy(17_000); runCurrent()
                    assertEquals(expired, h.shift.state.value.active)
                    assertEquals(if (expired) 2 else 1, h.grants(booking))
                    assertEquals(1, h.revokes(booking))
                    assertNull(h.shift.location.rideState.value.receipt)
                    val writesBefore = h.uploads()
                    advanceTimeBy(1); h.sample()
                    assertEquals(writesBefore + if (expired) 1 else 0, h.uploads())
                } finally { h.shift.stop(); runCurrent() }
            }
        }
    }

    @Test fun fifthConsecutivePutFailureStopsTrackingAcrossGrantReplacements() = runTest {
        val h = sharingShift()
        val booking = UUID.randomUUID()
        try {
            h.api.onRequest = {
                if (it.method == "PUT") throw AuthException(Failure.RATE_LIMITED, retryAfterMillis = 60_000)
            }
            h.confirmBooking(booking)
            var activeAfterFourth = false
            repeat(400) {
                advanceTimeBy(1_000); h.sample()
                if (h.uploads() == 4) activeAfterFourth = h.shift.state.value.active
            }
            assertTrue(activeAfterFourth)
            assertTrue(h.grants(booking) > 1)
            assertEquals(5, h.uploads())
            assertEquals(0L, h.shift.location.counters.acceptedUploads)
            assertFalse(h.shift.state.value.active)
        } finally { h.shift.stop(); runCurrent() }
    }

    @Test fun putRetryAfterDeadlineSurvivesReplacementOfTheFailedGrant() = runTest {
        val h = sharingShift()
        val booking = UUID.randomUUID()
        try {
            h.api.onRequest = {
                if (it.method == "PUT") throw AuthException(Failure.RATE_LIMITED, retryAfterMillis = 60_000)
            }
            h.confirmBooking(booking)
            advanceTimeBy(1); h.sample()
            assertEquals(1, h.uploads())
            advanceTimeBy(46_000); h.sample()
            assertEquals(2, h.grants(booking))
            assertEquals(1, h.revokes(booking))
            assertEquals(1, h.uploads())
            advanceTimeBy(13_999); h.sample()
            assertEquals(1, h.uploads())
            advanceTimeBy(1); h.sample()
            val puts = h.api.calls.filter { it.method == "PUT" }
            assertEquals(2, puts.size)
            assertNotEquals(
                Json.parseToJsonElement(puts[0].body!!).jsonObject["trackingGrant"],
                Json.parseToJsonElement(puts[1].body!!).jsonObject["trackingGrant"]
            )
        } finally { h.shift.stop(); runCurrent() }
    }

    @Test fun prepareRetirementAndWaitingCannotOutliveTheirBookingPermissionOrSession() = runTest {
        for (phase in listOf("prepare", "revoke", "waiting")) {
            for (loss in listOf("booking", "permission", "session")) {
                val h = sharingShift()
                val booking = UUID.randomUUID()
                val blocked = CompletableDeferred<Unit>()
                try {
                    h.api.onRequest = {
                        val target = when (phase) {
                            "prepare" -> it.path.endsWith("/$booking/tracking-grant")
                            "revoke" -> it.path.endsWith("/$booking/tracking-grant/revoke")
                            else -> false
                        }
                        if (target && blocked.complete(Unit)) awaitCancellation()
                    }
                    h.confirmBooking(booking)
                    advanceTimeBy(if (phase == "waiting") 100_000 else 46_000); runCurrent()
                    if (phase == "waiting") {
                        assertEquals(2, h.grants(booking))
                        assertEquals(2, h.revokes(booking))
                    } else assertTrue(phase, blocked.isCompleted)
                    val prepares = h.grants(booking)
                    when (loss) {
                        "booking" -> { h.shift.bookingEnded(booking); h.confirmBooking(null) }
                        "permission" -> h.ui(permission = false)
                        "session" -> h.repo.auth.logout()
                    }
                    runCurrent()
                    advanceTimeBy(60_000); runCurrent(); h.sample()
                    assertEquals("$phase $loss", prepares, h.grants(booking))
                    assertFalse(h.shift.location.rideState.value.active)
                    assertTrue(h.api.calls.none { it.method == "PUT" && it.path.endsWith("/$booking/location") })
                } finally { h.shift.stop(); runCurrent() }
            }
        }
    }

    @Test fun ambiguousRenewalPastLocalDeadlineRetiresTicketBeforeRequestingNewGrant() = runTest {
        val h = sharingShift()
        val booking = UUID.randomUUID()
        val server = GrantServer(h, "renew", committed = true)
        try {
            h.confirmBooking(booking)
            advanceTimeBy(1); runCurrent(); h.sample()
            val oldFix = LocationSample(48.0, 17.0, 15.0, h.clock.now(), h.clock.elapsedNanos())
            val oldTicket = server.ticket
            server.onFailure = { h.api.readinessProfileFailure = Failure.NETWORK }
            advanceTimeBy(46_000); runCurrent()
            assertEquals(ShiftStatus.NETWORK, h.shift.state.value.status)
            assertNull(h.shift.location.rideState.value.receipt)
            assertEquals(1, server.requests("renew").size)
            assertEquals(server.issuedAt!!.plusSeconds(60), server.expiresAt)
            h.api.readinessProfileFailure = null
            h.confirmBooking(booking)
            assertNotEquals(oldTicket, server.ticket)
            val revoke = server.requests("revoke").single()
            assertTrue(revoke.body!!.contains(oldTicket.toString()))
            assertTrue(h.api.calls.indexOf(revoke) < h.api.calls.indexOf(server.requests("prepare").last()))
            h.source.events.emit(LocationEvent.Sample(oldFix)); runCurrent()
            assertEquals(1, h.uploads())
            advanceTimeBy(1); runCurrent(); h.sample()
            assertEquals(2, h.uploads())
            assertEquals(1, server.requests("renew").size)
        } finally { h.shift.stop(); runCurrent() }
    }

    @Test fun replacementWaitsForRevokeAcknowledgementEvenIfServerAlreadyRevoked() = runTest {
        for (committed in listOf(false, true)) {
            val h = sharingShift()
            val booking = UUID.randomUUID()
            val server = GrantServer(h, "revoke", committed)
            try {
                h.confirmBooking(booking)
                advanceTimeBy(45_999); runCurrent()
                assertEquals(1, h.revokes(booking))
                assertEquals(1, h.grants(booking))
                assertTrue(h.shift.state.value.active)
                assertNull(h.shift.location.rideState.value.receipt)
                advanceTimeBy(1); runCurrent()
                assertEquals(2, h.revokes(booking))
                assertEquals(2, h.grants(booking))
                assertEquals(1, server.requests("revoke").map { it.body }.distinct().size)
                assertTrue(h.api.calls.lastIndexOf(server.requests("revoke").last()) <
                    h.api.calls.lastIndexOf(server.requests("prepare").last()))
                assertEquals(0, h.uploads())
            } finally { h.shift.stop(); runCurrent() }
        }
    }

    @Test fun repeatedGrantFailuresBackOffAndHonorRetryAfterWithoutParallelRequests() = runTest {
        val h = sharingShift()
        try {
            val attempts = mutableListOf<Long>()
            var concurrent = 0
            val success = h.api.responseFor!!
            h.api.responseFor = { call ->
                if (!call.path.endsWith("/tracking-grant")) success(call) else {
                    attempts += testScheduler.currentTime
                    assertEquals(1, ++concurrent)
                    try {
                        delay(100)
                        when (attempts.size) {
                            1 -> throw AuthException(Failure.NETWORK)
                            2 -> throw AuthException(Failure.UNAVAILABLE)
                            3 -> throw AuthException(Failure.RATE_LIMITED, retryAfterMillis = 12_000)
                            else -> success(call)
                        }
                    } finally { concurrent-- }
                }
            }
            h.confirmBooking(UUID.randomUUID())
            advanceTimeBy(12_000); runCurrent()
            assertEquals(3, attempts.size)
            assertNull(h.shift.location.rideState.value.receipt)
            advanceTimeBy(4_000); runCurrent()
            assertEquals(4, attempts.size)
            assertTrue(attempts[1] - attempts[0] >= 1_100)
            assertTrue(attempts[2] - attempts[1] >= 2_100)
            assertTrue(attempts[3] - attempts[2] >= 12_100)
            assertEquals(1, h.source.maximum)
        } finally { h.shift.stop(); runCurrent() }
    }

    @Test fun terminalAndReplacementDuringGrantRecoveryNeverRetryBookingA() = runTest {
        for (directReplacement in listOf(false, true)) {
            val h = sharingShift()
            val first = UUID.randomUUID()
            val next = UUID.randomUUID()
            try {
                val server = GrantServer(h, "confirm", committed = true)
                h.confirmBooking(first)
                assertTrue(h.shift.state.value.active)
                assertNull(h.shift.location.rideState.value.receipt)
                if (!directReplacement) {
                    h.shift.bookingEnded(first); runCurrent()
                    h.confirmBooking(null)
                }
                h.confirmBooking(next)
                advanceTimeBy(2_000); runCurrent()
                assertEquals(1, h.grants(first))
                assertEquals(1, h.revokes(first))
                assertEquals(1, h.grants(next))
                h.sample()
                assertTrue(h.api.calls.any { it.method == "PUT" && it.path.endsWith("/$next/location") })
                assertTrue(h.api.calls.none { it.method == "PUT" && it.path.endsWith("/$first/location") })
            } finally { h.shift.stop(); runCurrent() }
        }
    }

    @Test fun permissionStopProcessDeathLogoutAndOfflineFenceGrantRecovery() = runTest {
        for (loss in listOf("permission", "stop", "process", "logout", "offline")) {
            val h = sharingShift()
            val booking = UUID.randomUUID()
            try {
                GrantServer(h, "confirm", committed = true)
                h.confirmBooking(booking)
                assertTrue(loss, h.shift.state.value.active)
                when (loss) {
                    "permission" -> h.ui(permission = false)
                    "stop" -> h.shift.stop()
                    "process" -> h.shift.close()
                    "logout" -> h.repo.auth.logout()
                    "offline" -> {
                        h.api.profile = f.profile.replace("\"online\":true", "\"online\":false")
                        h.confirmBooking(booking)
                    }
                }
                runCurrent()
                advanceTimeBy(10_000); runCurrent()
                assertEquals(loss, 1, h.grants(booking))
                assertFalse(loss, h.shift.state.value.active)
                assertFalse(loss, h.shift.activate())
                assertEquals(loss, 0, h.source.listeners)
                if (loss == "process") {
                    val restarted = Harness(this, h.repo, h.api, rideEnabled = true, grantEnabled = true)
                    try {
                        restarted.ui()
                        restarted.confirmBooking(booking)
                        assertFalse(restarted.shift.activate())
                        assertEquals(1, h.grants(booking))
                    } finally { restarted.shift.close(); runCurrent() }
                }
            } finally { h.shift.close(); runCurrent() }
        }
    }

    @Test fun definitiveGrantErrorsStopInsteadOfRetrying() = runTest {
        for (failure in listOf(Failure.FORBIDDEN, Failure.NOT_FOUND, Failure.CONFLICT, Failure.PROTOCOL)) {
            val h = sharingShift()
            try {
                h.api.onRequest = { if (it.path.endsWith("/tracking-grant/confirm")) throw AuthException(failure) }
                val booking = UUID.randomUUID()
                h.confirmBooking(booking)
                advanceTimeBy(10_000); runCurrent()
                assertFalse(failure.name, h.shift.state.value.active)
                assertEquals(1, h.grants(booking))
                assertEquals(1, h.revokes(booking))
                assertNull(h.shift.location.rideState.value.receipt)
            } finally { h.shift.stop(); runCurrent() }
        }
    }

    private class GrantServer(private val h: Harness, private val failedOperation: String, private val committed: Boolean) {
        private val fallback = h.api.responseFor!!
        private var failurePending = true
        private var attempt: String? = null
        private var previousExpiry: Instant? = null
        private var confirmed = false
        private var bookingPath: String? = null
        var onFailure: () -> Unit = {}
        var issuedAt: Instant? = null
            private set
        var expiresAt: Instant? = null
            private set
        var ticket: UUID? = null
            private set

        init {
            h.api.responseFor = { call ->
                val operation = operation(call)
                if (operation == null) fallback(call) else {
                    val fail = failurePending && operation == failedOperation
                    if (fail && !committed) networkFailure()
                    val reply = respond(call, operation)
                    if (fail) networkFailure()
                    reply
                }
            }
        }

        fun requests(operation: String) = h.api.calls.filter { operation(it) == operation }

        private fun operation(call: DriverFixtures.Api.Call) =
            call.path.substringAfter("/tracking-grant", "other").let {
                when (it) {
                    "" -> "prepare"
                    "/confirm", "/renew", "/revoke" -> it.drop(1)
                    else -> null
                }
            }

        private fun networkFailure(): Nothing {
            failurePending = false
            onFailure()
            throw AuthException(Failure.NETWORK)
        }

        private fun respond(call: DriverFixtures.Api.Call, operation: String): String {
            val now = h.clock.now()
            val path = call.path.substringBefore("/tracking-grant")
            val body = Json.parseToJsonElement(requireNotNull(call.body)).jsonObject
            if (operation == "prepare") {
                val requested = body.getValue("attemptId").jsonPrimitive.content
                if (path == bookingPath && expiresAt?.isAfter(now) == true) {
                    if (attempt != requested) throw AuthException(Failure.CONFLICT)
                } else {
                    bookingPath = path
                    attempt = requested
                    ticket = UUID.randomUUID()
                    issuedAt = now
                    expiresAt = now.plusSeconds(15)
                    confirmed = false
                    previousExpiry = null
                }
                return """{"ticket":"$ticket"}"""
            }
            val matches = path == bookingPath && body.getValue("ticket").jsonPrimitive.content == ticket.toString()
            if (operation == "revoke") {
                if (matches) expiresAt = null
                return ""
            }
            if (!matches || expiresAt == null) throw AuthException(Failure.CONFLICT)
            if (expiresAt?.isAfter(now) != true)
                throw AuthException(Failure.CONFLICT, trackingConflict = TrackingConflict.EXPIRED)
            if (operation == "confirm" && !confirmed) {
                confirmed = true
                expiresAt = issuedAt!!.plusSeconds(45)
            }
            if (operation == "renew") {
                val expected = Instant.parse(body.getValue("expiresAt").jsonPrimitive.content)
                if (expected == expiresAt) {
                    previousExpiry = expected
                    expiresAt = expected.plusSeconds(15)
                } else if (expected != previousExpiry) throw AuthException(Failure.CONFLICT)
            }
            return """{"serverNow":"$now","expiresAt":"$expiresAt","renewAfter":"${expiresAt!!.minusSeconds(30)}"}"""
        }
    }

    @Test fun permissionLossRevokesAndLaterReadinessCannotStartAnotherGrant() = runTest {
        val h = sharingShift()
        val booking = UUID.randomUUID()
        val next = UUID.randomUUID()
        try {
            h.confirmBooking(booking)
            h.ui(permission = false); runCurrent()
            assertEquals(1, h.revokes(booking))
            assertFalse(h.shift.location.rideState.value.active)
            h.ui()
            h.confirmBooking(next)
            assertEquals(0, h.grants(next))
            assertFalse(h.shift.state.value.active)
            assertEquals(0, h.source.listeners)
        } finally { h.shift.stop(); runCurrent() }
    }

    @Test fun approximateCannotStartAndPrecisionDowngradeRequiresNewExplicitActivation() = runTest {
        val h = harness(); runCurrent(); h.ui(approximate = true)
        assertFalse(h.shift.requestStart(true)); assertEquals(0, h.source.listeners)
        h.ui(); assertTrue(h.shift.requestStart(true)); assertTrue(h.shift.activate()); runCurrent()
        h.ui(approximate = true); runCurrent(); assertFalse(h.shift.state.value.active); assertEquals(0, h.source.listeners)
        h.ui(); runCurrent(); assertFalse(h.shift.state.value.active); assertEquals(0, h.source.listeners)
        assertTrue(h.shift.requestStart(true)); assertTrue(h.shift.activate()); runCurrent(); assertEquals(1, h.source.listeners)
        h.shift.stop()
    }
    @Test fun continuousRideAuthorizationFailureStopsServiceWithoutAutomaticRestart() = runTest {
        val (repo, api) = f.repository(); val h = Harness(this, repo, api, rideEnabled = true)
        runCurrent(); h.ui(); assertTrue(h.shift.requestStart(true, true)); assertTrue(h.shift.activate()); runCurrent()
        api.hasActive = true; h.shift.observeActive(h.ready.profile, DriverJson.active(f.active, f.driver))
        advanceTimeBy(10_002); runCurrent()
        api.mutateFailure = Failure.FORBIDDEN; h.sample(); advanceTimeBy(1_001); runCurrent()
        assertFalse(h.shift.state.value.active); assertEquals(0, h.source.listeners)
        assertNull(h.shift.location.rideState.value.receipt)
        api.mutateFailure = null; h.ui(); advanceTimeBy(20_000); runCurrent()
        assertFalse(h.shift.state.value.active); assertEquals(0, h.source.listeners)
    }
    @Test fun startRequiresVisibleFreshApprovedOnlineVehicleAndNoPending() = runTest {
        val h = harness(); runCurrent()
        val invalid = listOf(h.ready.copy(fresh = false), h.ready.copy(busy = true), h.ready.copy(vehicle = null),
            h.ready.copy(pending = f.intent()),
            h.ready.copy(profile = h.ready.profile!!.copy(online = false)))
        for (s in invalid) { h.ui(s); assertFalse(h.shift.requestStart(true)); assertEquals(0, h.source.listeners) }
        h.ui(visible = false); assertFalse(h.shift.requestStart(true))
        h.ui(); assertFalse(h.shift.requestStart(false)); assertEquals(0, h.uploads())
    }
    @Test fun missingPermissionDisabledAndUnavailableDoNotCollect() = runTest {
        val h = harness(); runCurrent()
        h.ui(permission = false); assertFalse(h.shift.requestStart(true))
        for (problem in listOf(LocationStatus.DENIED, LocationStatus.DISABLED, LocationStatus.UNAVAILABLE)) {
            h.problem = problem; h.ui(); assertFalse(h.shift.requestStart(true))
        }
        assertEquals(0, h.source.maximum); assertEquals(0, h.uploads())
    }
    @Test fun doubleStartStopAndActivityHandoffKeepOneOwner() = runTest {
        val h = harness(); runCurrent(); h.ui(); h.shift.consentUi(true); runCurrent()
        assertEquals(1, h.source.listeners)
        assertTrue(h.shift.requestStart(true)); assertFalse(h.shift.requestStart(true))
        assertTrue(h.shift.activate()); assertFalse(h.shift.activate()); runCurrent()
        assertEquals(ShiftStatus.RUNNING, h.shift.state.value.status); assertEquals(1, h.source.maximum)
        h.shift.stop(); h.shift.stop(); runCurrent()
        assertEquals(0, h.source.listeners); assertNull(h.shift.location.state.value.receipt); assertFalse(h.shift.location.state.value.consent)
    }
    @Test fun backgroundAndActivityRecreationDoNotStopServiceOrAddListener() = runTest {
        val h = harness(); h.start()
        h.ui(DriverState(), visible = false); runCurrent(); assertEquals(1, h.source.listeners)
        h.ui(); runCurrent(); assertEquals(1, h.source.maximum)
        advanceTimeBy(10_001); runCurrent(); assertEquals(ShiftStatus.RUNNING, h.shift.state.value.status)
        assertEquals(1, h.source.maximum); h.shift.stop()
    }
    @Test fun approximatePermissionStillRequiresAccuracyAndNeverInventsFix() = runTest {
        val h = harness(); h.start(); h.ui(approximate = true); runCurrent()
        h.source.events.emit(LocationEvent.Sample(LocationSample(48.0, 17.0, 500.0, h.clock.now(), h.clock.elapsedNanos())))
        runCurrent(); assertEquals(ShiftStatus.SERVICE_INTERRUPTED, h.shift.state.value.status)
        assertEquals(0, h.source.listeners); assertEquals(0, h.uploads()); h.shift.stop()
    }
    @Test fun startupTimeoutAndFreshProcessNeverAutoStart() = runTest {
        val h = harness(); runCurrent(); assertFalse(h.shift.activate()); h.ui(); assertTrue(h.shift.requestStart(true))
        advanceTimeBy(4_001); runCurrent(); assertEquals(ShiftStatus.SERVICE_INTERRUPTED, h.shift.state.value.status)
        assertFalse(h.shift.activate()); assertEquals(0, h.source.maximum)
    }
    @Test fun networkOutagePausesUploadAndFreshReadsRecoverWithoutQueue() = runTest {
        for (failure in listOf(Failure.UNAVAILABLE, Failure.NETWORK)) {
            val h = harness(); h.start(); h.sample(); assertEquals(1, h.uploads())
            h.api.failure = failure
            advanceTimeBy(10_001); runCurrent(); assertEquals(ShiftStatus.NETWORK, h.shift.state.value.status)
            // The server-confirmed position keeps its own expiry; nothing may be decided or uploaded with it.
            assertNotNull(h.shift.location.state.value.receipt)
            assertNull(h.shift.coordinator.authority())
            h.sample(); assertEquals(1, h.uploads())
            assertEquals(SessionStatus.AUTHENTICATED, h.repo.auth.state.value.status)
            h.api.failure = null; advanceTimeBy(10_001); runCurrent()
            assertEquals(ShiftStatus.RUNNING, h.shift.state.value.status); assertEquals(1, h.uploads())
            h.shift.stop(); runCurrent()
        }
    }
    @Test fun receiptExpiresAtItsOriginalTimeDuringAnOutageAndThenReleasesTheProvider() = runTest {
        val h = harness()
        try {
            h.start(); h.sample()
            h.api.failure = Failure.NETWORK
            advanceTimeBy(29_000); runCurrent()
            assertNotNull("valid until the original expiry", h.shift.location.state.value.receipt)
            advanceTimeBy(3_000); runCurrent()
            assertNull(h.shift.location.state.value.receipt)
            assertEquals(0, h.source.listeners); assertEquals(ShiftStatus.NETWORK, h.shift.state.value.status)
            assertEquals(1, h.uploads())
        } finally { h.shift.stop(); runCurrent() }
    }
    @Test fun denialOrSignOutDuringAnOutageDropsTheReceiptImmediately() = runTest {
        for (denial in listOf(Failure.FORBIDDEN, Failure.NOT_FOUND)) {
            val h = harness()
            h.start(); h.sample()
            h.api.failure = Failure.NETWORK
            advanceTimeBy(10_001); runCurrent(); assertNotNull(h.shift.location.state.value.receipt)
            h.api.failure = denial
            h.shift.coordinator.requestRefresh(manual = true); runCurrent()
            assertNull(denial.name, h.shift.location.state.value.receipt)
            assertEquals(0, h.source.listeners)
            h.shift.stop(); runCurrent()
        }
        val h = harness()
        h.start(); h.sample()
        h.api.failure = Failure.NETWORK
        advanceTimeBy(10_001); runCurrent()
        h.api.failure = null
        h.repo.auth.logout(); runCurrent()
        assertNull(h.shift.location.state.value.receipt); assertEquals(0, h.source.listeners)
        assertEquals(ShiftStatus.SESSION_INVALID, h.shift.state.value.status)
    }
    @Test fun credentialRefreshKeepsProviderWithinLeaseButBlocksUploadsUntilFreshReads() = runTest {
        val h = harness(); h.start(); h.sample(); assertEquals(1, h.uploads())
        val refresh = CompletableDeferred<Unit>(); val reads = CompletableDeferred<Unit>()
        var rejectOnce = true
        h.api.onRefresh = { refresh.await() }
        h.api.onRequest = {
            if (it.method == "GET" && it.path.endsWith("/readiness") && rejectOnce) {
                rejectOnce = false; throw eu.taxido.mobile.core.network.AuthException(Failure.UNAUTHORIZED)
            }
            if (it.path.endsWith("/readiness") && !rejectOnce) reads.await()
        }
        try {
            advanceTimeBy(10_001); runCurrent()
            assertEquals(SessionStatus.REFRESHING, h.repo.auth.state.value.status)
            assertEquals(1, h.source.listeners); assertNull(h.shift.location.state.value.receipt)
            h.sample(); assertEquals(1, h.uploads())
            refresh.complete(Unit); runCurrent()
            assertEquals(SessionStatus.AUTHENTICATED, h.repo.auth.state.value.status)
            h.sample(); assertEquals(1, h.uploads()); assertEquals(1, h.source.listeners)
            reads.complete(Unit); runCurrent()
            advanceTimeBy(5_001); runCurrent()
            assertEquals(ShiftStatus.RUNNING, h.shift.state.value.status)
            assertEquals(1, h.uploads()) // No queued sample from the unverified session.
            h.sample(); assertEquals(2, h.uploads())
            assertEquals(LocationStatus.CONFIRMED, h.shift.location.state.value.status)
            assertEquals(1, h.source.starts); assertEquals(1, h.source.maximum)
        } finally { refresh.complete(Unit); reads.complete(Unit); h.shift.stop() }
    }
    @Test fun stalledCredentialRefreshCannotKeepProviderBeyondExistingLease() = runTest {
        val h = harness(); h.start()
        val refresh = CompletableDeferred<Unit>(); var rejectOnce = true
        h.api.onRefresh = { refresh.await() }
        h.api.onRequest = {
            if (it.path.endsWith("/readiness") && rejectOnce) {
                rejectOnce = false; throw eu.taxido.mobile.core.network.AuthException(Failure.UNAUTHORIZED)
            }
        }
        try {
            advanceTimeBy(10_001); runCurrent(); assertEquals(1, h.source.listeners)
            advanceTimeBy(5_001); runCurrent()
            assertEquals(0, h.source.listeners); h.sample(); assertEquals(0, h.uploads())
            assertNull(h.shift.location.state.value.receipt)
        } finally { refresh.complete(Unit); runCurrent(); h.shift.stop() }
    }
    @Test fun permissionRevokeCancelsInflightAndStopsService() = runTest {
        val h = harness(); h.start(); var cancelled = false
        h.api.onMutation = { try { awaitCancellation() } finally { cancelled = true } }
        h.sample(); assertEquals(LocationStatus.UPLOADING, h.shift.location.state.value.status)
        h.problem = LocationStatus.DENIED; advanceTimeBy(1_001); runCurrent()
        assertTrue(cancelled); assertEquals(0, h.source.listeners); assertFalse(h.shift.state.value.active)
    }
    @Test fun logoutAndAccountSwitchCannotUploadOrResurrectConsent() = runTest {
        val h = harness(); h.start(); h.repo.auth.logout(); runCurrent()
        assertEquals(ShiftStatus.SESSION_INVALID, h.shift.state.value.status); assertEquals(0, h.source.listeners)
        h.repo.auth.login("synthetic@example.test", "synthetic"); runCurrent(); h.sample()
        assertEquals(0, h.uploads()); assertFalse(h.shift.location.state.value.consent)
    }
    @Test fun identityRevocationAndEpochMismatchFailClosed() = runTest {
        val h = harness(); h.start(); h.api.identity = h.api.identity.copy(roles = emptySet())
        h.api.readinessProfileFailure = Failure.FORBIDDEN
        advanceTimeBy(10_001); runCurrent()
        assertEquals(ShiftStatus.SESSION_INVALID, h.shift.state.value.status); assertEquals(0, h.source.listeners)
        assertEquals(SessionStatus.SESSION_EXPIRED, h.repo.auth.state.value.status)
    }
    @Test fun suspensionOfflineAndPendingCommandStopAtReadBoundary() = runTest {
        for (mode in 0..2) {
            val h = harness(); h.start()
            when (mode) {
                0 -> h.api.profile = f.profile.replace("APPROVED", "SUSPENDED")
                1 -> h.api.profile = f.profile.replace("\"online\":true", "\"online\":false")
                else -> h.store.value = f.intent()
            }
            advanceTimeBy(10_001); runCurrent(); assertFalse(h.shift.state.value.active); assertEquals(0, h.source.listeners)
        }
    }
    @Test fun unconfirmedRideCommandPausesUploadsAndResumesWithoutANewActivation() = runTest {
        for (operation in DriverOperation.entries.filter { it.isLifecycle }) {
            val h = harness(); h.start()
            h.store.value = f.intent(operation)
            advanceTimeBy(10_001); runCurrent()
            assertTrue("$operation", h.shift.state.value.active)
            assertEquals("$operation", 0, h.source.listeners)
            h.store.value = null
            advanceTimeBy(60_000); runCurrent()
            assertEquals("$operation", ShiftStatus.RUNNING, h.shift.state.value.status)
            assertEquals("$operation", 1, h.source.listeners); assertEquals(1, h.source.maximum)
            h.shift.stop()
        }
    }
    @Test fun restartWithAnUnconfirmedRideCommandSharesTheRideTheServerStillReports() = runTest {
        for (operation in DriverOperation.entries.filter { it.isLifecycle }) {
            val (repo, api) = f.repository(); api.hasActive = true
            val h = Harness(this, repo, api, rideEnabled = true); h.store.value = f.intent(operation); runCurrent()
            h.ui(h.ready.copy(active = DriverJson.active(f.active, f.driver), pending = h.store.value))
            assertTrue("$operation", h.shift.requestStart(true, true)); assertTrue(h.shift.activate()); runCurrent()
            assertEquals("$operation", ShiftStatus.RUNNING, h.shift.state.value.status)
            assertEquals("$operation", 1, h.source.listeners)
            advanceTimeBy(10_001); runCurrent(); h.sample(); advanceTimeBy(1_001); runCurrent()
            assertTrue("$operation", h.uploads() > 0)
            h.shift.stop()
        }
    }
    @Test fun rideIsSharedWhileItsUnconfirmedCommandIsBeingRechecked() = runTest {
        val (repo, api) = f.repository(); api.hasActive = true
        val h = Harness(this, repo, api, rideEnabled = true); h.store.value = f.intent(DriverOperation.COMPLETE); runCurrent()
        val release = CompletableDeferred<Unit>()
        api.onRequest = { if (it.path.endsWith("/drivers/me")) release.await() }
        val recheck = backgroundScope.launch { h.commands.restore(repo) }; runCurrent()
        h.ui(h.ready.copy(active = DriverJson.active(f.active, f.driver), pending = h.store.value))
        assertTrue(h.shift.requestStart(true, true)); assertTrue(h.shift.activate()); runCurrent()
        assertTrue(recheck.isActive)
        assertEquals(ShiftStatus.RUNNING, h.shift.state.value.status); assertEquals(1, h.source.listeners)
        release.complete(Unit); h.shift.stop()
    }
    @Test fun activeRideWithoutCustomerOptInPausesDispatchAndCompletionRestoresShift() = runTest {
        val h = harness(); h.start(); h.api.hasActive = true
        advanceTimeBy(10_001); runCurrent(); assertEquals(ShiftStatus.RUNNING, h.shift.state.value.status)
        assertEquals(0, h.source.listeners); assertFalse(h.shift.location.state.value.consent)
        h.api.hasActive = false; h.ui(); advanceTimeBy(10_001); runCurrent()
        assertEquals(1, h.source.listeners); assertTrue(h.shift.location.state.value.consent); assertFalse(h.shift.activate())
        assertEquals(1, h.source.maximum); h.shift.stop()
    }
    @Test fun upload401RefreshDoesNotReplayAndRequiresFreshReadsBeforeNextFix() = runTest {
        val h = harness(); h.start()
        val release = CompletableDeferred<Unit>()
        h.api.onRequest = { if (it.path.endsWith("/readiness")) release.await() }
        h.api.mutateFailure = Failure.UNAUTHORIZED; h.sample()
        assertEquals(1, h.uploads()); assertEquals(1, h.source.listeners)
        assertTrue(h.shift.state.value.active); assertNull(h.shift.location.state.value.receipt)
        assertEquals(SessionStatus.AUTHENTICATED, h.repo.auth.state.value.status)
        h.api.mutateFailure = null
        advanceTimeBy(5_001); runCurrent(); h.sample(); assertEquals(1, h.uploads())
        release.complete(Unit); runCurrent()
        advanceTimeBy(5_000); runCurrent(); assertEquals(1, h.uploads())
        h.sample(); assertEquals(2, h.uploads()); assertEquals(LocationStatus.CONFIRMED, h.shift.location.state.value.status)
        assertEquals(1, h.source.starts); assertEquals(1, h.source.maximum); h.shift.stop()
    }
    @Test fun upload403StillStopsServiceAndClearsConsent() = runTest {
        val h = harness(); h.start(); h.api.mutateFailure = Failure.FORBIDDEN; h.sample(); runCurrent()
        assertEquals(1, h.uploads()); assertEquals(0, h.source.listeners)
        assertFalse(h.shift.state.value.active); assertFalse(h.shift.location.state.value.consent)
        assertNull(h.shift.location.state.value.receipt)
    }
    @Test fun bufferedPutThatAgesInTransitDoesNotStopAdaptiveOnlineShift() = runTest {
        val (repo, api) = f.repository()
        val h = Harness(this, repo, api, adaptiveGps = true)
        h.start()
        h.sample()
        assertEquals(1, h.uploads())
        runCurrent()
        advanceTimeBy(1_000)
        val buffered = h.fix()
        var stops = 0
        h.shift.onStop = { stops++ }
        MockWebServer().use { server ->
            server.start()
            val transport = MobileHttpApi(server.url("/").toString(), true)
            api.responseFor = { call ->
                if (call.method != "PUT" || h.uploads() != 2) null
                else {
                    delay(23_000)
                    val observed = Instant.parse(Json.parseToJsonElement(call.body!!).jsonObject.getValue("observedAt").jsonPrimitive.content)
                    assertEquals(buffered.observedAt, observed)
                    assertEquals(Duration.ofSeconds(30), Duration.between(observed, h.clock.now()))
                    server.enqueue(MockResponse.Builder().code(422).addHeader("Content-Type", "application/json")
                        .body("""{"status":422,"code":"LOCATION_STALE","message":"Location is too old."}""").build())
                    runBlocking { transport.request("PUT", call.path, call.body, "a".repeat(43), repo.epoch) }
                }
            }
            try {
                h.sample(buffered)
                advanceTimeBy(7_000); runCurrent()
                assertEquals(2, h.uploads())
                advanceTimeBy(23_000); runCurrent()
                assertEquals(1, server.requestCount)
                assertEquals(ShiftStatus.RUNNING, h.shift.state.value.status)
                assertTrue(h.shift.location.state.value.consent)
                assertEquals(0, stops)
                assertNull(h.shift.location.state.value.receipt)
                advanceTimeBy(9_000)
                val fresh = h.fix()
                h.sample(fresh)
                assertEquals(2, h.uploads())
                advanceTimeBy(1_000); runCurrent()
                assertEquals(3, h.uploads())
                assertEquals(fresh.observedAt, h.shift.location.state.value.receipt?.observedAt)
                assertEquals(1, h.source.starts)
            } finally { h.shift.stop() }
        }
    }

    @Test fun adaptiveAuthorizationAndUnrelatedValidationRejectionsStillStopTheShift() = runTest {
        for (failure in listOf(Failure.FORBIDDEN, Failure.CONFLICT, Failure.UNPROCESSABLE)) {
            val (repo, api) = f.repository()
            val h = Harness(this, repo, api, adaptiveGps = true)
            h.start()
            h.api.mutateFailure = failure
            h.sample()
            assertEquals(failure.name, ShiftStatus.SERVICE_INTERRUPTED, h.shift.state.value.status)
            assertFalse(h.shift.location.state.value.consent)
            assertNull(h.shift.location.state.value.receipt)
            assertEquals(0, h.source.listeners)
        }
    }

    @Test fun delayedFixFromWarmReadinessRecoveryCannotUploadAfterConcurrentReadsComplete() = runTest {
        val (repo, api) = f.repository()
        val h = Harness(this, repo, api, adaptiveGps = true)
        h.start(); h.sample()
        val rotation = CompletableDeferred<Unit>()
        val readiness = CompletableDeferred<Unit>()
        var rejectOnce = true
        api.onRefresh = { rotation.await() }
        api.onRequest = {
            if (it.path.endsWith("/readiness")) {
                if (rejectOnce) {
                    rejectOnce = false
                    throw AuthException(Failure.UNAUTHORIZED)
                }
                readiness.await()
            }
        }
        try {
            advanceTimeBy(10_001); runCurrent()
            assertEquals(SessionStatus.REFRESHING, repo.auth.state.value.status)
            rotation.complete(Unit); runCurrent()
            val concurrentRead = async { h.shift.coordinator.revalidate() }
            advanceTimeBy(1_000); runCurrent()
            assertFalse(concurrentRead.isCompleted)
            assertEquals(ShiftStatus.NETWORK, h.shift.state.value.status)
            assertEquals(1, h.source.listeners)
            val fixDuringRecovery = h.fix()
            advanceTimeBy(1_000)
            readiness.complete(Unit); runCurrent()
            concurrentRead.await()
            assertEquals(ShiftStatus.RUNNING, h.shift.state.value.status)
            h.sample(fixDuringRecovery)
            assertEquals(1, h.uploads())
            advanceTimeBy(1)
            h.sample()
            assertEquals(2, h.uploads())
            assertEquals(1, h.source.starts)
            assertEquals(1, h.source.maximum)
        } finally { rotation.complete(Unit); readiness.complete(Unit); h.shift.stop() }
    }
    @Test fun stopDoesNotSendOfflineMutationAndNextSampleCannotUpload() = runTest {
        val h = harness(); h.start(); h.sample(); h.shift.stop(); runCurrent(); h.sample()
        assertEquals(1, h.uploads()); assertTrue(h.api.calls.none { it.method == "PATCH" || it.method == "POST" })
        assertNull(h.shift.location.state.value.receipt)
    }
    @Test fun immediateMainDispatcherDoesNotMistakeConsentTransitionForStop() = runTest {
        val (repo, api) = f.repository(); val h = Harness(this, repo, api, immediate = true)
        h.start(); assertEquals(ShiftStatus.RUNNING, h.shift.state.value.status)
        assertEquals(1, h.source.listeners); h.shift.stop(); assertEquals(0, h.source.listeners)
    }
    @Test fun immediatePreflightRejectionCancelsAllServiceReads() = runTest {
        val (repo, api) = f.repository(); val h = Harness(this, repo, api, immediate = true)
        api.hasActive = true; h.ui(); assertTrue(h.shift.requestStart(true)); assertTrue(h.shift.activate()); runCurrent()
        assertEquals(ShiftStatus.RUNNING, h.shift.state.value.status)
        val reads = api.calls.size; advanceTimeBy(10_001); runCurrent(); assertTrue(api.calls.size > reads)
        assertEquals(0, h.source.listeners); assertEquals(0, h.uploads()); h.shift.stop()
    }
    @Test fun backgroundRaceBetweenTicketAndActivationCannotCollect() = runTest {
        val h = harness(); runCurrent(); h.ui(); assertTrue(h.shift.requestStart(true))
        h.ui(visible = false); assertFalse(h.shift.activate()); runCurrent()
        assertFalse(h.shift.state.value.active); assertEquals(0, h.source.maximum)
    }
    @Test fun readLeaseExpiresWhileServerReadIsStalled() = runTest {
        val h = harness(); h.start()
        h.api.onRequest = { if (it.method == "GET") awaitCancellation() }
        advanceTimeBy(15_001); runCurrent()
        assertEquals(ShiftStatus.NETWORK, h.shift.state.value.status); assertEquals(0, h.source.listeners)
        advanceTimeBy(4_000); runCurrent(); assertEquals(0, h.uploads()); h.shift.stop()
    }
    @Test fun dozeDelayedWatchdogCannotUploadAfterLeaseExpiry() = runTest {
        val h = harness(); h.start()
        h.clockOffsetMillis = 16_000 // Monotonic clock advances while coroutine timers remain suspended.
        h.sample()
        assertEquals(0, h.uploads()); assertEquals(LocationStatus.NOT_READY, h.shift.location.state.value.status)
        h.shift.stop()
    }

    @Test fun sixSecondReadinessResponseRestoresTheSameShiftAfterLeaseExpiry() = runTest {
        val (repo, api) = f.repository()
        val h = Harness(this, repo, api, rideEnabled = true, grantEnabled = true, revalidationMillis = 10_000)
        val starts = mutableListOf<Long>()
        var stops = 0
        h.shift.onStop = { stops++ }
        api.onRequest = {
            if (it.path.endsWith("/readiness")) {
                starts += currentTime
                if (starts.size == 2) delay(6_000)
            }
        }
        try {
            h.start()
            val first = requireNotNull(h.shift.coordinator.gpsAuthority())
            h.sample()
            assertEquals(1, h.uploads())
            assertTrue(h.shift.canAcceptOffer())
            advanceTimeBy(14_999)
            runCurrent()
            assertNotNull(h.shift.coordinator.gpsAuthority())
            assertEquals(listOf(0L, 10_000L), starts)

            advanceTimeBy(1)
            runCurrent()
            assertEquals(ShiftStatus.NETWORK, h.shift.state.value.status)
            assertNull(h.shift.coordinator.gpsAuthority())
            assertFalse(h.shift.canAcceptOffer())
            val gapFix = h.fix()
            h.sample(gapFix)
            assertEquals(1, h.uploads())

            advanceTimeBy(1_000)
            runCurrent()
            assertEquals(first.startedNanos + 10_000_000_000L,
                requireNotNull(h.shift.coordinator.gpsAuthority()).startedNanos)
            assertEquals(ShiftStatus.RUNNING, h.shift.state.value.status)
            assertFalse(h.shift.canAcceptOffer())
            h.sample(gapFix)
            assertEquals(1, h.uploads())
            val freshFix = h.fix()
            h.sample(freshFix)
            assertEquals(2, h.uploads())
            assertEquals(freshFix.observedAt, h.shift.location.state.value.receipt?.observedAt)
            assertTrue(h.shift.canAcceptOffer())
            assertEquals(1, h.source.maximum)
            assertEquals(0, stops)
            assertTrue(api.calls.none { it.method == "POST" || it.method == "PATCH" })
        } finally { h.shift.stop(); runCurrent() }
    }

    @Test fun externalActiveRideAlsoErasesForegroundConsentBeforeCompletion() = runTest {
        val h = harness(); runCurrent(); h.ui(); h.shift.consentUi(true); runCurrent()
        assertEquals(1, h.source.listeners)
        h.ui(h.ready.copy(active = DriverJson.active(f.active, f.driver))); runCurrent()
        assertEquals(0, h.source.listeners); assertFalse(h.shift.location.state.value.consent)
        h.ui(); runCurrent(); assertEquals(0, h.source.listeners)
    }
}
