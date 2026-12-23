package eu.taxido.mobile.feature.earnings

import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.core.network.parseContractObject
import eu.taxido.mobile.feature.driver.DriverJson
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlinx.serialization.json.*

enum class EarningsStatus { EARNING_RECORDED, PAYMENT_CONFIRMED_DEMO, PENDING, CONFIRMED, UNKNOWN, REVIEW, VOIDED, REFUNDED }
enum class EarningsPaymentMethod { CASH, CARD }

data class EarningsSummary(
    val currency: String,
    val totalCompletedRides: Long,
    val grossRideValue: BigDecimal,
    val totalPlatformCommission: BigDecimal,
    val totalDriverEarnings: BigDecimal,
    val pendingDemoConfirmation: BigDecimal,
    val confirmedDemoEarnings: BigDecimal,
    val sandbox: SandboxEarningsScope? = null,
)

data class SandboxEarningsScope(val date: LocalDate, val day: EarningsSummary, val reconciliationRequired: Long)
data class SandboxEarningTerms(val policyVersion: Int, val rate: BigDecimal, val paymentStatus: String,
    val adjustment: BigDecimal, val netDriverEarning: BigDecimal)

data class DriverEarning(
    val earningId: UUID,
    val bookingId: UUID,
    val completedAt: Instant,
    val paymentMethod: EarningsPaymentMethod,
    val currency: String,
    val grossAmount: BigDecimal,
    val platformCommission: BigDecimal,
    val driverEarning: BigDecimal,
    val status: EarningsStatus,
    val sandbox: SandboxEarningTerms? = null,
)

data class EarningsPage(val items: List<DriverEarning>, val page: Int, val size: Int, val hasMore: Boolean)

internal val earningsOrder = compareByDescending<DriverEarning> { it.completedAt }
    .thenByDescending { it.earningId.toString() } // PostgreSQL UUID order compares unsigned bytes.

object EarningsJson {
    private val decimal = Regex("(?:0|[1-9][0-9]{0,27})(?:\\.[0-9]{1,2})?")
    private val integer = Regex("0|[1-9][0-9]{0,18}")

    fun summary(body: String): EarningsSummary = parse(body) { value ->
        EarningsSummary(value.currency(), value.count("totalCompletedRides"), value.money("grossRideValue"),
            value.money("totalPlatformCommission"), value.money("totalDriverEarnings"),
            value.money("pendingDemoConfirmation"), value.money("confirmedDemoEarnings")).also {
            require(it.grossRideValue == it.totalPlatformCommission + it.totalDriverEarnings)
            require(it.totalDriverEarnings == it.pendingDemoConfirmation + it.confirmedDemoEarnings)
            require((it.totalCompletedRides == 0L) == (it.grossRideValue.signum() == 0))
        }
    }

    fun sandboxSummary(body: String, requested: LocalDate? = null): EarningsSummary = parse(body) { value ->
        require(value.text("timeZone") == "Europe/Bratislava")
        val date = LocalDate.parse(value.text("date"))
        require(requested == null || date == requested)
        val currency = value.currency()
        val all = value.getValue("allTime").jsonObject
        val day = value.getValue("day").jsonObject
        sandboxTotals(all, currency).copy(sandbox = SandboxEarningsScope(date, sandboxTotals(day, currency),
            all.count("reconciliationRequired")))
    }

    /** Each day carries the all-time totals of the same transaction, so a changed ledger is detected. */
    fun sandboxDays(body: String, from: LocalDate, to: LocalDate): Map<LocalDate, EarningsSummary> {
        val total = sandboxSummary(body, to)
        return parse(body) { value ->
            val days = value.jsonObject.getValue("days").jsonArray.associate { item ->
                val entry = item.jsonObject
                val date = LocalDate.parse(entry.text("date"))
                val day = sandboxTotals(entry.getValue("totals").jsonObject, total.currency)
                date to total.copy(sandbox = requireNotNull(total.sandbox).copy(date = date, day = day))
            }
            require(days.keys.sorted() == generateSequence(from) { it.plusDays(1) }.takeWhile { it <= to }.toList())
            days
        }
    }

    private fun sandboxTotals(value: JsonObject, currency: String): EarningsSummary {
        return EarningsSummary(currency, value.count("totalCompletedRides"), value.money("grossRideValue"),
            value.money("totalPlatformCommission"), value.money("totalDriverEarnings"),
            value.money("pendingEarnings"), value.money("confirmedEarnings")).also {
            require(it.grossRideValue == it.totalPlatformCommission + it.totalDriverEarnings)
            require(it.totalDriverEarnings == it.pendingDemoConfirmation + it.confirmedDemoEarnings)
            require(value.count("reconciliationRequired") <= it.totalCompletedRides && value.count("refundedRides") <= it.totalCompletedRides)
        }
    }

    fun page(body: String, page: Int, size: Int, sandbox: Boolean = false): EarningsPage = parse(body) { value ->
        require(page in 0..10000 && size in 1..100)
        require(value.count("page") == page.toLong() && value.count("size") == size.toLong())
        val more = value.getValue("hasMore").jsonPrimitive.also { require(!it.isString) }.boolean
        val rows = value.getValue("items").jsonArray
        require(rows.size <= size && (!more || rows.size == size))
        val items = rows.map { if (sandbox) sandboxItem(it.jsonObject) else item(it.jsonObject) }
        require(items.distinctBy { it.earningId }.size == items.size && items.distinctBy { it.bookingId }.size == items.size)
        require(items.zipWithNext().all { (a, b) -> earningsOrder.compare(a, b) < 0 })
        EarningsPage(items, page, size, more)
    }

    private fun item(value: JsonObject): DriverEarning {
        require("phoneNumber" !in value && "contact" !in value)
        return DriverEarning(DriverJson.uuid(value.text("earningId")), DriverJson.uuid(value.text("bookingId")),
            DriverJson.instant(value.text("completedAt")), EarningsPaymentMethod.valueOf(value.text("paymentMethod")),
            value.currency(), value.money("grossAmount", 18), value.money("platformCommission", 18),
            value.money("driverEarning", 18), EarningsStatus.valueOf(value.text("status"))).also {
            require(it.grossAmount.signum() > 0 && it.grossAmount == it.platformCommission + it.driverEarning)
            require(it.status in setOf(EarningsStatus.EARNING_RECORDED, EarningsStatus.PAYMENT_CONFIRMED_DEMO))
        }
    }

    fun sandboxDetail(body: String, booking: UUID): DriverEarning = parse(body) {
        sandboxItem(it).also { row -> require(row.bookingId == booking) }
    }

    private fun sandboxItem(value: JsonObject): DriverEarning {
        require("phoneNumber" !in value && "contact" !in value)
        require(value.text("environment") == "SANDBOX" && value.text("paymentMethod") == "CARD")
        require(value.text("commissionBasis") == "GROSS_TOTAL" && value.text("rounding") == "HALF_UP")
        val booking = DriverJson.uuid(value.text("bookingId"))
        val rate = value.getValue("commissionRate").jsonPrimitive.also {
            require(!it.isString && Regex("(?:0|1)(?:\\.[0-9]{1,8})?").matches(it.content))
        }.content.toBigDecimal().also { require(it <= BigDecimal.ONE) }
        val version = value.count("policyVersion").also { require(it in 1..32767) }.toInt()
        val adjustment = value.getValue("adjustment").jsonPrimitive.also {
            require(!it.isString && decimal.matches(it.content.removePrefix("-")))
        }.content.toBigDecimal().setScale(2)
        val status = EarningsStatus.valueOf(value.text("status")).also {
            require(it !in setOf(EarningsStatus.EARNING_RECORDED, EarningsStatus.PAYMENT_CONFIRMED_DEMO))
        }
        val paymentStatus = value.text("paymentStatus").also {
            require(it in setOf("UNSETTLED", "AUTHORIZED", "CAPTURED", "VOIDED", "REFUNDED", "RECONCILIATION_REQUIRED"))
        }
        return DriverEarning(booking, booking, DriverJson.instant(value.text("completedAt")), EarningsPaymentMethod.CARD,
            value.currency(), value.money("grossAmount", 18), value.money("platformCommission", 18),
            value.money("driverEarning", 18), status, SandboxEarningTerms(version, rate, paymentStatus,
                adjustment, value.money("netDriverEarning", 18))).also {
            require(it.grossAmount.signum() > 0 && it.grossAmount == it.platformCommission + it.driverEarning)
            val corrected = status == EarningsStatus.REFUNDED || status == EarningsStatus.VOIDED
            require(adjustment.compareTo(if (corrected) it.driverEarning.negate() else BigDecimal.ZERO) == 0)
            require(it.driverEarning + adjustment == requireNotNull(it.sandbox).netDriverEarning)
        }
    }

    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.let {
        require(it.isString && it.content.length <= 64)
        it.content
    }
    private fun JsonObject.currency() = text("currency").also { require(it == "EUR") }
    private fun JsonObject.count(key: String) = getValue(key).jsonPrimitive.let {
        require(!it.isString && integer.matches(it.content))
        it.content.toLong()
    }
    private fun JsonObject.money(key: String, precision: Int = 30) = getValue(key).jsonPrimitive.let {
        require(!it.isString && decimal.matches(it.content))
        it.content.toBigDecimal().setScale(2).also { amount -> require(amount.precision() <= precision) }
    }
    private inline fun <T> parse(body: String, read: (JsonObject) -> T): T = try {
        require(body.length <= 64 * 1024)
        read(parseContractObject(body))
    } catch (_: Exception) {
        throw AuthException(Failure.PROTOCOL)
    }
}
