package eu.taxido.mobile

import androidx.lifecycle.viewModelScope
import eu.taxido.mobile.core.location.ForegroundLocationSource
import eu.taxido.mobile.core.location.LocationClock
import eu.taxido.mobile.core.location.LocationEvent
import eu.taxido.mobile.core.network.*
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.offers.DriverCommands
import eu.taxido.mobile.feature.offers.DriverOperation
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class DriverRealtimeCoordinatorTest {
    private val f = DriverFixtures
    private val readiness = """{"profile":${f.profile},"activeVehicle":${f.car},"activeBooking":null}"""
    private val active = """{"readiness":$readiness,"profile":{"displayName":null,"profileImageReference":null},"offers":[],"paymentRecovery":[],"activePayment":null}"""
    private val snapshot = """{"value":$active,"watermark":"watermark","historyAction":"INVALIDATE_ALL"}"""
    private val event = UUID.randomUUID()
    private fun frame(revision: Long = 10, id: UUID = event) = DriverFrame("readiness.changed", "position-$revision",
        """{"eventId":"$id","eventType":"readiness.changed","aggregateType":"DRIVER_READINESS","aggregateId":"${f.driver}","schemaVersion":1,"aggregateRevision":$revision,"cursor":"position-$revision","occurredAt":"${f.time}","expiresAt":"${f.time.plusSeconds(60)}","payload":{"snapshotId":"${f.driver}"}}""")

    private fun offerFrame(revision: Long = 10, id: UUID = event): DriverFrame = frame(revision, id).let {
        DriverFrame("offer.changed", it.cursor, it.data.replace("readiness.changed", "offer.changed")
            .replace("DRIVER_READINESS", "OFFER").replace(f.driver.toString(), f.offer.toString()))
    }

    private inner class Api : DriverFixtures.Api() {
        val frames = Channel<DriverFrame?>(16)
        val cursors = mutableListOf<String>()
        val requests = mutableListOf<DriverRealtimeRequest>()
        var fail = false
        var sendHeartbeats = true
        var watermark = "watermark"
        var activeStreams = 0
        var maximumStreams = 0
        var offer: String? = null
        var offerProof = false
        var proofRevision = 10L
        var proofFailure: Failure? = null
        var receiptLoss = false
        var onProof: suspend () -> Unit = {}
        var onSnapshot: suspend () -> Unit = {}
        var onReceipt: suspend () -> Unit = {}
        var retryAfter = 0L
        override suspend fun stream(cursor: String, access: String, epoch: Long, opened: () -> Unit, heartbeat: () -> Unit, frame: (DriverFrame) -> Unit) = coroutineScope {
            cursors += cursor
            if (fail) throw AuthException(Failure.UNAVAILABLE, retryAfterMillis = retryAfter)
            activeStreams++
            maximumStreams = maxOf(maximumStreams, activeStreams)
            try {
                opened()
                val pulses = launch(start = CoroutineStart.UNDISPATCHED) {
                    while (true) {
                        if (sendHeartbeats) heartbeat()
                        delay(4000)
                    }
                }
                try {
                    for (value in frames) frame(value ?: return@coroutineScope)
                } finally { pulses.cancel() }
            } finally { activeStreams-- }
        }
        override suspend fun realtime(request: DriverRealtimeRequest, access: String, epoch: Long): String {
            requests += request
            if (failure == Failure.NETWORK) throw AuthException(Failure.NETWORK)
            val projection = active.replace(f.profile, profile).replace("\"offers\":[]", "\"offers\":[${offer.orEmpty()}]")
            if (request is DriverRealtimeRequest.Snapshot) {
                onSnapshot()
                return snapshot.replace(active, projection).replace("\"watermark\":\"watermark\"", "\"watermark\":\"$watermark\"")
            }
            if (request is DriverRealtimeRequest.Receipt) {
                onReceipt()
                if (receiptLoss) { receiptLoss = false; throw AuthException(Failure.NETWORK) }
                return ""
            }
            onProof()
            proofFailure?.let { throw AuthException(it) }
            val key = if (offer == null && !offerProof) "DRIVER_READINESS" to f.driver else "OFFER" to f.offer
            return """{"value":{"aggregateType":"${key.first}","aggregateId":"${key.second}","present":true,"active":$projection,"historyAction":"INVALIDATE_ALL"},"aggregateRevision":$proofRevision}"""
        }
    }

    @Test fun verifiedRemovalFencesDelayedDetailAndReplayedOfferAfterReconnect() = runTest {
        val open = f.offer(expires = f.time.plusSeconds(15)).dropLast(1) + ""","serverNow":"${f.time}"}"""
        val api = Api().apply { offer = open }
        val coordinator = start(api)
        assertTrue(coordinator.state.value.offers!!.items.single().actionable)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        api.responseFor = { request ->
            if (request.path.endsWith("/${f.offer}")) {
                entered.complete(Unit)
                release.await()
                open
            } else null
        }
        val delayed = async { runCatching { coordinator.offerDetail(f.offer) } }
        runCurrent()
        entered.await()
        api.offer = null
        api.offerProof = true
        api.frames.send(offerFrame())
        runCurrent()
        assertTrue(coordinator.endedOffer(f.offer))
        assertTrue(coordinator.state.value.offers!!.items.isEmpty())
        release.complete(Unit)
        runCurrent()
        assertTrue(delayed.await().isFailure)
        api.frames.send(null)
        advanceTimeBy(1800)
        runCurrent()
        assertTrue(api.cursors.size > 1)
        api.offer = open
        api.proofRevision = 11
        api.frames.send(offerFrame(11, UUID.randomUUID()))
        runCurrent()
        assertTrue(coordinator.endedOffer(f.offer))
        assertNotEquals("position-11", coordinator.state.value.checkpoint?.cursor)
        assertTrue(coordinator.state.value.offers?.items.orEmpty().none { it.actionable })
    }

    private suspend fun TestScope.start(api: Api, supplied: DriverRepository? = null): DriverSessionCoordinator {
        val repo = supplied ?: f.repository(api).first
        val clock = object : LocationClock {
            override fun elapsedNanos() = testScheduler.currentTime * 1000000
            override fun now() = f.time.plusMillis(testScheduler.currentTime)
        }
        return DriverSessionCoordinator(repo, clock, backgroundScope, realtimeEnabled = true, jitter = { 0 }).also {
            it.foreground(this, true, 0)
            it.service(true)
            runCurrent()
        }
    }

    @Test fun thirtyMinuteIdleProfilesIncludeAccessRotationAtFifteenMinutes() = runTest {
        data class Scenario(val name: String, val foreground: Boolean, val online: Boolean, val service: Boolean,
            val unavailable: Boolean = false, val networkDown: Boolean = false, val restored: Boolean = false)
        val scenarios = listOf(Scenario("offline-fg", true, false, false), Scenario("offline-bg", false, false, false),
            Scenario("online-fg", true, true, false), Scenario("online-bg", false, true, true),
            Scenario("healthy", true, true, true), Scenario("sse-unavailable", true, true, false, true),
            Scenario("network-unavailable", true, true, false, true, true),
            Scenario("return-to-sse", true, true, true, true, restored = true))
        for (scenario in scenarios) for (enabled in listOf(false, true)) {
            val api = Api().apply {
                responseFor = { call -> if (call.path.endsWith("/offers"))
                    """{"items":[],"page":0,"size":20,"hasNext":false}""" else null }
                fail = scenario.unavailable
                if (!scenario.online) profile = profile.replace("\"online\":true", "\"online\":false")
                if (scenario.networkDown) failure = Failure.NETWORK
            }
            val (repo, _) = f.repository(api)
            var rotations = 0
            api.onRefresh = { rotations++ }
            val clock = object : LocationClock {
                override fun elapsedNanos() = testScheduler.currentTime * 1000000
                override fun now() = f.time.plusMillis(testScheduler.currentTime)
            }
            val owner = Any()
            val coordinator = DriverSessionCoordinator(repo, clock, backgroundScope, realtimeEnabled = enabled, jitter = { 0 })
            coordinator.foreground(owner, scenario.foreground, 0)
            coordinator.service(scenario.service)
            runCurrent()
            advanceTimeBy(900000)
            // Model the server rejecting the old access token on the next authorized GET.
            var expired = true
            api.onRequest = {
                if (!scenario.networkDown && expired) { expired = false; throw AuthException(Failure.UNAUTHORIZED) }
            }
            if (scenario.restored) api.fail = false
            advanceTimeBy(900000)
            val counts = api.calls.groupingBy { it.path }.eachCount()
            val offers = counts["/api/v1/drivers/me/offers"] ?: 0
            if (!scenario.online || enabled && !scenario.unavailable) assertEquals(0, offers)
            if (enabled && scenario.unavailable) assertTrue(offers <= 360)
            if (scenario.online && !scenario.networkDown) assertEquals(1, rotations)
            assertTrue(counts.keys.all { it.endsWith("/readiness") || it.endsWith("/offers") })
            println("RT03 idle ${scenario.name} enabled=$enabled stream=${api.cursors.size} heartbeats=${coordinator.realtimeCounters.heartbeats} proofs=${coordinator.realtimeCounters.proofs} readiness=${counts["/api/v1/drivers/me/readiness"] ?: 0} offers=$offers snapshot=${api.requests.count { it is DriverRealtimeRequest.Snapshot }} refresh=$rotations")
            coordinator.close()
            runCurrent()
        }
    }

    @Test fun credentialRotationBootstrapsNewStreamAndFencesParkedProof() = runTest {
        val api = Api()
        val (repo, _) = f.repository(api)
        val coordinator = start(api, repo)
        val parked = CompletableDeferred<Unit>()
        try {
            api.frames.send(frame())
            runCurrent()
            assertEquals("position-10", coordinator.state.value.checkpoint?.cursor)
            api.onProof = { withContext(NonCancellable) { parked.await() } }
            api.frames.send(frame(11, UUID.randomUUID()))
            runCurrent()
            assertEquals(2, api.requests.count { it is DriverRealtimeRequest.Proof })
            var reject = true
            api.onRequest = {
                if (reject && it.path.endsWith("/drivers/me")) {
                    reject = false
                    throw AuthException(Failure.UNAUTHORIZED)
                }
            }
            val oldRevision = repo.auth.state.value.revision
            assertEquals(f.driver, repo.profile()?.driverId)
            api.watermark = "rotated-watermark"
            api.offer = f.offer(expires = f.time.plusSeconds(15)).dropLast(1) + ""","serverNow":"${f.time}"}"""
            runCurrent()
            assertEquals(0, api.activeStreams)
            parked.complete(Unit)
            runCurrent()
            val read = requireNotNull(coordinator.gpsAuthority())
            assertTrue(read.credentialRevision > oldRevision)
            assertEquals(listOf("watermark", "rotated-watermark"), api.cursors)
            assertEquals("rotated-watermark", coordinator.state.value.checkpoint?.cursor)
            assertEquals(2, api.requests.count { it is DriverRealtimeRequest.Snapshot })
            assertEquals(f.offer, coordinator.state.value.offers?.items?.single()?.offerId)
            assertEquals(1, api.maximumStreams)
        } finally { parked.complete(Unit); coordinator.close(); runCurrent() }
    }

    @Test fun silentOpenAndIdleStreamRecoverAnUnexpiredOfferAndResumeTheAppliedCursor() = runTest {
        for (initialHeartbeat in listOf(false, true)) {
            val begun = testScheduler.currentTime
            val api = Api().apply { sendHeartbeats = initialHeartbeat }
            val repo = f.repository(api).first
            val clock = object : LocationClock {
                override fun elapsedNanos() = (testScheduler.currentTime - begun) * 1_000_000L
                override fun now() = f.time.plusNanos(elapsedNanos())
            }
            val repository = DriverRepository(repo.auth, repo.identity, repo.epoch, clock::elapsedNanos)
            val coordinator = DriverSessionCoordinator(repository, clock, backgroundScope, realtimeEnabled = true, jitter = { 0 })
            coordinator.foreground(this, true, 0)
            runCurrent()
            assertEquals(1L, coordinator.realtimeCounters.streamOpens)
            assertEquals(if (initialHeartbeat) DriverTransport.HEALTHY else DriverTransport.CONNECTING, coordinator.state.value.transport)
            if (initialHeartbeat) {
                api.frames.send(frame())
                runCurrent()
            }
            val cursor = if (initialHeartbeat) "position-10" else "watermark"
            api.sendHeartbeats = false
            api.responseFor = { call ->
                if (!call.path.endsWith("/offers")) null else {
                    val offer = f.offer(expires = f.time.plusSeconds(15)).dropLast(1) + ""","serverNow":"${clock.now()}"}"""
                    """{"items":[$offer],"page":0,"size":20,"hasNext":false}"""
                }
            }
            advanceTimeBy(8999)
            runCurrent()
            assertEquals(0L, coordinator.realtimeCounters.fallbackPages)
            advanceTimeBy(1)
            runCurrent()
            assertEquals(DriverTransport.REST_FALLBACK, coordinator.state.value.transport)
            assertEquals(1L, coordinator.realtimeCounters.transportStalls)
            assertEquals(1L, coordinator.realtimeCounters.fallbackPages)
            assertEquals(0, api.activeStreams)
            val offer = requireNotNull(coordinator.state.value.offers?.items?.single())
            assertEquals(f.offer, offer.offerId)
            assertEquals(f.time.plusSeconds(15), offer.expiresAt)
            assertTrue(offer.canRespond(clock.now(), clock.elapsedNanos()))
            api.sendHeartbeats = true
            advanceTimeBy(1500)
            runCurrent()
            assertEquals(DriverTransport.HEALTHY, coordinator.state.value.transport)
            assertEquals(listOf("watermark", cursor), api.cursors)
            assertEquals(1, api.maximumStreams)
            advanceTimeBy(10_000)
            runCurrent()
            assertEquals(1L, coordinator.realtimeCounters.fallbackPages)
            coordinator.close()
            runCurrent()
        }
    }

    @Test fun proofAndSnapshotTimeoutIndependentlyOfStreamActivity() = runTest {
        val api = Api()
        val coordinator = start(api)
        api.onProof = { awaitCancellation() }
        advanceTimeBy(3500)
        api.frames.send(frame())
        runCurrent()
        advanceTimeBy(2999)
        runCurrent()
        assertEquals(DriverTransport.HEALTHY, coordinator.state.value.transport)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(DriverTransport.REST_FALLBACK, coordinator.state.value.transport)
        assertEquals("watermark", coordinator.state.value.checkpoint?.cursor)
        assertEquals(1L, coordinator.realtimeCounters.projectionTimeouts)
        assertEquals(0L, coordinator.realtimeCounters.transportStalls)
        coordinator.close()
        runCurrent()

        val hanging = Api().apply { onSnapshot = { awaitCancellation() } }
        val starting = start(hanging)
        advanceTimeBy(4000)
        runCurrent()
        assertEquals(DriverTransport.REST_FALLBACK, starting.state.value.transport)
        assertEquals(1L, starting.realtimeCounters.projectionTimeouts)
        assertEquals(1L, starting.realtimeCounters.fallbackPages)
        assertTrue(hanging.cursors.isEmpty())
        starting.close()
    }

    @Test fun queuedValidEventRefreshesWatchdogWhileEarlierProofIsPending() = runTest {
        val api = Api().apply { sendHeartbeats = false; onProof = { delay(2500) } }
        val coordinator = start(api)
        try {
            repeat(4) { api.frames.send(frame(id = UUID(0, it.toLong()))) }
            advanceTimeBy(8000)
            api.frames.send(frame(id = UUID(0, 4)))
            advanceTimeBy(1000)
            runCurrent()
            assertEquals(4L, coordinator.realtimeCounters.proofs)
            assertEquals(0L, coordinator.realtimeCounters.transportStalls)
            assertEquals(1, api.activeStreams)
            advanceTimeBy(3500)
            runCurrent()
            assertEquals(UUID(0, 4), coordinator.state.value.checkpoint?.lastEvent)
        } finally { coordinator.close() }
    }

    @Test fun fallbackResponseAfterOfferTtlCannotRestoreAnActionEvenIfReadinessIsFresh() = runTest {
        for (readinessStalls in listOf(false, true)) {
            val begun = testScheduler.currentTime
            val api = Api().apply { sendHeartbeats = false }
            val repo = f.repository(api).first
            val coordinator = start(api, DriverRepository(repo.auth, repo.identity, repo.epoch) {
                testScheduler.currentTime * 1_000_000L
            })
            try {
                api.fail = true
                api.onRequest = {
                    if (it.path.endsWith("/readiness") && readinessStalls) awaitCancellation()
                    if (it.path.endsWith("/offers")) delay(6100)
                }
                val offer = f.offer(expires = f.time.plusMillis(begun + 15_000))
                    .replace("\"createdAt\":\"${f.time}\"", "\"createdAt\":\"${f.time.plusMillis(begun)}\"").dropLast(1) +
                    ""","serverNow":"${f.time.plusMillis(begun + 9000)}"}"""
                api.responseFor = { if (it.path.endsWith("/offers")) """{"items":[$offer],"page":0,"size":20,"hasNext":false}""" else null }
                advanceTimeBy(9000)
                runCurrent()
                assertEquals(1L, coordinator.realtimeCounters.fallbackPages)
                advanceTimeBy(6100)
                runCurrent()
                assertEquals(!readinessStalls, coordinator.authority() != null)
                assertTrue(coordinator.state.value.offers?.items.orEmpty().isEmpty())
                assertTrue(coordinator.state.value.tracked.isEmpty())
            } finally { coordinator.close(); runCurrent() }
        }
    }

    @Test fun appliedOfferReachesConfirmedAcceptWithinOriginalTtlWithoutDecisionGet() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val api = Api()
        val repo = f.repository(api).first
        val clock = object : LocationClock {
            override fun elapsedNanos() = testScheduler.currentTime * 1_000_000L
            override fun now() = f.time.plusNanos(elapsedNanos())
        }
        val repository = DriverRepository(repo.auth, repo.identity, repo.epoch, clock::elapsedNanos)
        val coordinator = DriverSessionCoordinator(repository, clock, backgroundScope, realtimeEnabled = true, jitter = { 0 })
        val model = DriverViewModel(repository, DriverCommands(DriverFixtures.Store(), Dispatchers.Main),
            object : ForegroundLocationSource { override fun events() = emptyFlow<LocationEvent>() }, clock,
            sessionCoordinator = coordinator)
        try {
            model.foreground(true, false, false)
            runCurrent()
            val commit = testScheduler.currentTime
            advanceTimeBy(250)
            val received = testScheduler.currentTime
            api.offer = f.offer(expires = f.time.plusSeconds(15)).dropLast(1) + ""","serverNow":"${clock.now()}"}"""
            api.offerResponse = api.offer
            api.onProof = { delay(300) }
            api.frames.send(offerFrame())
            runCurrent()
            advanceTimeBy(300)
            runCurrent()
            val applied = testScheduler.currentTime
            assertEquals("position-10", coordinator.state.value.checkpoint?.cursor)
            val incoming = model.state.value.incomingOfferId(DriverDestination.HOME, clock.now(), clock.elapsedNanos())
                .takeIf { model.state.value.newOffer }
            assertEquals(f.offer, incoming)
            model.selectOffer(incoming)
            runCurrent()
            assertEquals(f.offer, model.state.value.detail?.offerId)
            val displayed = testScheduler.currentTime
            val detail = "/api/v1/drivers/me/offers/${f.offer}"
            var postAt = -1L
            val initialReadiness = api.calls.count { it.path.endsWith("/readiness") }
            api.onRequest = {
                if (it.path.endsWith("/readiness")) delay(180)
                if (it.path == detail) {
                    delay(220)
                    api.offerResponse = api.offer?.replace(f.time.plusMillis(received).toString(), clock.now().toString())
                }
                if (it.method == "POST" && it.path == "$detail/accept") {
                    assertEquals(initialReadiness, api.calls.count { call -> call.path.endsWith("/readiness") })
                    assertTrue(api.calls.none { call -> call.path == detail })
                    postAt = testScheduler.currentTime
                    delay(200)
                }
            }
            advanceTimeBy(1800) // Controlled driver reaction time before the single decision.
            assertEquals(0, api.calls.count { it.path == detail })
            model.decideOffer(f.offer, DriverOperation.ACCEPT)
            advanceTimeBy(200)
            runCurrent()
            assertEquals(f.booking, model.state.value.accepted?.bookingId)
            assertEquals(0, api.calls.count { it.path == detail })
            assertEquals(1, api.calls.count { it.path == "$detail/accept" })
            assertEquals(0L, coordinator.realtimeCounters.fallbackPages)
            assertEquals(1L, coordinator.realtimeCounters.proofs)
            val accepted = testScheduler.currentTime
            assertTrue(accepted - commit < 15_000)
            assertEquals(listOf(250L, 300L, 0L, 1800L, 200L),
                listOf(received - commit, applied - received, displayed - applied, postAt - displayed, accepted - postAt))
            println("RT03 fixture milliseconds commit-to-event=${received - commit} event-to-proof=${applied - received} proof-to-display=${displayed - applied} display-to-post=${postAt - displayed} post-to-ack=${accepted - postAt}")
        } finally {
            model.viewModelScope.cancel()
            coordinator.close()
            runCurrent()
            Dispatchers.resetMain()
        }
    }

    @Test fun heartbeatAndAppliedProofCannotExtendReadinessDuringAStalledGet() = runTest {
        val api = Api()
        val coordinator = start(api)
        try {
            val original = requireNotNull(coordinator.gpsAuthority())
            api.onRequest = { if (it.path.endsWith("/readiness")) awaitCancellation() }
            advanceTimeBy(14_000)
            runCurrent()
            assertTrue(coordinator.realtimeCounters.heartbeats >= 4)
            api.frames.send(frame())
            runCurrent()
            assertEquals("position-10", coordinator.state.value.checkpoint?.cursor)
            assertSame(original, coordinator.gpsAuthority())
            advanceTimeBy(1_000)
            runCurrent()
            assertEquals(DriverTransport.HEALTHY, coordinator.state.value.transport)
            assertNull(coordinator.gpsAuthority())
            assertEquals(2, api.calls.count { it.path.endsWith("/readiness") })
        } finally { coordinator.close(); runCurrent() }
    }

    @Test fun lostReceiptRetriesOnlyAckAndCheckpointIsAlreadyCommitted() = runTest {
        val api = Api()
        val coordinator = start(api)
        api.offer = f.offer(actionable = false, expires = f.time.plusSeconds(15)).dropLast(1) + ""","serverNow":"${f.time}"}"""
        api.receiptLoss = true
        api.onReceipt = {
            assertEquals("position-10", coordinator.state.value.checkpoint?.cursor)
            assertNotNull(coordinator.state.value.receipt)
        }
        val template = frame()
        api.frames.send(DriverFrame("offer.changed", template.cursor, template.data.replace("readiness.changed", "offer.changed")
            .replace("DRIVER_READINESS", "OFFER").replace(f.driver.toString(), f.offer.toString())))
        runCurrent()
        assertFalse(coordinator.state.value.offers!!.items.single().actionable)
        advanceTimeBy(1500)
        runCurrent()
        assertEquals(2, api.requests.count { it is DriverRealtimeRequest.Receipt })
        assertNull(coordinator.state.value.receipt)
        api.offerResponse = f.offer(expires = f.time.plusSeconds(15))
        advanceTimeBy(3500)
        runCurrent()
        assertTrue(coordinator.state.value.offers!!.items.single().actionable)
        advanceTimeBy(10000)
        runCurrent()
        assertTrue(coordinator.state.value.offers!!.items.isEmpty())
        assertTrue(api.calls.all { it.method == "GET" })
        coordinator.close()
    }

    @Test fun restartAfterProjectionDiscardsTheOldSessionsPendingReceipt() = runTest {
        val old = Api()
        val first = start(old)
        old.offer = f.offer(expires = f.time.plusSeconds(15)).dropLast(1) + ""","serverNow":"${f.time}"}"""
        old.onReceipt = { awaitCancellation() }
        val template = frame()
        old.frames.send(DriverFrame("offer.changed", template.cursor, template.data.replace("readiness.changed", "offer.changed")
            .replace("DRIVER_READINESS", "OFFER").replace(f.driver.toString(), f.offer.toString())))
        runCurrent()
        assertNotNull(first.state.value.receipt)
        assertEquals(template.cursor, first.state.value.checkpoint?.cursor)
        first.close()
        val new = Api()
        val replacement = start(new)
        assertEquals(listOf("watermark"), new.cursors)
        assertNull(replacement.state.value.receipt)
        assertEquals(0, new.requests.count { it is DriverRealtimeRequest.Receipt })
        replacement.close()
    }

    @Test fun lostProofKeepsAppliedCursorAndLogoutFencesPendingWork() = runTest {
        val api = Api()
        val coordinator = start(api)
        api.proofFailure = Failure.NETWORK
        api.frames.send(frame())
        runCurrent()
        assertEquals("watermark", coordinator.state.value.checkpoint!!.cursor)
        api.proofFailure = null
        advanceTimeBy(1500)
        runCurrent()
        assertEquals(listOf("watermark", "watermark"), api.cursors)
        val wait = CompletableDeferred<Unit>()
        api.onProof = { withContext(NonCancellable) { wait.await() } }
        api.frames.send(frame())
        runCurrent()
        coordinator.close()
        wait.complete(Unit)
        runCurrent()
        assertNull(coordinator.state.value.checkpoint)
        assertEquals(DriverTransport.STOPPED, coordinator.state.value.transport)
    }

    @Test fun invalidEnvelopeResyncsWithoutReceiptOrAdvancingThePrefix() = runTest {
        val template = frame()
        val invalid = listOf(
            DriverFrame("critical.future", template.cursor, template.data),
            DriverFrame("resync-required", null, "{}"),
            DriverFrame(template.event, template.cursor, "{"),
            DriverFrame(template.event, template.cursor, template.data.replace("\"schemaVersion\":1", "\"schemaVersion\":2")),
            DriverFrame(template.event, "another", template.data),
            DriverFrame(template.event, template.cursor, template.data.replace(f.time.plusSeconds(60).toString(), f.time.toString())),
        )
        for (frame in invalid) {
            val api = Api()
            val coordinator = start(api)
            api.frames.send(frame)
            runCurrent()
            assertNull(coordinator.state.value.checkpoint)
            assertEquals(1, coordinator.realtimeCounters.resyncs)
            assertEquals(0, coordinator.realtimeCounters.proofs)
            coordinator.close()
        }
    }

    @Test fun healthyStreamDoesNotRenewReadinessWhenRestStalls() = runTest {
        val api = Api()
        val coordinator = start(api)
        assertNotNull(coordinator.authority())
        api.onRequest = { if (it.path.endsWith("/readiness")) awaitCancellation() }
        advanceTimeBy(15000)
        runCurrent()
        assertEquals(DriverTransport.HEALTHY, coordinator.state.value.transport)
        assertNull(coordinator.authority())
        assertNull(coordinator.gpsAuthority())
        coordinator.close()
    }

    @Test fun backgroundWithoutOwnerStopsAndTheNextForegroundBootstraps() = runTest {
        val api = Api()
        val coordinator = start(api)
        coordinator.service(false)
        coordinator.foreground(this, false, null)
        runCurrent()
        assertEquals(DriverTransport.STOPPED, coordinator.state.value.transport)
        assertEquals(0, coordinator.realtimeCounters.activeStreams)
        assertNull(coordinator.state.value.checkpoint)
        coordinator.foreground(this, true, 0)
        runCurrent()
        assertEquals(2, api.requests.count { it is DriverRealtimeRequest.Snapshot })
        assertEquals(1, coordinator.realtimeCounters.activeStreams)
        coordinator.close()
    }

    @Test fun rollingRestartContinuesFromAppliedProofWithoutAnotherSnapshot() = runTest {
        val api = Api()
        val coordinator = start(api)
        api.frames.send(frame())
        runCurrent()
        api.frames.send(null)
        runCurrent()
        advanceTimeBy(1500)
        runCurrent()
        assertEquals(listOf("watermark", "position-10"), api.cursors)
        assertEquals(1, coordinator.realtimeCounters.snapshots)
        coordinator.close()
    }

    @Test fun accountSwitchWhileProofIsPendingCannotPublishOrAck() = runTest {
        val api = Api()
        val repo = f.repository(api).first
        val coordinator = start(api, repo)
        val blocked = CompletableDeferred<Unit>()
        api.onProof = { withContext(NonCancellable) { blocked.await() } }
        api.frames.send(frame())
        runCurrent()
        api.identity = api.identity.copy(accountId = UUID.randomUUID())
        repo.auth.login("other@example.test", "synthetic")
        blocked.complete(Unit)
        runCurrent()
        assertNull(coordinator.state.value.display)
        assertNull(coordinator.state.value.checkpoint)
        assertEquals(0, coordinator.realtimeCounters.receiptsConfirmed)
    }

    @Test fun forbiddenProofClearsDisplayAndRevokesStream() = runTest {
        val api = Api()
        val coordinator = start(api)
        api.proofFailure = Failure.FORBIDDEN
        api.frames.send(frame())
        runCurrent()
        assertNull(coordinator.state.value.display)
        assertNull(coordinator.state.value.checkpoint)
        assertNull(coordinator.gpsAuthority())
        advanceTimeBy(9000)
        runCurrent()
        assertEquals(1, api.cursors.size)
        coordinator.close()
    }

    @Test fun serverRetryAfterBoundsReconnect() = runTest {
        val api = Api().apply { fail = true; retryAfter = 12000 }
        val coordinator = start(api)
        advanceTimeBy(11999)
        runCurrent()
        assertEquals(1, api.cursors.size)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(2, api.cursors.size)
        coordinator.close()
    }

    @Test fun serialProofDuplicateAndRevisionGap() = runTest {
        val api = Api()
        val coordinator = start(api)
        assertEquals(DriverTransport.HEALTHY, coordinator.state.value.transport)
        api.frames.send(frame())
        api.frames.send(frame())
        runCurrent()
        assertEquals(2, coordinator.state.value.historyGeneration)
        assertEquals(2, api.requests.size)
        assertEquals("position-10", coordinator.state.value.checkpoint!!.cursor)
        api.frames.send(frame(13, UUID.randomUUID()))
        runCurrent()
        assertNull(coordinator.state.value.checkpoint)
        advanceTimeBy(1500)
        runCurrent()
        assertEquals(listOf("watermark", "watermark"), api.cursors)
        coordinator.close()
    }

    @Test fun healthyIdleUsesOnlyReadinessWhileFallbackIsBoundedAndStops() = runTest {
        val api = Api().apply { fail = true }
        val coordinator = start(api)
        advanceTimeBy(20000)
        runCurrent()
        val polls = api.calls.count { it.path.endsWith("/offers") }
        assertTrue(polls in 1..5)
        api.fail = false
        advanceTimeBy(60000)
        runCurrent()
        assertEquals(DriverTransport.HEALTHY, coordinator.state.value.transport)
        api.calls.clear()
        advanceTimeBy(60000)
        runCurrent()
        assertEquals(6, api.calls.count { it.path.endsWith("/readiness") })
        assertTrue(api.calls.all { it.path.endsWith("/readiness") })
        coordinator.close()
    }
}
