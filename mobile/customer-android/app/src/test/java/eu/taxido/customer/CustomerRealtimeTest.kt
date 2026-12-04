package eu.taxido.customer

import androidx.lifecycle.viewModelScope
import eu.taxido.customer.core.auth.AuthRepository
import eu.taxido.customer.core.network.*
import eu.taxido.customer.feature.booking.*
import eu.taxido.customer.feature.profile.ProfileRepository
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CustomerRealtimeTest {
    private val customerId = UUID.fromString("33e4567e-e89b-12d3-a456-426614174000")
    private val cursor = "A".repeat(66)
    private val next = "B".repeat(66)
    private val clock = Instant.parse("2026-12-04T12:00:00Z")
    private val active = """{"bookings":[],"paymentRecovery":[],"paymentIntents":[${cardIntentBody(bookingId, "UNKNOWN")}]}"""
    private val snapshot = """{"value":$active,"watermark":"$cursor","historyAction":"INVALIDATE_ALL"}"""

    @Test fun projectedRecoveryIsAtomicAndDuplicateGapAndOlderSnapshotCannotMoveTheCursor() = runTest {
        val projection = CustomerProjection(customerId) { clock }
        projection.bootstrap { snapshot }
        assertEquals(bookingId, projection.snapshot()!!.active.paymentIntents.values.single().id)
        val proof = """{"aggregateRevision":5,"value":{"aggregateType":"BOOKING","aggregateId":"$bookingId","present":false,"active":$active,"historyAction":"INVALIDATE_ALL"}}"""
        fun frame(id: UUID, rev: Long) = CustomerFrame("booking.changed", next,
            """{"schemaVersion":1,"eventId":"$id","eventType":"booking.changed","aggregateType":"BOOKING","aggregateId":"$bookingId","aggregateRevision":$rev,"occurredAt":"$clock","expiresAt":"${clock.plusSeconds(60)}","cursor":"$next","payload":{"snapshotId":"$bookingId"}}""")
        val first = frame(UUID.randomUUID(), 4)
        projection.apply(first) { _, _ -> proof }
        val checkpoint = projection.snapshot()
        assertEquals(next, checkpoint!!.appliedCursor)
        projection.apply(first) { _, _ -> error("duplicate read") }
        try { projection.apply(frame(UUID.randomUUID(), 7)) { _, _ -> error("gap read") }; fail() }
        catch (failure: AuthException) { assertEquals(Failure.PROTOCOL, failure.failure) }
        try { projection.bootstrap { projection.observeRest(); snapshot }; fail() }
        catch (failure: AuthException) { assertEquals(Failure.STALE, failure.failure) }
        assertSame(checkpoint, projection.snapshot())
    }

    @Test fun exhaustedEventCapacityRequiresACompletedSnapshotBeforeCheckpointReplacement() = runTest {
        val projection = CustomerProjection(customerId) { clock }
        projection.bootstrap { snapshot }
        fun frame(n: Long) = CustomerFrame("booking.changed", next,
            """{"schemaVersion":1,"eventId":"${UUID(0, n)}","eventType":"booking.changed","aggregateType":"BOOKING","aggregateId":"$bookingId","aggregateRevision":$n,"occurredAt":"$clock","expiresAt":"${clock.plusSeconds(60)}","cursor":"$next","payload":{"snapshotId":"$bookingId"}}""")
        suspend fun apply(n: Long) = projection.apply(frame(n)) { _, _ ->
            """{"aggregateRevision":$n,"value":{"aggregateType":"BOOKING","aggregateId":"$bookingId","present":false,"active":$active,"historyAction":"INVALIDATE_ALL"}}"""
        }
        for (n in 1L..512L) apply(n)
        val before = projection.snapshot()
        try { apply(513); fail() } catch (failure: AuthException) { assertEquals(Failure.PROTOCOL, failure.failure) }
        try { projection.bootstrap { throw AuthException(Failure.UNAVAILABLE) }; fail() }
        catch (failure: AuthException) { assertEquals(Failure.UNAVAILABLE, failure.failure) }
        val gate = CompletableDeferred<String>()
        val pending = launch { projection.bootstrap { gate.await() } }
        runCurrent()
        assertSame(before, projection.snapshot())
        gate.complete(snapshot)
        pending.join()
        apply(513)
        assertEquals(next, projection.snapshot()!!.appliedCursor)
    }

    @Test fun thirtyMinuteRideDetailsAndForegroundLogoutLifecycle() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            for (status in listOf("SEARCHING", "ASSIGNED", "IN_PROGRESS", "COMPLETED")) for (enabled in listOf(false, true)) {
                val booking = lifecycleBody(status)
                val assigned = status == "ASSIGNED" || status == "IN_PROGRESS"
                val assignment = if (assigned) assignmentBody().replace("ASSIGNED", status) else "null"
                val bookings = BookingApi().apply {
                    reply = { request -> if (request is BookingRequest.Assignment) assignment else booking }
                }
                var connections = 0
                var snapshots = 0
                var closed = 0
                val api = object : AuthApi by bookings {
                    override suspend fun activeCustomerSnapshot(access: String, epoch: Long): String {
                        snapshots++
                        val receipt = """{"bookingId":"$bookingId","method":"CASH","currency":"EUR","amount":2.46,"mode":"NONE","status":"UNRECORDED"}"""
                        val row = """{"booking":$booking,"payment":$receipt,"assignment":$assignment}"""
                        if (status == "COMPLETED") return snapshot
                        return snapshot.replace("\"bookings\":[]", "\"bookings\":[$row]")
                    }
                    override suspend fun customerStream(cursor: String, access: String, epoch: Long, opened: () -> Unit,
                        acceptFrame: (CustomerFrame) -> Unit) {
                        connections++
                        opened()
                        try { awaitCancellation() } finally { closed++ }
                    }
                }
                val auth = AuthRepository(api, MemorySession(), dispatcher)
                auth.login(customer.email, "synthetic-password")
                val realtime = if (enabled) CustomerRealtime(auth, ProfileRepository(auth), backgroundScope) { testScheduler.currentTime } else null
                val model = RideViewModel(auth, BookingCommands(auth, BookingMemoryStore()), dispatcher, realtime = realtime)
                try {
                    runCurrent()
                    model.show(BookingScope.ACTIVE, bookingId, true)
                    runCurrent()
                    realtime?.foreground(this, true)
                    runCurrent()
                    if (enabled) assertTrue(realtime!!.state.value.healthy)
                    val initial = bookings.calls.count { it is BookingRequest.Detail }
                    advanceTimeBy(1800000); runCurrent()
                    assertEquals(if (enabled || status == "COMPLETED") 0 else 360, bookings.calls.count { it is BookingRequest.Detail } - initial)
                    assertEquals(if (enabled) 1 else 0, connections)
                    assertEquals(connections, snapshots)
                    assertTrue(bookings.paymentCalls.isEmpty())
                    auth.logout(); runCurrent()
                    assertNull(model.state.value.detail)
                    assertEquals(connections, closed)
                } finally { model.viewModelScope.cancel() }
            }
        } finally { Dispatchers.resetMain() }
    }
}
