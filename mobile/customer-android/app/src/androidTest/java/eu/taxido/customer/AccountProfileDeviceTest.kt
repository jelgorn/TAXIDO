package eu.taxido.customer

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.viewModelScope
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.customer.app.CustomerSessionPanel
import eu.taxido.customer.core.auth.*
import eu.taxido.customer.core.model.*
import eu.taxido.customer.core.network.*
import eu.taxido.customer.core.ui.design.*
import eu.taxido.customer.feature.authentication.*
import eu.taxido.customer.feature.profile.*
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Offline synthetic host; screenshots never contain a password or reset token. */
class AccountProfileDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val dark = mutableStateOf(false)
    private val font = mutableFloatStateOf(1f)
    private val accountState = mutableStateOf<AccountForm?>(AccountForm())
    private val profileState = mutableStateOf<ProfileState?>(null)
    private val session = mutableStateOf(SessionState(SessionStatus.ANONYMOUS))
    private var live = false
    private var liveProfile = false
    private var wentHome = false
    private lateinit var view: android.view.View
    private lateinit var model: AccountViewModel
    private lateinit var profiles: ProfileViewModel
    private val api = Api()
    private class Api : AuthApi, AccountApi {
        var profile: CustomerProfile? = null
        var failure: Failure? = null
        var requests = 0
        var profileWrites = 0
        var hold: CompletableDeferred<Unit>? = null
        private val identity = Identity(UUID.fromString("23e4567e-e89b-12d3-a456-426614174000"), "synthetic@example.test", setOf(Role.CUSTOMER))
        private fun tokens() = Tokens("a".repeat(43), Instant.now().plusSeconds(900), "r".repeat(43), Instant.now().plusSeconds(3600))
        override suspend fun login(email: String, password: String, epoch: Long) = tokens()
        override suspend fun refresh(token: String, epoch: Long) = tokens()
        override suspend fun me(access: String, epoch: Long) = identity
        override suspend fun logout(refresh: String, epoch: Long) {}
        override fun cancelBefore(epoch: Long) {}
        override suspend fun request(method: String, path: String, body: String?, access: String, epoch: Long): String {
            if (method != "GET") { profileWrites++; hold?.await() }
            val p = profile ?: throw AuthException(Failure.NOT_FOUND, "CUSTOMER_NOT_FOUND")
            return org.json.JSONObject().put("customerId", p.customerId.toString()).put("accountId", p.accountId.toString())
                .put("firstName", p.firstName).put("lastName", p.lastName).put("phoneNumber", p.phoneNumber)
                .put("preferredLanguage", p.preferredLanguage).put("createdAt", p.createdAt.toString()).put("updatedAt", p.updatedAt.toString()).toString()
        }
        private suspend fun call() { requests++; hold?.await(); failure?.let { throw AuthException(it) } }
        override suspend fun register(email: String, password: String, epoch: Long) = call()
        override suspend fun verify(email: String, code: String, epoch: Long) = call()
        override suspend fun resend(email: String, epoch: Long) = call()
        override suspend fun requestReset(email: String, epoch: Long) = call()
        override suspend fun confirmReset(token: String, password: String, epoch: Long) = call()
    }
    private fun exampleProfile() = CustomerProfile(UUID.fromString("33e4567e-e89b-12d3-a456-426614174000"), UUID.fromString("23e4567e-e89b-12d3-a456-426614174000"),
        "Žofia", "Šťastná", "+421900000023", "sk", Instant.parse("2026-10-29T10:00:00Z"), Instant.parse("2026-10-29T10:00:00Z"))
    private fun open(useLive: Boolean = false, useProfile: Boolean = false) {
        live = useLive
        liveProfile = useProfile
        val auth = AuthRepository(api, RouteTestStore()); runBlocking { auth.bootstrap() }
        if (useProfile) runBlocking { auth.login("synthetic@example.test", "synthetic-password") }
        model = AccountViewModel(auth, AccountRepository(api)); profiles = ProfileViewModel(auth, ProfileRepository(auth))
        compose.setContent {
            val density = LocalDensity.current
            val host = LocalView.current
            SideEffect { view = host }
            CompositionLocalProvider(LocalDensity provides Density(density.density, font.floatValue)) {
                TaxidoDesignTheme(dark.value) {
                    Surface(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding(), color = LocalTaxidoColors.current.background) {
                        if (liveProfile) {
                            val state by profiles.state.collectAsState()
                            ProfileScreen(state, profiles, { wentHome = true })
                        }
                        else if (profileState.value != null) ProfileScreen(profileState.value!!, profiles, { wentHome = true })
                        else if (session.value.status == SessionStatus.LOGOUT_UNCONFIRMED) CustomerSessionPanel("Odhlásenie nebolo potvrdené", "Zákaznícke údaje sú skryté.") {
                            TaxidoButton("Zopakovať odhlásenie", {}); TaxidoButton("Vymazať iba lokálnu reláciu", {}, variant = TaxidoButtonVariant.TEXT)
                        }
                        else {
                            val form by model.form.collectAsState()
                            AccountScreen(if (live) form else accountState.value!!, session.value, model)
                        }
                    }
                }
            }
        }
    }
    private fun click(label: String) = compose.onNode(hasText(label) and hasClickAction()).performScrollTo().performClick()
    private fun capture(name: String, heading: String? = null) {
        if (InstrumentationRegistry.getArguments().getString("taxido.capture") != "true") return
        if (InstrumentationRegistry.getArguments().getString("polishCapture") == "true" && !name.endsWith("light-font100")) return
        if (heading != null) compose.onNodeWithText("TAXIDO").performScrollTo()
        compose.waitForIdle()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val config = context.resources.configuration
        java.io.File(context.noBackupFilesDir, "cust-ap01-${config.screenWidthDp}x${config.screenHeightDp}-$name.png").outputStream().use {
            val bitmap = if (name.contains("ime")) InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
                else compose.onRoot().captureToImage().asAndroidBitmap()
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }
    @Test fun allEightScreensHaveReachableActionsAtBothFontsAndThemes() {
        open()
        val profile = exampleProfile()
        for (isDark in listOf(false, true)) for (scale in listOf(1f, 2f)) {
            compose.runOnIdle { dark.value = isDark; font.floatValue = scale }
            val suffix = "${if (isDark) "dark" else "light"}-font${(scale * 100).toInt()}"
            for (page in AccountPage.entries) {
                compose.runOnIdle { profileState.value = null; accountState.value = AccountForm(page, email = "synthetic@example.test") }
                compose.onNodeWithText(page.action()).performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
                if (scale == 2f) capture("${page.name.lowercase()}-$suffix-actions")
                if (page != AccountPage.LOGIN) compose.onNodeWithText("Späť na prihlásenie").performScrollTo().assertIsDisplayed()
                capture("${page.name.lowercase()}-$suffix", page.title())
            }
            for ((name, state) in listOf("onboarding" to ProfileState(loaded = true, editing = true),
                "detail" to ProfileState(profile, profile.form(), loaded = true), "edit" to ProfileState(profile, profile.form(), loaded = true, editing = true))) {
                compose.runOnIdle { profileState.value = state }
                compose.onNodeWithText(if (state.editing) "Uložiť profil" else "Upraviť profil").performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
                if (scale == 2f) capture("$name-$suffix-actions")
                if (state.editing) {
                    compose.onNode(hasText("English") and isSelectable()).performScrollTo().assertExists()
                    compose.onNode(hasText("Slovenčina") and isSelectable()).assertIsSelected()
                }
                capture("$name-$suffix", if (name == "onboarding") "Doplňte svoj profil" else if (name == "edit") "Úprava profilu" else "Môj profil")
            }
        }
    }
    @Test fun errorsLoadingLongValuesAndUncertainOutcomesRemainTruthful() {
        open()
        compose.runOnIdle { accountState.value = AccountForm(page = AccountPage.REGISTER, errors = mapOf("email" to "Zadajte platný e-mail."), message = "Skontrolujte zadané údaje.") }
        compose.onNode(hasSetTextAction() and hasText("E-mail")).assert(SemanticsMatcher.expectValue(SemanticsProperties.Error, "Zadajte platný e-mail."))
        capture("field-validation", AccountPage.REGISTER.title())
        compose.runOnIdle { accountState.value = AccountForm(busy = true) }
        compose.onNodeWithText("Prihlásiť sa · Načítava sa").performScrollTo().assertIsNotEnabled(); capture("login-loading", AccountPage.LOGIN.title())
        compose.runOnIdle { accountState.value = AccountForm(email = "synthetic-long-email-address-".repeat(3) + "@example.test", failure = Failure.NETWORK,
            message = "Spojenie sa prerušilo. Skontrolujte pripojenie. ".repeat(6)); font.floatValue = 2f }
        compose.onNodeWithText("Prihlásiť sa").performScrollTo().assertIsDisplayed(); capture("long-email-server-error-font200", AccountPage.LOGIN.title())
        val profile = exampleProfile().copy(firstName = "Ž".repeat(100), lastName = "Š".repeat(100))
        compose.runOnIdle { profileState.value = ProfileState(profile, profile.form(), loaded = true, saveConfirmed = false, message = "Uloženie nebolo potvrdené. Skontrolujte aktuálne údaje.") }
        compose.onNodeWithText("Upraviť profil").performScrollTo().assertIsDisplayed(); capture("long-name-save-unconfirmed-font200", "Môj profil")
        compose.runOnIdle { profileState.value = ProfileState(busy = true) }; capture("profile-loading", "Môj profil")
        compose.runOnIdle { profileState.value = null; session.value = SessionState(SessionStatus.LOGOUT_UNCONFIRMED) }
        compose.onNodeWithText("Vymazať iba lokálnu reláciu").performScrollTo().assertIsDisplayed(); capture("logout-unconfirmed-font200", "Odhlásenie nebolo potvrdené")
    }
    @Test fun visibilityPasteBusyResendAndRateLimitUseRealViewModel() {
        open(true)
        compose.runOnIdle { model.open(AccountPage.REGISTER); model.password("synthetic-password") }
        compose.onNode(hasSetTextAction() and hasText("Heslo")).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
        click("Zobraziť heslo"); compose.onNodeWithText("synthetic-password").assertExists()
        click("Skryť heslo"); compose.onNode(hasSetTextAction() and hasText("Heslo")).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
        compose.runOnIdle { model.open(AccountPage.VERIFY); model.email("synthetic@example.test") }
        compose.onNode(hasSetTextAction() and hasText("Overovací kód")).performScrollTo().performTextReplacement("012345")
        assertEquals("012345", model.form.value.code)
        api.hold = CompletableDeferred(); api.failure = Failure.RATE_LIMITED
        click("Poslať kód znova"); compose.onNodeWithText("Poslať kód znova").assertIsNotEnabled()
        compose.runOnIdle { model.resend(); model.submit() }; assertEquals(AccountPage.VERIFY, model.form.value.page)
        api.hold!!.complete(Unit); compose.waitUntil(10000) { !model.form.value.busy }
        assertEquals(1, api.requests); assertEquals(Failure.RATE_LIMITED, model.form.value.failure)
        capture("verify-rate-limit", AccountPage.VERIFY.title())
    }
    @Test fun imeBackKeepsStepBeforeReturningToLoginAndResetsVisibility() {
        open(true); compose.runOnIdle { model.open(AccountPage.REGISTER); font.floatValue = 2f }
        compose.onNode(hasSetTextAction() and hasText("E-mail")).performScrollTo().performClick().performTextInput("synthetic@example.test")
        compose.waitUntil(5000) { ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) == true }
        compose.onNode(hasSetTextAction() and hasText("E-mail")).performImeAction()
        compose.onNode(hasSetTextAction() and hasText("Heslo")).assertIsFocused()
        compose.onNodeWithText("Zaregistrovať sa").performScrollTo().assertIsDisplayed()
        capture("register-ime-font200", AccountPage.REGISTER.title())
        Espresso.pressBack(); compose.waitUntil(5000) { ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) == false }
        assertEquals(AccountPage.REGISTER, model.form.value.page); Espresso.pressBack()
        compose.waitUntil(5000) { model.form.value.page == AccountPage.LOGIN }
        compose.onNodeWithText("Prihlásenie").assertExists()
    }
    @Test fun extendedTextFieldKeepsAddressDefaultsAndSupportsReadOnlyDisabledError() {
        compose.setContent { TaxidoDesignTheme { Column {
            var address by remember { mutableStateOf("") }
            TaxidoTextField(address, { address = it }, "Adresa")
            TaxidoTextField("", {}, "Heslo", enabled = false, singleLine = true, error = "Povinné pole", visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done))
            TaxidoTextField("synthetic", {}, "Read only", readOnly = true)
        } } }
        compose.onNode(hasSetTextAction() and hasText("Adresa")).performTextInput("Syntetická adresa")
        compose.onNode(hasSetTextAction() and hasText("Adresa")).assert(SemanticsMatcher.expectValue(SemanticsProperties.ImeAction, ImeAction.Search))
        compose.onNodeWithText("Heslo").assertIsNotEnabled().assert(SemanticsMatcher.expectValue(SemanticsProperties.Error, "Povinné pole"))
        compose.onNodeWithText("synthetic").assertExists().assert(hasSetTextAction().not())
    }
    @Test fun everyAccountFormUsesNextThenDoneWithoutBypassingValidation() {
        open(true)
        for (page in AccountPage.entries) {
            compose.runOnIdle { model.open(page) }
            val first = if (page == AccountPage.RESET_CONFIRM) "Token z e-mailu" else "E-mail"
            val last = when (page) {
                AccountPage.LOGIN, AccountPage.REGISTER -> "Heslo"
                AccountPage.VERIFY -> "Overovací kód"
                AccountPage.RESET_REQUEST -> "E-mail"
                AccountPage.RESET_CONFIRM -> "Nové heslo"
            }
            compose.onNode(hasSetTextAction() and hasText(first)).performScrollTo().performClick().assertIsFocused()
            if (first != last) compose.onNode(hasSetTextAction() and hasText(first)).performImeAction()
            compose.onNode(hasSetTextAction() and hasText(last)).assertIsFocused().performImeAction()
            compose.waitUntil(5000) { ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) == false }
            assertEquals(page, model.form.value.page)
            assertTrue(model.form.value.errors.isNotEmpty())
            compose.onNode(hasText(page.action()) and hasClickAction()).performScrollTo().assertIsDisplayed()
        }
        model.viewModelScope.cancel(); profiles.viewModelScope.cancel()
    }
    @Test fun profileImeOrderEndsAtPhoneAndKeepsSaveReachable() {
        api.profile = exampleProfile(); open(useProfile = true)
        compose.waitUntil(10000) { profiles.state.value.loaded }
        click("Upraviť profil")
        compose.onNode(hasSetTextAction() and hasText("Meno")).performScrollTo().performClick().performImeAction()
        compose.onNode(hasSetTextAction() and hasText("Priezvisko")).assertIsFocused().performImeAction()
        compose.onNode(hasSetTextAction() and hasText("Telefón")).assertIsFocused().performImeAction()
        compose.waitUntil(5000) { ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) == false }
        compose.onNodeWithText("Uložiť profil").performScrollTo().assertIsDisplayed()
        assertEquals(0, api.profileWrites)
        model.viewModelScope.cancel(); profiles.viewModelScope.cancel()
    }
    @Test fun profileEditSystemBackCancelsThenReturnsHomeAndBusySaveConsumesBack() {
        api.profile = exampleProfile(); open(useProfile = true)
        compose.waitUntil(10000) { profiles.state.value.loaded }
        click("Upraviť profil")
        compose.onNode(hasSetTextAction() and hasText("Meno")).performScrollTo().performTextReplacement("Neuložené")
        compose.waitUntil(5000) { ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) == true }
        Espresso.pressBack(); compose.waitUntil(5000) { ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) == false }
        assertTrue(profiles.state.value.editing); Espresso.pressBack(); compose.waitUntil(5000) { !profiles.state.value.editing }
        compose.onNodeWithText("Žofia Šťastná").assertExists(); assertFalse(wentHome); assertEquals(0, api.profileWrites)
        click("Upraviť profil"); compose.runOnIdle {
            profiles.change(profiles.state.value.form.copy(firstName = "Zuzana")); api.hold = CompletableDeferred(); profiles.save()
        }
        Espresso.pressBack(); assertTrue(profiles.state.value.busy); assertTrue(profiles.state.value.editing); assertFalse(wentHome)
        api.hold!!.complete(Unit); compose.waitUntil(10000) { !profiles.state.value.busy }
        assertEquals(1, api.profileWrites); Espresso.pressBack(); compose.waitUntil(5000) { wentHome }
        model.viewModelScope.cancel(); profiles.viewModelScope.cancel()
    }
}
