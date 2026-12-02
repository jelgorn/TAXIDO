package eu.taxido.customer.feature.booking

import eu.taxido.customer.core.network.AuthException
import eu.taxido.customer.core.network.Failure
import eu.taxido.customer.core.network.parseContractObject
import java.math.BigDecimal
import java.net.URI
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.json.*

enum class PaymentIntentStatus { PENDING_AUTHORIZATION, UNKNOWN, AUTHORIZED, REJECTED, EXPIRED, BOOKING_CREATED }

/** Provider status is trusted only through the owned TAXIDO API. */
data class PaymentIntent(val id: UUID, val quoteId: UUID, val amount: BigDecimal, val status: PaymentIntentStatus,
    val createdAt: Instant, val expiresAt: Instant, val authorizedAt: Instant?, val bookingId: UUID?, val revision: Int, val gwUrl: URI?, val environment: String,
    val providerState: String? = null, val checkoutResolved: Boolean = false) {
    override fun toString() = "PaymentIntent[redacted]"
}

object PaymentIntentJson {
    fun view(body: String, expectedId: UUID, expectedQuote: UUID): PaymentIntent = try {
        val root = parseContractObject(body)
        require(root.uuid("intentId") == expectedId && root.uuid("quoteId") == expectedQuote)
        require(root.text("method") == "CARD" && root.text("mode") == "GOPAY" && root.text("currency") == "EUR")
        val value = root.getValue("amount").jsonPrimitive
        require(!value.isString && value.content.length <= 40)
        val amount = value.content.toBigDecimal().stripTrailingZeros()
        require(amount.signum() > 0 && amount.scale() <= 2 && amount <= "90071992547409.91".toBigDecimal())
        val created = Instant.parse(root.text("createdAt")); val expires = Instant.parse(root.text("expiresAt"))
        require(expires > created)
        val authorized = if (root["authorizedAt"] == JsonNull) null else Instant.parse(root.text("authorizedAt"))
        val booking = if (root["bookingId"] == JsonNull) null else root.uuid("bookingId")
        val status = PaymentIntentStatus.valueOf(root.text("status"))
        val revision = root.getValue("revision").jsonPrimitive
        require(!revision.isString && revision.int >= 0)
        require(authorized == null || authorized >= created)
        require(status !in setOf(PaymentIntentStatus.AUTHORIZED, PaymentIntentStatus.BOOKING_CREATED) || authorized != null)
        require((status == PaymentIntentStatus.BOOKING_CREATED) == (booking != null))
        val environment = root.text("environment"); require(environment in setOf("SANDBOX", "PRODUCTION"))
        val url = if (root["gwUrl"] == JsonNull) null else URI(root.text("gwUrl")).also {
            require(it.scheme == "https" && it.host == (if (environment == "SANDBOX") "gw.sandbox.gopay.com" else "gate.gopay.cz") &&
                it.rawUserInfo == null && it.fragment == null && it.port in setOf(-1, 443))
        }
        val providerState = root["providerState"]?.takeUnless { it == JsonNull }?.let { root.text("providerState") }
        require(providerState == null || providerState in setOf("CREATED", "PAYMENT_METHOD_CHOSEN", "AUTHORIZED", "PAID", "CANCELED", "TIMEOUTED", "REFUNDED", "PARTIALLY_REFUNDED"))
        val resolved = root["checkoutResolved"]?.let { it.jsonPrimitive.also { value -> require(!value.isString) }.boolean } ?: false
        require(!resolved || status in setOf(PaymentIntentStatus.REJECTED, PaymentIntentStatus.EXPIRED))
        PaymentIntent(expectedId, expectedQuote, amount.setScale(2), status, created, expires, authorized, booking, revision.int, url, environment, providerState, resolved)
    } catch (_: Exception) { throw AuthException(Failure.PROTOCOL) }
}
