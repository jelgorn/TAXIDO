package eu.taxido.customer

import eu.taxido.customer.feature.booking.*
import eu.taxido.customer.feature.route.VehicleCategory
import eu.taxido.customer.feature.route.displayName
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class RideHistoryPresentationTest {
    private fun cardRide(status: String = "COMPLETED", paymentStatus: String, mode: String = "GOPAY", reconciliation: String? = null, lost: Boolean = false, review: String? = null): BookingView {
        val base = Json.parseToJsonElement(customerDetailBody(status)).jsonObject
        val payment = buildJsonObject {
            put("bookingId", base.getValue("bookingId")); put("amount", JsonPrimitive("2.46".toBigDecimal())); put("currency", "EUR")
            put("status", paymentStatus); put("mode", mode)
            if (mode == "GOPAY") put("environment", "SANDBOX")
            if (paymentStatus in setOf("CAPTURED")) { put("authorizedAt", "2026-10-29T12:02:00Z"); put("settledAt", "2026-10-29T12:04:00Z") }
            if (reconciliation != null) put("reconciliation", reconciliation)
            if (lost) put("reservationLost", true)
            if (review != null) put("review", review)
        }
        return BookingJson.view(JsonObject(base + mapOf("payment" to payment)).toString())
    }
    private fun kind(ride: BookingView, fresh: Boolean = true) = ride.paymentResult(fresh).kind

    @Test fun aHeldChargeIsItsOwnStateAndTheDecisionIsShownInHistory() {
        val held = cardRide(paymentStatus = "AUTHORIZED", reconciliation = "REVIEW", review = "PENDING")
        assertEquals(PaymentResultKind.HELD, kind(held))
        assertTrue(held.paymentResult(true).body.contains("nebola zaplatená"))
        assertEquals(PaymentResultKind.HELD, kind(cardRide(status = "ABORTED", paymentStatus = "AUTHORIZED", review = "PENDING")))
        assertEquals(PaymentResultKind.PROCESSING, kind(cardRide(paymentStatus = "AUTHORIZED", review = "CHARGED")))
        val charged = cardRide(paymentStatus = "CAPTURED", review = "CHARGED").paymentResult(true)
        assertEquals(PaymentResultKind.PAID, charged.kind)
        assertTrue(charged.body.startsWith("Po preverení"))
        val released = cardRide(paymentStatus = "VOIDED", review = "RELEASED").paymentResult(true)
        assertEquals(PaymentResultKind.VOIDED, released.kind)
        assertTrue(released.body.contains("neplatíte"))
    }

    @Test fun paidByCardAppearsOnlyForConfirmedCaptureOnACompletedFreshRide() {
        val captured = cardRide(paymentStatus = "CAPTURED")
        assertEquals("Platba úspešná", captured.paymentResult(true).headline)
        assertEquals("2,46\u00A0€", captured.priceText())
        // An outage keeps the last confirmed state and labels it; it never upgrades a reservation to a payment.
        assertEquals(PaymentResultKind.PAID, kind(captured, fresh = false))
        assertTrue(captured.paymentResult(false).body.contains("Posledný potvrdený stav"))
        assertFalse(captured.paymentResult(true).body.contains("Posledný potvrdený stav"))
        assertEquals(PaymentResultKind.PROCESSING, kind(cardRide(paymentStatus = "AUTHORIZED"), fresh = false))
        assertEquals(PaymentResultKind.UNDER_REVIEW, kind(cardRide(paymentStatus = "CAPTURED", reconciliation = "REVIEW")))
        // Every other receipt state, on the same completed ride, must never claim a paid ride.
        for (s in listOf("UNSETTLED", "AUTHORIZED", "VOIDED", "REFUNDED", "RECONCILIATION_REQUIRED", "UNKNOWN", "SOMETHING_NEW")) {
            val ride = cardRide(paymentStatus = s)
            assertNotEquals(s, "Platba úspešná", ride.paymentResult(true).headline)
            assertNotEquals(s, PaymentResultKind.PAID, kind(ride))
        }
    }

    @Test fun completedRideIsNotAPaidRideAndEachReceiptStateHasItsOwnText() {
        assertEquals(PaymentResultKind.PROCESSING, kind(cardRide(paymentStatus = "AUTHORIZED")))
        assertTrue(cardRide(paymentStatus = "AUTHORIZED").paymentResult(true).body.contains("zatiaľ nie je potvrdená"))
        assertEquals(PaymentResultKind.VOIDED, kind(cardRide(paymentStatus = "VOIDED")))
        assertEquals(PaymentResultKind.REFUNDED, kind(cardRide(paymentStatus = "REFUNDED")))
        assertEquals(PaymentResultKind.UNDER_REVIEW, kind(cardRide(paymentStatus = "RECONCILIATION_REQUIRED")))
        assertEquals(PaymentResultKind.UNDER_REVIEW, kind(cardRide(paymentStatus = "UNKNOWN")))
        assertEquals(PaymentResultKind.UNCONFIRMED, kind(cardRide(paymentStatus = "UNSETTLED")))
        assertEquals(PaymentResultKind.HISTORICAL, kind(cardRide(paymentStatus = "DEMO_SUCCEEDED", mode = "DEMO")))
        assertEquals(PaymentResultKind.RELEASE_PENDING, kind(cardRide(status = "CANCELLED", paymentStatus = "AUTHORIZED")))
        assertEquals(PaymentResultKind.RESERVED, kind(cardRide(status = "ASSIGNED", paymentStatus = "AUTHORIZED")))
        val withoutReceipt = JsonObject(Json.parseToJsonElement(customerDetailBody()).jsonObject - "payment")
        assertEquals(PaymentResultKind.UNCONFIRMED, kind(BookingJson.view(withoutReceipt.toString())))
        val all = PaymentResultKind.entries.map { it }.toSet()
        assertTrue(all.contains(PaymentResultKind.PAID))
    }

    @Test fun reservationEndedByTheGatewayIsAFinalAnswer() {
        val cancelled = cardRide(status = "CANCELLED", paymentStatus = "VOIDED", lost = true)
        assertEquals("Rezervácia zrušená", cancelled.paymentResult(true).headline)
        val unpaid = cardRide(paymentStatus = "RECONCILIATION_REQUIRED", reconciliation = "REVIEW", lost = true)
        assertEquals(PaymentResultKind.FAILED, kind(unpaid))
        assertEquals("Platba neúspešná", unpaid.paymentResult(true).headline)
        // Nothing left to wait for: the finished ride never keeps the customer on a loading state.
        assertFalse(unpaid.awaitsPaymentOutcome())
    }

    @Test fun paymentArtworkNeverClaimsMoreThanTheKnownOutcome() {
        val success = R.drawable.illustration_payment_success; val pending = R.drawable.illustration_payment_pending; val failed = R.drawable.illustration_payment_failed
        assertEquals(success, cardRide(paymentStatus = "CAPTURED").paymentResult(true).illustration)
        // During an outage the last confirmed result stays; its text says that it is being refreshed.
        assertEquals(success, cardRide(paymentStatus = "CAPTURED").paymentResult(false).illustration)
        for (s in listOf("UNKNOWN", "RECONCILIATION_REQUIRED", "AUTHORIZED", "UNSETTLED"))
            assertEquals(s, pending, cardRide(paymentStatus = s).paymentResult(true).illustration)
        for (s in listOf("VOIDED", "REFUNDED")) assertNull(s, cardRide(paymentStatus = s).paymentResult(true).illustration)
        fun intent(status: PaymentIntentStatus, resolved: Boolean = false) = PaymentIntent(UUID.randomUUID(), UUID.randomUUID(), "2.46".toBigDecimal(), status,
            Instant.now(), Instant.now(), null, null, 1, null, "SANDBOX", checkoutResolved = resolved).illustration()
        for (s in listOf(PaymentIntentStatus.PENDING_AUTHORIZATION, PaymentIntentStatus.UNKNOWN, PaymentIntentStatus.AUTHORIZED)) assertEquals(pending, intent(s))
        assertEquals(failed, intent(PaymentIntentStatus.REJECTED, true))
        assertEquals(pending, intent(PaymentIntentStatus.EXPIRED)); assertEquals(failed, intent(PaymentIntentStatus.EXPIRED, true))
        assertNull(intent(PaymentIntentStatus.BOOKING_CREATED))
    }

    @Test fun noFiscalDocumentWordingExistsInPaymentTexts() {
        val texts = listOf("CAPTURED", "AUTHORIZED", "VOIDED", "REFUNDED", "UNKNOWN", "UNSETTLED").flatMap {
            val r = cardRide(paymentStatus = it).paymentResult(true); listOf(r.headline, r.body)
        }
        texts.forEach { assertFalse(it, Regex("(?i)faktúr|daňov|účtenk|doklad").containsMatchIn(it)) }
    }

    @Test fun routeLinesAreAToBAndToleratePersistedHistoricViaStopsWithoutInventingAny() {
        val ab = BookingJson.view(customerDetailBody())
        assertEquals(listOf(false, true), ab.routeLines().map { it.destination })
        assertTrue(ab.routeLines().none { it.historicVia })
        val withVia = ab.copy(stops = listOf(ab.stops.first(), BookingStop(1, "VIA", null, "Stará zastávka"), ab.stops.last().copy(position = 2)))
        val lines = withVia.routeLines()
        assertEquals(3, lines.size); assertTrue(lines[1].historicVia); assertTrue(lines.last().destination)
        assertEquals(ab.price, withVia.price)
    }

    private fun item(status: BookingStatus = BookingStatus.COMPLETED, stops: List<BookingRouteLabel> = emptyList()) =
        BookingListItem(UUID.randomUUID(), UUID.randomUUID(), status, Instant.parse("2026-10-29T12:00:00Z"), VehicleCategory.ECONOMY, "12.50".toBigDecimal(), stops)

    @Test fun historyRowUsesServerLabelsWithLongAddressesAndTruthfulFallbacks() {
        val long = "Veľmi dlhá adresa ".repeat(40)
        val row = item(stops = listOf(BookingRouteLabel(0, "PICKUP", null, long), BookingRouteLabel(1, "DROPOFF", "Cieľ", "Iná adresa")))
        assertEquals(long, row.pickupText()); assertEquals("Cieľ", row.destinationText())
        assertEquals("Miesto nástupu", item().pickupText()); assertEquals("Cieľ jazdy", item().destinationText())
        assertEquals("12,50\u00A0€", row.priceText())
        assertNull(item(BookingStatus.CANCELLED).priceText()); assertNull(item(BookingStatus.ABORTED).priceText())
        assertEquals(VehicleCategory.ECONOMY.displayName(), row.metaText())
    }

    @Test fun historyListItemsWithoutStopsKeepParsingAndPagination() {
        val page = BookingJson.page(bookingPage())
        assertEquals(1, page.items.size); assertNull(page.nextCursor)
        assertEquals("Miesto nástupu", page.items.single().pickupText())
    }
}
