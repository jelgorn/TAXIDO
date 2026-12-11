package eu.taxido.mobile

import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.feature.driver.*
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DriverHistoryTest {
    private val first = UUID.fromString("10000000-0000-4000-8000-000000000001")
    private val second = UUID.fromString("10000000-0000-4000-8000-000000000002")
    private fun ride(id: UUID) = """
        {"bookingId":"$id","status":"COMPLETED","createdAt":"2026-11-26T10:00:00Z",
        "arrivedAt":"2026-11-26T10:01:00Z","startedAt":"2026-11-26T10:02:00Z","endedAt":"2026-11-26T10:10:00Z",
        "vehicleCategory":"ECONOMY","grossTotal":12.70,"currency":"EUR","paymentMethod":"CARD","trip":{"distanceMeters":2200,"durationSeconds":600}}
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
}
