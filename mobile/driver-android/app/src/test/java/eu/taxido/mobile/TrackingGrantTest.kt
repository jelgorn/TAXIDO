package eu.taxido.mobile

import eu.taxido.mobile.core.location.DriverLocationOwner
import eu.taxido.mobile.core.location.LocationEvent
import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.tracking.TrackingHarness
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TrackingGrantTest {
    private val ticket=UUID.fromString("23e4567e-e89b-12d3-a456-426614174050")
    private fun TrackingHarness.lease(seconds: Long=45) =
        """{"serverNow":"${clock.now()}","expiresAt":"${clock.now().plusSeconds(seconds)}","renewAfter":"${clock.now().plusSeconds(15)}"}"""

    @Test fun admissionWithdrawnBetweenPrepareAndConfirmRecoversAndConfirmsTheSameTicket() = runTest {
        val h=TrackingHarness(StandardTestDispatcher(testScheduler))
        var admitted=true
        var prepares=0
        var confirms=0
        var recoveries=0
        h.onGrant={operation,_->
            when (operation) {
                // A newer readiness read arrives while prepare is in flight.
                "" -> { prepares++; admitted=false; """{"ticket":"$ticket"}""" }
                "/confirm" -> { confirms++; h.lease() }
                "/revoke" -> ""
                else -> error("Unexpected grant operation")
            }
        }
        val owner=DriverLocationOwner(h.source,h.clock,h.repository(),backgroundScope,canUpload={ admitted },
            trackingGrantEnabled=true,recoverGrant={ recoveries++ })
        owner.activateRide(h.driver,h.booking) { true }
        runCurrent()
        assertEquals(0,confirms)
        assertEquals(1,recoveries)
        admitted=true
        owner.resumeRide(h.driver,h.booking) { true }
        runCurrent()
        assertEquals(1,prepares)
        assertEquals(1,confirms)
        h.emit(); runCurrent()
        assertEquals(1,h.puts)
        owner.close(); runCurrent()
    }

    @Test fun stoppingWhilePrepareIsInFlightNeverConfirmsTheTicket() = runTest {
        val h=TrackingHarness(StandardTestDispatcher(testScheduler))
        val response=CompletableDeferred<Unit>()
        h.onGrant={operation,_->
            assertEquals("",operation)
            withContext(NonCancellable) { response.await() }
            """{"ticket":"$ticket"}"""
        }
        val owner=DriverLocationOwner(h.source,h.clock,h.repository(),backgroundScope,trackingGrantEnabled=true)
        owner.activateRide(h.driver,h.booking) { true }
        runCurrent()
        owner.close()
        response.complete(Unit)
        runCurrent()
        assertEquals(0,h.starts)
        assertFalse(owner.rideState.value.active)
        assertFalse(h.paths.any { it.endsWith("/confirm") })
    }

    @Test fun stopRevokesPendingConfirmationAndFencesItsLateResponse() = runTest {
        val h=TrackingHarness(StandardTestDispatcher(testScheduler))
        val response=CompletableDeferred<Unit>()
        var revocations=0
        h.onGrant={operation,body->
            when (operation) {
                "" -> """{"ticket":"$ticket"}"""
                "/confirm" -> { withContext(NonCancellable) { response.await() }; h.lease() }
                "/revoke" -> {
                    assertEquals(ticket.toString(),body.getValue("ticket").jsonPrimitive.content)
                    revocations++
                    ""
                }
                else -> error("Unexpected grant operation")
            }
        }
        val owner=DriverLocationOwner(h.source,h.clock,h.repository(),backgroundScope,trackingGrantEnabled=true)
        owner.activateRide(h.driver,h.booking) { true }
        runCurrent()
        owner.close()
        runCurrent()
        assertFalse(owner.rideState.value.active)
        assertNull(owner.rideState.value.receipt)
        assertEquals(0,revocations)
        response.complete(Unit)
        runCurrent()
        assertEquals(1,revocations)
        assertEquals(0,h.starts)
        assertEquals(0,h.puts)
        assertNull(owner.rideState.value.receipt)
    }

    @Test fun phoneClockBehindTheServerWaitsForAFixObservedAfterTheGrant() = runTest {
        val h=TrackingHarness(StandardTestDispatcher(testScheduler))
        h.onGrant={operation,_->
            when (operation) {
                "" -> """{"ticket":"$ticket"}"""
                "/confirm" -> h.clock.now().plusSeconds(1).let {
                    """{"serverNow":"$it","expiresAt":"${it.plusSeconds(45)}","renewAfter":"${it.plusSeconds(15)}"}"""
                }
                "/revoke" -> ""
                else -> error("Unexpected grant operation")
            }
        }
        val owner=DriverLocationOwner(h.source,h.clock,h.repository(),backgroundScope,trackingGrantEnabled=true)
        owner.activateRide(h.driver,h.booking) { true }
        runCurrent()
        h.emit(); runCurrent()
        assertEquals(0,h.puts)
        assertTrue(owner.rideState.value.active)
        h.advance(1); h.emit(); runCurrent()
        assertEquals(1,h.puts)
        assertNotNull(owner.rideState.value.receipt)
        owner.close(); runCurrent()
    }

    @Test fun onlyFreshSamplesCarryTicketAndOfflineStopFencesOneInFlightRenewal() = runTest {
        val h=TrackingHarness(StandardTestDispatcher(testScheduler))
        val renewal=CompletableDeferred<Unit>()
        var attempts=0
        var revocations=0
        h.onGrant={operation,body->
            when (operation) {
                "" -> """{"ticket":"$ticket"}"""
                "/confirm" -> h.lease()
                "/renew" -> {
                    assertEquals(ticket.toString(),body.getValue("ticket").jsonPrimitive.content)
                    attempts++
                    withContext(NonCancellable) { renewal.await() }
                    h.lease()
                }
                "/revoke" -> { revocations++; throw AuthException(Failure.NETWORK) }
                else -> error("Unexpected grant operation")
            }
        }
        val owner=DriverLocationOwner(h.source,h.clock,h.repository(),backgroundScope,trackingGrantEnabled=true,
            adaptiveGpsEnabled=true)
        val old=h.sample()
        owner.activateRide(h.driver,h.booking) { true }
        runCurrent()
        h.events.emit(LocationEvent.Sample(old)); runCurrent()
        assertEquals(0,h.puts)
        h.emit(); runCurrent()
        assertEquals(ticket.toString(),h.lastUpload!!.getValue("trackingGrant").jsonPrimitive.content)
        h.advance(16); advanceTimeBy(16_000); runCurrent()
        assertEquals(1,attempts)
        owner.close(); runCurrent()
        assertEquals(0,revocations)
        assertFalse(owner.rideState.value.active)
        assertNull(owner.rideState.value.receipt)
        renewal.complete(Unit); runCurrent()
        assertEquals(1,revocations)
        h.advance(60); advanceTimeBy(60_000); runCurrent()
        assertEquals(0,h.listeners)
        assertEquals(1,h.puts)
        assertEquals(1,attempts)
        assertNull(owner.rideState.value.receipt)
    }

    @Test fun independentStopRestartSharesOneSlotAndDiscardsAnOldRenewalResponse() = runTest {
        val h = TrackingHarness(StandardTestDispatcher(testScheduler))
        val nextTicket = UUID.randomUUID()
        val tickets = ArrayDeque(listOf(ticket, nextTicket))
        val revoked = mutableListOf<String>()
        val pendingRenewal = CompletableDeferred<Unit>()
        var renewals = 0
        h.onGrant = { operation, body ->
            when (operation) {
                "" -> """{"ticket":"%s"}""".format(tickets.removeFirst())
                "/confirm" -> h.lease()
                "/renew" -> {
                    renewals++
                    withContext(NonCancellable) { pendingRenewal.await() }
                    h.lease()
                }
                "/revoke" -> {
                    revoked += body.getValue("ticket").jsonPrimitive.content
                    ""
                }
                else -> error("Unexpected grant operation")
            }
        }
        val owner = DriverLocationOwner(h.source,h.clock,h.repository(),backgroundScope,trackingGrantEnabled=true)
        try {
            owner.activateRide(h.driver,h.booking) { true }
            runCurrent()
            assertEquals(1,h.starts)
            h.emit(); runCurrent()
            h.advance(16); advanceTimeBy(16_000); runCurrent()
            assertEquals(1,renewals)
            h.emit(); runCurrent()
            assertEquals("GPS must share the in-flight renewal slot",1,h.puts)

            owner.close(); runCurrent()
            assertTrue(revoked.isEmpty())
            assertFalse(owner.rideState.value.active)
            owner.activateRide(h.driver,h.booking) { true }
            runCurrent()
            assertEquals("The previous coroutine still owns the transport pipeline",1,tickets.size)

            pendingRenewal.complete(Unit); runCurrent()
            assertEquals(listOf(ticket.toString()),revoked)
            assertEquals(0,tickets.size)
            assertEquals(2,h.starts)
            assertEquals(1,h.listeners)
            assertNull(owner.rideState.value.receipt)
            owner.close(); runCurrent()
            assertEquals(listOf(ticket.toString(),nextTicket.toString()),revoked)
            assertEquals(0,h.listeners)
            assertEquals(1,h.puts)
        } finally {
            pendingRenewal.complete(Unit)
            owner.close(); runCurrent()
        }
    }

}
