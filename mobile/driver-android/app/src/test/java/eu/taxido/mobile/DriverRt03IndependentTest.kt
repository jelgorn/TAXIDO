package eu.taxido.mobile

import eu.taxido.mobile.core.location.LocationClock
import eu.taxido.mobile.core.network.*
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.offers.OfferStatus
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.*
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class DriverRt03IndependentTest {
    private val f = DriverFixtures
    private val owner = Any()
    private val second = UUID.fromString("23e4567e-e89b-12d3-a456-426614174005")

    private fun offer(id: UUID = f.offer, status: String = "OFFERED", createdAfterSeconds: Long = 0,
        serverAfterSeconds: Long = createdAfterSeconds): String {
        val created = f.time.plusSeconds(createdAfterSeconds)
        val booking = if (id == f.offer) f.booking else f.account
        return f.offer(status = status, expires = created.plusSeconds(15)).dropLast(1)
            .replace(f.offer.toString(), id.toString()).replace(f.booking.toString(), booking.toString())
            .replace("\"createdAt\":\"${f.time}\"", "\"createdAt\":\"$created\"") + ""","serverNow":"${f.time.plusSeconds(serverAfterSeconds)}"}"""
    }

    private fun page(vararg items: String, number: Int = 0, hasNext: Boolean = false) =
        """{"items":[${items.joinToString(",")}],"page":$number,"size":20,"hasNext":$hasNext}"""

    private inner class Api : DriverFixtures.Api() {
        var snapshotOffers = ""
        var snapshotFailure: Failure? = null
        var snapshotRetryAfter = 0L
        var restPage = page()
        var snapshotGate: CompletableDeferred<Unit>? = null
        var beforeSnapshot: suspend () -> Unit = {}
        var snapshotWatermark = "snapshot"
        var proofGate: CompletableDeferred<Unit>? = null
        var receiptGate: CompletableDeferred<Unit>? = null
        var streamAvailable = true
        var opens = 0
        var activeStreams = 0
        var maxStreams = 0
        val requests = mutableListOf<DriverRealtimeRequest>()
        val streamCursors = mutableListOf<String>()
        val frames = Channel<DriverFrame>(Channel.UNLIMITED)
        val disconnect = CompletableDeferred<Unit>()
        val startedReceipt = CompletableDeferred<Unit>()
        var disconnectFirstStream = false

        init {
            responseFor = { call -> if (call.path.endsWith("/offers")) restPage else null }
        }

        private fun projection(offers: String) =
            """{"readiness":{"profile":$profile,"activeVehicle":$readinessVehicle,"activeBooking":null},"profile":{"displayName":null,"profileImageReference":null},"offers":[$offers],"paymentRecovery":[],"activePayment":null}"""

        override suspend fun stream(cursor: String, access: String, epoch: Long, opened: () -> Unit, heartbeat: () -> Unit, frame: (DriverFrame) -> Unit) = coroutineScope {
            opens++
            streamCursors += cursor
            if (!streamAvailable) throw AuthException(Failure.UNAVAILABLE)
            activeStreams++
            maxStreams = maxOf(maxStreams, activeStreams)
            try {
                opened()
                val pulses = launch(start = CoroutineStart.UNDISPATCHED) {
                    while (true) {
                        heartbeat()
                        delay(4000)
                    }
                }
                try {
                    if (disconnectFirstStream && opens == 1) disconnect.await()
                    else for (item in frames) frame(item)
                } finally { pulses.cancel() }
            } finally { activeStreams-- }
        }

        override suspend fun realtime(request: DriverRealtimeRequest, access: String, epoch: Long): String {
            requests += request
            if (failure == Failure.NETWORK) throw AuthException(Failure.NETWORK)
            return when (request) {
                DriverRealtimeRequest.Snapshot -> {
                    snapshotFailure?.let { throw AuthException(it, retryAfterMillis = snapshotRetryAfter) }
                    beforeSnapshot()
                    val captured = projection(snapshotOffers)
                    val watermark = snapshotWatermark
                    snapshotGate?.let { withContext(NonCancellable) { it.await() } }
                    """{"value":$captured,"watermark":"$watermark","historyAction":"INVALIDATE_ALL"}"""
                }
                is DriverRealtimeRequest.Receipt -> {
                    startedReceipt.complete(Unit)
                    receiptGate?.await()
                    ""
                }
                is DriverRealtimeRequest.Proof -> {
                    val cursor = requireNotNull(request.cursor)
                    val isOffer = cursor.startsWith("offer-position")
                    val type = if (isOffer) "OFFER" else "DRIVER_READINESS"
                    val id = if (isOffer) f.offer else f.driver
                    val active = projection(if (isOffer) offer() else "")
                    val revision = cursor.substringAfterLast('-').toLongOrNull() ?: 1L
                    proofGate?.await()
                    """{"value":{"aggregateType":"$type","aggregateId":"$id","present":true,"active":$active,"historyAction":"INVALIDATE_ALL"},"aggregateRevision":$revision}"""
                }
            }
        }
    }

    private fun event(isOffer: Boolean, revision: Long = 1): DriverFrame {
        val name = if (isOffer) "offer.changed" else "readiness.changed"
        val type = if (isOffer) "OFFER" else "DRIVER_READINESS"
        val id = if (isOffer) f.offer else f.driver
        val eventId = if (revision > 1) UUID(0, revision) else if (isOffer) f.booking else f.account
        val position = if (isOffer) "offer-position" else "readiness-position"
        val cursor = if (revision == 1L) position else "$position-$revision"
        return DriverFrame(name, cursor, """{"eventId":"$eventId","eventType":"$name","aggregateType":"$type","aggregateId":"$id","schemaVersion":1,"aggregateRevision":$revision,"cursor":"$cursor","occurredAt":"${f.time}","expiresAt":"${f.time.plusSeconds(15)}","payload":{"snapshotId":"$id"}}""")
    }

    private suspend fun TestScope.start(api: Api, polling: OfferPollingPolicy = OfferPollingPolicy()):
        Pair<DriverSessionCoordinator, DriverRepository> {
        val initial = f.repository(api).first
        val clock = object : LocationClock {
            override fun elapsedNanos() = testScheduler.currentTime * 1_000_000L
            override fun now() = f.time.plusMillis(testScheduler.currentTime)
        }
        val repository = DriverRepository(initial.auth, initial.identity, initial.epoch, clock::elapsedNanos)
        val coordinator = DriverSessionCoordinator(repository, clock, backgroundScope, polling, realtimeEnabled = true, jitter = { 0 })
        coordinator.foreground(owner, true, 0)
        runCurrent()
        return coordinator to repository
    }

    @Test fun reconnectDoesNotDiscardRestDiscoveredOfferBeforeReplay() = runTest {
        val api = Api().apply { streamAvailable = false; restPage = page(offer(second)) }
        val (coordinator, _) = start(api)
        assertEquals(DriverTransport.REST_FALLBACK, coordinator.state.value.transport)
        assertEquals(listOf(second), coordinator.state.value.offers?.items?.map { it.offerId })
        api.streamAvailable = true
        advanceTimeBy(1500)
        runCurrent()
        assertEquals(DriverTransport.HEALTHY, coordinator.state.value.transport)
        assertEquals("snapshot", coordinator.state.value.checkpoint?.cursor)
        assertEquals("A reconnect header supplies no newer offer facts", listOf(second), coordinator.state.value.offers?.items?.map { it.offerId })
    }

    @Test fun fallbackDiscoversSuccessorWhileTheFirstDetailIsUnavailable() = runTest {
        val api = Api().apply {
            streamAvailable = false
            restPage = page(offer())
        }
        val (coordinator, _) = start(api)
        assertEquals(listOf(f.offer), coordinator.state.value.tracked.map { it.offerId })
        advanceTimeBy(1000)
        runCurrent()
        api.restPage = page(offer(second, createdAfterSeconds = 1), offer(status = "REVOKED"))
        val detailGate = CompletableDeferred<Unit>()
        try {
            api.onRequest = { call -> if (call.path.endsWith("/${f.offer}")) detailGate.await() }
            advanceTimeBy(4500)
            runCurrent()
            assertEquals(1L, coordinator.realtimeCounters.offerDetails)
            assertTrue("A successor should be visible at the next bounded list poll",
                coordinator.state.value.offers?.items?.any { it.offerId == second } == true)
        } finally { detailGate.complete(Unit) }
    }

    @Test fun reconnectDoesNotReinsertAnOfferRemovedByAuthoritativeDetail() = runTest {
        val api = Api().apply {
            disconnectFirstStream = true
            snapshotOffers = offer()
            offerResponse = offer(status = "REVOKED")
        }
        val (coordinator, _) = start(api)
        assertEquals(OfferStatus.OFFERED, coordinator.state.value.offers?.items?.single()?.status)
        api.streamAvailable = false
        api.disconnect.complete(Unit)
        runCurrent()
        advanceTimeBy(5000)
        runCurrent()
        assertTrue(coordinator.state.value.tracked.isEmpty())
        assertTrue(coordinator.state.value.offers?.items?.isEmpty() == true)
        val detailGate = CompletableDeferred<Unit>()
        try {
            api.onRequest = { call -> if (call.path.endsWith("/${f.offer}")) detailGate.await() }
            api.streamAvailable = true
            advanceTimeBy(5500)
            runCurrent()
            assertEquals(DriverTransport.HEALTHY, coordinator.state.value.transport)
            assertTrue("A transport-open callback cannot revive a revoked offer while the next detail is pending",
                coordinator.state.value.tracked.isEmpty() && coordinator.state.value.offers?.items?.isEmpty() == true)
        } finally { detailGate.complete(Unit) }
    }

    @Test fun delayedSnapshotCannotRollBackNewerRestPresence() = runTest {
        val snapshot = CompletableDeferred<Unit>()
        val thirdRead = CompletableDeferred<Unit>()
        val api = Api().apply { snapshotGate = snapshot }
        val (coordinator, _) = start(api)
        try {
            assertEquals(true, coordinator.state.value.display?.profile?.online)
            api.profile = api.profile.replace("\"online\":true", "\"online\":false")
            coordinator.refresh()
            assertEquals(false, coordinator.state.value.display?.profile?.online)
            api.onRequest = { call -> if (call.path.endsWith("/readiness")) thirdRead.await() }
            snapshot.complete(Unit)
            runCurrent()
            assertEquals("The older snapshot cannot restore online presence", false, coordinator.state.value.display?.profile?.online)
        } finally {
            snapshot.complete(Unit)
            thirdRead.complete(Unit)
        }
    }

    @Test fun logoutDuringSnapshotCannotOpenStreamOrPublish() = runTest {
        val gate = CompletableDeferred<Unit>()
        val api = Api().apply { snapshotGate = gate }
        val (coordinator, repository) = start(api)
        try {
            assertEquals(listOf(DriverRealtimeRequest.Snapshot), api.requests)
            repository.auth.logout()
            gate.complete(Unit)
            runCurrent()
            assertEquals(0, api.opens)
            assertNull(coordinator.state.value.checkpoint)
            assertNull(coordinator.state.value.display)
        } finally { gate.complete(Unit) }
    }

    @Test fun refreshDuringAckDoesNotRetryWithTheNewCredentials() = runTest {
        val gate = CompletableDeferred<Unit>()
        val api = Api().apply { receiptGate = gate }
        val (coordinator, repository) = start(api)
        api.frames.send(event(isOffer = true))
        runCurrent()
        assertTrue(api.startedReceipt.isCompleted)
        assertEquals("offer-position", coordinator.state.value.checkpoint?.cursor)
        var expire = true
        api.onRequest = {
            if (expire) {
                expire = false
                throw AuthException(Failure.UNAUTHORIZED)
            }
        }
        repository.readiness()
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        assertEquals(1, api.requests.count { it is DriverRealtimeRequest.Receipt })
        assertEquals(0L, coordinator.realtimeCounters.receiptsConfirmed)
        assertEquals("snapshot", coordinator.state.value.checkpoint?.cursor)
        assertEquals(1, api.maxStreams)
        assertEquals(2, api.opens)
    }

    @Test fun stalledTechnicalReceiptDoesNotHoldTheNextReadinessEvent() = runTest {
        val gate = CompletableDeferred<Unit>()
        val api = Api().apply { receiptGate = gate }
        val (coordinator, _) = start(api)
        api.frames.send(event(isOffer = true))
        runCurrent()
        assertTrue(api.startedReceipt.isCompleted)
        assertEquals("offer-position", coordinator.state.value.checkpoint?.cursor)
        api.frames.send(event(isOffer = false))
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals("A stalled receipt held the next event for at least 10 seconds",
            "readiness-position", coordinator.state.value.checkpoint?.cursor)
    }

    @Test fun zeroRetryAfterDoesNotProduceTwoWireRequestsWithinOneFallbackRead() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().code(503).addHeader("Retry-After", "0").build())
            server.enqueue(MockResponse.Builder().addHeader("Content-Type", "application/json").body(page()).build())
            val api = MobileHttpApi(server.url("/").toString(), debug = true)
            runCatching { api.requestChecked("GET", "/api/v1/drivers/me/offers", null, "access", 1, OfferQuery(0)) {} }
            assertEquals("A single scheduled offer read must make at most one HTTP request", 1, server.requestCount)
        }
    }

    @Test fun lateFallbackPageCannotOverrideTheHealthyProjection() = runTest {
        val gate = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val api = Api().apply {
            streamAvailable = false
            restPage = page(offer(second))
            onRequest = { call ->
                if (call.path.endsWith("/offers")) {
                    started.complete(Unit)
                    withContext(NonCancellable) { gate.await() }
                }
            }
        }
        val (coordinator, _) = start(api)
        try {
            assertTrue(started.isCompleted)
            api.streamAvailable = true
            advanceTimeBy(1500)
            runCurrent()
            assertEquals(DriverTransport.HEALTHY, coordinator.state.value.transport)
            gate.complete(Unit)
            runCurrent()
            assertEquals(emptyList<UUID>(), coordinator.state.value.offers?.items?.map { it.offerId })
        } finally { gate.complete(Unit) }
    }

    @Test fun openHistoryDoesNotStartANewPageForEveryEventInABurst() = runTest {
        var generation = 0L
        var requests = 0
        val finish = CompletableDeferred<Unit>()
        val history = DriverHistoryOwner(
            backgroundScope,
            history = { page, size ->
                requests++
                if (requests > 1) finish.await()
                DriverHistoryPage(emptyList(), page, size, false)
            },
            detail = { error("No selected detail") },
            checkSession = {},
            generation = { generation },
        )
        history.refresh()
        runCurrent()
        assertNotNull(history.state.value.page)
        repeat(5) {
            generation++
            history.invalidate()
            runCurrent()
            advanceTimeBy(100)
        }
        assertTrue("Five close invalidations should coalesce; observed ${requests - 1} refresh calls",
            requests <= 3)
    }

    @Test fun thirtyMinuteRequestBudgetForEightIdleSchedules() = runTest {
        data class Counts(val readiness: Int, val list: Int, val streams: Int, val snapshots: Int, val refreshes: Int)
        data class Schedule(val name: String, val foreground: Boolean, val service: Boolean, val online: Boolean,
            val sseAvailable: Boolean, val offline: Boolean, val restoreSse: Boolean, val expected: Counts)
        val schedules = listOf(
            Schedule("offline-fg", true, false, false, true, false, false, Counts(182, 0, 2, 2, 1)),
            Schedule("offline-bg", false, false, false, true, false, false, Counts(0, 0, 0, 0, 0)),
            Schedule("online-fg", true, false, true, true, false, false, Counts(182, 0, 2, 2, 1)),
            Schedule("online-bg", false, true, true, true, false, false, Counts(182, 0, 2, 2, 1)),
            Schedule("healthy", true, true, true, true, false, false, Counts(182, 0, 2, 2, 1)),
            Schedule("sse-unavailable", true, false, true, false, false, false, Counts(181, 360, 46, 2, 1)),
            Schedule("network-unavailable", true, false, true, false, true, false, Counts(32, 0, 0, 42, 0)),
            Schedule("return-to-sse", true, true, true, false, false, true, Counts(181, 181, 24, 2, 1)),
        )
        val clock = object : LocationClock {
            override fun elapsedNanos() = testScheduler.currentTime * 1_000_000L
            override fun now() = f.time.plusMillis(testScheduler.currentTime)
        }
        for (schedule in schedules) {
            val api = Api().apply {
                streamAvailable = schedule.sseAvailable
                if (!schedule.online) profile = profile.replace("\"online\":true", "\"online\":false")
                if (schedule.offline) failure = Failure.NETWORK
            }
            val initial = f.repository(api).first
            val repo = DriverRepository(initial.auth, initial.identity, initial.epoch, clock::elapsedNanos)
            val coordinator = DriverSessionCoordinator(repo, clock, backgroundScope, realtimeEnabled = true, jitter = { 0 })
            coordinator.foreground(owner, schedule.foreground, 0)
            coordinator.service(schedule.service)
            var rotations = 0
            api.onRefresh = { rotations++ }
            runCurrent()
            advanceTimeBy(900_000)
            var expired = true
            api.onRequest = {
                if (!schedule.offline && expired) {
                    expired = false
                    throw AuthException(Failure.UNAUTHORIZED)
                }
            }
            if (schedule.restoreSse) api.streamAvailable = true
            advanceTimeBy(900_000)
            val actual = Counts(api.calls.count { it.path.endsWith("/readiness") },
                api.calls.count { it.path.endsWith("/offers") }, api.opens,
                api.requests.count { it == DriverRealtimeRequest.Snapshot }, rotations)
            assertEquals(schedule.name, schedule.expected, actual)
            assertEquals(schedule.name, actual.readiness + actual.list, api.calls.size)
            assertTrue(schedule.name, api.requests.all { it == DriverRealtimeRequest.Snapshot })
            assertTrue(schedule.name, api.maxStreams <= 1)
            println("RT03 independent ${schedule.name} $actual")
            coordinator.close()
            runCurrent()
        }
    }

    @Test fun serviceKeepsTheSameStreamWhenTheActivityIsRecreated() = runTest {
        val api = Api()
        val (coordinator, _) = start(api)
        coordinator.service(true)
        runCurrent()
        coordinator.foreground(owner, false, null)
        runCurrent()
        val replacement = Any()
        coordinator.foreground(replacement, true, 0)
        runCurrent()
        assertEquals(1, api.opens)
        assertEquals(1, api.activeStreams)
        coordinator.foreground(replacement, false, null)
        coordinator.service(false)
        runCurrent()
        assertEquals(0, api.activeStreams)
        assertEquals(DriverTransport.STOPPED, coordinator.state.value.transport)
    }

    @Test fun aLaterWaiterCannotExtendFreshnessOfTheSharedOfferRead() = runTest {
        val gate = CompletableDeferred<Unit>()
        val api = Api().apply {
            offerResponse = offer()
            onRequest = { call -> if (call.path.endsWith("/${f.offer}")) gate.await() }
        }
        val (coordinator, _) = start(api)
        val first = async { coordinator.offerDetail(f.offer) }
        runCurrent()
        advanceTimeBy(4000)
        val secondWaiter = async { coordinator.offerDetail(f.offer) }
        runCurrent()
        assertEquals(1, api.calls.count { it.path.endsWith("/${f.offer}") })
        gate.complete(Unit)
        runCurrent()
        val expiresFromFirstObservation = first.await().actionDeadlineNanos
        assertEquals("Both callers consumed the same HTTP response", expiresFromFirstObservation,
            secondWaiter.await().actionDeadlineNanos)
    }

    @Test fun physicalOfferRegainsActionabilityAtFiveSecondsAndExpiresAtOriginalTtl() = runTest {
        val initiallyUnavailable = offer().replace("\"actionable\":true", "\"actionable\":false")
        val api = Api().apply { snapshotOffers = initiallyUnavailable; offerResponse = offer() }
        val (coordinator, _) = start(api)
        assertFalse(requireNotNull(coordinator.state.value.offers).items.single().actionable)
        advanceTimeBy(4999)
        runCurrent()
        assertEquals(0L, coordinator.realtimeCounters.offerDetails)
        advanceTimeBy(1)
        runCurrent()
        val restored = requireNotNull(coordinator.state.value.offers).items.single()
        assertTrue(restored.canRespond(f.time.plusSeconds(5), 5_000_000_000L))
        advanceTimeBy(10_000)
        runCurrent()
        assertTrue(requireNotNull(coordinator.state.value.offers).items.isEmpty())
        assertEquals(2L, coordinator.realtimeCounters.offerDetails)
        assertEquals(0L, coordinator.realtimeCounters.fallbackPages)
    }

    @Test fun delayedOfflineSnapshotPreservesNewerOnlinePresenceAndBootstrapsOnce() = runTest {
        val gate = CompletableDeferred<Unit>()
        val api = Api().apply {
            snapshotGate = gate
            profile = profile.replace("\"online\":true", "\"online\":false")
        }
        val (coordinator, _) = start(api)
        try {
            assertEquals(false, coordinator.state.value.display?.profile?.online)
            api.profile = f.profile
            coordinator.refresh()
            gate.complete(Unit)
            runCurrent()
            assertEquals(true, coordinator.state.value.display?.profile?.online)
            assertNull(coordinator.state.value.checkpoint)
            advanceTimeBy(1500)
            runCurrent()
            assertEquals(true, coordinator.state.value.checkpoint?.readiness?.profile?.online)
            advanceTimeBy(60_000)
            runCurrent()
            assertEquals(2L, coordinator.realtimeCounters.snapshots)
            assertEquals(1, api.opens)
        } finally { gate.complete(Unit) }
    }

    @Test fun snapshotAcrossBusinessMutationCannotCommitItsOldWatermark() = runTest {
        val gate = CompletableDeferred<Unit>()
        val api = Api().apply { snapshotGate = gate }
        val (coordinator, repository) = start(api)
        try {
            assertEquals(1L, coordinator.realtimeCounters.snapshots)
            coordinator.beginMutation(owner)
            repository.presence(f.intent(eu.taxido.mobile.feature.offers.DriverOperation.PRESENCE))
            coordinator.endMutation(owner)
            gate.complete(Unit)
            runCurrent()
            assertEquals(0, api.opens)
            assertNull(coordinator.state.value.checkpoint)
            advanceTimeBy(1500)
            runCurrent()
            assertEquals(false, coordinator.state.value.checkpoint?.readiness?.profile?.online)
            assertEquals(1, api.opens)
        } finally { gate.complete(Unit) }
    }

    @Test fun delayedProofCannotRollBackRestOrAdvanceTheCursor() = runTest {
        val gate = CompletableDeferred<Unit>()
        val api = Api().apply { proofGate = gate }
        val (coordinator, _) = start(api)
        api.frames.send(event(isOffer = false))
        runCurrent()
        assertEquals(1L, coordinator.realtimeCounters.proofs)
        api.profile = api.profile.replace("\"online\":true", "\"online\":false")
        coordinator.refresh()
        gate.complete(Unit)
        runCurrent()
        assertEquals(false, coordinator.state.value.display?.profile?.online)
        assertEquals("snapshot", coordinator.state.value.checkpoint?.cursor)
        advanceTimeBy(1500)
        runCurrent()
        api.frames.send(event(isOffer = false))
        runCurrent()
        assertEquals("readiness-position", coordinator.state.value.checkpoint?.cursor)
        assertEquals(false, coordinator.state.value.display?.profile?.online)
    }

    @Test fun receiptQueueIsBoundedAndExpiredEntriesAreNeverSent() = runTest {
        val api = Api().apply { receiptGate = CompletableDeferred() }
        val (coordinator, _) = start(api)
        for (revision in 1L..20) {
            api.frames.send(event(isOffer = true, revision))
            runCurrent()
        }
        assertEquals("offer-position-20", coordinator.state.value.checkpoint?.cursor)
        assertEquals(20L, coordinator.realtimeCounters.proofs)
        assertEquals(1, api.requests.count { it is DriverRealtimeRequest.Receipt })
        assertEquals(3L, coordinator.realtimeCounters.receiptsDropped)
        advanceTimeBy(15_000)
        runCurrent()
        assertEquals(1, api.requests.count { it is DriverRealtimeRequest.Receipt })
        assertEquals(0L, coordinator.realtimeCounters.receiptsConfirmed)
        assertNull(coordinator.state.value.receipt)
    }

    @Test fun rotatingTheSessionDiscardsQueuedReceiptsWithTheInFlightReceipt() = runTest {
        val gate = CompletableDeferred<Unit>()
        val api = Api().apply { receiptGate = gate }
        val (coordinator, repository) = start(api)
        for (revision in 1L..4) {
            api.frames.send(event(isOffer = true, revision))
            runCurrent()
        }
        assertEquals("offer-position-4", coordinator.state.value.checkpoint?.cursor)
        var expired = true
        api.onRequest = {
            if (expired) {
                expired = false
                throw AuthException(Failure.UNAUTHORIZED)
            }
        }
        repository.readiness()
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        assertEquals(1, api.requests.count { it is DriverRealtimeRequest.Receipt })
        assertEquals(0L, coordinator.realtimeCounters.receiptsConfirmed)
        assertEquals("snapshot", coordinator.state.value.checkpoint?.cursor)
        assertNull(coordinator.state.value.receipt)
    }

    @Test fun historyKeepsRefreshingDuringALongBurstAndPublishesTheLatestGeneration() = runTest {
        var generation = 0L
        var active = 0
        var maxActive = 0
        val starts = mutableListOf<Pair<Long, Long>>()
        val history = DriverHistoryOwner(
            backgroundScope,
            history = { page, size ->
                val sampled = generation
                starts += testScheduler.currentTime to sampled
                maxActive = maxOf(maxActive, ++active)
                try {
                    if (sampled > 0) delay(150)
                    DriverHistoryPage(emptyList(), page, size, sampled == 20L)
                } finally { active-- }
            },
            detail = { error("No selected detail") },
            checkSession = {},
            generation = { generation },
        )
        history.refresh()
        runCurrent()
        repeat(20) {
            generation++
            history.invalidate()
            assertNull(history.state.value.page)
            advanceTimeBy(100)
            runCurrent()
        }
        assertTrue(starts.count { it.second in 1..19 } >= 3)
        advanceTimeBy(800)
        runCurrent()
        assertEquals(1, maxActive)
        assertEquals(20L, starts.last().second)
        assertTrue(starts.drop(1).zipWithNext().all { (first, next) -> next.first - first.first >= 500 })
        assertTrue(history.state.value.page?.hasMore == true)
        val completed = starts.size
        history.clear()
        advanceTimeBy(5000)
        runCurrent()
        assertEquals(completed, starts.size)
    }

    @Test fun fallbackTransportKeepsPositiveRetryAfterAndLegacyReadBehavior() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().code(503).addHeader("Retry-After", "9").build())
            server.enqueue(MockResponse.Builder().code(503).addHeader("Retry-After", "0").build())
            server.enqueue(MockResponse.Builder().addHeader("Content-Type", "application/json").body(page()).build())
            val api = MobileHttpApi(server.url("/").toString(), debug = true)
            val path = "/api/v1/drivers/me/offers"
            val unavailable = runCatching { api.requestChecked("GET", path, null, "access", 1, OfferQuery(0)) {} }
                .exceptionOrNull() as AuthException
            assertEquals(9000L, unavailable.retryAfterMillis)
            assertEquals(1, server.requestCount)
            assertEquals(page(), api.request("GET", path, null, "access", 1, OfferQuery(0)))
            assertEquals(3, server.requestCount)
        }
    }

    @Test fun equivalentScheduledReadinessFencesOlderProofOfAnEndedAssignment() = runTest {
        val gate = CompletableDeferred<Unit>()
        val api = Api().apply { proofGate = gate }
        val (coordinator, _) = start(api)
        val before = requireNotNull(coordinator.authority())
        assertEquals(f.vehicle, before.snapshot.vehicle?.vehicleId)
        advanceTimeBy(9_000)
        api.readinessVehicle = "null"
        api.frames.send(event(isOffer = false))
        runCurrent()
        assertEquals(1L, coordinator.realtimeCounters.proofs)
        api.readinessVehicle = f.car
        advanceTimeBy(1_000)
        runCurrent()
        val renewed = requireNotNull(coordinator.authority())
        assertNotSame(before, renewed)
        assertEquals(before.snapshot, renewed.snapshot)
        val recheck = CompletableDeferred<Unit>()
        api.onRequest = { call -> if (call.path.endsWith("/readiness")) recheck.await() }
        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf(f.vehicle, "snapshot"), listOf(coordinator.state.value.display?.vehicle?.vehicleId,
            coordinator.state.value.checkpoint?.cursor))
    }

    @Test fun matchingScheduledReadinessDoesNotStarveSlowProofs() = runTest {
        val api = Api()
        val (coordinator, _) = start(api)
        for (revision in 1L..8) {
            val gate = CompletableDeferred<Unit>()
            api.proofGate = gate
            advanceTimeBy(if (revision == 1L) 9_000 else 8_000)
            val frame = event(isOffer = false, revision).let {
                DriverFrame(it.event, it.cursor, it.data.replace(f.time.plusSeconds(15).toString(),
                    f.time.plusMillis(testScheduler.currentTime + 15_000).toString()))
            }
            api.frames.send(frame)
            runCurrent()
            val readsBefore = coordinator.realtimeCounters.readinessRequests
            advanceTimeBy(2_000)
            runCurrent()
            assertTrue(coordinator.realtimeCounters.readinessRequests > readsBefore)
            gate.complete(Unit)
            runCurrent()
            assertEquals(frame.cursor, coordinator.state.value.checkpoint?.cursor)
        }
        assertEquals(0L, coordinator.realtimeCounters.staleDrops)
        assertEquals(1, api.opens)
    }

    @Test fun fallbackDiscoveryThenIdleReconnectKeepsVariantBRecovery() = runTest {
        val a = offer().replace("\"actionable\":true", "\"actionable\":false")
        val b = offer(second, createdAfterSeconds = 4)
        val detailGate = CompletableDeferred<Unit>()
        val listStarts = mutableListOf<Long>()
        val api = Api().apply {
            streamAvailable = false
            snapshotOffers = a
            restPage = page(a)
            onRequest = { call ->
                if (call.path.endsWith("/offers")) listStarts += testScheduler.currentTime
                if (call.path.endsWith("/${f.offer}")) detailGate.await()
            }
            responseFor = { call -> when {
                call.path.endsWith("/offers") -> restPage
                call.path.endsWith("/$second") -> b
                else -> null
            } }
            offerResponse = offer()
        }
        val (coordinator, _) = start(api)
        assertFalse(coordinator.state.value.offers!!.items.single().actionable)
        advanceTimeBy(4_000)
        api.restPage = page(b, a)
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(listOf(second, f.offer), coordinator.state.value.offers!!.items.map { it.offerId })
        detailGate.complete(Unit)
        runCurrent()
        assertTrue(coordinator.state.value.offers!!.items.first { it.offerId == f.offer }.canRespond(f.time.plusSeconds(5), 5_000_000_000L))
        api.streamAvailable = true
        advanceTimeBy(5_500)
        runCurrent()
        assertEquals(DriverTransport.HEALTHY, coordinator.state.value.transport)
        assertEquals("snapshot", coordinator.state.value.checkpoint?.cursor)
        assertEquals(setOf(second, f.offer), coordinator.state.value.offers!!.items.map { it.offerId }.toSet())
        advanceTimeBy(11_000)
        runCurrent()
        assertEquals(listOf(0L, 5_000L, 10_000L), listStarts)
        assertTrue(coordinator.state.value.offers!!.items.isEmpty())
    }

    @Test fun receiptQueueOverflowFollowedByRotationCannotLeakOldReceipts() = runTest {
        val gate = CompletableDeferred<Unit>()
        val api = Api().apply { receiptGate = gate }
        val (coordinator, repository) = start(api)
        for (revision in 1L..20) {
            api.frames.send(event(isOffer = true, revision))
            runCurrent()
        }
        assertEquals(3L, coordinator.realtimeCounters.receiptsDropped)
        assertEquals("offer-position-20", coordinator.state.value.checkpoint?.cursor)
        assertEquals(0L, coordinator.realtimeCounters.receiptsConfirmed)
        // The offer remains live across rotation, so the complete active snapshot still includes it.
        api.snapshotOffers = offer()
        var expired = true
        api.onRequest = {
            if (expired) {
                expired = false
                throw AuthException(Failure.UNAUTHORIZED)
            }
        }
        repository.readiness()
        runCurrent()
        assertEquals("snapshot", coordinator.state.value.checkpoint?.cursor)
        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf("offer-position"), api.requests.filterIsInstance<DriverRealtimeRequest.Receipt>().map { it.cursor })
        assertEquals(0L, coordinator.realtimeCounters.receiptsConfirmed)
        api.frames.send(event(isOffer = true, 21L))
        runCurrent()
        assertEquals(listOf("offer-position", "offer-position-21"),
            api.requests.filterIsInstance<DriverRealtimeRequest.Receipt>().map { it.cursor })
        assertEquals(1L, coordinator.realtimeCounters.receiptsConfirmed)
    }

    @Test fun closingHistoryMidRecoveryDiscardsItsLateResultAndPendingGeneration() = runTest {
        val gate = CompletableDeferred<Unit>()
        var generation = 0L
        val starts = mutableListOf<Long>()
        val history = DriverHistoryOwner(backgroundScope,
            history = { page, size ->
                starts += generation
                if (generation > 0) withContext(NonCancellable) { gate.await() }
                DriverHistoryPage(emptyList(), page, size, true)
            },
            detail = { error("No selected detail") }, checkSession = {}, generation = { generation })
        history.refresh()
        runCurrent()
        assertNotNull(history.state.value.page)
        generation++
        history.invalidate()
        runCurrent()
        generation++
        history.invalidate()
        history.clear()
        gate.complete(Unit)
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(listOf(0L, 1L), starts)
        assertEquals(DriverHistoryState(), history.state.value)
    }

    @Test fun fallbackUnauthorizedRotatesWithoutRepeatingTheListWireRequest() = runBlocking {
        MockWebServer().use { server ->
            fun json(body: String) = MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build()
            fun tokens(access: String, refresh: String) = AuthJson.body(
                "accessToken" to access.repeat(43), "tokenType" to "Bearer",
                "expiresAt" to java.time.Instant.now().plusSeconds(900).toString(),
                "refreshToken" to refresh.repeat(43), "refreshExpiresAt" to java.time.Instant.now().plusSeconds(86400).toString())
            val identity = """{"accountId":"${f.account}","email":"synthetic@example.test","roles":["DRIVER"]}"""
            server.start()
            server.enqueue(json(tokens("a", "r")))
            server.enqueue(json(identity))
            server.enqueue(MockResponse.Builder().code(401).build())
            server.enqueue(json(tokens("b", "s")))
            server.enqueue(json(identity))
            server.enqueue(json(page()))
            val auth = eu.taxido.mobile.core.auth.AuthRepository(MobileHttpApi(server.url("/").toString(), true), DriverFixtures.RefreshStore())
            auth.login("synthetic@example.test", "synthetic")
            val initialRevision = auth.state.value.revision
            val repository = DriverRepository(auth, f.identity, auth.state.value.epoch)
            repeat(2) { server.takeRequest() }
            val error = runCatching { repository.fallbackOffers(0) }.exceptionOrNull() as AuthException
            assertEquals(Failure.STALE, error.failure)
            assertTrue(auth.state.value.revision > initialRevision)
            assertEquals(5, server.requestCount)
            val requests = List(3) { server.takeRequest() }
            assertEquals(listOf("/api/v1/drivers/me/offers", "/api/v1/auth/refresh", "/api/v1/auth/me"),
                requests.map { it.url.encodedPath })
            assertEquals("Bearer " + "a".repeat(43), requests[0].headers["Authorization"])
            assertEquals("Bearer " + "b".repeat(43), requests[2].headers["Authorization"])
            assertTrue(repository.fallbackOffers(0).items.isEmpty())
        }
    }

    @Test fun equivalentReadinessFencesConflictingRetrySnapshot() = runTest {
        val api = Api()
        val (coordinator, _) = start(api)
        api.frames.send(DriverFrame("resync-required", null, "{}"))
        runCurrent()
        assertNull(coordinator.state.value.checkpoint)
        val gate = CompletableDeferred<Unit>()
        api.snapshotGate = gate
        api.readinessVehicle = "null"
        advanceTimeBy(1_500)
        runCurrent()
        assertEquals(2L, coordinator.realtimeCounters.snapshots)
        api.readinessVehicle = f.car
        advanceTimeBy(8_500)
        runCurrent()
        assertEquals(f.vehicle, coordinator.authority()?.snapshot?.vehicle?.vehicleId)
        gate.complete(Unit)
        runCurrent()
        assertNull(coordinator.state.value.checkpoint)
        assertEquals(f.vehicle, coordinator.state.value.display?.vehicle?.vehicleId)
        advanceTimeBy(2_999)
        runCurrent()
        assertEquals(2L, coordinator.realtimeCounters.snapshots)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(3L, coordinator.realtimeCounters.snapshots)
        assertEquals(f.vehicle, coordinator.state.value.checkpoint?.readiness?.vehicle?.vehicleId)
    }

    @Test fun matchingProofOverlapsReadinessRefreshWithoutRestarting() = runTest {
        val gate = CompletableDeferred<Unit>()
        val api = Api().apply { proofGate = gate }
        val (coordinator, _) = start(api)
        advanceTimeBy(9000)
        val frame = event(isOffer = false)
        api.frames.send(frame)
        runCurrent()
        val readsBefore = coordinator.realtimeCounters.readinessRequests
        advanceTimeBy(1000)
        runCurrent()
        assertEquals(1L, coordinator.realtimeCounters.readinessRequests - readsBefore)
        assertEquals("snapshot", coordinator.state.value.checkpoint?.cursor)
        gate.complete(Unit)
        runCurrent()
        assertEquals(frame.cursor, coordinator.state.value.checkpoint?.cursor)
        assertEquals(1L, coordinator.realtimeCounters.proofs)
        assertEquals(0L, coordinator.realtimeCounters.staleDrops)
        assertEquals(0L, coordinator.realtimeCounters.reconnects)
        assertEquals(1, api.opens)
    }

    @Test fun equivalentFallbackListFencesConflictingSnapshot() = runTest {
        val api = Api().apply { snapshotFailure = Failure.UNAVAILABLE }
        val (coordinator, _) = start(api)
        assertEquals(1L, coordinator.realtimeCounters.fallbackPages)
        val gate = CompletableDeferred<Unit>()
        api.snapshotFailure = null
        api.snapshotGate = gate
        api.snapshotOffers = offer(second)
        advanceTimeBy(1_500)
        runCurrent()
        assertEquals(2L, coordinator.realtimeCounters.snapshots)
        api.snapshotOffers = ""
        api.restPage = page(offer(second, status = "REVOKED"))
        advanceTimeBy(3_500)
        runCurrent()
        assertEquals(2L, coordinator.realtimeCounters.fallbackPages)
        assertTrue(coordinator.state.value.offers!!.items.none { it.status == OfferStatus.OFFERED })
        gate.complete(Unit)
        runCurrent()
        assertNull(coordinator.state.value.checkpoint)
        assertTrue(coordinator.state.value.offers!!.items.none { it.status == OfferStatus.OFFERED })
        advanceTimeBy(3_000)
        runCurrent()
        assertEquals("snapshot", coordinator.state.value.checkpoint?.cursor)
        assertEquals(1, api.opens)
    }

    @Test fun equivalentOfferDetailFencesConflictingProof() = runTest {
        val unavailable = offer().replace("\"actionable\":true", "\"actionable\":false")
        val gate = CompletableDeferred<Unit>()
        val api = Api().apply {
            snapshotOffers = unavailable
            offerResponse = unavailable
            restPage = page(unavailable)
            proofGate = gate
        }
        val (coordinator, _) = start(api)
        advanceTimeBy(4_000)
        api.frames.send(event(isOffer = true))
        runCurrent()
        assertEquals(1L, coordinator.realtimeCounters.proofs)
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(1L, coordinator.realtimeCounters.offerDetails)
        assertFalse(coordinator.state.value.offers!!.items.single().actionable)
        gate.complete(Unit)
        runCurrent()
        assertEquals("snapshot", coordinator.state.value.checkpoint?.cursor)
        assertFalse(coordinator.state.value.offers!!.items.single().actionable)
        assertFalse(api.startedReceipt.isCompleted)
    }

    @Test fun matchingOfferProofSurvivesADetailTemporarilyDisablingActions() = runTest {
        val proof = CompletableDeferred<Unit>()
        val secondDetail = CompletableDeferred<Unit>()
        var details = 0
        val api = Api().apply {
            snapshotOffers = offer()
            offerResponse = offer()
            proofGate = proof
            onRequest = { call ->
                if (call.path.endsWith("/${f.offer}") && ++details == 2) secondDetail.await()
            }
        }
        val (coordinator, _) = start(api)
        advanceTimeBy(8_000)
        api.frames.send(event(isOffer = true))
        runCurrent()
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(2, details)
        assertFalse(coordinator.state.value.offers!!.items.single().actionable)
        proof.complete(Unit)
        runCurrent()
        assertEquals("offer-position", coordinator.state.value.checkpoint?.cursor)
        assertEquals(0L, coordinator.realtimeCounters.staleDrops)
        assertEquals(1, api.opens)
        secondDetail.complete(Unit)
    }

    @Test fun partialFallbackPageDoesNotFenceAnOfferOnAnotherPage() = runTest {
        val historyPage = page(offer(status = "REVOKED")).replace("\"hasNext\":false", "\"hasNext\":true")
        val api = Api().apply { snapshotFailure = Failure.UNAVAILABLE; restPage = historyPage }
        val (coordinator, _) = start(api)
        val gate = CompletableDeferred<Unit>()
        api.snapshotFailure = null
        api.snapshotGate = gate
        api.snapshotOffers = offer(second)
        advanceTimeBy(1_500)
        runCurrent()
        advanceTimeBy(3_500)
        runCurrent()
        assertEquals(2L, coordinator.realtimeCounters.fallbackPages)
        assertTrue(coordinator.state.value.offers!!.hasNext)
        gate.complete(Unit)
        runCurrent()
        assertEquals("snapshot", coordinator.state.value.checkpoint?.cursor)
        assertEquals(second, coordinator.state.value.offers?.items?.single()?.offerId)
        assertEquals(1, api.opens)
        assertEquals(0L, coordinator.realtimeCounters.staleDrops)
    }

    @Test fun failedReadinessDoesNotFenceAnOtherwiseValidProof() = runTest {
        val gate = CompletableDeferred<Unit>()
        val api = Api().apply { proofGate = gate }
        val (coordinator, _) = start(api)
        advanceTimeBy(9_000)
        api.readinessVehicle = "null"
        api.frames.send(event(isOffer = false))
        runCurrent()
        api.readinessProfileFailure = Failure.UNAVAILABLE
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(Failure.UNAVAILABLE, coordinator.state.value.failure)
        assertEquals(f.vehicle, coordinator.state.value.display?.vehicle?.vehicleId)
        gate.complete(Unit)
        runCurrent()
        assertEquals("readiness-position", coordinator.state.value.checkpoint?.cursor)
        assertNull(coordinator.state.value.checkpoint?.readiness?.vehicle)
        assertEquals(0L, coordinator.realtimeCounters.staleDrops)
    }

    @Test fun missingOfferDetailInvalidatesAnOlderProof() = runTest {
        val gate = CompletableDeferred<Unit>()
        val api = Api().apply {
            snapshotOffers = offer()
            proofGate = gate
            onRequest = { call -> if (call.path.endsWith("/${f.offer}")) throw AuthException(Failure.NOT_FOUND) }
        }
        val (coordinator, _) = start(api)
        advanceTimeBy(4_000)
        api.frames.send(event(isOffer = true))
        runCurrent()
        advanceTimeBy(1_000)
        runCurrent()
        assertTrue(coordinator.state.value.tracked.isEmpty())
        gate.complete(Unit)
        runCurrent()
        assertEquals("snapshot", coordinator.state.value.checkpoint?.cursor)
        assertTrue(coordinator.state.value.offers!!.items.isEmpty())
        assertFalse(api.startedReceipt.isCompleted)
    }

    @Test fun changingFallbackPagesAfterRevokedDetailDoesNotReviveOfferFromOlderSnapshot() = runTest {
        val history = (10L..29L).map { offer(UUID(0, it), status = "REVOKED", createdAfterSeconds = -it) }
        val firstPage = page(offer(), *history.take(19).toTypedArray())
            .replace("\"hasNext\":false", "\"hasNext\":true")
        val secondPage = page(history.last()).replace("\"page\":0", "\"page\":1")
        val snapshot = CompletableDeferred<Unit>()
        val list = CompletableDeferred<Unit>()
        val api = Api().apply {
            snapshotFailure = Failure.UNAVAILABLE
            restPage = firstPage
            offerResponse = offer(status = "REVOKED")
        }
        val (coordinator, _) = start(api)
        try {
            assertEquals(listOf(f.offer), coordinator.state.value.tracked.map { it.offerId })
            api.snapshotFailure = null
            api.snapshotGate = snapshot
            api.snapshotOffers = offer()
            advanceTimeBy(1_500)
            runCurrent()
            assertEquals(2L, coordinator.realtimeCounters.snapshots)
            api.restPage = secondPage
            api.onRequest = { call -> if (call.path.endsWith("/offers")) list.await() }
            coordinator.foreground(owner, true, 1)
            advanceTimeBy(3_500)
            runCurrent()
            assertEquals(1L, coordinator.realtimeCounters.offerDetails)
            assertTrue(coordinator.state.value.tracked.isEmpty())
            list.complete(Unit)
            runCurrent()
            assertEquals(1, coordinator.state.value.offers?.page)
            assertTrue(coordinator.state.value.offers!!.items.none { it.offerId == f.offer })
            snapshot.complete(Unit)
            runCurrent()
            assertEquals("Revoked offer and unapplied cursor must survive the delayed snapshot",
                Pair(null, emptyList<UUID>()),
                Pair(coordinator.state.value.checkpoint?.cursor, coordinator.state.value.tracked.map { it.offerId }))
        } finally {
            list.complete(Unit)
            snapshot.complete(Unit)
        }
    }

    @Test fun terminalDetailsSurviveRepeatedPageChangesAndRejectAnOlderSnapshot() {
        for (status in listOf("ACCEPTED", "DECLINED", "EXPIRED", "REVOKED")) runTest {
            val snapshot = CompletableDeferred<Unit>()
            val detail = CompletableDeferred<Unit>()
            val terminal = offer(status = status, serverAfterSeconds = if (status == "EXPIRED") 15 else 5)
            val api = Api().apply {
                snapshotFailure = Failure.UNAVAILABLE
                snapshotRetryAfter = 7_000
                restPage = page(offer(), hasNext = true)
                offerResponse = terminal
                onRequest = { call -> if (call.path.endsWith("/${f.offer}")) detail.await() }
            }
            val (coordinator, _) = start(api)
            try {
                api.snapshotFailure = null
                api.snapshotGate = snapshot
                api.snapshotOffers = offer()
                advanceTimeBy(4_000)
                coordinator.foreground(owner, true, 1)
                api.restPage = page(offer(UUID(0, 30), status = "REVOKED"), number = 1)
                advanceTimeBy(3_000)
                runCurrent()
                assertEquals(status, 2L, coordinator.realtimeCounters.snapshots)
                assertEquals(status, 1, coordinator.state.value.offers?.page)
                assertEquals(status, listOf(f.offer), coordinator.state.value.tracked.map { it.offerId })
                assertEquals(status, 1L, coordinator.realtimeCounters.offerDetails)

                detail.complete(Unit)
                runCurrent()
                assertTrue(status, coordinator.state.value.tracked.isEmpty())
                coordinator.foreground(owner, true, 2)
                api.restPage = page(offer(second, createdAfterSeconds = 10), number = 2)
                advanceTimeBy(3_000)
                runCurrent()
                assertEquals(status, 2, coordinator.state.value.offers?.page)
                assertEquals(status, listOf(second), coordinator.state.value.tracked.map { it.offerId })
                snapshot.complete(Unit)
                runCurrent()
                assertNull(status, coordinator.state.value.checkpoint)
                assertEquals(status, listOf(second), coordinator.state.value.offers?.items?.map { it.offerId })
                assertEquals(status, 1L, coordinator.realtimeCounters.staleDrops)

                api.snapshotOffers = offer(second, createdAfterSeconds = 10)
                advanceTimeBy(3_000)
                runCurrent()
                assertEquals(status, "snapshot", coordinator.state.value.checkpoint?.cursor)
                assertEquals(status, listOf(second), coordinator.state.value.tracked.map { it.offerId })
            } finally {
                detail.complete(Unit)
                snapshot.complete(Unit)
            }
        }
    }

    @Test fun terminalDetailRejectsAnOlderOfferProofWithoutSendingReceipt() = runTest {
        val gate = CompletableDeferred<Unit>()
        val api = Api().apply {
            snapshotOffers = offer()
            offerResponse = offer(status = "DECLINED")
            proofGate = gate
        }
        val (coordinator, _) = start(api)
        advanceTimeBy(4_000)
        api.frames.send(event(isOffer = true))
        runCurrent()
        assertEquals(1L, coordinator.realtimeCounters.proofs)
        advanceTimeBy(1_000)
        runCurrent()
        assertTrue(coordinator.state.value.tracked.isEmpty())
        gate.complete(Unit)
        runCurrent()
        assertEquals("snapshot", coordinator.state.value.checkpoint?.cursor)
        assertTrue(coordinator.state.value.offers!!.items.isEmpty())
        assertFalse(api.startedReceipt.isCompleted)
        assertEquals(1L, coordinator.realtimeCounters.staleDrops)
    }

    @Test fun terminalDetailWinsOverFallbackListCapturedBeforeItCompleted() = runTest {
        val list = CompletableDeferred<Unit>()
        val detail = CompletableDeferred<Unit>()
        val api = Api().apply {
            streamAvailable = false
            snapshotOffers = offer()
            restPage = page(offer())
            offerResponse = offer(status = "ACCEPTED")
        }
        val (coordinator, _) = start(api)
        api.responseFor = { call -> when {
            call.path.endsWith("/offers") -> page(offer()).also { list.await() }
            call.path.endsWith("/${f.offer}") -> api.offerResponse.also { detail.await() }
            else -> null
        } }
        try {
            advanceTimeBy(5_000)
            runCurrent()
            assertEquals(2L, coordinator.realtimeCounters.fallbackPages)
            assertEquals(1L, coordinator.realtimeCounters.offerDetails)
            detail.complete(Unit)
            runCurrent()
            assertTrue(coordinator.state.value.tracked.isEmpty())
            list.complete(Unit)
            runCurrent()
            assertTrue(coordinator.state.value.offers!!.items.isEmpty())
            assertEquals("snapshot", coordinator.state.value.checkpoint?.cursor)
        } finally {
            detail.complete(Unit)
            list.complete(Unit)
        }
    }

    @Test fun localExpiryStaysPinnedUntilAnOlderSnapshotFinishes() = runTest {
        val gate = CompletableDeferred<Unit>()
        val api = Api().apply {
            snapshotFailure = Failure.UNAVAILABLE
            snapshotRetryAfter = 12_000
            restPage = page(offer(), hasNext = true)
            onRequest = { call -> if (call.path.endsWith("/${f.offer}")) throw AuthException(Failure.NETWORK) }
        }
        val (coordinator, _) = start(api)
        try {
            api.snapshotFailure = null
            api.snapshotOffers = offer()
            api.snapshotGate = gate
            coordinator.foreground(owner, true, 1)
            api.restPage = page(number = 1)
            advanceTimeBy(15_000)
            runCurrent()
            assertEquals(1, coordinator.state.value.offers?.page)
            assertTrue(coordinator.state.value.tracked.isEmpty())
            gate.complete(Unit)
            runCurrent()
            assertNull(coordinator.state.value.checkpoint)
            assertTrue(coordinator.state.value.offers!!.items.isEmpty())
            assertEquals(1L, coordinator.realtimeCounters.staleDrops)

            api.snapshotOffers = ""
            advanceTimeBy(3_000)
            runCurrent()
            assertEquals("snapshot", coordinator.state.value.checkpoint?.cursor)
            assertTrue(coordinator.state.value.tracked.isEmpty())
        } finally { gate.complete(Unit) }
    }

    @Test fun failedDetailLeavesMatchingProofFreeToAdvanceWithoutReconnect() = runTest {
        val gate = CompletableDeferred<Unit>()
        val api = Api().apply {
            snapshotOffers = offer()
            proofGate = gate
            onRequest = { call -> if (call.path.endsWith("/${f.offer}")) throw AuthException(Failure.UNAVAILABLE) }
        }
        val (coordinator, _) = start(api)
        advanceTimeBy(4_000)
        api.frames.send(event(isOffer = true))
        runCurrent()
        advanceTimeBy(1_000)
        runCurrent()
        assertFalse(coordinator.state.value.offers!!.items.single().actionable)
        gate.complete(Unit)
        runCurrent()
        assertEquals("offer-position", coordinator.state.value.checkpoint?.cursor)
        assertEquals(listOf(f.offer), coordinator.state.value.tracked.map { it.offerId })
        assertEquals(0L, coordinator.realtimeCounters.staleDrops)
        assertEquals(0L, coordinator.realtimeCounters.reconnects)
        assertEquals(0L, coordinator.realtimeCounters.resyncs)
    }

    @Test fun terminalEvidenceSurvivesCredentialRotationButDoesNotCrossAccounts() = runTest {
        val api = Api().apply {
            snapshotOffers = offer()
            offerResponse = offer(status = "REVOKED")
        }
        val (coordinator, repository) = start(api)
        assertEquals(OfferStatus.REVOKED, coordinator.offerDetail(f.offer).status)
        runCurrent()
        assertTrue(coordinator.state.value.tracked.isEmpty())
        val oldRevision = repository.auth.state.value.revision
        var expired = true
        api.onRequest = {
            if (expired) {
                expired = false
                throw AuthException(Failure.UNAUTHORIZED)
            }
        }
        repository.readiness()
        runCurrent()
        assertTrue(repository.auth.state.value.revision > oldRevision)
        assertNull(coordinator.state.value.checkpoint)
        assertTrue(coordinator.state.value.tracked.isEmpty())

        val newAccount = UUID(1, 1)
        api.identity = api.identity.copy(accountId = newAccount)
        api.profile = api.profile.replace(f.account.toString(), newAccount.toString())
        repository.auth.login("different@example.test", "synthetic")
        runCurrent()
        assertEquals(DriverReadState(), coordinator.state.value.copy(observationRevision = 0))
        val session = repository.auth.state.value
        val newRepository = DriverRepository(repository.auth, api.identity, session.epoch)
        val clock = object : LocationClock {
            override fun elapsedNanos() = testScheduler.currentTime * 1_000_000L
            override fun now() = f.time.plusMillis(testScheduler.currentTime)
        }
        val replacement = DriverSessionCoordinator(newRepository, clock, backgroundScope, realtimeEnabled = true, jitter = { 0 })
        replacement.foreground(owner, true, 0)
        runCurrent()
        assertEquals(newAccount, replacement.state.value.checkpoint?.readiness?.profile?.accountId)
        assertEquals("snapshot", replacement.state.value.checkpoint?.cursor)
        assertEquals(listOf(f.offer), replacement.state.value.tracked.map { it.offerId })
    }

    @Test fun capacityFencesOutstandingProofAndRetriesFreshSnapshotAfterExpiry() = runTest {
        val api = Api()
        val (coordinator, _) = start(api)
        api.responseFor = { call ->
            when {
                call.path.endsWith("/offers") -> page()
                call.path.contains("/offers/") -> offer(UUID.fromString(call.path.substringAfterLast('/')), status = "REVOKED")
                else -> null
            }
        }
        repeat(1024) { index ->
            assertEquals(OfferStatus.REVOKED, coordinator.offerDetail(UUID(2, index.toLong())).status)
        }
        val proof = CompletableDeferred<Unit>()
        api.proofGate = proof
        api.frames.send(event(isOffer = true))
        runCurrent()
        assertEquals(1L, coordinator.realtimeCounters.proofs)
        val overflow = runCatching { coordinator.offerDetail(UUID(2, 1024)) }.exceptionOrNull() as AuthException
        assertEquals(Failure.UNAVAILABLE, overflow.failure)
        runCurrent()
        assertNull(coordinator.state.value.offers)
        assertTrue(coordinator.state.value.tracked.isEmpty())
        assertEquals("snapshot", coordinator.state.value.checkpoint?.cursor)
        proof.complete(Unit)
        runCurrent()
        assertFalse(api.startedReceipt.isCompleted)
        advanceTimeBy(14_999)
        runCurrent()
        assertEquals(1L, coordinator.realtimeCounters.snapshots)
        api.snapshotOffers = offer(second, createdAfterSeconds = 15)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(2L, coordinator.realtimeCounters.snapshots)
        assertEquals("snapshot", coordinator.state.value.checkpoint?.cursor)
        assertEquals(listOf(second), coordinator.state.value.tracked.map { it.offerId })
        assertEquals(2, api.opens)
        assertEquals(OfferStatus.REVOKED, coordinator.offerDetail(UUID(2, 1024)).status)
    }

    @Test fun capacityKeepsOffersHiddenUntilRecoverySnapshotPublishes() = runTest {
        val api = Api()
        val (coordinator, repository) = start(api)
        val snapshot = CompletableDeferred<Unit>()
        val freshOffer = offer(second, createdAfterSeconds = 15)
        api.responseFor = { call -> when {
            call.path.endsWith("/offers") -> page(freshOffer)
            call.path.endsWith("/$second") -> freshOffer
            call.path.contains("/offers/") -> offer(UUID.fromString(call.path.substringAfterLast('/')), status = "REVOKED")
            else -> null
        } }
        repeat(1024) { coordinator.offerDetail(UUID(2, it.toLong())) }
        api.snapshotOffers = freshOffer
        api.snapshotGate = snapshot
        try {
            val overflow = runCatching { coordinator.offerDetail(UUID(2, 1024)) }.exceptionOrNull() as AuthException
            assertEquals(Failure.UNAVAILABLE, overflow.failure)
            runCurrent()
            assertNull(coordinator.state.value.offers)
            advanceTimeBy(15_000)
            runCurrent()
            assertEquals(2L, coordinator.realtimeCounters.snapshots)
            assertEquals(1, api.opens)
            coordinator.requireAuthority(requireNotNull(coordinator.authority()))
            repository.checkSession()
            val listed = coordinator.state.value.offers?.items?.map { it.offerId }
            val openedDetail = try { coordinator.offerDetail(second).offerId } catch (_: AuthException) { null }
            assertEquals("REST list and detail must stay hidden while the recovery snapshot is pending",
                Pair(null, null), Pair(listed, openedDetail))
        } finally { snapshot.complete(Unit) }
    }

    private fun capacityApi() = Api().apply {
        responseFor = { call -> when {
            call.path.endsWith("/offers") -> restPage
            call.path.contains("/offers/") -> offer(UUID.fromString(call.path.substringAfterLast('/')), status = "REVOKED")
            else -> null
        } }
    }

    private suspend fun DriverSessionCoordinator.assertDetailFailure(id: UUID, failure: Failure) {
        assertEquals(failure, (runCatching { offerDetail(id) }.exceptionOrNull() as? AuthException)?.failure)
    }

    private suspend fun TestScope.beginCapacityRecovery(coordinator: DriverSessionCoordinator, api: Api,
        snapshot: CompletableDeferred<Unit>) {
        repeat(1024) { coordinator.offerDetail(UUID(2, it.toLong())) }
        api.snapshotOffers = offer(second, createdAfterSeconds = 15)
        api.snapshotWatermark = "recovered"
        api.snapshotGate = snapshot
        coordinator.assertDetailFailure(UUID(2, 1024), Failure.UNAVAILABLE)
        runCurrent()
        advanceTimeBy(15_000)
        runCurrent()
        assertEquals(2L, coordinator.realtimeCounters.snapshots)
        assertEquals(1L, coordinator.realtimeCounters.fallbackPages)
        assertNull(coordinator.state.value.offers)
    }

    @Test fun currentFallbackForbiddenRevokesAuthorityDuringCapacityRecovery() = runTest {
        val api = capacityApi()
        val (coordinator, repository) = start(api)
        val snapshot = CompletableDeferred<Unit>()
        val list = CompletableDeferred<Unit>()
        api.onRequest = { call ->
            if (call.path.endsWith("/offers")) {
                list.await()
                throw AuthException(Failure.FORBIDDEN)
            }
        }
        try {
            beginCapacityRecovery(coordinator, api, snapshot)
            assertNotNull(coordinator.authority())
            repository.checkSession()
            list.complete(Unit)
            runCurrent()
            assertEquals(Failure.FORBIDDEN, coordinator.state.value.failure)
            assertNull(coordinator.authority())
            assertNull(coordinator.state.value.checkpoint)
            assertEquals(DriverTransport.STOPPED, coordinator.state.value.transport)
            snapshot.complete(Unit)
            runCurrent()
            assertNull(coordinator.authority())
            assertNull(coordinator.state.value.checkpoint)
            assertNull(coordinator.state.value.offers)
            assertEquals(listOf("snapshot"), api.streamCursors)
            assertEquals(0, api.activeStreams)
        } finally {
            list.complete(Unit)
            snapshot.complete(Unit)
        }
    }

    @Test fun currentFallbackUnavailablePublishesFailureAndRetriesDuringCapacityRecovery() = runTest {
        val api = capacityApi()
        val (coordinator, _) = start(api, OfferPollingPolicy(intervalMillis = 2_000))
        val snapshot = CompletableDeferred<Unit>()
        val lists = mutableListOf<Long>()
        api.onRequest = { call ->
            if (call.path.endsWith("/offers")) {
                lists += testScheduler.currentTime
                if (lists.size == 1) throw AuthException(Failure.UNAVAILABLE, retryAfterMillis = 6_000)
            }
        }
        try {
            beginCapacityRecovery(coordinator, api, snapshot)
            api.restPage = page(api.snapshotOffers)
            api.responseFor = { call -> when {
                call.path.endsWith("/offers") -> api.restPage
                call.path.endsWith("/$second") -> api.snapshotOffers
                else -> null
            } }
            assertEquals(Failure.UNAVAILABLE, coordinator.state.value.offerFailure)
            assertNotNull(coordinator.authority())
            assertEquals("snapshot", coordinator.state.value.checkpoint?.cursor)
            advanceTimeBy(5_999)
            runCurrent()
            assertEquals(listOf(15_000L), lists)
            advanceTimeBy(1)
            runCurrent()
            assertEquals(listOf(15_000L, 21_000L), lists)
            assertNull(coordinator.state.value.offers)
            coordinator.assertDetailFailure(second, Failure.STALE)
            assertEquals(listOf("snapshot"), api.streamCursors)

            snapshot.complete(Unit)
            runCurrent()
            assertEquals(1L, coordinator.realtimeCounters.projectionTimeouts)
            assertNull(coordinator.state.value.offers)
            api.snapshotOffers = offer(second, createdAfterSeconds = 15, serverAfterSeconds = 24)
            advanceTimeBy(3000)
            runCurrent()
            assertNull(coordinator.state.value.offerFailure)
            assertEquals(listOf(second), coordinator.state.value.offers?.items?.map { it.offerId })
            assertEquals(listOf("snapshot", "recovered"), api.streamCursors)
        } finally { snapshot.complete(Unit) }
    }

    private fun Api.holdFirstFallbackError(failure: Failure, release: CompletableDeferred<Unit>) {
        var first = true
        onRequest = { call ->
            if (first && call.path.endsWith("/offers")) {
                first = false
                withContext(NonCancellable) {
                    release.await()
                    throw AuthException(failure, retryAfterMillis = 60_000)
                }
            }
        }
    }

    @Test fun lateFallbackForbiddenCannotRevokeRecoveredAuthority() =
        assertLateFallbackErrorAfterRecovery(Failure.FORBIDDEN)

    @Test fun lateFallbackUnavailableCannotReplaceRecoveredState() =
        assertLateFallbackErrorAfterRecovery(Failure.UNAVAILABLE)

    private fun assertLateFallbackErrorAfterRecovery(failure: Failure) = runTest {
        val api = capacityApi()
        val (coordinator, _) = start(api)
        val list = CompletableDeferred<Unit>()
        val snapshot = CompletableDeferred<Unit>()
        api.holdFirstFallbackError(failure, list)
        try {
            beginCapacityRecovery(coordinator, api, snapshot)
            snapshot.complete(Unit)
            runCurrent()
            val recovered = coordinator.state.value
            assertEquals("recovered", recovered.checkpoint?.cursor)
            assertEquals(listOf(second), recovered.offers?.items?.map { it.offerId })
            assertNotNull(coordinator.authority())
            list.complete(Unit)
            runCurrent()
            assertEquals(recovered, coordinator.state.value)
            assertNotNull(coordinator.authority())
            assertEquals(listOf("snapshot", "recovered"), api.streamCursors)
        } finally {
            list.complete(Unit)
            snapshot.complete(Unit)
        }
    }

    private fun withHeldFallbackError(failure: Failure,
        verify: suspend TestScope.(Api, DriverSessionCoordinator, DriverRepository, CompletableDeferred<Unit>) -> Unit) = runTest {
        val list = CompletableDeferred<Unit>()
        val api = capacityApi().apply {
            streamAvailable = false
            holdFirstFallbackError(failure, list)
        }
        val (coordinator, repository) = start(api)
        try {
            assertEquals(1L, coordinator.realtimeCounters.fallbackPages)
            assertNotNull(coordinator.authority())
            verify(api, coordinator, repository, list)
        } finally { list.complete(Unit) }
    }

    @Test fun fallbackErrorFromOldOfferEpochCannotDelayNewFallback() =
        withHeldFallbackError(Failure.UNAVAILABLE) { api, coordinator, _, list ->
            val snapshot = CompletableDeferred<Unit>()
            try {
                repeat(1024) { coordinator.offerDetail(UUID(2, it.toLong())) }
                coordinator.assertDetailFailure(UUID(2, 1024), Failure.UNAVAILABLE)
                assertEquals(DriverTransport.REST_FALLBACK, coordinator.state.value.transport)
                val recovery = coordinator.state.value
                list.complete(Unit)
                runCurrent()
                assertEquals(recovery, coordinator.state.value)
                api.snapshotGate = snapshot
                advanceTimeBy(15_000)
                runCurrent()
                assertEquals(2L, coordinator.realtimeCounters.fallbackPages)
                assertNull(coordinator.state.value.offerFailure)
            } finally { snapshot.complete(Unit) }
        }

    @Test fun reviewProbeOldEpochErrorLeavesNextFallbackAtCapacityDeadline() =
        reviewProbeOldEpochFallbackDeadline(fail = true)

    @Test fun reviewProbeOldEpochSuccessLeavesNextFallbackAtCapacityDeadline() =
        reviewProbeOldEpochFallbackDeadline(fail = false)

    private fun reviewProbeOldEpochFallbackDeadline(fail: Boolean) = runTest {
        val list = CompletableDeferred<Unit>()
        val snapshot = CompletableDeferred<Unit>()
        val lists = mutableListOf<Long>()
        val api = capacityApi().apply {
            streamAvailable = false
            onRequest = { call ->
                if (call.path.endsWith("/offers")) {
                    lists += testScheduler.currentTime
                    if (lists.size == 1) {
                        list.await()
                        if (fail) throw AuthException(Failure.UNAVAILABLE, retryAfterMillis = 60_000)
                    }
                }
            }
        }
        val (coordinator, _) = start(api)
        try {
            assertEquals(listOf(0L), lists)
            repeat(1024) { coordinator.offerDetail(UUID(2, it.toLong())) }
            coordinator.assertDetailFailure(UUID(2, 1024), Failure.UNAVAILABLE)
            api.snapshotGate = snapshot
            advanceTimeBy(7_000)
            runCurrent()
            val beforeCompletion = coordinator.state.value
            val authority = requireNotNull(coordinator.authority())
            list.complete(Unit)
            runCurrent()
            assertNull(coordinator.state.value.offerFailure)
            assertEquals(beforeCompletion, coordinator.state.value)
            assertSame(authority, coordinator.authority())
            advanceTimeBy(10_001)
            runCurrent()
            assertEquals("fallback request start times in virtual milliseconds", listOf(0L, 15_000L), lists)
        } finally {
            list.complete(Unit)
            snapshot.complete(Unit)
        }
    }

    @Test fun obsoleteFallbackErrorPreservesConsecutiveFailures() =
        assertObsoleteFallbackPreservesConsecutiveFailures(fail = true)

    @Test fun obsoleteFallbackSuccessPreservesConsecutiveFailures() =
        assertObsoleteFallbackPreservesConsecutiveFailures(fail = false)

    private fun assertObsoleteFallbackPreservesConsecutiveFailures(fail: Boolean) = runTest {
        val list = CompletableDeferred<Unit>()
        val snapshot = CompletableDeferred<Unit>()
        val starts = mutableListOf<Long>()
        val api = capacityApi().apply {
            streamAvailable = false
            onRequest = { call ->
                if (call.path.endsWith("/offers")) {
                    starts += testScheduler.currentTime
                    when (starts.size) {
                        1, 2, 4, 6 -> throw AuthException(Failure.UNAVAILABLE)
                        3 -> {
                            list.await()
                            if (fail) throw AuthException(Failure.RATE_LIMITED, retryAfterMillis = 60_000)
                        }
                    }
                }
            }
        }
        val (coordinator, _) = start(api)
        try {
            advanceTimeBy(30_000)
            runCurrent()
            assertEquals(listOf(0L, 10_000L, 30_000L), starts)
            assertEquals(Failure.UNAVAILABLE, coordinator.state.value.offerFailure)

            repeat(1024) { coordinator.offerDetail(UUID(2, it.toLong())) }
            coordinator.assertDetailFailure(UUID(2, 1024), Failure.UNAVAILABLE)
            api.snapshotGate = snapshot
            advanceTimeBy(7_000)
            runCurrent()
            val beforeCompletion = coordinator.state.value
            list.complete(Unit)
            runCurrent()
            assertEquals(beforeCompletion, coordinator.state.value)

            // The fourth GET is the third current failure. The success at 85 s resets the count.
            advanceTimeBy(48_000)
            runCurrent()
            assertEquals(listOf(0L, 10_000L, 30_000L, 45_000L, 85_000L), starts)
            assertNull(coordinator.state.value.offers)
            advanceTimeBy(15_000)
            runCurrent()
            assertEquals(listOf(0L, 10_000L, 30_000L, 45_000L, 85_000L, 90_000L, 100_000L), starts)
        } finally {
            list.complete(Unit)
            snapshot.complete(Unit)
        }
    }

    @Test fun lateAndRepeatedObsoleteFallbacksRespectCapacityAndMinimumSpacing() = runTest {
        val firstList = CompletableDeferred<Unit>()
        val secondList = CompletableDeferred<Unit>()
        val firstSnapshot = CompletableDeferred<Unit>()
        val secondSnapshot = CompletableDeferred<Unit>()
        val starts = mutableListOf<Long>()
        val api = capacityApi().apply {
            streamAvailable = false
            onRequest = { call ->
                if (call.path.endsWith("/offers")) {
                    starts += testScheduler.currentTime
                    when (starts.size) {
                        1 -> withContext(NonCancellable) {
                            firstList.await()
                            throw AuthException(Failure.UNAVAILABLE, retryAfterMillis = 60_000)
                        }
                        3 -> secondList.await()
                    }
                }
            }
        }
        val (coordinator, _) = start(api)
        try {
            repeat(1024) { coordinator.offerDetail(UUID(2, it.toLong())) }
            coordinator.assertDetailFailure(UUID(2, 1024), Failure.UNAVAILABLE)
            api.snapshotGate = firstSnapshot
            advanceTimeBy(16_000)
            runCurrent()
            assertEquals(listOf(0L), starts)
            assertNull(coordinator.state.value.offers)
            firstList.complete(Unit)
            runCurrent()
            assertEquals(listOf(0L, 16_000L), starts)
            assertNull(coordinator.state.value.offerFailure)
            assertNull(coordinator.state.value.offers)

            firstSnapshot.complete(Unit)
            runCurrent()
            advanceTimeBy(5_000)
            runCurrent()
            assertEquals(listOf(0L, 16_000L, 21_000L), starts)
            repeat(1024) { coordinator.offerDetail(UUID(3, it.toLong())) }
            coordinator.assertDetailFailure(UUID(3, 1024), Failure.UNAVAILABLE)
            api.snapshotGate = secondSnapshot
            advanceTimeBy(1_000)
            runCurrent()
            secondList.complete(Unit)
            runCurrent()
            advanceTimeBy(13_999)
            runCurrent()
            assertEquals(listOf(0L, 16_000L, 21_000L), starts)
            advanceTimeBy(10_001)
            runCurrent()
            assertEquals(listOf(0L, 16_000L, 21_000L, 36_000L, 41_000L, 46_000L), starts)
            assertNull(coordinator.state.value.offers)
        } finally {
            firstList.complete(Unit)
            secondList.complete(Unit)
            firstSnapshot.complete(Unit)
            secondSnapshot.complete(Unit)
        }
    }

    @Test fun fallbackKeepsCurrentRetryAfterAndDiscardsPreviousPagesRetryAfter() = runTest {
        val list = CompletableDeferred<Unit>()
        val starts = mutableListOf<Long>()
        val api = Api().apply {
            streamAvailable = false
            responseFor = { call -> call.query?.let { page(number = it.page) } }
            onRequest = { call ->
                if (call.path.endsWith("/offers")) {
                    starts += testScheduler.currentTime
                    when (starts.size) {
                        1 -> throw AuthException(Failure.UNAVAILABLE, retryAfterMillis = 18_000)
                        2 -> withContext(NonCancellable) {
                            list.await()
                            throw AuthException(Failure.UNAVAILABLE, retryAfterMillis = 60_000)
                        }
                    }
                }
            }
        }
        val (coordinator, _) = start(api)
        try {
            assertEquals(Failure.UNAVAILABLE, coordinator.state.value.offerFailure)
            coordinator.foreground(owner, true, 1)
            runCurrent()
            advanceTimeBy(17_999)
            runCurrent()
            assertEquals(listOf(0L), starts)
            advanceTimeBy(1)
            runCurrent()
            assertEquals(listOf(0L, 18_000L), starts)
            coordinator.foreground(owner, true, 0)
            runCurrent()
            list.complete(Unit)
            runCurrent()
            advanceTimeBy(5_000)
            runCurrent()
            assertEquals(listOf(0L, 18_000L, 23_000L), starts)
            assertNull(coordinator.state.value.offerFailure)
        } finally { list.complete(Unit) }
    }

    @Test fun fallbackErrorForPreviousPageCannotRevokeAuthority() =
        withHeldFallbackError(Failure.FORBIDDEN) { api, coordinator, _, list ->
            api.restPage = page(number = 1)
            coordinator.foreground(owner, true, 1)
            runCurrent()
            list.complete(Unit)
            runCurrent()
            assertNotNull(coordinator.authority())
            assertNull(coordinator.state.value.failure)
            advanceTimeBy(5_000)
            runCurrent()
            assertEquals(1, coordinator.state.value.offers?.page)
        }

    @Test fun cancelledFallbackErrorCannotAffectReselectedPage() =
        withHeldFallbackError(Failure.UNAVAILABLE) { _, coordinator, _, list ->
            coordinator.foreground(owner, true, null)
            runCurrent()
            coordinator.foreground(owner, true, 0)
            runCurrent()
            list.complete(Unit)
            runCurrent()
            assertNull(coordinator.state.value.offerFailure)
            advanceTimeBy(5_000)
            runCurrent()
            assertEquals(0, coordinator.state.value.offers?.page)
        }

    @Test fun fallbackErrorAcrossBusinessMutationCannotRevokeAuthority() =
        withHeldFallbackError(Failure.FORBIDDEN) { api, coordinator, _, list ->
            coordinator.beginMutation(owner)
            list.complete(Unit)
            runCurrent()
            assertNull(coordinator.state.value.failure)
            api.streamAvailable = true
            coordinator.endMutation(owner)
            runCurrent()
            assertNotNull(coordinator.authority())
            assertEquals(DriverTransport.HEALTHY, coordinator.state.value.transport)
        }

    @Test fun fallbackErrorFromPreviousCredentialsCannotRevokeFreshAuthority() =
        withHeldFallbackError(Failure.FORBIDDEN) { api, coordinator, repository, list ->
            val revision = repository.auth.state.value.revision
            var expired = true
            api.onRequest = {
                if (expired) {
                    expired = false
                    throw AuthException(Failure.UNAUTHORIZED)
                }
            }
            api.streamAvailable = true
            repository.readiness()
            runCurrent()
            assertTrue(repository.auth.state.value.revision > revision)
            assertEquals(DriverTransport.HEALTHY, coordinator.state.value.transport)
            assertNotNull(coordinator.authority())
            val current = coordinator.state.value
            list.complete(Unit)
            runCurrent()
            assertEquals(current, coordinator.state.value)
        }

    @Test fun fallbackErrorFromClosedSessionCannotRepopulateState() =
        withHeldFallbackError(Failure.UNAVAILABLE) { _, coordinator, repository, list ->
            repository.auth.logout()
            runCurrent()
            val closed = coordinator.state.value
            assertNull(coordinator.authority())
            assertEquals(DriverReadState(), closed.copy(observationRevision = 0))
            list.complete(Unit)
            runCurrent()
            assertEquals(closed, coordinator.state.value)
        }

    @Test fun capacityFencesOverlappingReadsAndRecoversAgainFromANewWatermark() = runTest {
        val api = capacityApi()
        val (coordinator, _) = start(api)
        val oldDetail = CompletableDeferred<Unit>()
        val latePage = CompletableDeferred<Unit>()
        val snapshot = CompletableDeferred<Unit>()
        try {
            repeat(1023) { assertEquals(OfferStatus.REVOKED, coordinator.offerDetail(UUID(2, it.toLong())).status) }
            assertEquals(DriverTransport.HEALTHY, coordinator.state.value.transport)
            assertEquals(OfferStatus.REVOKED, coordinator.offerDetail(UUID(2, 1023)).status)
            assertEquals(DriverTransport.HEALTHY, coordinator.state.value.transport)
            api.onRequest = { call ->
                if (call.path.endsWith("/$second")) oldDetail.await()
                if (call.path.endsWith("/offers")) withContext(NonCancellable) { latePage.await() }
            }
            val first = async { coordinator.assertDetailFailure(second, Failure.STALE) }
            val overlapping = async { coordinator.assertDetailFailure(second, Failure.STALE) }
            runCurrent()
            assertEquals(1, api.calls.count { it.path.endsWith("/$second") })
            coordinator.assertDetailFailure(UUID(2, 1024), Failure.UNAVAILABLE)
            runCurrent()
            advanceTimeBy(14_999)
            runCurrent()
            coordinator.assertDetailFailure(f.offer, Failure.UNAVAILABLE)
            assertNull(coordinator.state.value.offers)
            assertEquals(1L, coordinator.realtimeCounters.snapshots)

            api.snapshotOffers = offer(second, createdAfterSeconds = 15)
            api.snapshotWatermark = "capacity-first"
            api.snapshotGate = snapshot
            advanceTimeBy(2)
            runCurrent()
            assertEquals(2L, coordinator.realtimeCounters.snapshots)
            assertEquals(1L, coordinator.realtimeCounters.fallbackPages)
            coordinator.assertDetailFailure(f.offer, Failure.STALE)
            assertNull(coordinator.state.value.offers)
            assertEquals("snapshot", coordinator.state.value.checkpoint?.cursor)

            snapshot.complete(Unit)
            runCurrent()
            assertEquals(listOf(second), coordinator.state.value.offers?.items?.map { it.offerId })
            oldDetail.complete(Unit)
            latePage.complete(Unit)
            runCurrent()
            first.await()
            overlapping.await()
            assertEquals(listOf(second), coordinator.state.value.offers?.items?.map { it.offerId })
            assertEquals(listOf("snapshot", "capacity-first"), api.streamCursors)

            // The recovered offer consumes one slot in the next capacity cycle.
            repeat(1023) { coordinator.offerDetail(UUID(3, it.toLong())) }
            coordinator.assertDetailFailure(UUID(3, 1023), Failure.UNAVAILABLE)
            api.snapshotOffers = offer(f.offer, createdAfterSeconds = 30)
            api.snapshotWatermark = "capacity-second"
            runCurrent()
            assertNull(coordinator.state.value.offers)
            advanceTimeBy(15_000)
            runCurrent()
            assertEquals(listOf(f.offer), coordinator.state.value.offers?.items?.map { it.offerId })
            assertEquals(listOf("snapshot", "capacity-first", "capacity-second"), api.streamCursors)
            assertEquals(1, api.maxStreams)
        } finally {
            oldDetail.complete(Unit)
            latePage.complete(Unit)
            snapshot.complete(Unit)
        }
    }

    @Test fun capacitySnapshotFailureAndTransportTimeoutKeepTheFenceThroughBackoff() = runTest {
        val api = capacityApi()
        val (coordinator, _) = start(api)
        repeat(1024) { coordinator.offerDetail(UUID(2, it.toLong())) }
        api.beforeSnapshot = {
            when (api.requests.count { it == DriverRealtimeRequest.Snapshot }) {
                2 -> throw AuthException(Failure.UNAVAILABLE, retryAfterMillis = 7_000)
                3 -> {
                    // Model the HTTP owner's cancellation and NETWORK result at its timeout.
                    withTimeoutOrNull(1_000) { CompletableDeferred<Unit>().await() }
                    throw AuthException(Failure.NETWORK)
                }
            }
        }
        api.restPage = page(offer(second, createdAfterSeconds = 15))
        coordinator.assertDetailFailure(UUID(2, 1024), Failure.UNAVAILABLE)
        runCurrent()
        advanceTimeBy(15_000)
        runCurrent()
        assertEquals(2L, coordinator.realtimeCounters.snapshots)
        assertNull(coordinator.state.value.offers)
        coordinator.assertDetailFailure(second, Failure.STALE)
        advanceTimeBy(6_999)
        runCurrent()
        assertEquals(2L, coordinator.realtimeCounters.snapshots)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(3L, coordinator.realtimeCounters.snapshots)
        advanceTimeBy(6_999)
        runCurrent()
        assertEquals(3L, coordinator.realtimeCounters.snapshots)
        assertEquals(listOf("snapshot"), api.streamCursors)
        assertEquals("snapshot", coordinator.state.value.checkpoint?.cursor)
        assertNull(coordinator.state.value.offers)
        coordinator.assertDetailFailure(second, Failure.STALE)

        api.snapshotOffers = offer(second, createdAfterSeconds = 29)
        api.snapshotWatermark = "after-timeout"
        advanceTimeBy(1)
        runCurrent()
        assertEquals(4L, coordinator.realtimeCounters.snapshots)
        assertEquals(listOf(second), coordinator.state.value.offers?.items?.map { it.offerId })
        assertEquals(listOf("snapshot", "after-timeout"), api.streamCursors)
        assertEquals(DriverTransport.HEALTHY, coordinator.state.value.transport)
        api.restPage = page(offer(f.offer, createdAfterSeconds = 29))
        api.responseFor = { call ->
            when {
                call.path.endsWith("/$second") -> api.snapshotOffers
                call.path.endsWith("/offers") -> api.restPage
                else -> null
            }
        }
        assertTrue(coordinator.offerDetail(second).actionable)
        api.frames.close()
        runCurrent()
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(DriverTransport.REST_FALLBACK, coordinator.state.value.transport)
        assertEquals(listOf(f.offer), coordinator.state.value.offers?.items?.map { it.offerId })
        assertEquals(4L, coordinator.realtimeCounters.snapshots)
    }

    @Test fun capacityRejectsConflictingAndPreviousCredentialSnapshots() = runTest {
        val api = capacityApi()
        val (coordinator, repository) = start(api)
        val conflict = CompletableDeferred<Unit>()
        val beforeRotation = CompletableDeferred<Unit>()
        val afterRotation = CompletableDeferred<Unit>()
        try {
            repeat(1024) { coordinator.offerDetail(UUID(2, it.toLong())) }
            coordinator.assertDetailFailure(UUID(2, 1024), Failure.UNAVAILABLE)
            runCurrent()
            api.readinessVehicle = "null"
            api.snapshotGate = conflict
            api.snapshotWatermark = "conflicting"
            advanceTimeBy(15_000)
            runCurrent()
            assertEquals(2L, coordinator.realtimeCounters.snapshots)
            api.readinessVehicle = f.car
            coordinator.refresh()
            conflict.complete(Unit)
            runCurrent()
            assertEquals("snapshot", coordinator.state.value.checkpoint?.cursor)
            assertNull(coordinator.state.value.offers)
            coordinator.assertDetailFailure(second, Failure.STALE)

            api.snapshotGate = beforeRotation
            api.snapshotWatermark = "old-credentials"
            advanceTimeBy(3_000)
            runCurrent()
            assertEquals(3L, coordinator.realtimeCounters.snapshots)
            val revision = repository.auth.state.value.revision
            var expired = true
            api.onRequest = {
                if (expired) {
                    expired = false
                    throw AuthException(Failure.UNAUTHORIZED)
                }
            }
            repository.readiness()
            runCurrent()
            assertTrue(repository.auth.state.value.revision > revision)
            api.snapshotGate = afterRotation
            api.snapshotWatermark = "current-credentials"
            api.snapshotOffers = offer(second, createdAfterSeconds = 18)
            beforeRotation.complete(Unit)
            runCurrent()
            assertEquals(4L, coordinator.realtimeCounters.snapshots)
            assertNull(coordinator.state.value.checkpoint)
            assertNull(coordinator.state.value.offers)
            assertEquals(listOf("snapshot"), api.streamCursors)
            coordinator.assertDetailFailure(second, Failure.STALE)
            afterRotation.complete(Unit)
            runCurrent()
            assertEquals("current-credentials", coordinator.state.value.checkpoint?.cursor)
            assertEquals(listOf(second), coordinator.state.value.offers?.items?.map { it.offerId })
            assertEquals(listOf("snapshot", "current-credentials"), api.streamCursors)
        } finally {
            conflict.complete(Unit)
            beforeRotation.complete(Unit)
            afterRotation.complete(Unit)
        }
    }

    @Test fun accountSwitchDiscardsThePendingCapacitySnapshot() = runTest {
        val api = capacityApi()
        val (coordinator, repository) = start(api)
        val snapshot = CompletableDeferred<Unit>()
        try {
            repeat(1024) { coordinator.offerDetail(UUID(2, it.toLong())) }
            coordinator.assertDetailFailure(UUID(2, 1024), Failure.UNAVAILABLE)
            runCurrent()
            api.snapshotOffers = offer(second, createdAfterSeconds = 15)
            api.snapshotGate = snapshot
            advanceTimeBy(15_000)
            runCurrent()
            assertEquals(2L, coordinator.realtimeCounters.snapshots)
            api.identity = api.identity.copy(accountId = UUID(1, 1))
            repository.auth.login("different@example.test", "synthetic")
            runCurrent()
            snapshot.complete(Unit)
            runCurrent()
            assertEquals(DriverReadState(), coordinator.state.value.copy(observationRevision = 0))
            assertEquals(listOf("snapshot"), api.streamCursors)
            coordinator.assertDetailFailure(second, Failure.STALE)
        } finally { snapshot.complete(Unit) }
    }
}
