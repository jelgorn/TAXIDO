package eu.taxido.mobile

import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.core.network.MobileHttpApi
import eu.taxido.mobile.core.network.parseContractObject
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.earnings.CompletionFinance
import eu.taxido.mobile.feature.earnings.observeCompletionFinance
import eu.taxido.mobile.feature.earnings.loadCompletionFinance
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DriverHistoryTest {
    private val first = UUID.fromString("10000000-0000-4000-8000-000000000001")
    private val second = UUID.fromString("10000000-0000-4000-8000-000000000002")
    private fun ride(id: UUID) = """
        {"bookingId":"$id","status":"COMPLETED","createdAt":"2026-11-26T10:00:00Z",
        "arrivedAt":"2026-11-26T10:01:00Z","startedAt":"2026-11-26T10:02:00Z","endedAt":"2026-11-26T10:10:00Z",
        "vehicleCategory":"ECONOMY","grossTotal":12.70,"currency":"EUR","trip":{"distanceMeters":2200,"durationSeconds":600}}
    """.trimIndent()
    private fun page(items: String, number: Int, more: Boolean) =
        DriverHistoryJson.page("""{"items":[$items],"page":$number,"size":10,"hasMore":$more}""", number, 10)
    private fun detail(body: String) =
        """{"ride":$body,"vehicle":null,"payment":{"status":"AUTHORIZED","mode":"GOPAY","environment":"SANDBOX","reconciliation":null}}"""

    @Test fun unavailableProviderMetricsPreserveTheHistoricalFinancialProjection() {
        val baseline = DriverHistoryJson.detail(detail(ride(first)), first)
        val withoutMetrics = DriverHistoryJson.detail(detail(ride(first)
            .replace("\"distanceMeters\":2200,\"durationSeconds\":600", "\"distanceMeters\":null,\"durationSeconds\":null")), first)
        assertNull(withoutMetrics.ride.trip?.distanceMeters)
        assertNull(withoutMetrics.ride.trip?.durationSeconds)
        assertEquals(baseline.ride.copy(trip = withoutMetrics.ride.trip), withoutMetrics.ride)
        assertEquals(baseline.payment, withoutMetrics.payment)
    }

    @Test fun streetsAreOptionalAndStopsStayRejected() {
        val without = DriverHistoryJson.detail(detail(ride(first)), first).ride
        assertNull(without.pickupStreet); assertNull(without.destinationStreet)
        val with = DriverHistoryJson.detail(detail(ride(first).replace("\"trip\":",
            "\"pickupStreet\":\"Hlavná\",\"destinationStreet\":\"Obchodná\",\"trip\":")), first).ride
        assertEquals("Hlavná", with.pickupStreet); assertEquals("Obchodná", with.destinationStreet)
    }

    @Test fun additiveProjectionStillRejectsContactForeignDetailAndInvalidAuthority() {
        assertEquals(listOf(second, first), page("${ride(second)},${ride(first)}", 0, false).items.map { it.bookingId })
        val baseline = DriverHistoryJson.detail(detail(ride(first)), first)
        assertEquals("AUTHORIZED", baseline.payment.status)
        assertEquals(2200.toBigDecimal(), baseline.ride.trip?.distanceMeters)
        assertEquals(baseline, DriverHistoryJson.detail(detail(ride(first))
            .replaceFirst("{", """{"metadata":true,""")
, first))
        for (parse in listOf<() -> Unit>(
            { page("${ride(first)},${ride(second)}", 0, false) },
            { page("${ride(first)},${ride(first)}", 0, false) },
            { DriverHistoryJson.detail(detail(ride(first)), second) },
            { DriverHistoryJson.detail(detail(ride(first).replace("\"status\":", "\"contact\":{},\"status\":")), first) },
            { DriverHistoryJson.detail(detail(ride(first).replace("\"trip\":", "\"stops\":[],\"trip\":")), first) },
            { DriverHistoryJson.detail(detail(ride(first)).replace("AUTHORIZED", "PAID"), first) },
            { DriverHistoryJson.detail(detail(ride(first)).replace("\"vehicle\":null", "\"metadata\":null"), first) },
            { DriverHistoryJson.detail(detail(ride(first)).replace("2026-11-26", "2026-11-31"), first) },
        )) {
            val error = assertThrows(AuthException::class.java) { parse() }
            assertEquals(Failure.PROTOCOL, error.failure)
        }
    }

    @Test fun zeroRetryAfterCannotExceedTheCompletionPanelWireBudget() = runBlocking {
        mockwebserver3.MockWebServer().use { server ->
            repeat(12) {
                server.enqueue(mockwebserver3.MockResponse.Builder().code(503).addHeader("Retry-After", "0").build())
            }
            server.start()
            val api = MobileHttpApi(server.url("/").toString(), true)
            val paths = listOf("/api/v1/drivers/me/bookings/history/$first", "/api/v1/drivers/me/earnings/sandbox/$first")
            val result = loadCompletionFinance(
                payment = { api.request("GET", paths[0], null, "access", 1); error("unexpected success") },
                earning = { api.request("GET", paths[1], null, "access", 1); error("unexpected success") }
            )
            assertTrue(result.failed)
            assertEquals(6, server.requestCount)
            val requests = List(6) { server.takeRequest().url.encodedPath }
            assertEquals(paths.associateWith { 3 }, requests.groupingBy { it }.eachCount())
        }
    }

    @Test fun completionRefreshesConfirmedCaptureAndEarningWithBoundedReads() = runTest {
        val api = DriverFixtures.Api()
        val repository = DriverFixtures.repository(api).first
        val revision = repository.auth.state.value.revision
        val reads = MutableStateFlow(DriverReadState())
        val refresh = MutableStateFlow(0L)
        val history = "/api/v1/drivers/me/bookings/history/$first"
        val earnings = "/api/v1/drivers/me/earnings/sandbox/$first"
        val results = mutableListOf<CompletionFinance?>()
        var captured = false
        var earningFailures = 0
        api.responseFor = { request ->
            when (request.path) {
                history -> detail(ride(first)).let { if (captured) it.replace("AUTHORIZED", "CAPTURED") else it }
                earnings -> {
                    if (!captured) throw AuthException(Failure.NOT_FOUND)
                    if (earningFailures-- > 0) throw AuthException(Failure.UNAVAILABLE, retryAfterMillis = 750)
                    EarningsFixture.sandboxItem.replace("00000000-0000-4000-8000-000000000002", first.toString())
                        .replace("\"adjustment\":-2.21", "\"adjustment\":0.00")
                        .replace("\"netDriverEarning\":0.00", "\"netDriverEarning\":2.21")
                        .replace("\"paymentStatus\":\"REFUNDED\"", "\"paymentStatus\":\"CAPTURED\"")
                        .replace("\"status\":\"REFUNDED\"", "\"status\":\"CONFIRMED\"")
                }
                else -> null
            }
        }
        fun signal(booking: UUID, version: Long) {
            val current = reads.value
            val previous = current.checkpoint?.revisions.orEmpty()
            val ready = DriverJson.readiness(
                """{"profile":${DriverFixtures.profile},"activeVehicle":${DriverFixtures.car},"activeBooking":null}""", DriverFixtures.account)
            val point = DriverCheckpoint("cursor-$version", ready, emptyList(), previous + (("PAYMENT" to booking) to version),
                emptySet(), null, emptyList(), null, null, false)
            reads.value = current.copy(checkpoint = point)
        }
        val visible = launch { observeCompletionFinance(repository, first, revision, reads, refresh, results::add) }
        runCurrent()
        assertEquals("Autorizovaná · úhrada nepotvrdená", paymentLabel(requireNotNull(results.last()?.payment)))
        assertNull(results.last()?.earning)
        signal(second, 1)
        runCurrent()
        assertEquals(2, api.calls.size)
        captured = true
        earningFailures = 2
        signal(first, 1)
        runCurrent()
        advanceTimeBy(1749)
        runCurrent()
        assertNull(results.last())
        advanceTimeBy(1)
        runCurrent()
        assertEquals("Úhrada potvrdená", paymentLabel(requireNotNull(results.last()?.payment)))
        assertEquals("CONFIRMED", results.last()?.earning?.status?.name)
        assertEquals(4, api.calls.count { it.path == earnings })
        advanceTimeBy(20_000)
        runCurrent()
        assertEquals(4, api.calls.count { it.path == earnings })
        earningFailures = 10
        refresh.value++
        runCurrent()
        advanceTimeBy(1750)
        runCurrent()
        assertTrue(results.last()?.failed == true)
        assertEquals(7, api.calls.count { it.path == earnings })
        visible.cancel()
        val stopped = api.calls.size
        signal(first, 2)
        runCurrent()
        assertEquals(stopped, api.calls.size)
        earningFailures = 0
        val returned = launch { observeCompletionFinance(repository, first, revision, reads, refresh, results::add) }
        runCurrent()
        assertEquals("CAPTURED", results.last()?.payment?.status)
        returned.cancel()
    }

    @Test fun completionCannotPublishARequestFromAnOldBookingGenerationOrAccount() = runTest {
        val api = DriverFixtures.Api()
        val repository = DriverFixtures.repository(api).first
        val revision = repository.auth.state.value.revision
        val reads = MutableStateFlow(DriverReadState())
        val refresh = MutableStateFlow(0L)
        val gate = CompletableDeferred<Unit>()
        var historyRequests = 0
        api.responseFor = { request ->
            if (request.path.contains("/earnings/")) throw AuthException(Failure.NOT_FOUND)
            if (historyRequests++ == 0) {
                withContext(NonCancellable) { gate.await() }
                detail(ride(first)).replace("AUTHORIZED", "CAPTURED")
            } else detail(ride(first))
        }
        val results = mutableListOf<CompletionFinance?>()
        val visible = launch { observeCompletionFinance(repository, first, revision, reads, refresh, results::add) }
        try {
            runCurrent()
            reads.value = reads.value.copy(snapshotGeneration = 1)
            runCurrent()
            gate.complete(Unit)
            runCurrent()
            assertEquals(listOf("AUTHORIZED"), results.mapNotNull { it?.payment?.status })
            val pending = CompletableDeferred<Unit>()
            api.onRequest = { withContext(NonCancellable) { pending.await() } }
            refresh.value++
            runCurrent()
            api.identity = api.identity.copy(accountId = second)
            repository.auth.login("different@example.test", "synthetic")
            runCurrent()
            pending.complete(Unit)
            runCurrent()
            assertNull(results.last())
            assertEquals(listOf("AUTHORIZED"), results.mapNotNull { it?.payment?.status })
        } finally {
            gate.complete(Unit)
            visible.cancel()
        }
    }

    @Test fun reloadAndAppendDetailRetryAndBackPreserveTheCurrentList() = runTest {
        var detailUnavailable = true
        val owner = DriverHistoryOwner(this, { index, _ ->
            if (index == 0) page(ride(second), 0, true) else page(ride(first), 1, false)
        }, {
            if (detailUnavailable) throw AuthException(Failure.NETWORK)
            DriverHistoryJson.detail(detail(ride(it)), it)
        }, {})
        owner.refresh()
        assertTrue(owner.state.value.loading)
        runCurrent()
        owner.more()
        runCurrent()
        assertEquals(listOf(second, first), owner.state.value.page!!.items.map { it.bookingId })
        owner.open(first)
        runCurrent()
        assertEquals(Failure.NETWORK, owner.state.value.failure)
        detailUnavailable = false
        owner.open(first)
        runCurrent()
        assertEquals(first, owner.state.value.detail!!.ride.bookingId)
        owner.closeDetail()
        assertNull(owner.state.value.selected)
        assertEquals(2, owner.state.value.page!!.items.size)
        owner.refresh()
        runCurrent()
        assertEquals(listOf(second), owner.state.value.page!!.items.map { it.bookingId })
    }

    @Test fun refreshJoinsTheReadInFlightAndKeepsTheListUntilItSucceeds() = runTest {
        var gate = CompletableDeferred<Unit>()
        var failure: Failure? = null
        var items = ride(first)
        var reads = 0
        val owner = DriverHistoryOwner(this, { index, _ ->
            reads++
            gate.await()
            failure?.let { throw AuthException(it) }
            page(items, index, true)
        }, { error("Unexpected detail") }, {})
        owner.refresh(); runCurrent()
        owner.refresh(); runCurrent()
        assertEquals(1, reads)
        gate.complete(Unit); runCurrent()
        val shown = owner.state.value
        assertEquals(DriverHistoryState(page = shown.page), shown)

        gate = CompletableDeferred()
        failure = Failure.NETWORK
        owner.refresh(); runCurrent()
        owner.refresh(); owner.more(); runCurrent()
        assertEquals(2, reads)
        assertEquals(shown.copy(refreshing = true), owner.state.value)
        gate.complete(Unit); runCurrent()
        assertEquals(shown.copy(refreshFailure = Failure.NETWORK), owner.state.value)

        failure = null
        items = ride(second)
        owner.refresh(); runCurrent()
        assertEquals(listOf(second), owner.state.value.page!!.items.map { it.bookingId })
        assertNull(owner.state.value.refreshFailure)
        assertFalse(owner.state.value.refreshing)
    }

    @Test fun deniedRefreshWipesTheListAndClearAllowsANewRead() = runTest {
        var failure: Failure? = null
        var gate = CompletableDeferred(Unit)
        val owner = DriverHistoryOwner(this, { index, _ ->
            gate.await()
            failure?.let { throw AuthException(it) }
            page(ride(first), index, false)
        }, { error("Unexpected detail") }, {})
        for (denied in listOf(Failure.STALE, Failure.UNAUTHORIZED, Failure.FORBIDDEN)) {
            failure = null
            owner.refresh(); runCurrent()
            assertNotNull(owner.state.value.page)
            failure = denied
            owner.refresh(); runCurrent()
            assertEquals(DriverHistoryState(failure = denied), owner.state.value)
        }
        failure = null
        owner.refresh(); runCurrent()
        gate = CompletableDeferred()
        owner.refresh(); runCurrent()
        owner.clear()
        assertEquals(DriverHistoryState(), owner.state.value)
        gate = CompletableDeferred(Unit)
        owner.refresh(); runCurrent()
        assertNotNull(owner.state.value.page)
    }

    @Test fun refreshInANewGenerationNeitherKeepsTheOldListNorJoinsTheOldRead() = runTest {
        var generation = 0L
        var gate = CompletableDeferred(Unit)
        var reads = 0
        val owner = DriverHistoryOwner(this, { index, _ ->
            reads++
            gate.await()
            page(ride(first), index, false)
        }, { error("Unexpected detail") }, {}, { generation })
        owner.refresh(); runCurrent()
        gate = CompletableDeferred()
        owner.refresh(); runCurrent()
        generation++
        owner.refresh(); runCurrent()
        assertEquals(3, reads)
        assertEquals(DriverHistoryState(loading = true), owner.state.value)
        gate.complete(Unit); runCurrent()
        assertNotNull(owner.state.value.page)
    }

    @Test fun invalidationReloadsTheOpenPageAndDetailAndFencesTheOlderRead() = runTest {
        var generation = 0L
        val wait = CompletableDeferred<Unit>()
        var details = 0
        var pages = 0
        val owner = DriverHistoryOwner(this, { _, _ ->
            pages++
            page(ride(first), 0, false)
        }, {
            if (++details == 1) withContext(NonCancellable) { wait.await() }
            DriverHistoryJson.detail(detail(ride(it)), it)
        }, {}, { generation })
        owner.refresh()
        runCurrent()
        owner.open(first)
        runCurrent()
        generation++
        owner.invalidate()
        runCurrent()
        val current = owner.state.value
        assertEquals(2, pages)
        assertEquals(2, details)
        assertEquals(first, current.detail?.ride?.bookingId)
        wait.complete(Unit)
        runCurrent()
        assertSame(current, owner.state.value)
    }

    @Test fun cancelledOrOldSessionCanNeverPublishACompletedResponse() = runTest {
        val release = CompletableDeferred<Unit>()
        var current = true
        val owner = DriverHistoryOwner(this, { _, _ ->
            withContext(NonCancellable) { release.await() }
            page(ride(first), 0, false)
        }, { error("Unexpected detail") }, { if (!current) throw AuthException(Failure.STALE) })
        owner.refresh()
        runCurrent()
        owner.clear()
        release.complete(Unit)
        runCurrent()
        assertEquals(DriverHistoryState(), owner.state.value)
        current = false
        owner.refresh()
        runCurrent()
        assertNull(owner.state.value.page)
        assertEquals(Failure.STALE, owner.state.value.failure)
    }

    @Test fun retryRestoresDetailWhenInvalidationCouldNotReloadThePage() = runTest {
        var generation = 0L
        var unavailable = false
        val owner = DriverHistoryOwner(this, { _, _ ->
            if (unavailable) throw AuthException(Failure.NETWORK)
            page(ride(first), 0, false)
        }, { DriverHistoryJson.detail(detail(ride(it)), it) }, {}, { generation })
        owner.refresh()
        runCurrent()
        owner.open(first)
        runCurrent()
        unavailable = true
        generation++
        owner.invalidate()
        runCurrent()
        assertNull(owner.state.value.page)
        assertEquals(first, owner.state.value.selected)
        assertEquals(Failure.NETWORK, owner.state.value.failure)
        unavailable = false
        owner.open(first)
        advanceUntilIdle()
        assertEquals(first, owner.state.value.detail?.ride?.bookingId)
        owner.closeDetail()
        assertEquals(first, owner.state.value.page?.items?.single()?.bookingId)
    }

    @Test fun aHeldRideSaysSoAndPromisesNoEarning() {
        fun read(status: String, review: String) = DriverHistoryJson.payment(parseContractObject(
            """{"status":"$status","mode":"GOPAY","environment":"SANDBOX","reconciliation":null,"review":"$review"}"""))
        assertEquals("Platbu preveruje podpora · zatiaľ nezaplatená", paymentLabel(read("AUTHORIZED", "PENDING")))
        assertEquals("Po preverení uvoľnená · za jazdu nie je zárobok", paymentLabel(read("VOIDED", "RELEASED")))
        assertEquals("Úhrada potvrdená", paymentLabel(read("CAPTURED", "CHARGED")))
        assertThrows(IllegalArgumentException::class.java) { read("AUTHORIZED", "PAID") }
    }
}
