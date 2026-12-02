package eu.taxido.customer

import eu.taxido.customer.core.model.Role
import eu.taxido.customer.core.network.AuthException
import eu.taxido.customer.core.network.AuthJson
import eu.taxido.customer.core.network.Failure
import eu.taxido.customer.core.push.validatePushRegistration
import eu.taxido.customer.feature.booking.PaymentIntentJson
import eu.taxido.customer.feature.booking.PaymentIntentStatus
import java.math.BigDecimal
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class ApiCompatibilityTest {
    private fun fixture(name: String) = requireNotNull(javaClass.getResource("/$name.json")).readText()

    @Test fun identityAdditionsDoNotChangeAccountOrRoles() {
        val baseline = fixture("identity")
        val identity = AuthJson.identity(baseline)
        assertEquals(setOf(Role.CUSTOMER), identity.roles)
        assertEquals(identity, AuthJson.identity(fixture("identity-additive")))
        for (invalid in listOf("{", "null", baseline.replace("\"CUSTOMER\"", "\"OPERATOR\""),
            baseline.replace("\"CUSTOMER\"", "null"), baseline.replace("\"email\":", "\"other\":"),
            baseline.replaceFirst("{", """{"email":"customer@example.test","""))) {
            assertEquals(Failure.PROTOCOL, assertThrows(AuthException::class.java) { AuthJson.identity(invalid) }.failure)
        }
    }

    @Test fun paymentAdditionsDoNotChangeRecoveryAuthority() {
        val baseline = fixture("payment-intent")
        val id = UUID.fromString("20000000-0000-4000-8000-000000000001")
        val quote = UUID.fromString("20000000-0000-4000-8000-000000000002")
        val payment = PaymentIntentJson.view(baseline, id, quote)
        assertEquals(PaymentIntentStatus.UNKNOWN, payment.status)
        assertEquals(BigDecimal("18.45"), payment.amount)
        assertNull(payment.bookingId)
        assertEquals(payment, PaymentIntentJson.view(
            baseline.replaceFirst("{", """{"metadata":{"status":"PAID"},"""), id, quote))
        assertEquals(payment, PaymentIntentJson.view(
            baseline.replaceFirst("{", """{"metadata":{"note":"contains \"a\": followed by text"},"""), id, quote))
        assertEquals(payment, PaymentIntentJson.view(
            baseline.replace(Regex(""",\s*"providerState": null,\s*"checkoutResolved": false"""), ""), id, quote))
        for (invalid in listOf("{", baseline.replace("18.45", "\"18.45\""), baseline.replace("EUR", "USD"),
            baseline.replaceFirst("{", """{"st\u0061tus":"UNKNOWN","""),
            baseline.replace("UNKNOWN", "PAID"), baseline.replace("\"revision\": 2", "\"revision\": 2.0"),
            baseline.replace("\"revision\": 2", "\"revision\": null"), baseline.replace("\"revision\":", "\"other\":"),
            baseline.replace("12:15:00Z", "12:00:00Z"), baseline.replace(quote.toString(), id.toString()))) {
            assertEquals(Failure.PROTOCOL, assertThrows(AuthException::class.java) {
                PaymentIntentJson.view(invalid, id, quote)
            }.failure)
        }
    }

    @Test fun registrationAcceptsMetadataAndStillRequiresAnActiveTypedReceipt() {
        val baseline = """{"registrationId":"20000000-0000-4000-8000-000000000001","generation":1,"active":true}"""
        validatePushRegistration(baseline)
        validatePushRegistration(baseline.replaceFirst("{", """{"metadata":{"hint":true},"""))
        for (invalid in listOf(baseline.replace("\"active\":true", "\"active\":false"),
            baseline.replaceFirst("{", """{"active":true,"""),
            baseline.replace("\"active\":true", "\"other\":true"),
            baseline.replace("\"generation\":1", "\"generation\":1.5"),
            baseline.replace("\"generation\":1", "\"generation\":\"1\""),
            baseline.replace("20000000-0000-4000-8000-000000000001", "invalid"))) {
            assertThrows(RuntimeException::class.java) { validatePushRegistration(invalid) }
        }
    }
}
