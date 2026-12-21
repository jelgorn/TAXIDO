package eu.taxido.customer

import eu.taxido.customer.core.network.AuthException
import eu.taxido.customer.core.network.Failure
import eu.taxido.customer.feature.rideoptions.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RideOptionsClientTest {
    private class FakeTransport(val respond: suspend (String) -> String) : RideOptionsTransport {
        val bodies = mutableListOf<String>()
        override suspend fun rideOptions(body: String): String { bodies += body; return respond(body) }
    }
    private val request = RideOptionsRequest(ridePickup, rideDropoff)
    private fun failed(result: RideOptionsResult) = (result as RideOptionsResult.Failed)

    @Test fun oneCallReturnsFourEstimatesAndStampsArrivalTime() = runTest {
        val transport = FakeTransport { rideOptionsBody() }
        val client = RideOptionsClient(transport, now = { rideNow.plusSeconds(2) })
        val loaded = client.estimate(request) as RideOptionsResult.Loaded
        assertEquals(1, transport.bodies.size)
        assertEquals(4, loaded.snapshot.estimate.options.size)
        assertEquals(rideNow.plusSeconds(2), loaded.snapshot.receivedAt)
        assertEquals(rideNow.plusSeconds(90), loaded.snapshot.validUntil)
        assertEquals(request.json(), transport.bodies.single())
    }

    @Test fun neverRetriesAFailedRequest() = runTest {
        val transport = FakeTransport { throw AuthException(Failure.UNAVAILABLE) }
        assertEquals(RideOptionsFailure.SERVER_UNAVAILABLE, failed(RideOptionsClient(transport).estimate(request)).failure)
        assertEquals(1, transport.bodies.size)
    }

    @Test fun invalidResponseIsReportedNotGuessed() = runTest {
        for (body in listOf("{}", "garbage", rideOptionsBody(guaranteed = "true"))) {
            val client = RideOptionsClient(FakeTransport { body })
            assertEquals(RideOptionsFailure.INVALID_RESPONSE, failed(client.estimate(request)).failure)
        }
    }

    @Test fun transportFailuresMapToDistinctPresentationFailures() = runTest {
        suspend fun map(error: AuthException) = failed(runTestResult(error)).failure
        assertEquals(RideOptionsFailure.OFFLINE, map(AuthException(Failure.NETWORK)))
        assertEquals(RideOptionsFailure.RATE_LIMITED, map(AuthException(Failure.RATE_LIMITED, retryAfterMillis = 5000)))
        assertEquals(RideOptionsFailure.RATE_LIMITED, map(AuthException(Failure.RATE_LIMITED, "PUBLIC_BUDGET_EXHAUSTED")))
        assertEquals(RideOptionsFailure.ESTIMATES_DISABLED, map(AuthException(Failure.UNAVAILABLE, "PUBLIC_ESTIMATES_DISABLED")))
        assertEquals(RideOptionsFailure.SERVER_UNAVAILABLE, map(AuthException(Failure.UNAVAILABLE)))
        assertEquals(RideOptionsFailure.ROUTE_NOT_FOUND, map(AuthException(Failure.UNPROCESSABLE, "ROUTE_NOT_FOUND")))
        assertEquals(RideOptionsFailure.OUTSIDE_COVERAGE, map(AuthException(Failure.UNPROCESSABLE, "ROUTING_OUTSIDE_COVERAGE")))
        assertEquals(RideOptionsFailure.POINT_SOURCE_UNSUPPORTED, map(AuthException(Failure.UNPROCESSABLE, "ROUTE_POINT_SOURCE_UNSUPPORTED")))
        assertEquals(RideOptionsFailure.REJECTED, map(AuthException(Failure.BAD_REQUEST, "INVALID_REQUEST")))
        assertEquals(RideOptionsFailure.INVALID_RESPONSE, map(AuthException(Failure.PROTOCOL)))
        assertEquals(RideOptionsFailure.SERVER_UNAVAILABLE, map(AuthException(Failure.FORBIDDEN)))
        assertEquals(5000L, failed(runTestResult(AuthException(Failure.RATE_LIMITED, retryAfterMillis = 5000))).retryAfterMillis)
    }
    private suspend fun runTestResult(error: AuthException) = RideOptionsClient(FakeTransport { throw error }).estimate(request)

    @Test fun hungCallBecomesTimeoutWithoutRetry() = runTest {
        val transport = FakeTransport { awaitCancellation() }
        val client = RideOptionsClient(transport, timeoutMillis = 1_000)
        val result = async { client.estimate(request) }
        runCurrent(); advanceTimeBy(999); runCurrent()
        assertTrue(result.isActive)
        advanceTimeBy(2); runCurrent()
        assertEquals(RideOptionsFailure.TIMEOUT, failed(result.await()).failure)
        assertEquals(1, transport.bodies.size)
    }

    @Test fun cancellationPropagatesAndIsNeverReportedAsFailure() = runTest {
        val started = CompletableDeferred<Unit>()
        var transportCancelled = false
        val transport = FakeTransport {
            started.complete(Unit)
            try { awaitCancellation() } catch (e: CancellationException) { transportCancelled = true; throw e }
        }
        var outcome: RideOptionsResult? = null
        val job = launch { outcome = RideOptionsClient(transport).estimate(request) }
        runCurrent(); assertTrue(started.isCompleted)
        job.cancel(); job.join()
        assertTrue(job.isCancelled); assertTrue(transportCancelled); assertNull(outcome)
    }

    @Test fun zeroTimeoutIsRefused() {
        try { RideOptionsClient(FakeTransport { "" }, timeoutMillis = 0); fail("Accepted") } catch (_: IllegalArgumentException) { }
    }
}
