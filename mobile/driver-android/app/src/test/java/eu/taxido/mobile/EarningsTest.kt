package eu.taxido.mobile

import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.feature.earnings.*
import java.math.BigDecimal
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

internal object EarningsFixture {
    const val summary = """{"currency":"EUR","totalCompletedRides":1,"grossRideValue":10.00,"totalPlatformCommission":1.00,"totalDriverEarnings":9.00,"pendingDemoConfirmation":9.00,"confirmedDemoEarnings":0.00}"""
    const val item = """{"earningId":"00000000-0000-4000-8000-000000000001","bookingId":"00000000-0000-4000-8000-000000000002","completedAt":"2026-11-06T12:00:00Z","paymentMethod":"CASH","currency":"EUR","grossAmount":10.00,"platformCommission":1.00,"driverEarning":9.00,"status":"EARNING_RECORDED"}"""
    fun body(item: String = this.item, page: Int = 0, more: Boolean = false, size: Int = 20) =
        """{"items":[$item],"page":$page,"size":$size,"hasMore":$more}"""
}

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class EarningsTest {
    private val fixture = EarningsFixture
    private val totals = EarningsJson.summary(fixture.summary)
    private val page = EarningsJson.page(fixture.body(), 0, 20)

    @Test fun exactSummaryHistoryAndMoneyFormatting() {
        assertEquals(BigDecimal("9.00"), totals.totalDriverEarnings)
        assertEquals(BigDecimal("9.00"), page.items.single().driverEarning)
        assertEquals(EarningsStatus.EARNING_RECORDED, page.items.single().status)
        val confirmed = fixture.item.replace("CASH", "CARD").replace("EARNING_RECORDED", "PAYMENT_CONFIRMED_DEMO")
        val card = EarningsJson.page(fixture.body(confirmed), 0, 20).items.single()
        assertEquals(EarningsPaymentMethod.CARD, card.paymentMethod)
        assertEquals(EarningsStatus.PAYMENT_CONFIRMED_DEMO, card.status)
        assertEquals("9,00 €", formatEarnings(card.driverEarning).replace('\u00a0', ' '))
        assertEquals(0, EarningsJson.page(fixture.body(""), 0, 20).items.size)
        assertEquals(0L, EarningsJson.summary(fixture.summary.replace("Rides\":1", "Rides\":0")
            .replace(Regex("10\\.00|9\\.00|1\\.00"), "0.00")).totalCompletedRides)
    }

    @Test fun rejectsMalformedCurrencyAmountsMetadataIdentityAndPrivateFields() {
        for (bad in listOf("{", "null", "x".repeat(65537), fixture.summary.replace("EUR", "USD"),
            fixture.summary.replace("9.00", "-9.00"), fixture.summary.replace("9.00", "9.001"),
            fixture.summary.replace("9.00", "\"9.00\""), fixture.summary.replace("9.00", "9e0"),
            fixture.summary.replace("10.00", "11.00"), fixture.summary.replace("Rides\":1", "Rides\":1.0"))) {
            protocol { EarningsJson.summary(bad) }
        }
        for (bad in listOf(fixture.body(fixture.item.replace("EARNING_RECORDED", "PAID_OUT")),
            fixture.body(fixture.item.replace("CASH", "OTHER")), fixture.body(fixture.item.replace("000000000001", "1")),
            fixture.body(fixture.item.replace("2026-11-06", "2026-11-31")), fixture.body(fixture.item.replace("EUR", "USD")),
            fixture.body(fixture.item.dropLast(1) + ""","phoneNumber":"synthetic"}"""),
            fixture.body("${fixture.item},${fixture.item}"), fixture.body(page = 1), fixture.body(size = 21),
            fixture.body(more = true), fixture.body().replace("false", "\"false\""))) {
            protocol { EarningsJson.page(bad, 0, 20) }
        }
    }

    @Test fun refreshInvalidatesLatePaginationAndDeduplicatesOverlap() = runTest {
        val late = CompletableDeferred<EarningsPage>()
        var calls = 0
        var first = page.copy(hasMore = true)
        val owner = EarningsOwner(this, { totals }, { number, _ ->
            if (number == 0) first else {
                calls++
                if (calls == 1) page.copy(page = 1, hasMore = true)
                else withContext(NonCancellable) { late.await() }
            }
        }, {})
        owner.refresh(); runCurrent()
        owner.more(); owner.more(); runCurrent()
        assertEquals(1, calls)
        assertEquals(1, (owner.state.value as EarningsState.Ready).history.items.size)
        owner.more(); runCurrent()
        first = page.copy(items = emptyList())
        owner.refresh(); owner.refresh(); runCurrent()
        late.complete(page.copy(page = 2)); runCurrent()
        assertTrue((owner.state.value as EarningsState.Ready).history.items.isEmpty())
    }

    @Test fun changedSessionClearsResultAndLateReadCannotPublishAfterDisposal() = runTest {
        var valid = true
        val late = CompletableDeferred<EarningsPage>()
        val owner = EarningsOwner(this, { totals }, { _, _ -> withContext(NonCancellable) { late.await() } },
            { if (!valid) throw AuthException(Failure.STALE) })
        owner.refresh(); runCurrent()
        assertEquals(EarningsState.Loading, owner.state.value)
        valid = false; late.complete(page); runCurrent()
        assertEquals(EarningsState.Failed(Failure.STALE), owner.state.value)
        valid = true; owner.refresh(); owner.clear(); runCurrent()
        assertEquals(EarningsState.Initial, owner.state.value)
    }

    @Test fun failuresAreNotEmptyAndExplicitRetryLoadsRealState() = runTest {
        var failure: Failure? = Failure.NETWORK
        val owner = EarningsOwner(this, { failure?.let { throw AuthException(it) }; totals }, { _, _ -> page }, {})
        for (kind in listOf(Failure.NETWORK, Failure.UNAUTHORIZED, Failure.FORBIDDEN, Failure.UNAVAILABLE, Failure.PROTOCOL)) {
            failure = kind; owner.refresh(); runCurrent()
            assertEquals(EarningsState.Failed(kind), owner.state.value)
        }
        failure = null; owner.refresh(); runCurrent()
        assertEquals(page, (owner.state.value as EarningsState.Ready).history)
    }

    private fun protocol(parse: () -> Unit) {
        try { parse(); fail("Expected protocol error") }
        catch (error: AuthException) { assertEquals(Failure.PROTOCOL, error.failure) }
    }
}
