package eu.taxido.customer

import eu.taxido.customer.core.network.AuthException
import eu.taxido.customer.core.network.PaymentIntentRequest
import eu.taxido.customer.feature.booking.PaymentIntentJson
import eu.taxido.customer.feature.booking.PaymentIntentStatus
import java.util.UUID
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Test

class PaymentIntentTest {
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun openCheckoutKeepsReadingSlowlyAfterTheFastWindow() = kotlinx.coroutines.test.runTest {
        var reads = 0
        val polling = launch { eu.taxido.customer.feature.booking.pollCheckout { reads++ } }
        testScheduler.advanceTimeBy(900_001); assertEquals(300, reads)
        testScheduler.advanceTimeBy(29_998); assertEquals(300, reads)
        testScheduler.advanceTimeBy(3_600_001); assertEquals(420, reads)
        polling.cancel()
    }
    private val id = UUID.fromString("01ae7e41-04cf-4125-92aa-973608b5b4e2")
    private val quote = UUID.fromString("648bda1d-10f8-4380-afc7-fd980efb1094")
    private val body = """{"intentId":"$id","quoteId":"$quote","mode":"GOPAY","environment":"SANDBOX","amount":7.38,"currency":"EUR","status":"PENDING_AUTHORIZATION","createdAt":"2026-11-12T10:00:00Z","expiresAt":"2026-11-12T10:01:30Z","authorizedAt":null,"bookingId":null,"revision":0,"gwUrl":"https://gw.sandbox.gopay.com/gw/v3/checkout?token=opaque"}"""

    @Test fun pendingHostedCheckoutIsNotABookingOrAnAuthorization() {
        val intent = PaymentIntentJson.view(body, id, quote)
        assertEquals(PaymentIntentStatus.PENDING_AUTHORIZATION, intent.status)
        assertNull(intent.bookingId); assertNull(intent.authorizedAt)
        assertEquals("gw.sandbox.gopay.com", intent.gwUrl!!.host)
        assertFalse(intent.toString().contains("opaque"))
    }
    @Test fun forgedBindingsDemoOutcomesAndUnsafeRedirectsFailClosed() {
        for (invalid in listOf(body.replace("GOPAY", "DEMO"), body.replace("EUR", "CZK"), body.replace("7.38", "7.381"),
            body.replace("PENDING_AUTHORIZATION", "AUTHORIZED"), body.replace("PENDING_AUTHORIZATION", "BOOKING_CREATED"),
            body.replace("gw.sandbox.gopay.com", "evil.example"), body.replace("https://", "http://"),
            body.replace("gw.sandbox.gopay.com", "secret@gw.sandbox.gopay.com"), body.replace("gw.sandbox.gopay.com", "gw.sandbox.gopay.com:8443"))) {
            assertThrows(AuthException::class.java) { PaymentIntentJson.view(invalid, id, quote) }
        }
        assertThrows(AuthException::class.java) { PaymentIntentJson.view(body, UUID.randomUUID(), quote) }
        assertThrows(AuthException::class.java) { PaymentIntentJson.view(body, id, UUID.randomUUID()) }
    }
    @Test fun mutationsRequireAnIdempotencyKeyAndDoNotExposeIt() {
        assertThrows(IllegalArgumentException::class.java) { PaymentIntentRequest.Create(id, quote, "short") }
        assertThrows(IllegalArgumentException::class.java) { PaymentIntentRequest.Reconcile(id, "short") }
        val key = UUID.randomUUID().toString()
        assertFalse(PaymentIntentRequest.Create(id, quote, key).toString().contains(key))
    }
    @Test fun sandboxAuthorityCannotOpenAProductionCheckout() {
        assertThrows(AuthException::class.java) { PaymentIntentJson.view(body.replace("gw.sandbox.gopay.com", "gate.gopay.cz"),id,quote) }
        assertThrows(AuthException::class.java) { PaymentIntentJson.view(body.replace("SANDBOX", "DEMO"),id,quote) }
    }
    @Test fun missingResolutionIsUnresolvedAndOnlyTerminalIntentCanBeResolved() {
        assertFalse(PaymentIntentJson.view(body, id, quote).checkoutResolved)
        assertThrows(AuthException::class.java) { PaymentIntentJson.view(body.dropLast(1)+",\"checkoutResolved\":true}",id,quote) }
        assertThrows(AuthException::class.java) { PaymentIntentJson.view(body.dropLast(1)+",\"checkoutResolved\":\"false\"}",id,quote) }
        assertThrows(AuthException::class.java) { PaymentIntentJson.view(body.dropLast(1)+",\"providerState\":\"CLIENT_AUTHORIZED\"}",id,quote) }
    }
    @Test fun registeredTransportUsesExactIntentContractsAndNeverRetriesFinancialMutation() = kotlinx.coroutines.test.runTest {
        mockwebserver3.MockWebServer().use { server ->
            server.start();val api=eu.taxido.customer.core.network.MobileHttpApi(server.url("/").toString(),true);val key=UUID.randomUUID().toString()
            fun reply(value: String)=mockwebserver3.MockResponse.Builder().code(200).addHeader("Content-Type","application/json").body(value).build()
            server.enqueue(reply(body));api.payment(PaymentIntentRequest.Create(id,quote,key),"a".repeat(43),1)
            val posted=server.takeRequest();assertEquals("POST",posted.method);assertEquals("/api/v1/payment-intents",posted.url.encodedPath)
            assertEquals(listOf(key),posted.headers.values("Idempotency-Key"));assertEquals("{\"intentId\":\"$id\",\"quoteId\":\"$quote\"}",posted.body!!.utf8())
            assertNull(posted.headers["Cookie"]);assertNull(posted.headers["X-XSRF-TOKEN"])
            server.enqueue(reply(body));api.payment(PaymentIntentRequest.Read(id),"a".repeat(43),1)
            val read=server.takeRequest();assertEquals("GET",read.method);assertEquals("/api/v1/payment-intents/$id",read.url.encodedPath);assertNull(read.headers["Idempotency-Key"])
            server.enqueue(mockwebserver3.MockResponse.Builder().code(503).addHeader("Retry-After","0").build())
            try { api.payment(PaymentIntentRequest.Reconcile(id,key),"a".repeat(43),1);fail() } catch (error: AuthException) {assertEquals(eu.taxido.customer.core.network.Failure.UNAVAILABLE,error.failure)}
            val reconcile=server.takeRequest();assertEquals("/api/v1/payment-intents/$id/reconcile",reconcile.url.encodedPath);assertEquals("{}",reconcile.body!!.utf8());assertEquals(3,server.requestCount)
        }
    }

}
