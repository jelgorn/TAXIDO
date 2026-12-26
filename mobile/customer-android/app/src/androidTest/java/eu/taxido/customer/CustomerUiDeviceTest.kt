package eu.taxido.customer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.foundation.layout.size
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.material3.Surface
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import eu.taxido.customer.core.auth.*
import eu.taxido.customer.core.model.*
import eu.taxido.customer.core.network.*
import eu.taxido.customer.core.security.*
import eu.taxido.customer.core.ui.design.TaxidoDesignTheme
import eu.taxido.customer.feature.authentication.*
import eu.taxido.customer.feature.profile.*
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class CustomerUiDeviceTest {
    @get:Rule(order = 0) val privacy = CustomerPrivacyRule()
    @get:Rule(order = 1) val compose = createComposeRule()
    internal class Api : AuthApi, AccountApi {
        var registrations = 0
        private val id = UUID.fromString("23e4567e-e89b-12d3-a456-426614174000")
        override suspend fun login(email: String, password: String, epoch: Long) = Tokens("a".repeat(43), Instant.now().plusSeconds(900), "r".repeat(43), Instant.now().plusSeconds(3600))
        override suspend fun refresh(token: String, attempt: String, epoch: Long) = login("", "", epoch)
        override suspend fun me(access: String, epoch: Long) = Identity(id, "synthetic@example.test", setOf(Role.CUSTOMER))
        override suspend fun logout(refresh: String, epoch: Long) { }
        override suspend fun request(method: String, path: String, body: String?, access: String, epoch: Long): String = throw AuthException(Failure.NOT_FOUND, "CUSTOMER_NOT_FOUND")
        override fun cancelBefore(epoch: Long) { }
        override suspend fun startRegistration(email: String, epoch: Long): StartedRegistration { registrations++; return StartedRegistration("s".repeat(43), Instant.now().plusSeconds(3600)) }
        override suspend fun verify(token: String, email: String, code: String, epoch: Long) = "c".repeat(43)
        override suspend fun completeRegistration(token: String, completionToken: String, email: String, password: String, epoch: Long) = login("", "", epoch)
        override suspend fun resend(token: String, email: String, epoch: Long) { }
        override suspend fun requestReset(email: String, epoch: Long) { }
        override suspend fun confirmReset(token: String, password: String, epoch: Long) { }
    }
    internal class Store : SessionStore {
        var value: StoredRefresh? = null
        override fun load() = value
        override fun save(value: StoredRefresh) { this.value = value }
        override fun clear() { value = null }
    }
    private fun snapshot(name: String) {
        if (androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("taxido.capture") != "true") return
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        java.io.File(context.noBackupFilesDir, name).outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }
    @Test fun registrationValidationVisibilityAndVerificationAreAccessible() {
        val api = Api(); val auth = AuthRepository(api, Store()); val model = AccountViewModel(auth, AccountRepository(api))
        model.open(AccountPage.REGISTER)
        compose.setContent {
            TaxidoDesignTheme {
                val form by model.form.collectAsState()
                AccountScreen(form, SessionState(SessionStatus.ANONYMOUS), model)
            }
        }
        compose.onNodeWithText("Poslať overovací kód").performScrollTo().performClick()
        compose.onNodeWithText("Skontrolujte označené údaje.").assertExists()
        snapshot("i23-registration-light.png")
        assertEquals(0, api.registrations)
        compose.onNode(hasSetTextAction() and hasText("E-mail")).performTextInput("synthetic@example.test")
        compose.onNode(hasSetTextAction() and hasText("Heslo")).assertDoesNotExist()
        compose.onNodeWithText("Poslať overovací kód").performScrollTo().performClick()
        compose.waitUntil(10000) { model.form.value.page == AccountPage.VERIFY }
        compose.onNodeWithText("Overovací kód").assertExists()
        compose.onNodeWithText("Poslať znova o", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNode(hasSetTextAction() and hasContentDescription("Overovací kód")).performScrollTo().performTextInput("012345")
        compose.onNode(hasText("Overiť e-mail") and hasClickAction()).performScrollTo().performClick()
        compose.waitUntil(10000) { model.form.value.page == AccountPage.FINISH }
        compose.onNode(hasSetTextAction() and hasText("Heslo")).performTextInput("synthetic-password")
        compose.onNodeWithContentDescription("Zobraziť heslo").performClick()
        compose.onNodeWithText("synthetic-password").assertExists()
        compose.onNodeWithText("Vytvoriť účet").performScrollTo().performClick()
        compose.waitUntil(10000) { auth.state.value.status == SessionStatus.AUTHENTICATED && !model.form.value.busy }
        assertEquals("", model.form.value.password)
    }
    @Test fun darkTwoHundredPercentFontProfileValidationAndControlsFitScrollableScreen() = runBlocking {
        val api = Api(); val auth = AuthRepository(api, Store()); auth.login("synthetic@example.test", "synthetic-password")
        val model = ProfileViewModel(auth, ProfileRepository(auth))
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                TaxidoDesignTheme(dark = true) { Surface(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                    val state by model.state.collectAsState()
                    ProfileScreen(state, model)
                } }
            }
        }
        compose.waitUntil(10000) { model.state.value.loaded }
        snapshot("i23-profile-dark200-top.png")
        compose.onNodeWithText("Uložiť profil").performScrollTo().performClick()
        compose.onNodeWithText("Skontrolujte označené údaje.").assertExists()
        for ((label, error) in listOf("Meno" to "Zadajte 1–100 znakov bez riadiacich znakov.", "Priezvisko" to "Zadajte 1–100 znakov bez riadiacich znakov.",
            "Telefón" to "Použite medzinárodný formát: + a 7–15 číslic."))
            compose.onNode(hasSetTextAction() and hasText(label)).assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.Error, error))
        compose.onNodeWithText("Telefón", substring = false).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Preferovaný jazyk").assertDoesNotExist()
        snapshot("i23-profile-dark200-bottom.png")
    }
    @Test fun loginBusySemanticsAndResetFormDoNotExposePasswordInStateDump() {
        val api = Api(); val model = AccountViewModel(AuthRepository(api, Store()), AccountRepository(api))
        model.open(AccountPage.RESET_CONFIRM)
        compose.setContent {
            TaxidoDesignTheme {
                AccountScreen(AccountForm(page = AccountPage.RESET_CONFIRM, busy = true, token = "t".repeat(43)), SessionState(SessionStatus.ANONYMOUS), model)
            }
        }
        compose.onNodeWithText("Token z e-mailu").assertDoesNotExist()
        compose.onNodeWithText("Nové heslo").assertIsNotEnabled()
        compose.onNodeWithText("Ukladáme heslo…").performScrollTo().assertIsNotEnabled()
        assertFalse(AccountForm(password = "private-password", token = "private-token").toString().contains("private"))
    }

}
