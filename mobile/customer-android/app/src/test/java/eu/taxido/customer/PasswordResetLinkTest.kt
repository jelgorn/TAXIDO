package eu.taxido.customer

import eu.taxido.customer.feature.authentication.*
import org.junit.Assert.*
import org.junit.Test

class PasswordResetLinkTest {
    private val token = "t".repeat(43)
    @Test fun onlyExactTrustedHttpsFragmentLinksAreAccepted() {
        val host = "sandbox.taxido.eu"
        assertEquals(token, PasswordResetLink.token("https://$host/nove-heslo#token=$token", host))
        for (value in listOf("http://$host/nove-heslo#token=$token", "https://$host.evil/nove-heslo#token=$token",
            "https://user@$host/nove-heslo#token=$token", "https://$host:443/nove-heslo#token=$token",
            "https://$host/nove-heslo?token=$token", "https://$host/nove-heslo#token=$token&extra=1",
            "https://$host/nove-heslo/other#token=$token", "https://$host/nove-heslo#token=short")) {
            assertNull(PasswordResetLink.token(value, host))
        }
    }
    @Test fun resetRequiresMatchingPasswordsWithoutExtraComplexityRules() {
        val form = AccountForm(AccountPage.RESET_CONFIRM, token=token, password="a".repeat(12), confirmation="a".repeat(12))
        assertTrue(form.inputErrors().isEmpty())
        assertEquals(setOf("confirmation"), form.copy(confirmation="other").inputErrors().keys)
        assertEquals(setOf("token"), form.copy(token="").inputErrors().keys)
        assertFalse(form.toString().contains(token))
    }
}
