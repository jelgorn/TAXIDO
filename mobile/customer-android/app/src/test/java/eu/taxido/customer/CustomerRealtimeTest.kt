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

    @Test fun customerRealtimeDefaultsToOff() {
        assertFalse(BuildConfig.CUSTOMER_SSE_ENABLED)
        assertFalse(BuildConfig.CUSTOMER_TRACKING_SSE_ENABLED)
    }

    @Test fun trackingDenialExpiresLocallyAndControlReturnsToTheAppliedAccountCursor() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val bookings = BookingApi()
        var shared = true
        // The read offers a position once, then nothing: the stream is refused right after it.
        bookings.reply = { if (shared) driverPosition(clock.plusMillis(testScheduler.currentTime)).also { shared = false } else "" }
        val receipt = """{"bookingId":"$bookingId","currency":"EUR","amount":2.46,"mode":"GOPAY","environment":"SANDBOX","status":"AUTHORIZED"}"""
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
                if (trackingBooking != null && deny) throw AuthException(Failure.CONFLICT, "RIDE_TRACKING_INACTIVE")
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
        shared = true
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

    @Test fun noTrackingStreamIsAskedUntilTheServerHasAPositionForTheShownRide() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var shared = false
        var reads = 0
        val bookings = BookingApi()
        bookings.reply = { request ->
            assertEquals(BookingRequest.DriverLocation(bookingId), request)
            reads++
            if (shared) driverPosition(clock.plusMillis(testScheduler.currentTime)) else ""
        }
        val receipt = """{"bookingId":"$bookingId","currency":"EUR","amount":2.46,"mode":"GOPAY","environment":"SANDBOX","status":"AUTHORIZED"}"""
        val row = """{"booking":${lifecycleBody("ASSIGNED")},"payment":$receipt,"assignment":${assignmentBody()}}"""
        val assigned = snapshot.replace("\"bookings\":[]", "\"bookings\":[$row]")
        val attempts = mutableListOf<UUID?>()
        var open = 0
        val api = object : AuthApi by bookings {
            override suspend fun activeCustomerSnapshot(access: String, epoch: Long) = assigned
            override suspend fun customerStream(cursor: String, access: String, epoch: Long, trackingBooking: UUID?, opened: () -> Unit,
                acceptFrame: (CustomerFrame) -> Unit) {
                attempts += trackingBooking
                open++
                try { opened(); awaitCancellation() } finally { open-- }
            }
        }
        val auth = AuthRepository(api, MemorySession(), dispatcher)
        auth.login(customer.email, "synthetic-password")
        val realtime = CustomerRealtime(auth, ProfileRepository(auth), backgroundScope,
            elapsed = { testScheduler.currentTime }, trackingEnabled = true, wall = { clock.plusMillis(testScheduler.currentTime) })
        realtime.foreground(this, true)
        realtime.track(this, bookingId)
        advanceTimeBy(20_001); runCurrent()
        // The account stream is never replaced while there is nothing to show; one read per two seconds.
        assertEquals(listOf<UUID?>(null), attempts)
        assertEquals(1, open)
        assertEquals(11, reads)
        shared = true
        advanceTimeBy(2000); runCurrent()
        assertEquals(listOf(null, bookingId), attempts)
        assertEquals(1, open)
        // The position is shown from the read itself; it does not wait for the stream to deliver one.
        assertEquals(bookingId, realtime.location.value.bookingId)
        assertNotNull(realtime.location.value.point)
        val asked = reads
        advanceTimeBy(20_000); runCurrent()
        assertEquals(asked, reads)

        shared = false
        realtime.track(this, null)
        advanceTimeBy(20_000); runCurrent()
        assertEquals(asked, reads)
        realtime.foreground(this, false)
    }

    @Test fun refusedTrackingStreamStillShowsAndRefreshesThePosition() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        fun now() = clock.plusMillis(testScheduler.currentTime)
        val bookings = BookingApi().apply { reply = { driverPosition(now()) } }
        val receipt = """{"bookingId":"$bookingId","currency":"EUR","amount":2.46,"mode":"GOPAY","environment":"SANDBOX","status":"AUTHORIZED"}"""
        val row = """{"booking":${lifecycleBody("ASSIGNED")},"payment":$receipt,"assignment":${assignmentBody()}}"""
        val assigned = snapshot.replace("\"bookings\":[]", "\"bookings\":[$row]")
        var refused = 0
        val api = object : AuthApi by bookings {
            override suspend fun activeCustomerSnapshot(access: String, epoch: Long) = assigned
            override suspend fun customerStream(cursor: String, access: String, epoch: Long, trackingBooking: UUID?, opened: () -> Unit,
                acceptFrame: (CustomerFrame) -> Unit) {
                // What the server answers while it still counts the streams abandoned by a background return.
                if (trackingBooking != null) { refused++; throw AuthException(Failure.RATE_LIMITED) }
                opened(); awaitCancellation()
            }
        }
        val auth = AuthRepository(api, MemorySession(), dispatcher)
        auth.login(customer.email, "synthetic-password")
        val realtime = CustomerRealtime(auth, ProfileRepository(auth), backgroundScope,
            elapsed = { testScheduler.currentTime }, trackingEnabled = true, wall = { now() })
        realtime.foreground(this, true)
        realtime.track(this, bookingId)
        advanceTimeBy(2_001); runCurrent()
        assertTrue(refused > 0)
        val first = requireNotNull(realtime.location.value.point).observedAt
        advanceTimeBy(10_000); runCurrent()
        assertTrue(requireNotNull(realtime.location.value.point).observedAt > first)

        realtime.foreground(this, false); runCurrent()
        assertNull(realtime.location.value.point)
        val reads = bookings.calls.size
        advanceTimeBy(20_000); runCurrent()
        assertEquals(reads, bookings.calls.size)
    }

    @Test fun refusedTrackingCapabilityIsAskedOnceAndThePositionStaysRead() = readOnlyTracking(
        AuthException(Failure.CONFLICT, "TRACKING_CAPABILITY_REQUIRED"), failingRead = false)

    @Test fun failingPositionReadsAreAskedLessAndLessOften() = readOnlyTracking(
        AuthException(Failure.RATE_LIMITED), failingRead = true)

    private fun readOnlyTracking(refusal: AuthException, failingRead: Boolean) = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        fun now() = clock.plusMillis(testScheduler.currentTime)
        var reads = 0
        val bookings = BookingApi().apply { reply = {
            reads++
            if (failingRead) throw AuthException(Failure.UNAVAILABLE)
            driverPosition(now())
        } }
        val receipt = """{"bookingId":"$bookingId","currency":"EUR","amount":2.46,"mode":"GOPAY","environment":"SANDBOX","status":"AUTHORIZED"}"""
        val row = """{"booking":${lifecycleBody("ASSIGNED")},"payment":$receipt,"assignment":${assignmentBody()}}"""
        val assigned = snapshot.replace("\"bookings\":[]", "\"bookings\":[$row]")
        var streams = 0
        val api = object : AuthApi by bookings {
            override suspend fun activeCustomerSnapshot(access: String, epoch: Long) = assigned
            override suspend fun customerStream(cursor: String, access: String, epoch: Long, trackingBooking: UUID?, opened: () -> Unit,
                acceptFrame: (CustomerFrame) -> Unit) {
                if (trackingBooking != null) { streams++; throw refusal }
                opened(); awaitCancellation()
            }
        }
        val auth = AuthRepository(api, MemorySession(), dispatcher)
        auth.login(customer.email, "synthetic-password")
        val realtime = CustomerRealtime(auth, ProfileRepository(auth), backgroundScope,
            elapsed = { testScheduler.currentTime }, trackingEnabled = true, wall = { now() })
        realtime.foreground(this, true)
        realtime.track(this, bookingId)
        advanceTimeBy(60_001); runCurrent()
        if (failingRead) {
            assertTrue("$reads reads in a minute of failures", reads in 3..7)
        } else {
            assertEquals(1, streams)
            assertNotNull(realtime.location.value.point)
        }
        realtime.foreground(this, false); runCurrent()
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

    @Test fun resyncRecoversThePendingIntentAndReadmitsARenewedGrantForTheVisibleRide() = grantRecovery("renewed")
    @Test fun resyncNotFoundSurvivesIdenticalSnapshots() = grantRecovery("404")
    @Test fun resyncBeforeTheRenewedGrantIsConfirmedReadmitsTheVisibleRide() = grantRecovery("409")
    @Test fun protectedRecoveryRespectsServerRetryAfter() = grantRecovery("429", "503")
    @Test fun cursorRejectionRefreshesTheSnapshotWithoutSuppressingTracking() = grantRecovery("cursor")
    @Test fun onlyTheCurrentRideAndSessionCanFinishRecovery() =
        grantRecovery("new booking", "terminal", "rotation", "logout", "foreground")
    @Test fun repeatedControlsThenEofAreBounded() = grantRecovery("repeated")

    @Test fun repeatedAccountControlsEnableRestUntilSnapshotAndStreamRecover() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val frames = Channel<CustomerFrame>(Channel.UNLIMITED)
        val fallback = CompletableDeferred<Unit>()
        val reconciliation = CompletableDeferred<Unit>()
        val control = CustomerFrame("resync-required", null, """{"code":"RESYNC_REQUIRED"}""")
        val attempts = mutableListOf<Pair<UUID?, String>>()
        var status = "SEARCHING"
        var open = 0
        var peak = 0
        var snapshots = 0
        val bookings = BookingApi().apply {
            reply = { request ->
                when (request) {
                    is BookingRequest.Assignment -> assignmentBody()
                    is BookingRequest.DriverLocation -> driverPosition(Instant.now())
                    is BookingRequest.Detail -> {
                        if (status == "ASSIGNED") fallback.await()
                        lifecycleBody(status)
                    }
                    else -> error("unexpected booking request: ${request.javaClass.simpleName}")
                }
            }
        }
        val api = object : AuthApi by bookings {
            override suspend fun activeCustomerSnapshot(access: String, epoch: Long): String {
                snapshots++
                if (snapshots <= 2) return snapshot
                reconciliation.await()
                val receipt = """{"bookingId":"$bookingId","currency":"EUR","amount":2.46,"mode":"GOPAY","environment":"SANDBOX","status":"AUTHORIZED"}"""
                val row = """{"booking":${lifecycleBody(status)},"payment":$receipt,"assignment":${assignmentBody()}}"""
                return snapshot.replace(cursor, next).replace("\"bookings\":[]", "\"bookings\":[$row]")
            }
            override suspend fun customerStream(cursor: String, access: String, epoch: Long, trackingBooking: UUID?,
                opened: () -> Unit, acceptFrame: (CustomerFrame) -> Unit) {
                attempts += trackingBooking to cursor
                open++
                peak = maxOf(peak, open)
                try {
                    opened()
                    for (frame in frames) acceptFrame(frame)
                } finally { open-- }
            }
        }
        val auth = AuthRepository(api, MemorySession(), dispatcher)
        val transport = CustomerRealtime(auth, ProfileRepository(auth), backgroundScope,
            elapsed = { testScheduler.currentTime }, trackingEnabled = true)
        val model = RideViewModel(auth, BookingCommands(auth, BookingMemoryStore()), dispatcher, realtime = transport)
        try {
            auth.login(customer.email, "synthetic-password")
            model.show(BookingScope.ACTIVE, bookingId, true)
            transport.foreground(this, true); runCurrent()
            assertTrue(transport.state.value.healthy)
            assertEquals(BookingStatus.SEARCHING, model.state.value.detail?.status)

            frames.send(control); runCurrent()
            advanceTimeBy(2000); runCurrent()
            assertEquals(List(2) { null to cursor }, attempts)
            assertEquals(1, open)
            status = "ASSIGNED"
            frames.send(control); runCurrent()
            assertEquals(0, open)
            assertFalse("a closed account stream must let consumers use REST fallback", transport.state.value.healthy)
            advanceTimeBy(1000); runCurrent()
            fallback.complete(Unit); runCurrent()
            assertEquals(BookingStatus.ASSIGNED, model.state.value.detail?.status)
            advanceTimeBy(8999); runCurrent()
            assertEquals(2, attempts.size)
            assertEquals(0, open)

            advanceTimeBy(1); runCurrent()
            assertEquals(3, snapshots)
            assertEquals(2, attempts.size)
            assertFalse(transport.state.value.healthy)
            assertEquals(0, open)

            reconciliation.complete(Unit); runCurrent()
            assertEquals(listOf(null to cursor, null to cursor, null to next), attempts)
            assertTrue(transport.state.value.healthy)
            val healthyReads = bookings.calls.size
            advanceTimeBy(2000); runCurrent()
            assertEquals(bookingId to next, attempts.last())
            assertEquals(4, attempts.size)
            assertEquals(1, open)
            advanceTimeBy(1_800_000); runCurrent()
            assertEquals(healthyReads, bookings.calls.size)
            assertEquals(1, peak)
            assertTrue(bookings.paymentCalls.isEmpty())
        } finally {
            model.viewModelScope.cancel()
            transport.foreground(this, false); runCurrent()
            Dispatchers.resetMain()
        }
    }

    private fun grantRecovery(vararg scenarios: String) = runTest {
        for (scenario in scenarios) verifyGrantRecovery(scenario)
    }

    private suspend fun TestScope.verifyGrantRecovery(scenario: String) {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var unauthorized = false
        val base = CustomerApi().apply {
            respond = { _, _ ->
                if (unauthorized) {
                    unauthorized = false
                    throw AuthException(Failure.UNAUTHORIZED)
                }
                profileBody
            }
        }
        val bookings = BookingApi(base)
        bookings.reply = { driverPosition(clock.plusMillis(testScheduler.currentTime)) }
        val receipt = """{"bookingId":"$bookingId","currency":"EUR","amount":2.46,"mode":"GOPAY","environment":"SANDBOX","status":"AUTHORIZED"}"""
        val row = """{"booking":${lifecycleBody("ASSIGNED")},"payment":$receipt,"assignment":${assignmentBody()}}"""
        val attempts = mutableListOf<Pair<UUID?, String>>()
        var protectedFrames = Channel<CustomerFrame>(Channel.UNLIMITED)
        var selected: UUID? = bookingId
        var admissionError: AuthException? = null
        var snapshotGate: CompletableDeferred<Unit>? = null
        var bootstraps = 0
        var open = 0
        var peak = 0
        val api = object : AuthApi by bookings {
            override suspend fun activeCustomerSnapshot(access: String, epoch: Long): String {
                val count = ++bootstraps
                snapshotGate?.await()
                val rows = selected?.let { row.replace(bookingId.toString(), it.toString()) }.orEmpty()
                val assigned = snapshot.replace("\"bookings\":[]", "\"bookings\":[$rows]")
                return if (count == 1) assigned else assigned.replace(cursor, next)
            }

            override suspend fun customerStream(cursor: String, access: String, epoch: Long, trackingBooking: UUID?, opened: () -> Unit,
                acceptFrame: (CustomerFrame) -> Unit) {
                attempts += trackingBooking to cursor
                if (trackingBooking != null) admissionError?.let { admissionError = null; throw it }
                open++
                peak = maxOf(peak, open)
                try {
                    opened()
                    if (trackingBooking == null) awaitCancellation()
                    val frames = Channel<CustomerFrame>(Channel.UNLIMITED).also { protectedFrames = it }
                    for (frame in frames) acceptFrame(frame)
                } finally { open-- }
            }
        }
        val auth = AuthRepository(api, MemorySession(), dispatcher)
        auth.login(customer.email, "synthetic-password")
        val realtime = CustomerRealtime(auth, ProfileRepository(auth), backgroundScope,
            elapsed = { testScheduler.currentTime }, trackingEnabled = true, wall = { clock.plusMillis(testScheduler.currentTime) })
        fun position(latitude: Int): CustomerFrame {
            val observed = clock.plusMillis(testScheduler.currentTime)
            return CustomerFrame("location.latest", null,
                """{"latitude":$latitude,"longitude":17,"accuracyMeters":5,"observedAt":"$observed","expiresAt":"${observed.plusSeconds(45)}"}""")
        }
        val activity = Any()
        realtime.foreground(activity, true)
        realtime.track(activity, bookingId)
        runCurrent()
        assertEquals(0, open)
        assertTrue("planned scope change keeps the reconciled account state", realtime.state.value.healthy)
        advanceTimeBy(2000); runCurrent()
        protectedFrames.send(position(48)); runCurrent()
        assertEquals(48.0, requireNotNull(realtime.location.value.point).latitude, 0.00001)
        val control = CustomerFrame("resync-required", null, """{"code":"RESYNC_REQUIRED"}""")
        if (scenario in setOf("new booking", "terminal", "rotation", "logout", "foreground"))
            snapshotGate = CompletableDeferred()
        val oldFrames = protectedFrames
        val resyncedAt = clock.plusMillis(testScheduler.currentTime)
        oldFrames.trySend(control).getOrThrow()
        runCurrent()
        oldFrames.trySend(position(50)).getOrThrow()
        runCurrent()
        assertNull(realtime.location.value.point)
        advanceTimeBy(2000); runCurrent()
        assertEquals(2, bootstraps)
        when (scenario) {
            "new booking" -> {
                selected = UUID.randomUUID()
                realtime.track(activity, selected)
            }
            "terminal" -> selected = null
            "logout" -> auth.logout()
            "rotation" -> {
                val before = auth.state.value.revision
                unauthorized = true
                auth.request("GET", "/api/v1/customers/me")
                assertTrue(auth.state.value.revision > before)
            }
            "foreground" -> {
                realtime.foreground(activity, false)
                realtime.foreground(activity, true)
            }
            "404" -> admissionError = AuthException(Failure.NOT_FOUND, "BOOKING_NOT_FOUND")
            "409" -> admissionError = AuthException(Failure.CONFLICT, "RIDE_TRACKING_INACTIVE")
            "429" -> admissionError = AuthException(Failure.RATE_LIMITED, retryAfterMillis = 12_000)
            "503" -> admissionError = AuthException(Failure.UNAVAILABLE, retryAfterMillis = 12_000)
            "cursor" -> admissionError = AuthException(Failure.CONFLICT, "RESYNC_REQUIRED")
        }
        snapshotGate?.complete(Unit)
        runCurrent()
        advanceTimeBy(2000); runCurrent()
        // Nothing survives the recovery: a point shown now was read again from the authorized endpoint.
        val shown = realtime.location.value.point
        if (scenario in setOf("logout", "terminal", "404", "409")) assertNull(shown)
        else shown?.let { assertTrue(it.observedAt > resyncedAt) }
        if (scenario == "logout" || scenario == "terminal") {
            assertEquals(if (scenario == "logout") 2 else 3, attempts.size)
        } else {
            assertEquals(listOf(null to cursor, bookingId to cursor, null to next, selected to next), attempts)
            when (scenario) {
                "409" -> {
                    advanceTimeBy(4000); runCurrent()
                    assertEquals(2, bootstraps)
                    assertEquals(listOf(null to next, selected to next), attempts.takeLast(2))
                }
                "404" -> {
                    advanceTimeBy(2000); runCurrent()
                    unauthorized = true
                    auth.request("GET", "/api/v1/customers/me")
                    advanceTimeBy(10_000); runCurrent()
                    assertEquals(3, bootstraps)
                    assertEquals(List(2) { null to next }, attempts.takeLast(2))
                    assertEquals(6, attempts.size)
                    assertNull(realtime.location.value.point)
                }
                "429", "503", "cursor" -> {
                    advanceTimeBy(if (scenario == "cursor") 9999 else 11999); runCurrent()
                    assertEquals(4, attempts.size)
                    advanceTimeBy(1501); runCurrent()
                    assertEquals(5, attempts.size)
                    if (scenario == "cursor") {
                        assertEquals(null to next, attempts.last())
                        advanceTimeBy(2000); runCurrent()
                        assertEquals(3, bootstraps)
                    }
                    assertEquals(selected to next, attempts.last())
                }
                "repeated" -> {
                    protectedFrames.send(control); runCurrent()
                    advanceTimeBy(9999); runCurrent()
                    assertEquals(4, attempts.size)
                    advanceTimeBy(1); runCurrent()
                    assertEquals(5, attempts.size)
                    advanceTimeBy(2000); runCurrent()
                    assertEquals(selected to next, attempts.last())
                    protectedFrames.close(); runCurrent()
                    advanceTimeBy(19_999); runCurrent()
                    assertEquals(6, attempts.size)
                    advanceTimeBy(1501); runCurrent()
                    assertEquals(null to next, attempts.last())
                    advanceTimeBy(2000); runCurrent()
                }
            }
            if (scenario != "404") {
                protectedFrames.send(position(49)); runCurrent()
                assertEquals(selected, realtime.location.value.bookingId)
                assertEquals(49.0, requireNotNull(realtime.location.value.point).latitude, 0.00001)
            }
        }
        assertEquals(1, peak)
        assertTrue(bookings.paymentCalls.isEmpty())
        realtime.foreground(activity, false)
        runCurrent()
        assertEquals(0, open)
    }

    @Test fun terminalInvalidationRecoversFromOneFailedDetailReadWhileTheSocketStaysHealthy() = detailRecovery("retry")
    @Test fun detailRecoverySurvivesATimeoutAndAnotherUnavailableResponse() = detailRecovery("timeout")
    @Test fun newerInvalidationsSurviveAnInFlightDetailWithoutOverlappingReads() = detailRecovery("in flight")
    @Test fun detailRecoveryKeepsTheCurrentBookingAndSession() =
        detailRecovery("switch", "logout", "rotation", "hidden")

    @Test fun cancelReleasesTheTrackingBindingAndAccountInvalidationStillRefreshesPayment() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val frames = Channel<CustomerFrame>(Channel.UNLIMITED)
        val post = CompletableDeferred<Unit>()
        val detail = BookingRequest.Detail(bookingId)
        val cancel = BookingRequest.Cancel(bookingId)
        val attempts = mutableListOf<UUID?>()
        var payment = "AUTHORIZED"
        fun receipt(status: String) = """{"bookingId":"$bookingId","currency":"EUR","amount":2.46,
            "mode":"GOPAY","environment":"SANDBOX","status":"$status"}"""
        fun booking(status: String) = lifecycleBody(status)
        // The account checkpoint can still carry a tracking binding when the detail GET has moved on.
        val row = """{"booking":${booking("ASSIGNED")},"payment":${receipt("AUTHORIZED")},"assignment":${assignmentBody()}}"""
        val assigned = active.replace("\"bookings\":[]", "\"bookings\":[$row]")
        val bookings = BookingApi().apply { reply = { request -> when (request) {
            cancel -> { post.await(); booking("CANCELLED") }
            BookingRequest.DriverLocation(bookingId) -> driverPosition(clock.plusMillis(testScheduler.currentTime))
            detail -> if (post.isCompleted) booking("CANCELLED").dropLast(1) + ",\"payment\":${receipt(payment)}}" else booking("SEARCHING")
            else -> error("Unexpected booking request")
        } } }
        val api = object : AuthApi by bookings {
            override suspend fun activeCustomerSnapshot(access: String, epoch: Long) = snapshot.replace(active, assigned)
            override suspend fun activeCustomerChange(eventId: UUID, cursor: String, access: String, epoch: Long): String {
                val type = if (cursor == next) "BOOKING" else "PAYMENT"
                val present = type == "BOOKING"
                return """{"aggregateRevision":1,"value":{"aggregateType":"$type","aggregateId":"$bookingId","present":$present,
                    "active":${if (present) assigned else active},"historyAction":"INVALIDATE_ALL"}}"""
            }
            override suspend fun customerStream(cursor: String, access: String, epoch: Long, trackingBooking: UUID?, opened: () -> Unit,
                acceptFrame: (CustomerFrame) -> Unit) {
                attempts += trackingBooking
                opened()
                for (frame in frames) acceptFrame(frame)
            }
        }
        val auth = AuthRepository(api, MemorySession(), dispatcher)
        val realtime = CustomerRealtime(auth, ProfileRepository(auth), backgroundScope,
            elapsed = { testScheduler.currentTime }, trackingEnabled = true, wall = { clock.plusMillis(testScheduler.currentTime) })
        val model = RideViewModel(auth, BookingCommands(auth, BookingMemoryStore()), dispatcher, realtime = realtime)
        try {
            auth.login(customer.email, "synthetic-password")
            model.show(BookingScope.ACTIVE, bookingId, true)
            realtime.foreground(this, true); runCurrent()
            advanceTimeBy(2_000); runCurrent()
            assertEquals(listOf(null, bookingId), attempts)
            val observed = clock.plusMillis(testScheduler.currentTime)
            frames.send(CustomerFrame("location.latest", null, """{"latitude":48,"longitude":17,"accuracyMeters":5,
                "observedAt":"$observed","expiresAt":"${observed.plusSeconds(45)}"}"""))
            runCurrent()
            assertNotNull(realtime.location.value.point)

            model.cancel(); runCurrent()
            val before = bookings.calls.toList()
            assertEquals(cancel, before.last())
            frames.send(rideInvalidation("booking.changed", "BOOKING", next)); runCurrent()
            assertEquals(before, bookings.calls)
            post.complete(Unit); runCurrent()
            assertEquals(before + detail, bookings.calls)
            assertEquals(BookingStatus.CANCELLED, model.state.value.detail?.status)
            assertEquals("AUTHORIZED", model.state.value.detail?.payment?.status)
            assertNull(realtime.location.value.point)
            advanceTimeBy(2_000); runCurrent()
            assertEquals(listOf(null, bookingId, null), attempts)

            payment = "VOIDED"
            frames.send(rideInvalidation("payment.changed", "PAYMENT", "C".repeat(66))); runCurrent()
            assertEquals("VOIDED", model.state.value.detail?.payment?.status)
            advanceTimeBy(1_800_000); runCurrent()
            assertEquals(before + listOf(detail, detail), bookings.calls)
            assertEquals(1, bookings.calls.count { it == cancel })
            assertTrue(bookings.paymentCalls.isEmpty())
            assertTrue(realtime.state.value.healthy)
        } finally {
            model.viewModelScope.cancel()
            realtime.foreground(this, false); runCurrent()
            Dispatchers.resetMain()
        }
    }

    @Test fun cancelHandsOffToRestDuringAnOutageAndReconnectStopsPolling() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val disconnect = CompletableDeferred<Unit>()
        val reopen = CompletableDeferred<Unit>()
        val post = CompletableDeferred<Unit>()
        val other = UUID.randomUUID()
        val detailA = BookingRequest.Detail(bookingId)
        val detailB = BookingRequest.Detail(other)
        val cancel = BookingRequest.Cancel(bookingId)
        val bookings = BookingApi().apply { reply = { request -> when (request) {
            cancel -> { post.await(); throw AuthException(Failure.NETWORK) }
            detailA -> lifecycleBody(if (post.isCompleted) "CANCELLED" else "SEARCHING")
            detailB -> lifecycleBody("SEARCHING").replace(bookingId.toString(), other.toString())
            else -> error("Unexpected booking request")
        } } }
        var connects = 0
        var open = 0
        val api = object : AuthApi by bookings {
            override suspend fun activeCustomerSnapshot(access: String, epoch: Long) = snapshot
            override suspend fun customerStream(cursor: String, access: String, epoch: Long, trackingBooking: UUID?, opened: () -> Unit,
                acceptFrame: (CustomerFrame) -> Unit) {
                val first = ++connects == 1
                if (!first) reopen.await()
                assertEquals(0, open++)
                try {
                    opened()
                    if (first) {
                        disconnect.await()
                        throw AuthException(Failure.UNAVAILABLE, retryAfterMillis = 20_000)
                    }
                    awaitCancellation()
                } finally { open-- }
            }
        }
        val auth = AuthRepository(api, MemorySession(), dispatcher)
        val realtime = CustomerRealtime(auth, ProfileRepository(auth), backgroundScope, elapsed = { testScheduler.currentTime })
        val model = RideViewModel(auth, BookingCommands(auth, BookingMemoryStore()), dispatcher, realtime = realtime)
        try {
            auth.login(customer.email, "synthetic-password")
            model.show(BookingScope.ACTIVE, bookingId, true)
            realtime.foreground(this, true); runCurrent()
            assertTrue(realtime.state.value.healthy)
            model.cancel(); runCurrent()
            val before = bookings.calls.toList()
            assertEquals(cancel, before.last())
            disconnect.complete(Unit); runCurrent()
            model.show(BookingScope.ACTIVE, other, true)
            post.complete(Unit); runCurrent()
            advanceTimeBy(19_999); runCurrent()
            assertEquals(before, bookings.calls)
            assertFalse(realtime.state.value.healthy)

            advanceTimeBy(1); runCurrent()
            assertEquals(before + listOf(detailA, detailB), bookings.calls)
            assertEquals(other, model.state.value.detail?.id)
            assertTrue(model.state.value.fresh)
            advanceTimeBy(5_001); runCurrent()
            assertEquals(before + listOf(detailA, detailB, detailB), bookings.calls)

            reopen.complete(Unit); runCurrent()
            // REST advanced since the reconnect attempt started. The existing owner first repairs its checkpoint.
            assertFalse(realtime.state.value.healthy)
            advanceTimeBy(12_000); runCurrent()
            assertTrue(realtime.state.value.healthy)
            val recovered = bookings.calls.toList()
            advanceTimeBy(1_800_000); runCurrent()
            assertEquals(recovered, bookings.calls)
            assertEquals(1, bookings.calls.count { it == cancel })
            assertEquals(1, open)
        } finally {
            model.viewModelScope.cancel()
            realtime.foreground(this, false); runCurrent()
            Dispatchers.resetMain()
        }
    }

    private fun rideInvalidation(event: String, aggregate: String, token: String): CustomerFrame {
        val now = Instant.now()
        return CustomerFrame(event, token, """{"schemaVersion":1,"eventId":"${UUID.randomUUID()}","eventType":"$event",
            "aggregateType":"$aggregate","aggregateId":"$bookingId","aggregateRevision":1,"occurredAt":"$now",
            "expiresAt":"${now.plusSeconds(60)}","cursor":"$token","payload":{"snapshotId":"$bookingId"}}""")
    }

    private fun detailRecovery(vararg scenarios: String) = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            for (scenario in scenarios) verifyDetailRecovery(scenario, dispatcher)
        } finally { Dispatchers.resetMain() }
    }

    private suspend fun TestScope.verifyDetailRecovery(scenario: String, dispatcher: CoroutineDispatcher) {
        val frames = Channel<CustomerFrame>(Channel.UNLIMITED)
        val olderResponse = CompletableDeferred<Unit>()
        val nextBooking = UUID.randomUUID()
        var cancelled = false
        var failures = 0
        var unauthorized = false
        val base = CustomerApi().apply { respond = { _, _ ->
            if (unauthorized) { unauthorized = false; throw AuthException(Failure.UNAUTHORIZED) }
            profileBody
        } }
        val requests = mutableListOf<Long>()
        lateinit var auth: AuthRepository
        var activeReads = 0
        var peakReads = 0
        val bookings = BookingApi(base).apply {
            reply = { request ->
                val id = (request as BookingRequest.Detail).id
                activeReads++
                peakReads = maxOf(peakReads, activeReads)
                try {
                    if (id == nextBooking) lifecycleBody("SEARCHING").replace(bookingId.toString(), id.toString())
                    else if (!cancelled) lifecycleBody("SEARCHING")
                    else {
                        requests += auth.state.value.revision
                        when (++failures) {
                            1 -> when (scenario) {
                                "timeout" -> awaitCancellation()
                                "in flight" -> { olderResponse.await(); lifecycleBody("SEARCHING") }
                                else -> throw AuthException(Failure.UNAVAILABLE, retryAfterMillis = 12_000)
                            }
                            2 -> if (scenario == "timeout")
                                throw AuthException(Failure.UNAVAILABLE, retryAfterMillis = 12_000)
                            else lifecycleBody("CANCELLED")
                            else -> lifecycleBody("CANCELLED")
                        }
                    }
                } finally { activeReads-- }
            }
        }
        val proofRevisions = mutableListOf<Int>()
        val api = object : AuthApi by bookings {
            override suspend fun activeCustomerSnapshot(access: String, epoch: Long) = snapshot
            override suspend fun activeCustomerChange(eventId: UUID, cursor: String, access: String, epoch: Long): String {
                val revision = cursor.first() - 'A'
                proofRevisions += revision
                return """{"aggregateRevision":$revision,"value":{"aggregateType":"BOOKING","aggregateId":"$bookingId","present":false,"active":$active,"historyAction":"INVALIDATE_ALL"}}"""
            }
            override suspend fun customerStream(cursor: String, access: String, epoch: Long, trackingBooking: UUID?, opened: () -> Unit,
                acceptFrame: (CustomerFrame) -> Unit) {
                opened()
                for (frame in frames) acceptFrame(frame)
            }
        }
        auth = AuthRepository(api, MemorySession(), dispatcher)
        val realtime = CustomerRealtime(auth, ProfileRepository(auth), backgroundScope, elapsed = { testScheduler.currentTime })
        val model = RideViewModel(auth, BookingCommands(auth, BookingMemoryStore()), dispatcher, realtime = realtime)
        try {
            auth.login(customer.email, "synthetic-password")
            runCurrent()
            model.show(BookingScope.ACTIVE, bookingId, true)
            realtime.foreground(this, true)
            runCurrent()
            assertEquals(BookingStatus.SEARCHING, model.state.value.detail?.status)
            cancelled = true
            val now = Instant.now()
            fun event(revision: Int): CustomerFrame {
                val token = ('A' + revision).toString().repeat(66)
                return CustomerFrame("booking.changed", token,
                    """{"schemaVersion":1,"eventId":"${UUID.randomUUID()}","eventType":"booking.changed","aggregateType":"BOOKING","aggregateId":"$bookingId","aggregateRevision":$revision,"occurredAt":"$now","expiresAt":"${now.plusSeconds(60)}","cursor":"$token","payload":{"snapshotId":"$bookingId"}}""")
            }
            frames.send(event(1))
            runCurrent()
            assertTrue(realtime.state.value.healthy)
            assertEquals(1, failures)
            when (scenario) {
                "in flight" -> {
                    frames.send(event(2)); runCurrent()
                    assertEquals(1, activeReads)
                    assertFalse(model.state.value.fresh)
                    olderResponse.complete(Unit)
                    runCurrent()
                    frames.send(event(3)); runCurrent()
                    assertEquals(listOf(1, 2, 3), proofRevisions)
                }
                "timeout" -> {
                    advanceTimeBy(34_999); runCurrent()
                    assertEquals(1, failures)
                    advanceTimeBy(12_001); runCurrent()
                    assertEquals(2, failures)
                    assertFalse(model.state.value.fresh)
                    advanceTimeBy(22_000); runCurrent()
                }
                "switch", "logout", "rotation", "hidden" -> {
                    val oldRevision = auth.state.value.revision
                    when (scenario) {
                        "switch" -> model.show(BookingScope.ACTIVE, nextBooking, true)
                        "logout" -> auth.logout()
                        "hidden" -> model.show(BookingScope.ACTIVE, bookingId, false)
                        "rotation" -> {
                            unauthorized = true
                            auth.request("GET", "/api/v1/customers/me")
                            assertTrue(auth.state.value.revision > oldRevision)
                        }
                    }
                    advanceTimeBy(16_000); runCurrent()
                    assertEquals(1, requests.count { it == oldRevision })
                    when (scenario) {
                        "switch" -> assertEquals(nextBooking, model.state.value.detail?.id)
                        "logout" -> assertNull(model.state.value.detail)
                        "hidden" -> assertFalse(model.state.value.fresh)
                        "rotation" -> assertEquals(BookingStatus.CANCELLED, model.state.value.detail?.status)
                    }
                }
                else -> {
                    advanceTimeBy(11_999); runCurrent()
                    assertEquals(1, failures)
                    advanceTimeBy(3_001); runCurrent()
                }
            }
            if (scenario !in setOf("switch", "logout", "hidden"))
                assertEquals(BookingStatus.CANCELLED, model.state.value.detail?.status)
            assertEquals(1, peakReads)
            val recoveredReads = bookings.calls.size
            advanceTimeBy(1_800_000); runCurrent()
            assertEquals(recoveredReads, bookings.calls.size)
            assertTrue(bookings.paymentCalls.isEmpty())
        } finally {
            model.viewModelScope.cancel()
            realtime.foreground(this, false)
            runCurrent()
        }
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
                        val receipt = """{"bookingId":"$bookingId","currency":"EUR","amount":2.46,"mode":"GOPAY","environment":"SANDBOX","status":"AUTHORIZED"}"""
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

    private fun driverPosition(observed: Instant) = """{"latitude":48,"longitude":17,"accuracyMeters":5,
        "observedAt":"$observed","expiresAt":"${observed.plusSeconds(45)}"}"""
}
