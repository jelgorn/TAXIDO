package eu.taxido.mobile

import eu.taxido.mobile.core.location.*
import eu.taxido.mobile.core.auth.SessionStatus
import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.offers.DriverCommands
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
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
        grantEnabled: Boolean = false) {
        val source = Source()
        val store = DriverFixtures.Store()
        var problem: LocationStatus? = null
        var clockOffsetMillis = 0L
        val clock = object : LocationClock {
            override fun now() = DriverFixtures.time.plusMillis(test.testScheduler.currentTime + clockOffsetMillis)
            override fun elapsedNanos() = 100_000_000_000L + (test.testScheduler.currentTime + clockOffsetMillis) * 1_000_000L
        }
        val shift = DriverShift(repo, source, clock, DriverCommands(store, StandardTestDispatcher(test.testScheduler)),
            if (immediate) CoroutineScope(test.backgroundScope.coroutineContext + UnconfinedTestDispatcher(test.testScheduler)) else test.backgroundScope,
            { problem }, rideTrackingEnabled = rideEnabled, trackingGrantEnabled = grantEnabled)
        val ready = DriverState(profile = DriverJson.driver(DriverFixtures.profile, DriverFixtures.account),
            vehicle = DriverJson.vehicle(DriverFixtures.car), assignments = DriverJson.vehicles(DriverFixtures.assignments), fresh = true)
        fun ui(value: DriverState = ready, visible: Boolean = true, permission: Boolean = true, approximate: Boolean = false) =
            shift.configureUi(value, visible, permission, approximate)
        suspend fun start() { ui(); assertTrue(shift.requestStart(true)); assertTrue(shift.activate()); test.runCurrent() }
        suspend fun sample() {
            source.events.emit(LocationEvent.Sample(LocationSample(48.0, 17.0, 15.0, clock.now(), clock.elapsedNanos())))
            test.runCurrent()
        }
        fun uploads() = api.calls.count { it.method == "PUT" }
    }
    private suspend fun TestScope.harness(): Harness {
        val (repo, api) = f.repository(); return Harness(this, repo, api)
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
        assertTrue(api.calls.filter { it.method == "GET" }.all { it.path.endsWith("/readiness") })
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
    @Test fun explicitShiftWaitsForAssignmentAndStopPreventsAnotherGrant() = runTest {
        val (repo, api) = f.repository()
        val h = Harness(this, repo, api, rideEnabled = true, grantEnabled = true)
        val ticket = java.util.UUID.randomUUID()
        api.responseFor = { call ->
            when {
                call.path.endsWith("/tracking-grant") -> """{"ticket":"$ticket"}"""
                call.path.endsWith("/tracking-grant/confirm") -> {
                    val now = h.clock.now()
                    """{"serverNow":"$now","expiresAt":"${now.plusSeconds(45)}","renewAfter":"${now.plusSeconds(15)}"}"""
                }
                call.path.endsWith("/tracking-grant/revoke") -> ""
                else -> null
            }
        }
        runCurrent(); h.ui()
        assertTrue(h.shift.requestStart(true, true)); assertTrue(h.shift.activate()); runCurrent()
        assertTrue(api.calls.none { it.path.contains("/tracking-grant") })
        api.hasActive = true
        h.shift.observeActive(h.ready.profile, DriverJson.active(f.active, f.driver))
        advanceTimeBy(10_002); runCurrent()
        assertEquals(TrackingPurpose.ACTIVE_RIDE, h.shift.purpose)
        assertEquals(1, api.calls.count { it.path.endsWith("/tracking-grant/confirm") })
        h.shift.stop(); runCurrent()
        assertEquals(1, api.calls.count { it.path.endsWith("/tracking-grant/revoke") })
        api.activeBody = RideFixtures.ride(booking = java.util.UUID.randomUUID())
        h.shift.observeActive(h.ready.profile, DriverJson.active(api.activeBody, f.driver))
        advanceTimeBy(20_001); runCurrent()
        assertEquals(1, api.calls.count { it.path.endsWith("/tracking-grant") })
        assertEquals(0, h.source.listeners)
    }


    @Test fun replacementBookingDoesNotInheritTheFirstGrantConsent() = runTest {
        val (repo, api) = f.repository()
        val h = Harness(this, repo, api, rideEnabled = true, grantEnabled = true)
        val firstTicket = java.util.UUID.randomUUID()
        api.responseFor = { call ->
            when {
                call.path.endsWith("/tracking-grant") -> """{"ticket":"$firstTicket"}"""
                call.path.endsWith("/tracking-grant/confirm") -> {
                    val now = h.clock.now()
                    """{"serverNow":"%s","expiresAt":"%s","renewAfter":"%s"}""".format(now, now.plusSeconds(45), now.plusSeconds(15))
                }
                call.path.endsWith("/tracking-grant/revoke") -> ""
                else -> null
            }
        }
        try {
            runCurrent(); h.ui()
            assertTrue(h.shift.requestStart(true, true)); assertTrue(h.shift.activate()); runCurrent()
            api.hasActive = true
            val original = DriverJson.active(f.active, f.driver)
            h.shift.observeActive(h.ready.profile, original)
            advanceTimeBy(10_002); runCurrent()
            assertTrue(api.calls.any { it.path.contains("/" + original.bookingId + "/tracking-grant/confirm") })

            val replacement = java.util.UUID.randomUUID()
            api.activeBody = RideFixtures.ride(booking = replacement)
            h.shift.observeActive(h.ready.profile, DriverJson.active(api.activeBody, f.driver))
            advanceTimeBy(10_002); runCurrent()
            assertFalse("Replacement ride requires a fresh explicit sharing action",
                api.calls.any { it.path.contains("/$replacement/tracking-grant") })
        } finally { h.shift.stop(); runCurrent() }
    }


    private suspend fun TestScope.sharingShift(): Harness {
        val (repo, api) = f.repository()
        val h = Harness(this, repo, api, rideEnabled = true, grantEnabled = true)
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
        assertTrue(h.shift.requestStart(true, true)); assertTrue(h.shift.activate()); runCurrent()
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

    @Test fun repeatedReadKeepsConsentButTerminalAndReturningToTheFirstBookingDoNot() = runTest {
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
            h.confirmBooking(null)
            assertEquals(1, h.revokes(first))
            assertEquals(TrackingPurpose.DISPATCH, h.shift.purpose)
            h.confirmBooking(next)
            assertEquals(0, h.grants(next))
            h.confirmBooking(first)
            assertEquals(1, h.grants(first))
            assertFalse(h.shift.location.rideState.value.active)
            assertTrue(h.shift.state.value.active)
            assertEquals(0, stops)
        } finally { h.shift.stop(); runCurrent() }
    }

    @Test fun freshConsentForReplacementStartsOnlyThatRideAndKeepsTheShift() = runTest {
        val h = sharingShift()
        val first = UUID.randomUUID()
        val next = UUID.randomUUID()
        var stops = 0
        h.shift.onStop = { stops++ }
        try {
            h.confirmBooking(first)
            h.confirmBooking(next)
            assertEquals(1, h.revokes(first))
            h.confirmBooking(first)
            assertEquals(1, h.grants(first))
            h.confirmBooking(next)
            assertEquals(0, h.grants(next))
            assertTrue(h.shift.requestRideStart(true, true, next))
            runCurrent()
            assertEquals(1, h.grants(next))
            assertTrue(h.shift.location.rideState.value.active)
            assertEquals(ShiftStatus.RUNNING, h.shift.state.value.status)
            assertEquals(1, h.source.maximum)
            assertEquals(0, stops)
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
                    "tracking-grant/renew" -> { advanceTimeBy(16_000); runCurrent() }
                    "location" -> { advanceTimeBy(1); runCurrent(); h.sample() }
                }
                assertTrue(operation, sent.isCompleted)
                h.confirmBooking(next)
                assertFalse(operation, h.shift.location.rideState.value.active)
                assertEquals(operation, 1, h.revokes(first))
                assertEquals(operation, 0, h.grants(next))
                assertTrue(h.shift.requestRideStart(true, true, next))
                runCurrent()
                assertEquals("Pending $operation still holds the shared pipeline", 0, h.grants(next))
                response.complete(Unit); runCurrent()
                assertEquals(operation, 1, h.grants(next))
                assertTrue(h.shift.location.rideState.value.active)
                assertNull(h.shift.location.rideState.value.receipt)
                assertEquals(0, h.shift.location.counters.acceptedUploads)
                assertEquals(1, h.source.maximum)
            } finally { response.complete(Unit); h.shift.stop(); runCurrent() }
        }
    }

    @Test fun sessionRotationDisarmsUnboundAndBookingConsentAndLogoutCannotRestoreEither() = runTest {
        for (assigned in listOf(false, true)) {
            val h = sharingShift()
            val booking = UUID.randomUUID()
            try {
                if (assigned) h.confirmBooking(booking)
                var rejectOnce = true
                h.api.onRequest = {
                    if (rejectOnce && it.path.endsWith("/readiness")) {
                        rejectOnce = false
                        throw AuthException(Failure.UNAUTHORIZED)
                    }
                }
                val revision = h.repo.auth.state.value.revision
                try {
                    h.confirmBooking(if (assigned) booking else null)
                    fail("Read started under the previous session must be stale")
                } catch (error: AuthException) {
                    assertEquals(Failure.STALE, error.failure)
                }
                assertTrue(h.repo.auth.state.value.revision > revision)
                h.confirmBooking(booking)
                assertEquals(if (assigned) 1 else 0, h.grants(booking))
                assertFalse(h.shift.location.rideState.value.active)
                assertTrue(h.shift.state.value.active)
                h.repo.auth.logout(); runCurrent()
                assertEquals(ShiftStatus.SESSION_INVALID, h.shift.state.value.status)
                assertFalse(h.shift.activate())
                assertEquals(0, h.source.listeners)
            } finally { h.shift.stop(); runCurrent() }
        }
    }

    @Test fun freshShiftOwnerCannotRestoreBookingConsentFromTheSession() = runTest {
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
        val h = harness(); h.start(); h.sample(); assertEquals(1, h.uploads())
        h.api.failure = Failure.UNAVAILABLE
        advanceTimeBy(10_001); runCurrent(); assertEquals(ShiftStatus.NETWORK, h.shift.state.value.status)
        assertEquals(0, h.source.listeners); assertNull(h.shift.location.state.value.receipt)
        assertEquals(SessionStatus.AUTHENTICATED, h.repo.auth.state.value.status)
        h.api.failure = null; advanceTimeBy(10_001); runCurrent()
        assertEquals(ShiftStatus.RUNNING, h.shift.state.value.status); assertEquals(1, h.uploads()); h.shift.stop()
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
    @Test fun externalActiveRideAlsoErasesForegroundConsentBeforeCompletion() = runTest {
        val h = harness(); runCurrent(); h.ui(); h.shift.consentUi(true); runCurrent()
        assertEquals(1, h.source.listeners)
        h.ui(h.ready.copy(active = DriverJson.active(f.active, f.driver))); runCurrent()
        assertEquals(0, h.source.listeners); assertFalse(h.shift.location.state.value.consent)
        h.ui(); runCurrent(); assertEquals(0, h.source.listeners)
    }
}
