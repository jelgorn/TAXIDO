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
import eu.taxido.customer.core.ui.CustomerTheme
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
    private class Api : AuthApi, AccountApi {
        var registrations = 0
        private val id = UUID.fromString("23e4567e-e89b-12d3-a456-426614174000")
        override suspend fun login(email: String, password: String, epoch: Long) = Tokens("a".repeat(43), Instant.now().plusSeconds(900), "r".repeat(43), Instant.now().plusSeconds(3600))
        override suspend fun refresh(token: String, epoch: Long) = login("", "", epoch)
        override suspend fun me(access: String, epoch: Long) = Identity(id, "synthetic@example.test", setOf(Role.CUSTOMER))
        override suspend fun logout(refresh: String, epoch: Long) { }
        override suspend fun request(method: String, path: String, body: String?, access: String, epoch: Long): String = throw AuthException(Failure.NOT_FOUND, "CUSTOMER_NOT_FOUND")
        override fun cancelBefore(epoch: Long) { }
        override suspend fun register(email: String, password: String, epoch: Long) { registrations++ }
        override suspend fun verify(email: String, code: String, epoch: Long) { }
        override suspend fun resend(email: String, epoch: Long) { }
        override suspend fun requestReset(email: String, epoch: Long) { }
        override suspend fun confirmReset(token: String, password: String, epoch: Long) { }
    }
    private class Store : SessionStore {
        var value: StoredRefresh? = null
        override fun load() = value
        override fun save(value: StoredRefresh) { this.value = value }
        override fun clear() { value = null }
    }
    private fun snapshot(name: String) {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        java.io.File(context.noBackupFilesDir, name).outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }
    @Test fun registrationValidationVisibilityAndVerificationAreAccessible() {
        val api = Api(); val auth = AuthRepository(api, Store()); val model = AccountViewModel(auth, AccountRepository(api))
        model.open(AccountPage.REGISTER)
        compose.setContent {
            CustomerTheme { Column(Modifier.verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                val form by model.form.collectAsState()
                AccountScreen(form, SessionState(SessionStatus.ANONYMOUS), model)
            } }
        }
        compose.onNodeWithText("Zaregistrovať sa").performScrollTo().performClick()
        compose.onNodeWithText("Zadajte platný e-mail a heslo s dĺžkou 12–128 znakov.").assertExists()
        snapshot("i23-registration-light.png")
        assertEquals(0, api.registrations)
        compose.onNode(hasSetTextAction() and hasText("E-mail")).performTextInput("synthetic@example.test")
        compose.onNode(hasSetTextAction() and hasText("Heslo")).performTextInput("synthetic-password")
        compose.onNodeWithText("Zobraziť heslo").performClick()
        compose.onNodeWithText("synthetic-password").assertExists()
        compose.onNodeWithText("Zaregistrovať sa").performScrollTo().performClick()
        compose.waitUntil(10000) { model.form.value.page == AccountPage.VERIFY }
        compose.onNodeWithText("Overovací kód").assertExists()
        compose.onNodeWithText("Poslať kód znova").performScrollTo().assertIsDisplayed()
        assertEquals("", model.form.value.password)
    }
    @Test fun darkTwoHundredPercentFontProfileValidationAndControlsFitScrollableScreen() = runBlocking {
        val api = Api(); val auth = AuthRepository(api, Store()); auth.login("synthetic@example.test", "synthetic-password")
        val model = ProfileViewModel(auth, ProfileRepository(auth))
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                CustomerTheme(dark = true) { Surface(Modifier.fillMaxSize()) { Column(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()).padding(24.dp)) {
                    val state by model.state.collectAsState()
                    ProfileScreen(state, model)
                } } }
            }
        }
        compose.waitUntil(10000) { model.state.value.loaded }
        snapshot("i23-profile-dark200-top.png")
        compose.onNodeWithText("Uložiť profil").performScrollTo().performClick()
        compose.onNodeWithText("Meno a priezvisko:", substring = true).assertExists()
        compose.onNodeWithText("Telefón", substring = false).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Jazyk (sk alebo en)").performScrollTo().assertIsDisplayed()
        snapshot("i23-profile-dark200-bottom.png")
    }
    @Test fun loginBusySemanticsAndResetFormDoNotExposePasswordInStateDump() {
        val api = Api(); val model = AccountViewModel(AuthRepository(api, Store()), AccountRepository(api))
        model.open(AccountPage.RESET_CONFIRM)
        compose.setContent {
            CustomerTheme { Column(Modifier.verticalScroll(rememberScrollState()).padding(24.dp)) {
                AccountScreen(AccountForm(page = AccountPage.RESET_CONFIRM, busy = true), SessionState(SessionStatus.ANONYMOUS), model)
            } }
        }
        compose.onNodeWithText("Token z e-mailu").assertIsNotEnabled()
        compose.onNodeWithText("Zmeniť heslo").performScrollTo().assertIsNotEnabled()
        assertFalse(AccountForm(password = "private-password", token = "private-token").toString().contains("private"))
    }
}
