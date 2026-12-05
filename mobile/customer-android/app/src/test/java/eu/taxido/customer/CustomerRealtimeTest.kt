package eu.taxido.customer

import androidx.lifecycle.viewModelScope
import eu.taxido.customer.core.auth.AuthRepository
import eu.taxido.customer.core.network.*
import eu.taxido.customer.feature.booking.*
import eu.taxido.customer.feature.profile.ProfileRepository
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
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

    @Test fun trackingDenialExpiresLocallyAndControlReturnsToTheAppliedAccountCursor() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val bookings = BookingApi()
        val receipt = """{"bookingId":"$bookingId","method":"CASH","currency":"EUR","amount":2.46,"mode":"NONE","status":"UNRECORDED"}"""
        val row = """{"booking":${lifecycleBody("ASSIGNED")},"payment":$receipt,"assignment":${assignmentBody()}}"""
        val assigned = snapshot.replace("\"bookings\":[]", "\"bookings\":[$row]")
        val attempts = mutableListOf<UUID?>()
        val frames = Channel<CustomerFrame>(Channel.UNLIMITED)
        var deny = true
        val api = object : AuthApi by bookings {
            override suspend fun activeCustomerSnapshot(access: String, epoch: Long) = assigned
            override suspend fun customerStream(cursor: String, access: String, epoch: Long, trackingBooking: UUID?, opened: () -> Unit,
                acceptFrame: (CustomerFrame) -> Unit) {
                assertEquals(this@CustomerRealtimeTest.cursor, cursor)
                attempts += trackingBooking
                if (trackingBooking != null && deny) throw AuthException(Failure.CONFLICT)
                opened()
                if (trackingBooking == null) awaitCancellation()
                for (frame in frames) acceptFrame(frame)
            }
        }
        val auth = AuthRepository(api, MemorySession(), dispatcher)
        auth.login(customer.email, "synthetic-password")
        val realtime = CustomerRealtime(auth, ProfileRepository(auth), backgroundScope,
            elapsed = { testScheduler.currentTime }, trackingEnabled = true, wall = { clock.plusMillis(testScheduler.currentTime) })
        realtime.foreground(this, true)
        realtime.track(this, bookingId)
        advanceTimeBy(4000); runCurrent()
        assertEquals(listOf(null, bookingId, null), attempts)
        assertNull(realtime.location.value.point)
        realtime.track(this, bookingId)
        runCurrent()
        assertEquals(3, attempts.size)

        deny = false
        realtime.track(this, null)
        realtime.track(this, bookingId)
        advanceTimeBy(2000); runCurrent()
        assertEquals(bookingId, attempts.last())
        val observed = clock.plusMillis(testScheduler.currentTime)
        val data = """{"latitude":48,"longitude":17,"accuracyMeters":5,"observedAt":"$observed","expiresAt":"${observed.plusSeconds(5)}","futureMetadata":true}"""
        frames.send(CustomerFrame("location.latest", null, data))
        runCurrent()
        frames.send(CustomerFrame("location.latest", null, data.replace("48", "49").replace(observed.toString(), observed.minusSeconds(1).toString())))
        runCurrent()
        assertEquals(48.0, requireNotNull(realtime.location.value.point).latitude, 0.00001)
        advanceTimeBy(5000); runCurrent()
        assertNull(realtime.location.value.point)
        frames.send(CustomerFrame("resync-required", null, """{"code":"RESYNC_REQUIRED"}"""))
        runCurrent()
        assertEquals(listOf(null, bookingId, null, bookingId, null), attempts)
        assertTrue(realtime.state.value.healthy)
    }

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

    @Test fun thirtyMinuteIdlePendingOutageAndReconnectCounts() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            for (scenario in listOf("idle", "pending", "unavailable", "reconnect")) {
                var snapshots = 0
                var attempts = 0
                var open = 0
                var peak = 0
                val bookings = BookingApi().apply { reply = { lifecycleBody("SEARCHING") } }
                val api = object : AuthApi by bookings {
                    override suspend fun activeCustomerSnapshot(access: String, epoch: Long): String {
                        snapshots++
                        return if (scenario == "pending") snapshot else snapshot.replace(cardIntentBody(bookingId, "UNKNOWN"), "")
                    }
                    override suspend fun customerStream(cursor: String, access: String, epoch: Long, trackingBooking: UUID?, opened: () -> Unit,
                        acceptFrame: (CustomerFrame) -> Unit) {
                        attempts++
                        if (scenario == "unavailable") throw AuthException(Failure.UNAVAILABLE, retryAfterMillis = 120000)
                        open++
                        peak = maxOf(peak, open)
                        try {
                            opened()
                            if (scenario == "reconnect" && attempts == 1) delay(600000) else awaitCancellation()
                        } finally { open-- }
                    }
                }
                val auth = AuthRepository(api, MemorySession(), dispatcher)
                auth.login(customer.email, "synthetic-password")
                val transport = CustomerRealtime(auth, ProfileRepository(auth), backgroundScope, elapsed = { testScheduler.currentTime })
                val model = RideViewModel(auth, BookingCommands(auth, BookingMemoryStore()), dispatcher, realtime = transport)
                try {
                    runCurrent()
                    if (scenario in setOf("unavailable", "reconnect")) model.show(BookingScope.ACTIVE, bookingId, true)
                    transport.foreground(this, true)
                    advanceTimeBy(1800000); runCurrent()
                    val details = bookings.calls.count { it is BookingRequest.Detail }
                    println("RT04 $scenario streams=$attempts snapshots=$snapshots details=$details peak=$peak")
                    assertEquals(when (scenario) { "unavailable" -> 16; "reconnect" -> 2; else -> 1 }, attempts)
                    assertEquals(if (scenario == "unavailable") 0 else 1, peak)
                    assertTrue(when (scenario) { "unavailable" -> details in 1..17; "reconnect" -> details in 1..8; else -> details == 0 })
                    assertTrue(bookings.paymentCalls.isEmpty())
                    auth.logout(); runCurrent()
                    assertEquals(0, open)
                } finally { model.viewModelScope.cancel() }
            }
        } finally { Dispatchers.resetMain() }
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
                    override suspend fun customerStream(cursor: String, access: String, epoch: Long, trackingBooking: UUID?, opened: () -> Unit,
                        acceptFrame: (CustomerFrame) -> Unit) {
                        connections++
                        opened()
                        try { awaitCancellation() } finally { closed++ }
                    }
                }
                val auth = AuthRepository(api, MemorySession(), dispatcher)
                auth.login(customer.email, "synthetic-password")
                val realtime = if (enabled) CustomerRealtime(auth, ProfileRepository(auth), backgroundScope, elapsed = { testScheduler.currentTime }) else null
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
