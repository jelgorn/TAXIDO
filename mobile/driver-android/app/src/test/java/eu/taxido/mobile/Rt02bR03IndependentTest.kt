package eu.taxido.mobile

import eu.taxido.mobile.core.location.*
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
class Rt02bR03IndependentTest {
    @Test fun stopDuringLateConfirmRenewOrPutCannotPublishOrGrantTheNextBooking() = runTest {
        for (operation in listOf("tracking-grant/confirm", "tracking-grant/renew", "location")) {
            val h = start()
            val a = UUID.randomUUID()
            val b = UUID.randomUUID()
            val blocked = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            h.api.onRequest = {
                if (it.path.endsWith("/$a/$operation")) {
                    blocked.complete(Unit)
                    withContext(NonCancellable) { release.await() }
                }
            }
            try {
                h.read(a)
                if (operation.endsWith("renew")) {
                    h.sample()
                    advanceTimeBy(16_001); runCurrent()
                } else if (operation == "location") h.sample()
                assertTrue(operation, blocked.isCompleted)
                val publishedBeforeStop = h.shift.location.counters.acceptedUploads

                h.shift.stop()
                h.shift.stop()
                h.read(b)
                assertFalse(h.shift.location.rideState.value.active)
                assertNull(h.shift.location.rideState.value.receipt)
                assertTrue(h.calls(a, "tracking-grant/revoke").isEmpty())
                assertTrue(h.calls(b, "tracking-grant").isEmpty())

                release.complete(Unit); runCurrent()
                assertEquals(h.calls(a, "tracking-grant/confirm").single().body,
                    h.calls(a, "tracking-grant/revoke").single().body)
                h.api.readinessProfileFailure = Failure.NETWORK
                try {
                    h.read(b)
                    fail("Expected a transient readiness failure")
                } catch (error: AuthException) { assertEquals(Failure.NETWORK, error.failure) }
                h.api.readinessProfileFailure = null
                h.read(b)
                assertFalse(h.shift.state.value.active)
                assertNull(h.shift.location.rideState.value.receipt)
                assertEquals(publishedBeforeStop, h.shift.location.counters.acceptedUploads)
                assertTrue(h.calls(b, "tracking-grant").isEmpty())

                h.read(null)
                h.sample()
                assertFalse("The stopped service cannot resume from readiness alone", h.api.calls.any {
                    it.method == "PUT" && it.path.endsWith("/me/location")
                })
            } finally { release.complete(Unit); h.shift.close(); runCurrent() }
        }
    }

    @Test fun unexpectedOfflineReadInvalidatesGrantBeforeTerminalAndCannotReactivate() = runTest {
        val h = start()
        val a = UUID.randomUUID()
        val b = UUID.randomUUID()
        try {
            h.read(a)
            h.read(a, online = false)
            advanceTimeBy(16_001); runCurrent()
            // FIX-03 supersedes OFFLINE continuation. The first OFFLINE read revokes A.
            assertTrue(h.calls(a, "tracking-grant/renew").isEmpty())
            assertEquals(h.calls(a, "tracking-grant/confirm").single().body,
                h.calls(a, "tracking-grant/revoke").single().body)
            assertFalse(h.shift.state.value.active)

            h.read(null, online = false)
            assertFalse(h.shift.state.value.active)
            assertEquals(1, h.calls(a, "tracking-grant/revoke").size)
            h.read(b, online = true)
            assertTrue(h.calls(b, "tracking-grant").isEmpty())
        } finally { h.shift.close(); runCurrent() }
    }

    @Test fun deniedReadinessWhileOnlineClosesTheSharingAuthority() = runTest {
        val h = start()
        val a = UUID.randomUUID()
        try {
            h.read(a)
            h.api.readinessProfileFailure = Failure.FORBIDDEN
            try {
                h.read(a)
                fail("Readiness should be denied")
            } catch (error: AuthException) { assertEquals(Failure.FORBIDDEN, error.failure) }
            runCurrent()
            assertFalse(h.shift.location.rideState.value.active)
            assertFalse(h.shift.state.value.active)
            h.api.readinessProfileFailure = null
            h.read(UUID.randomUUID())
            assertEquals(1, h.api.calls.count { it.path.endsWith("/tracking-grant") })
        } finally { h.shift.close(); runCurrent() }
    }

    @Test fun offlineAuthorityForACannotCrossAnUnobservedTerminalIntoAnotherBooking() = runTest {
        val h = start()
        val a = UUID.randomUUID()
        val b = UUID.randomUUID()
        try {
            h.read(a)
            h.read(a, online = false)
            // A ends remotely. Between polling reads, availability changes on the server
            // and B is assigned. No local action establishes a new operational session.
            h.read(b, online = false)
            assertEquals(1, h.calls(a, "tracking-grant/revoke").size)
            val prepares = h.calls(b, "tracking-grant").size
            val confirms = h.calls(b, "tracking-grant/confirm").size
            assertEquals("The retained offline service was only for A. Observed B prepare count / confirm count",
                0 to 0, prepares to confirms)
        } finally { h.shift.close(); runCurrent() }
    }

    @Test fun acceptFailureAndAnAcceptanceReceiptWithoutReadinessNeverPrepareAGrant() = runTest {
        val h = start()
        try {
            h.api.onRequest = {
                if (it.path.endsWith("/accept")) throw AuthException(Failure.CONFLICT)
            }
            try {
                h.repo.accept(DriverFixtures.intent())
                fail("Expected acceptance rejection")
            } catch (error: AuthException) { assertEquals(Failure.CONFLICT, error.failure) }
            h.read(null)
            assertTrue(h.api.calls.none { it.path.contains("/tracking-grant") })

            h.api.onRequest = null
            val receipt = h.repo.accept(DriverFixtures.intent())
            h.read(null)
            assertTrue(h.calls(receipt.bookingId, "tracking-grant").isEmpty())
            h.read(receipt.bookingId)
            h.read(receipt.bookingId)
            assertEquals(1, h.calls(receipt.bookingId, "tracking-grant/confirm").size)
        } finally { h.shift.close(); runCurrent() }
    }

    private suspend fun TestScope.start(): Harness {
        val (repo, api) = DriverFixtures.repository()
        val h = Harness(this, repo, api)
        runCurrent()
        h.shift.configureUi(DriverState(profile = DriverJson.driver(api.profile, DriverFixtures.account),
            vehicle = DriverJson.vehicle(api.readinessVehicle), fresh = true), true, true, false)
        check(h.shift.requestStart(true))
        check(h.shift.activate())
        runCurrent()
        check(h.shift.state.value.status == ShiftStatus.RUNNING)
        check(api.calls.none { it.path.contains("/tracking-grant") })
        return h
    }

    private class Harness(val test: TestScope, val repo: DriverRepository, val api: DriverFixtures.Api) {
        private val events = MutableSharedFlow<LocationEvent>(extraBufferCapacity = 1)
        private val clock = object : LocationClock {
            override fun now() = DriverFixtures.time.plusMillis(test.testScheduler.currentTime)
            override fun elapsedNanos() = 100_000_000_000 + test.testScheduler.currentTime * 1_000_000
        }
        val shift = DriverShift(repo, object : ForegroundLocationSource {
            override fun events(): Flow<LocationEvent> = events
        }, clock, DriverCommands(DriverFixtures.Store(), StandardTestDispatcher(test.testScheduler)), test.backgroundScope,
            rideTrackingEnabled = true, trackingGrantEnabled = true)

        init {
            api.responseFor = { call ->
                when (call.path.substringAfter("/tracking-grant", "other")) {
                    "" -> """{"ticket":"${UUID.randomUUID()}"}"""
                    "/confirm", "/renew" -> clock.now().let {
                        """{"serverNow":"$it","expiresAt":"${it.plusSeconds(45)}","renewAfter":"${it.plusSeconds(15)}"}"""
                    }
                    "/revoke" -> ""
                    else -> null
                }
            }
        }

        suspend fun read(booking: UUID?, online: Boolean = true) {
            api.profile = DriverFixtures.profile.replace("\"online\":true", "\"online\":$online")
            api.hasActive = booking != null
            if (booking != null) api.activeBody = RideFixtures.ride(booking = booking)
            shift.coordinator.refresh()
            test.runCurrent()
        }

        fun calls(booking: UUID, suffix: String) = api.calls.filter { it.path.endsWith("/$booking/$suffix") }

        suspend fun sample() {
            test.advanceTimeBy(1); test.runCurrent()
            events.emit(LocationEvent.Sample(LocationSample(48.1, 17.1, 5.0, clock.now(), clock.elapsedNanos())))
            test.runCurrent()
        }
    }
}
