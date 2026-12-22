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
    const val sandboxItem = """{"bookingId":"00000000-0000-4000-8000-000000000002","completedAt":"2026-11-26T12:00:00Z","grossAmount":2.46,"platformCommission":0.25,"driverEarning":2.21,"adjustment":-2.21,"netDriverEarning":0.00,"currency":"EUR","paymentMethod":"CARD","environment":"SANDBOX","policyVersion":1,"commissionRate":0.10000000,"commissionBasis":"GROSS_TOTAL","rounding":"HALF_UP","paymentStatus":"REFUNDED","status":"REFUNDED"}"""
    const val sandboxTotals = """{"totalCompletedRides":1,"grossRideValue":0.00,"totalPlatformCommission":0.00,"totalDriverEarnings":0.00,"pendingEarnings":0.00,"confirmedEarnings":0.00,"reconciliationRequired":0,"refundedRides":1}"""
    const val sandboxSummary = """{"currency":"EUR","timeZone":"Europe/Bratislava","date":"2026-11-26","allTime":$sandboxTotals,"day":$sandboxTotals}"""
    fun body(item: String = this.item, page: Int = 0, more: Boolean = false, size: Int = 20) =
        """{"items":[$item],"page":$page,"size":$size,"hasMore":$more}"""
}

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class EarningsTest {
    private val fixture = EarningsFixture
    private val totals = EarningsJson.summary(fixture.summary)
    private val page = EarningsJson.page(fixture.body(), 0, 20)

    @Test fun additiveMetadataDoesNotChangeTotalsOrRows() {
        fun contract(name: String) = requireNotNull(javaClass.getResource("/$name.json")).readText()
        assertEquals(totals, EarningsJson.summary(contract("driver-earnings")))
        assertEquals(totals, EarningsJson.summary(contract("driver-earnings-additive")))
        val nested = fixture.item.replaceFirst("{", """{"metadata":{"status":"PAID_OUT"},""")
        assertEquals(page, EarningsJson.page(fixture.body(nested), 0, 20))
        protocol {
            val duplicate = fixture.item.replaceFirst("{", """{"currency":"EUR",""")
            EarningsJson.page(fixture.body(duplicate), 0, 20)
        }
        val sandbox = fixture.sandboxSummary.replaceFirst("\"day\":{", """"day":{"metadata":{"currency":"USD"},""")
        assertEquals(EarningsJson.sandboxSummary(fixture.sandboxSummary), EarningsJson.sandboxSummary(sandbox))
        protocol { EarningsJson.summary(contract("driver-earnings").replace("\"currency\":", "\"unknown\":")) }
        protocol { EarningsJson.summary(contract("driver-earnings").replace("10.00", "null")) }
        protocol {
            EarningsJson.sandboxDetail(fixture.sandboxItem.replace("\"paymentStatus\":\"REFUNDED\"", "\"paymentStatus\":\"PAID_OUT\""),
                java.util.UUID.fromString("00000000-0000-4000-8000-000000000002"))
        }
    }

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

    @Test fun sandboxRefundKeepsOriginalAndRejectsWrongBookingOrCorrection() {
        val booking = java.util.UUID.fromString("00000000-0000-4000-8000-000000000002")
        val result = EarningsJson.sandboxDetail(fixture.sandboxItem, booking)
        assertEquals(EarningsStatus.REFUNDED, result.status)
        assertEquals(BigDecimal("2.21"), result.driverEarning)
        assertEquals(BigDecimal("0.00"), result.sandbox?.netDriverEarning)
        assertEquals(BigDecimal("0.00"), EarningsJson.sandboxSummary(fixture.sandboxSummary).sandbox?.day?.totalDriverEarnings)
        protocol { EarningsJson.sandboxDetail(fixture.sandboxItem, java.util.UUID.randomUUID()) }
        protocol { EarningsJson.sandboxDetail(fixture.sandboxItem.replace("-2.21", "-0.25"), booking) }
    }

    @Test fun sandboxHistoryUsesTheTermsAndAmountsOfEachPolicyVersion() {
        val v2 = """{"bookingId":"00000000-0000-4000-8000-000000000003","completedAt":"2026-11-27T12:00:00Z","grossAmount":13.00,"platformCommission":0.65,"driverEarning":12.35,"adjustment":0.00,"netDriverEarning":12.35,"currency":"EUR","paymentMethod":"CARD","environment":"SANDBOX","policyVersion":2,"commissionRate":0.05000000,"commissionBasis":"GROSS_TOTAL","rounding":"HALF_UP","paymentStatus":"CAPTURED","status":"CONFIRMED"}"""
        val rows = EarningsJson.page(fixture.body(item = "$v2,${fixture.sandboxItem}"), 0, 20, sandbox = true).items
        assertEquals(listOf(2, 1), rows.map { it.sandbox?.policyVersion })
        assertEquals(listOf(BigDecimal("0.05000000"), BigDecimal("0.10000000")), rows.map { it.sandbox?.rate })
        assertEquals(listOf(BigDecimal("0.65"), BigDecimal("0.25")), rows.map { it.platformCommission })
        assertEquals(listOf(BigDecimal("12.35"), BigDecimal("2.21")), rows.map { it.driverEarning })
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

    @Test fun refreshJoinsTheReadInFlightAndKeepsContentUnlessAccessIsDenied() = runTest {
        var gate = CompletableDeferred<Unit>()
        var failure: Failure? = null
        var reads = 0
        var pages = 0
        val owner = EarningsOwner(this, {
            reads++
            gate.await()
            failure?.let { throw AuthException(it) }
            totals
        }, { _, _ -> pages++; page.copy(hasMore = true) }, {})
        owner.refresh(); runCurrent()
        owner.refresh(); runCurrent()
        assertEquals(1, reads)
        gate.complete(Unit); runCurrent()
        val shown = EarningsState.Ready(totals, page.copy(hasMore = true))
        assertEquals(shown, owner.state.value)

        for (kind in listOf(Failure.NETWORK, Failure.STALE, Failure.UNAUTHORIZED, Failure.FORBIDDEN)) {
            failure = null; owner.refresh(); runCurrent()
            assertEquals(shown, owner.state.value)
            gate = CompletableDeferred(); failure = kind
            val before = reads to pages
            owner.refresh(); runCurrent()
            owner.refresh(); owner.more(); runCurrent()
            assertEquals(before.first + 1 to before.second, reads to pages)
            assertEquals(shown.copy(refreshing = true), owner.state.value)
            gate.complete(Unit); runCurrent()
            assertEquals(if (kind == Failure.NETWORK) shown.copy(refreshFailure = kind) else EarningsState.Failed(kind),
                owner.state.value)
        }
    }

    /** A ledger that has one ride of the given value on each listed day. */
    private class Ledger(val today: java.time.LocalDate, val rides: MutableMap<java.time.LocalDate, String>) {
        val asked = mutableListOf<java.time.LocalDate>()
        var failure: Failure? = null
        fun totals(values: Collection<String>): EarningsSummary {
            val sum = values.fold(BigDecimal("0.00")) { a, b -> a + BigDecimal(b) }
            return EarningsSummary("EUR", values.size.toLong(), sum, BigDecimal("0.00"), sum, BigDecimal("0.00"), sum)
        }
        fun day(date: java.time.LocalDate) = totals(rides.values).copy(
            sandbox = SandboxEarningsScope(date, totals(listOfNotNull(rides[date])), 0))
        fun read(from: java.time.LocalDate, to: java.time.LocalDate): Map<java.time.LocalDate, EarningsSummary> {
            failure?.let { throw AuthException(it) }
            val days = generateSequence(from) { it.plusDays(1) }.takeWhile { it <= to }.toList()
            asked += days
            return days.associateWith(::day)
        }
    }
    private fun EarningsOwner.ready() = state.value as EarningsState.Ready
    private fun EarningsOwner.sum() = ready().periodDays?.map { it.second }?.total()?.totalDriverEarnings

    @Test fun averagePerRideRoundsToCentsAndIsAbsentWithoutRides() {
        fun summary(rides: Long, earned: String) = EarningsSummary("EUR", rides, BigDecimal(earned), BigDecimal("0.00"),
            BigDecimal(earned), BigDecimal("0.00"), BigDecimal(earned))
        assertEquals(BigDecimal("3.33"), eu.taxido.mobile.feature.earnings.averagePerRide(summary(3, "10.00")))
        assertNull(eu.taxido.mobile.feature.earnings.averagePerRide(summary(0, "0.00")))
    }

    @Test fun periodsStartOnMondayAndOnTheFirstAndEndToday() {
        val thursday = java.time.LocalDate.of(2026, 11, 26)
        assertEquals(listOf(thursday), EarningsPeriod.DAY.days(thursday))
        assertEquals((23..26).map { java.time.LocalDate.of(2026, 11, it) }, EarningsPeriod.WEEK.days(thursday))
        assertEquals((1..26).map { java.time.LocalDate.of(2026, 11, it) }, EarningsPeriod.MONTH.days(thursday))
        assertEquals(java.time.LocalDate.of(2026, 11, 30), EarningsPeriod.WEEK.days(java.time.LocalDate.of(2026, 12, 2)).first())
    }

    @Test fun periodTotalsComeFromCompleteServerDaysAndNeverFromThePagedHistory() = runTest {
        val today = java.time.LocalDate.of(2026, 11, 26)
        val ledger = Ledger(today, mutableMapOf(today to "5.00", today.minusDays(3) to "7.00", today.minusDays(20) to "11.00"))
        val owner = EarningsOwner(this, { ledger.day(today) }, { _, _ -> page.copy(hasMore = true) }, {}, ledger::read)
        owner.refresh(); runCurrent()
        assertEquals(BigDecimal("5.00"), owner.sum())
        assertTrue(ledger.asked.isEmpty())
        owner.select(EarningsPeriod.WEEK)
        assertNull(owner.sum())
        runCurrent()
        assertEquals(BigDecimal("12.00"), owner.sum())
        assertEquals((23..25).toSet(), ledger.asked.map { it.dayOfMonth }.toSet())
        owner.select(EarningsPeriod.MONTH); runCurrent()
        assertEquals(BigDecimal("23.00"), owner.sum())
        assertEquals(25, ledger.asked.size)
        owner.select(EarningsPeriod.WEEK); runCurrent()
        owner.refresh(); runCurrent()
        assertEquals("unchanged ledger keeps its days", 25, ledger.asked.size)

        ledger.rides[today.minusDays(1)] = "1.00"
        owner.refresh(); runCurrent()
        assertEquals(BigDecimal("13.00"), owner.sum())
        assertEquals(28, ledger.asked.size)
    }

    @Test fun incompletePeriodShowsAFailureAndRetriesWithoutLosingTheRest() = runTest {
        val today = java.time.LocalDate.of(2026, 11, 26)
        val ledger = Ledger(today, mutableMapOf(today to "5.00"))
        val owner = EarningsOwner(this, { ledger.day(today) }, { _, _ -> page }, {}, ledger::read)
        owner.refresh(); runCurrent()
        ledger.failure = Failure.NETWORK
        owner.select(EarningsPeriod.WEEK); runCurrent()
        assertNull(owner.sum())
        assertEquals(Failure.NETWORK, owner.ready().periodFailure)
        assertEquals(page, owner.ready().history)
        owner.select(EarningsPeriod.DAY); runCurrent()
        assertEquals(BigDecimal("5.00"), owner.sum())
        assertNull(owner.ready().periodFailure)
        ledger.failure = null
        owner.select(EarningsPeriod.WEEK); runCurrent()
        assertEquals(BigDecimal("5.00"), owner.sum())
        ledger.failure = Failure.UNAUTHORIZED
        owner.select(EarningsPeriod.MONTH); runCurrent()
        assertEquals(EarningsState.Failed(Failure.UNAUTHORIZED), owner.state.value)
    }

    @Test fun daysReadFromAChangedLedgerAreReloadedTogether() = runTest {
        val today = java.time.LocalDate.of(2026, 11, 26)
        val ledger = Ledger(today, mutableMapOf(today to "5.00"))
        val owner = EarningsOwner(this, { ledger.day(today) }, { _, _ -> page }, {}, ledger::read)
        owner.refresh(); runCurrent()
        ledger.rides[today.minusDays(1)] = "2.00"
        owner.select(EarningsPeriod.WEEK); runCurrent()
        assertEquals(BigDecimal("7.00"), owner.sum())
        assertEquals(BigDecimal("7.00"), owner.ready().summary.totalDriverEarnings)
    }

    @Test fun periodStaysSelectedAfterReturningFromBackground() = runTest {
        val today = java.time.LocalDate.of(2026, 11, 26)
        val ledger = Ledger(today, mutableMapOf(today.minusDays(1) to "2.00"))
        val owner = EarningsOwner(this, { ledger.day(today) }, { _, _ -> page }, {}, ledger::read)
        owner.refresh(); runCurrent()
        owner.select(EarningsPeriod.WEEK); runCurrent()
        owner.clear()
        assertEquals(EarningsState.Initial, owner.state.value)
        owner.refresh(); runCurrent()
        assertEquals(EarningsPeriod.WEEK, owner.ready().period)
        assertEquals(BigDecimal("2.00"), owner.sum())
    }

    @Test fun successfulPageRetryRemovesThePageFailure() = runTest {
        var failure: Failure? = Failure.NETWORK
        val owner = EarningsOwner(this, { totals }, { number, _ ->
            if (number > 0) failure?.let { throw AuthException(it) }
            page.copy(page = number, hasMore = number == 0)
        }, {})
        owner.refresh(); runCurrent()
        owner.more(); runCurrent()
        assertEquals(Failure.NETWORK, (owner.state.value as EarningsState.Ready).pageFailure)
        failure = null
        owner.more(); runCurrent()
        assertEquals(EarningsState.Ready(totals, page.copy(page = 1)), owner.state.value)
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
