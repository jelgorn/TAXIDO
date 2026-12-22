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
        compose.onNodeWithText("Zaregistrovať sa").performScrollTo().performClick()
        compose.onNodeWithText("Skontrolujte označené údaje.").assertExists()
        snapshot("i23-registration-light.png")
        assertEquals(0, api.registrations)
        compose.onNode(hasSetTextAction() and hasText("E-mail")).performTextInput("synthetic@example.test")
        compose.onNode(hasSetTextAction() and hasText("Heslo")).performTextInput("synthetic-password")
        compose.onNodeWithContentDescription("Zobraziť heslo").performClick()
        compose.onNodeWithText("synthetic-password").assertExists()
        compose.onNodeWithText("Zaregistrovať sa").performScrollTo().performClick()
        compose.waitUntil(10000) { model.form.value.page == AccountPage.VERIFY }
        compose.onNodeWithText("Overovací kód").assertExists()
        compose.onNodeWithText("Poslať znova o", substring = true).performScrollTo().assertIsDisplayed()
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
        compose.onNodeWithText("Preferovaný jazyk").performScrollTo().assertIsDisplayed()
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
        compose.onNodeWithText("Zmeniť heslo", substring = true).performScrollTo().assertIsNotEnabled()
        assertFalse(AccountForm(password = "private-password", token = "private-token").toString().contains("private"))
    }

    @Test fun customerVisualReview() {
        val args = androidx.test.platform.app.InstrumentationRegistry.getArguments()
        org.junit.Assume.assumeTrue(args.getString("customerReview") == "true")
        val api = Api()
        val model = AccountViewModel(AuthRepository(api, Store()), AccountRepository(api))
        data class Frame(val name: String, val width: Int, val dark: Boolean, val scale: Float)
        val frame = mutableStateOf(Frame("LOGIN", 393, false, 1f))
        compose.setContent {
            val item = frame.value
            key(item) {
                CompositionLocalProvider(LocalDensity provides Density(2f, item.scale)) {
                    TaxidoDesignTheme(item.dark) {
                        Surface(Modifier.size(item.width.dp, 850.dp).testTag("review")) {
                            if (item.name == "LOGIN" || item.name == "REGISTER") {
                                AccountScreen(AccountForm(page = AccountPage.valueOf(item.name)),
                                    SessionState(SessionStatus.ANONYMOUS), model)
                            } else CustomerConcept(Concept.valueOf(item.name))
                        }
                    }
                }
            }
        }
        val problems = mutableListOf<String>()
        val screens = listOf("LOGIN", "REGISTER") + Concept.entries.map { it.name }
        for (width in listOf(393, 320, 360, 430)) for (dark in listOf(false, true)) {
            for (scale in listOf(1f, 1.5f)) for (name in screens) {
                val id = "$name-$width-$dark-$scale"
                privacy.stage = id
                compose.runOnIdle { frame.value = Frame(name, width, dark, scale) }
                compose.waitForIdle()
                val root = compose.onNodeWithTag("review")
                assertEquals(width * 2, root.fetchSemanticsNode().size.width)
                assertEquals(1700, root.fetchSemanticsNode().size.height)
                compose.onAllNodes(hasClickAction()).fetchSemanticsNodes().forEach {
                    privacy.stage = "$id target " + it.size
                    if (it.size.width < 96 || it.size.height < 96) problems += privacy.stage
                }
                compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult),
                    useUnmergedTree = true).fetchSemanticsNodes().forEach {
                    val layouts = mutableListOf<TextLayoutResult>()
                    it.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
                    privacy.stage = "$id overflow " + it.size
                    // The paragraph can span the whole parent. Check the actual laid-out lines.
                    layouts.forEach { result ->
                        if (result.didOverflowHeight || (0 until result.lineCount).any { line ->
                            result.isLineEllipsized(line) || result.getLineLeft(line) < 0f ||
                                result.getLineRight(line) > result.size.width
                        }) problems += "$id text " + result.size + " right " + result.getLineRight(0)
                    }
                }
                if (width == 393 && scale == 1f && args.getString("taxido.capture") == "true") {
                    val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
                    java.io.File(context.noBackupFilesDir, "$name-$width-$dark.png").outputStream().use {
                        root.captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                    }
                }
            }
        }
        privacy.stage = problems.take(5).joinToString()
        assertTrue(problems.isEmpty())
    }
}
