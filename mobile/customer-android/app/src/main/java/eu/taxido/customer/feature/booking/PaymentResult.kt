package eu.taxido.customer.feature.booking

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.taxido.customer.core.ui.design.TaxidoFeedbackTone
import eu.taxido.customer.core.ui.design.TaxidoFormFeedback
import eu.taxido.customer.core.ui.design.TaxidoIllustration
import eu.taxido.customer.R
import androidx.compose.ui.Alignment

/** Truthful card-payment presentation. A completed ride is never, by itself, a paid ride. */
internal enum class PaymentResultKind { UNCONFIRMED, HISTORICAL, UNDER_REVIEW, RELEASE_PENDING, RESERVED, PROCESSING, PAID, VOIDED, REFUNDED, FAILED, HELD }

internal data class PaymentResult(val kind: PaymentResultKind, val headline: String, val body: String, val sandbox: Boolean) {
    val tone get() = when (kind) {
        PaymentResultKind.PAID -> TaxidoFeedbackTone.SUCCESS
        PaymentResultKind.UNDER_REVIEW, PaymentResultKind.RELEASE_PENDING, PaymentResultKind.UNCONFIRMED, PaymentResultKind.FAILED -> TaxidoFeedbackTone.WARNING
        else -> TaxidoFeedbackTone.INFO
    }
    /** Success only for a confirmed capture. A receipt has no failed kind: a declined card never becomes a ride. */
    val illustration get() = when (kind) {
        PaymentResultKind.PAID -> R.drawable.illustration_payment_success
        PaymentResultKind.UNDER_REVIEW, PaymentResultKind.PROCESSING, PaymentResultKind.UNCONFIRMED,
        PaymentResultKind.HELD -> R.drawable.illustration_payment_pending
        else -> null
    }
}

/** Artwork of the checkout result. Pending until the outcome is known; failed only when the payment definitely did not happen. */
internal fun PaymentIntent.illustration(): Int? = when (status) {
    PaymentIntentStatus.REJECTED -> R.drawable.illustration_payment_failed
    PaymentIntentStatus.EXPIRED -> if (checkoutResolved) R.drawable.illustration_payment_failed else R.drawable.illustration_payment_pending
    PaymentIntentStatus.PENDING_AUTHORIZATION, PaymentIntentStatus.UNKNOWN, PaymentIntentStatus.AUTHORIZED -> R.drawable.illustration_payment_pending
    PaymentIntentStatus.BOOKING_CREATED -> null
}

private val reviewStatuses = setOf("UNKNOWN", "RECONCILIATION_REQUIRED", "REVIEW")

/**
 * Maps only the server receipt (BookingPayment) to customer text. "Platba úspešná" is produced exclusively
 * for a CAPTURED GoPay receipt on a COMPLETED ride without an open reconciliation.
 * During an outage the last confirmed state stays and says so.
 */
internal fun BookingView.paymentResult(fresh: Boolean): PaymentResult {
    val receipt = payment
    val sandbox = receipt?.environment == "SANDBOX"
    fun result(kind: PaymentResultKind, headline: String, body: String) = PaymentResult(kind, headline,
        if (fresh || receipt == null) body else "$body Posledný potvrdený stav, aktualizujeme ho automaticky.", sandbox)
    val unconfirmed = result(PaymentResultKind.UNCONFIRMED, "Platba nie je potvrdená", "Úhrada nie je potvrdená. Stav platby overujeme automaticky.")
    return when {
        receipt == null -> unconfirmed
        receipt.mode == "DEMO" -> result(PaymentResultKind.HISTORICAL, "Historický platobný záznam",
            "Historický platobný záznam nie je potvrdením novej kartovej úhrady.")
        receipt.reservationLost && status == BookingStatus.COMPLETED && receipt.review != "RELEASED" -> result(PaymentResultKind.FAILED, "Platba neúspešná",
            "Rezervácia na karte zanikla a suma nebola stiahnutá. Jazdu preveríme.")
        receipt.reservationLost && receipt.review != "RELEASED" -> result(PaymentResultKind.VOIDED, "Rezervácia zrušená",
            "Platobná brána zrušila rezerváciu na karte. Nič sme nestiahli a môžete objednať znova.")
        // A held charge is its own state: never paid, and the customer is told who decides.
        receipt.review == "PENDING" && receipt.status != "VOIDED" && receipt.status != "REFUNDED" -> result(PaymentResultKind.HELD,
            "Platbu preveruje podpora", "Suma je na karte iba rezervovaná, zatiaľ nebola zaplatená. Výsledok uvidíte tu. Aplikáciu môžete ďalej používať.")
        receipt.review == "RELEASED" && receipt.status == "VOIDED" -> result(PaymentResultKind.VOIDED, "Rezervácia uvoľnená",
            "Po preverení jazdy sme rezerváciu uvoľnili. Za jazdu neplatíte.")
        receipt.reconciliation != null || receipt.status in reviewStatuses -> result(PaymentResultKind.UNDER_REVIEW, "Výsledok platby sa zatiaľ overuje",
            "Platbu overujeme. Úhrada zatiaľ nie je potvrdená.")
        receipt.status == "AUTHORIZED" && status in setOf(BookingStatus.CANCELLED, BookingStatus.EXPIRED, BookingStatus.ABORTED) ->
            result(PaymentResultKind.RELEASE_PENDING, "Uvoľňujeme rezerváciu", "Uvoľnenie rezervovanej sumy ešte čaká na potvrdenie platobnej brány.")
        receipt.status == "AUTHORIZED" && status == BookingStatus.COMPLETED -> result(PaymentResultKind.PROCESSING, "Spracovávame platbu po jazde",
            "Jazda je dokončená. Suma je rezervovaná, úhrada zatiaľ nie je potvrdená.")
        receipt.status == "AUTHORIZED" -> result(PaymentResultKind.RESERVED, "Suma rezervovaná", "Suma je na karte iba rezervovaná. Úhrada zatiaľ nie je potvrdená.")
        receipt.status == "CAPTURED" && status == BookingStatus.COMPLETED -> result(PaymentResultKind.PAID, "Platba úspešná",
            if (receipt.review == "CHARGED") "Po preverení jazdy bola platba potvrdená." else "Platba bola potvrdená.")
        receipt.status == "VOIDED" -> result(PaymentResultKind.VOIDED, "Rezervácia uvoľnená", "Rezervácia sumy bola uvoľnená. Úhrada nebola zúčtovaná.")
        receipt.status == "REFUNDED" -> result(PaymentResultKind.REFUNDED, "Platba vrátená", "Platba bola vrátená.")
        else -> unconfirmed
    }
}

/** True while a COMPLETED card ride has no final settlement: the server, not the client, decides when it ends. */
internal fun BookingView.awaitsPaymentOutcome(): Boolean = status == BookingStatus.COMPLETED &&
    paymentResult(true).kind in setOf(PaymentResultKind.PROCESSING, PaymentResultKind.UNDER_REVIEW, PaymentResultKind.UNCONFIRMED,
        PaymentResultKind.HELD)

@Composable
internal fun PaymentResultSection(detail: BookingView, fresh: Boolean, modifier: Modifier = Modifier) {
    val result = detail.paymentResult(fresh)
    Column(modifier) {
        result.illustration?.let { TaxidoIllustration(it, Modifier.align(Alignment.CenterHorizontally), 88.dp) }
        if (result.sandbox) TaxidoFormFeedback("GoPay Sandbox · testovací platobný stav")
        Text(result.headline, fontSize = 17.sp, fontWeight = FontWeight.Black, modifier = Modifier.padding(bottom = 6.dp).semantics { heading() })
        TaxidoFormFeedback(result.body, result.tone)
        if (detail.payment?.review != null) eu.taxido.customer.core.ui.SupportContact(detail.id)
    }
}
