package eu.taxido.customer

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsActions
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
    private val font = mutableFloatStateOf(InstrumentationRegistry.getInstrumentation().targetContext.resources.configuration.fontScale)
    private val accountState = mutableStateOf<AccountForm?>(AccountForm())
    private val profileState = mutableStateOf<ProfileState?>(null)
    private val session = mutableStateOf(SessionState(SessionStatus.ANONYMOUS))
    private var live = false
    private var liveProfile = false
    private var wentHome = false
    private lateinit var view: android.view.View
    private lateinit var composeImeBottom: () -> Int
    private lateinit var formFocus: androidx.compose.ui.focus.FocusManager
    private lateinit var inputMode: androidx.compose.ui.input.InputModeManager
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
        override suspend fun refresh(token: String, attempt: String, epoch: Long) = tokens()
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
        override suspend fun startRegistration(email: String, epoch: Long): StartedRegistration { call(); return StartedRegistration("s".repeat(43), Instant.now().plusSeconds(3600)) }
        override suspend fun verify(token: String, email: String, code: String, epoch: Long): String { call(); return "c".repeat(43) }
        override suspend fun resend(token: String, email: String, epoch: Long) = call()
        override suspend fun requestReset(email: String, epoch: Long) = call()
        override suspend fun confirmReset(token: String, password: String, epoch: Long) = call()
    }
    private fun exampleProfile() = CustomerProfile(UUID.fromString("33e4567e-e89b-12d3-a456-426614174000"), UUID.fromString("23e4567e-e89b-12d3-a456-426614174000"),
        "Žofia", "Šťastná", "+421900000023", "sk", Instant.parse("2026-10-29T10:00:00Z"), Instant.parse("2026-10-29T10:00:00Z"))
    private fun open(useLive: Boolean = false, useProfile: Boolean = false, pending: PendingRegistration? = null) {
        live = useLive
        liveProfile = useProfile
        val auth = AuthRepository(api, RouteTestStore()); runBlocking { auth.bootstrap() }
        if (useProfile) runBlocking { auth.login("synthetic@example.test", "synthetic-password") }
        model = AccountViewModel(auth, AccountRepository(api), object : PendingRegistrationStore {
            override fun load() = pending
            override fun save(value: PendingRegistration?) {}
        }); profiles = ProfileViewModel(auth, ProfileRepository(auth))
        compose.setContent {
            val density = LocalDensity.current
            val host = LocalView.current
            val focus = LocalFocusManager.current
            val mode = LocalInputModeManager.current
            val ime = WindowInsets.ime
            SideEffect {
                view = host; formFocus = focus; inputMode = mode
                composeImeBottom = { ime.getBottom(density) }
            }
            CompositionLocalProvider(LocalDensity provides Density(density.density, font.floatValue)) {
                TaxidoDesignTheme(dark.value) {
                    Surface(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding(), color = LocalTaxidoColors.current.background) {
                        if (liveProfile) {
                            val state by profiles.state.collectAsState()
                            ProfileScreen(state, profiles, { wentHome = true })
                        }
                        else if (profileState.value != null) ProfileScreen(profileState.value!!, profiles, { wentHome = true })
                        else if (session.value.status == SessionStatus.LOGOUT_UNCONFIRMED) CustomerSessionPanel("Odhlásenie nebolo potvrdené", "Zákaznícke údaje sú skryté.") {
                            TaxidoButton("Zopakovať odhlásenie", {}); TaxidoButton("Odhlásiť sa iba v tomto zariadení", {}, variant = TaxidoButtonVariant.TEXT)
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
    private fun text(id: Int) = InstrumentationRegistry.getInstrumentation().targetContext.getString(id)
    private fun click(label: String) = compose.onNode(hasText(label) and hasClickAction()).performScrollTo().performClick()
    private fun capture(name: String, heading: String? = null) {
        if (InstrumentationRegistry.getArguments().getString("taxido.capture") != "true") return
        if (InstrumentationRegistry.getArguments().getString("polishCapture") == "true" && !name.endsWith("light-font100")) return
        if (name.startsWith("auth-ux-")) compose.runOnIdle { formFocus.clearFocus(force = true) }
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
                compose.runOnIdle { profileState.value = null; accountState.value = AccountForm(page, email = "synthetic@example.test", token = if (page == AccountPage.RESET_CONFIRM) "t".repeat(43) else "") }
                compose.onNodeWithText(text(page.action())).performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
                if (scale == 2f) capture("${page.name.lowercase()}-$suffix-actions")
                if (page !in setOf(AccountPage.LOGIN, AccountPage.RESET_SUCCESS)) compose.onNodeWithText("Späť na prihlásenie").performScrollTo().assertIsDisplayed()
                capture("${page.name.lowercase()}-$suffix", text(page.title()))
            }
            for ((name, state) in listOf("onboarding" to ProfileState(loaded = true, editing = true),
                "detail" to ProfileState(profile, profile.form(), loaded = true), "edit" to ProfileState(profile, profile.form(), loaded = true, editing = true))) {
                compose.runOnIdle { profileState.value = state }
                compose.onNodeWithText(if (state.editing) "Uložiť profil" else "Upraviť profil").performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
                if (scale == 2f) capture("$name-$suffix-actions")
                if (state.editing) {
                    // The app follows the system language; a stored preference is kept but no longer edited here.
                    compose.onNode(isSelectable()).assertDoesNotExist()
                    compose.onNodeWithText("Preferovaný jazyk").assertDoesNotExist()
                }
                capture("$name-$suffix", if (name == "onboarding") "Doplňte svoj profil" else if (name == "edit") "Úprava profilu" else "Môj profil")
            }
        }
    }
    @Test fun authUxScreensHaveReachableActionsAndOptionalSanitizedCaptures() {
        open()
        for (page in AccountPage.entries) {
            compose.runOnIdle { accountState.value = AccountForm(page, email="synthetic@example.test",
                token=if (page==AccountPage.RESET_CONFIRM) "t".repeat(43) else "") }
            compose.onNodeWithText(text(page.action())).performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
            compose.onNodeWithText("Token z e-mailu").assertDoesNotExist()
            capture("auth-ux-${page.name.lowercase()}",text(page.title()))
        }
    }
    @Test fun errorsLoadingLongValuesAndUncertainOutcomesRemainTruthful() {
        open()
        compose.runOnIdle { accountState.value = AccountForm(page = AccountPage.REGISTER, errors = mapOf("email" to R.string.auth_email_error), message = R.string.auth_check_fields) }
        compose.onNode(hasSetTextAction() and hasText("E-mail")).assert(SemanticsMatcher.expectValue(SemanticsProperties.Error, "Zadajte platný e-mail."))
        capture("field-validation", text(AccountPage.REGISTER.title()))
        compose.runOnIdle { accountState.value = AccountForm(busy = true) }
        compose.onNodeWithText("Prihlasujeme vás…").performScrollTo().assertIsNotEnabled(); capture("login-loading", text(AccountPage.LOGIN.title()))
        compose.runOnIdle { accountState.value = AccountForm(email = "synthetic-long-email-address-".repeat(3) + "@example.test", failure = Failure.NETWORK,
            message = R.string.auth_invalid_code); font.floatValue = 2f }
        compose.onNodeWithText("Prihlásiť sa").performScrollTo().assertIsDisplayed(); capture("long-email-server-error-font200", text(AccountPage.LOGIN.title()))
        val profile = exampleProfile().copy(firstName = "Ž".repeat(100), lastName = "Š".repeat(100))
        compose.runOnIdle { profileState.value = ProfileState(profile, profile.form(), loaded = true, saveConfirmed = false, message = "Uloženie nebolo potvrdené. Skontrolujte aktuálne údaje.") }
        compose.onNodeWithText("Upraviť profil").performScrollTo().assertIsDisplayed(); capture("long-name-save-unconfirmed-font200", "Môj profil")
        compose.runOnIdle { profileState.value = ProfileState(busy = true) }; compose.onNodeWithContentDescription("Načítavame profil…").performScrollTo().assertIsDisplayed(); capture("profile-loading", "Môj profil")
        compose.runOnIdle { profileState.value = null; session.value = SessionState(SessionStatus.LOGOUT_UNCONFIRMED) }
        compose.onNodeWithText("Odhlásiť sa iba v tomto zariadení").performScrollTo().assertIsDisplayed(); capture("logout-unconfirmed-font200", "Odhlásenie nebolo potvrdené")
    }
    private val noError = SemanticsMatcher.keyNotDefined(SemanticsProperties.Error)
    @Test fun errorAppearsAfterLeavingAFilledFieldAndClearsWhileTyping() {
        open(true)
        val email = compose.onNode(hasSetTextAction() and hasText("E-mail"))
        val password = compose.onNode(hasSetTextAction() and hasText("Heslo"))
        email.performScrollTo().performClick().performTextInput("synthetic")
        email.assert(noError); email.performImeAction()
        email.assert(SemanticsMatcher.expectValue(SemanticsProperties.Error, "Zadajte platný e-mail."))
        password.assert(noError) // An untouched empty field is not an error yet.
        email.performScrollTo().performTextInput("@example.test"); email.assert(noError)
        assertEquals(0, api.requests)
        model.viewModelScope.cancel(); profiles.viewModelScope.cancel()
    }
    @Test fun accountRefreshKeepsTheNameAndOffersRetry() {
        val profile = exampleProfile()
        val state = mutableStateOf(ProfileState(busy = true))
        var refreshes = 0
        compose.setContent { TaxidoDesignTheme { Surface(Modifier.fillMaxSize()) { AccountOverview(state.value, {}, {}, refresh = { refreshes++ }) } } }
        compose.onNodeWithContentDescription("Načítavame údaje účtu").assertIsDisplayed()
        compose.onNodeWithText("Osobné údaje").assertHasClickAction()
        compose.runOnIdle { state.value = ProfileState(profile, profile.form(), loaded = true) }
        compose.onNodeWithContentDescription("Načítavame údaje účtu").assertDoesNotExist()
        compose.onNode(hasScrollAction()).performTouchInput { swipeDown() }
        compose.runOnIdle { assertEquals(1, refreshes); state.value = state.value.copy(failure = Failure.NETWORK) }
        compose.onNodeWithText("Žofia Šťastná").assertIsDisplayed()
        compose.onNodeWithText("Skúsiť znova").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(2, refreshes) }
    }
    @Test fun visibilityPasteBusyResendAndRateLimitUseRealViewModel() {
        open(true, pending = PendingRegistration("synthetic@example.test", "s".repeat(43), System.currentTimeMillis() + 3_600_000, 0))
        compose.runOnIdle { model.open(AccountPage.FINISH); model.password("synthetic-password") }
        compose.onNode(hasSetTextAction() and hasText("Heslo")).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
        compose.onNodeWithContentDescription("Zobraziť heslo").performScrollTo().performClick(); compose.onNodeWithText("synthetic-password").assertExists()
        compose.onNodeWithContentDescription("Skryť heslo").performScrollTo().performClick(); compose.onNode(hasSetTextAction() and hasText("Heslo")).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
        compose.runOnIdle { model.open(AccountPage.VERIFY); model.email("synthetic@example.test"); font.floatValue = 2f }
        compose.onNode(hasSetTextAction() and hasContentDescription("Overovací kód")).performScrollTo().performTextReplacement("012345")
        assertEquals("012345", model.form.value.code)
        val otp = compose.onNode(hasSetTextAction() and hasContentDescription("Overovací kód"))
        otp.assertHeightIsAtLeast(56.dp)
        val otpHeight = otp.fetchSemanticsNode().boundsInRoot.height
        otp.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action ->
            val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            assertTrue(action(layouts)); assertTrue(layouts.isNotEmpty())
            assertTrue(layouts.none { it.hasVisualOverflow })
            assertEquals("012345", layouts.single().layoutInput.text.text)
            assertTrue(layouts.single().size.height <= otpHeight)
        }
        api.hold = CompletableDeferred(); api.failure = Failure.RATE_LIMITED
        click("Poslať znova"); compose.onNodeWithText("Poslať znova o", substring = true).assertIsNotEnabled()
        compose.runOnIdle { model.resend(); model.submit() }; assertEquals(AccountPage.VERIFY, model.form.value.page)
        api.hold!!.complete(Unit); compose.waitUntil(10000) { !model.form.value.busy }
        assertEquals(1, api.requests); assertEquals(Failure.RATE_LIMITED, model.form.value.failure)
        capture("verify-rate-limit", text(AccountPage.VERIFY.title()))
    }
    @Test fun imeBackKeepsStepBeforeReturningToLoginAndResetsVisibility() {
        open(true); compose.runOnIdle { model.open(AccountPage.REGISTER); font.floatValue = 2f }
        compose.onNode(hasSetTextAction() and hasText("E-mail")).performScrollTo().performClick().performTextInput("synthetic@example.test")
        compose.waitUntil(5000) { ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) == true }
        compose.onNodeWithText("Poslať overovací kód").performScrollTo().assertIsDisplayed()
        capture("register-ime-font200", text(AccountPage.REGISTER.title()))
        compose.onNode(hasSetTextAction() and hasText("E-mail")).performScrollTo().performClick()
        compose.waitUntil(5000) { ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) == true }
        Espresso.pressBack()
        // The framework reports the target visibility before Compose finishes resizing for the IME.
        compose.waitUntil(5000) {
            ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) == false &&
                composeImeBottom() == 0
        }
        assertEquals(AccountPage.REGISTER, model.form.value.page)
        compose.waitForIdle()
        Espresso.pressBack()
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
        for (page in listOf(AccountPage.LOGIN, AccountPage.REGISTER, AccountPage.VERIFY, AccountPage.FINISH, AccountPage.RESET_REQUEST, AccountPage.RESET_CONFIRM)) {
            compose.runOnIdle { if (page == AccountPage.RESET_CONFIRM) model.resetLink("t".repeat(43)) else model.open(page) }
            val labels = when (page) {
                AccountPage.LOGIN -> listOf("E-mail", "Heslo")
                AccountPage.FINISH -> listOf("Heslo")
                AccountPage.VERIFY -> listOf("Overovací kód")
                AccountPage.REGISTER, AccountPage.RESET_REQUEST -> listOf("E-mail")
                else -> listOf("Nové heslo", "Potvrďte nové heslo")
            }
            for ((index, label) in labels.withIndex()) {
                val matcher = hasSetTextAction() and if (label == "Overovací kód") hasContentDescription(label) else hasText(label)
                val node = compose.onNode(matcher)
                if (index == 0) node.performScrollTo().performClick() else node.assertIsFocused()
                node.performImeAction()
            }
            compose.waitUntil(5000) { ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) == false }
            assertEquals(page, model.form.value.page)
            assertTrue(model.form.value.errors.isNotEmpty())
            compose.onNode(hasText(text(page.action())) and hasClickAction()).performScrollTo().assertIsDisplayed()
        }
        model.viewModelScope.cancel(); profiles.viewModelScope.cancel()
    }
    @Test fun resetPasswordNextSkipsVisibilityToggleInKeyboardInputMode() {
        open(true)
        compose.runOnIdle { model.resetLink("t".repeat(43)) }
        val previousMode = inputMode.inputMode
        val first = compose.onNode(hasSetTextAction() and hasText("Nové heslo"))
        first.performScrollTo().performClick()
        compose.waitUntil(5000) { ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) == true }
        try {
            aboveIme(first)
            aboveIme(compose.onNodeWithText(text(eu.taxido.customer.R.string.auth_password_help), useUnmergedTree = true))
            compose.runOnIdle { assertTrue(inputMode.requestInputMode(androidx.compose.ui.input.InputMode.Keyboard)) }
            first.assertIsFocused()
            assertTrue(ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) == true)
            first.performImeAction()
            val confirmation = compose.onNode(hasSetTextAction() and hasText("Potvrďte nové heslo"))
            confirmation.assertIsFocused()
            aboveIme(confirmation)
            assertTrue(ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) == true)
            confirmation.performImeAction()
            compose.waitUntil(5000) { ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) == false }
            assertEquals(AccountPage.RESET_CONFIRM, model.form.value.page)
            assertEquals(0, api.requests)
            confirmation.performScrollTo().performClick()
            aboveIme(confirmation)
            aboveIme(compose.onNodeWithText(text(model.form.value.errors.getValue("confirmation")), useUnmergedTree = true))
            Espresso.pressBack()
            compose.waitUntil(5000) { ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) == false }
            assertEquals(AccountPage.RESET_CONFIRM, model.form.value.page)
        } finally {
            compose.runOnIdle { inputMode.requestInputMode(previousMode) }
            model.viewModelScope.cancel(); profiles.viewModelScope.cancel()
        }
    }
    private fun aboveIme(node: SemanticsNodeInteraction) {
        compose.waitUntil(5000) {
            val bottom = ViewCompat.getRootWindowInsets(view)?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0
            val bounds = node.getUnclippedBoundsInRoot()
            val density = view.resources.displayMetrics.density
            val frame = android.graphics.Rect(); view.getWindowVisibleDisplayFrame(frame)
            val location = IntArray(2); view.getLocationOnScreen(location)
            bottom > 0 && bounds.top.value * density + location[1] >= frame.top - 1 &&
                bounds.bottom.value * density + location[1] <= frame.bottom + 1
        }
        node.assertIsDisplayed()
    }
    @Test fun profileOnboardingNextAndDoneValidateWithoutWriting() {
        open(useProfile = true)
        compose.waitUntil(10000) { profiles.state.value.loaded }
        compose.onNode(hasSetTextAction() and hasText("Meno")).performScrollTo().performClick().performImeAction()
        compose.onNode(hasSetTextAction() and hasText("Priezvisko")).assertIsFocused().performImeAction()
        compose.onNode(hasSetTextAction() and hasText("Telefón")).assertIsFocused().performImeAction()
        compose.waitUntil(5000) { ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) == false }
        assertEquals(setOf("firstName", "lastName", "phoneNumber"), profiles.state.value.errors.keys)
        assertEquals(0, api.profileWrites)
        compose.onNodeWithText("Uložiť profil").performScrollTo().assertIsDisplayed()
        model.viewModelScope.cancel(); profiles.viewModelScope.cancel()
    }
    @Test fun profileDoneUsesSaveValidationAndSingleBusyRequest() {
        api.profile = exampleProfile(); open(useProfile = true)
        compose.waitUntil(10000) { profiles.state.value.loaded }
        click("Upraviť profil")
        val phone = compose.onNode(hasSetTextAction() and hasText("Telefón"))
        phone.performScrollTo().performTextReplacement("invalid")
        phone.performImeAction()
        compose.runOnIdle { assertTrue(profiles.state.value.errors.containsKey("phoneNumber")); assertEquals(0, api.profileWrites) }
        compose.onNode(hasSetTextAction() and hasText("Meno")).performScrollTo().performTextReplacement("Synthetic changed")
        api.hold = CompletableDeferred()
        phone.performScrollTo().performTextReplacement("+421900000024")
        phone.performImeAction()
        compose.waitUntil(5000) { api.profileWrites == 1 }
        compose.onNodeWithText("Telefón").assertIsNotEnabled()
        compose.onNodeWithText("Ukladáme profil…").assertIsNotEnabled()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Načítava sa"))
        compose.runOnIdle { profiles.save(); assertEquals(1, api.profileWrites) }
        api.hold!!.complete(Unit)
        compose.waitUntil(5000) { !profiles.state.value.busy }
        assertEquals(1, api.profileWrites)
        model.viewModelScope.cancel(); profiles.viewModelScope.cancel()
    }
    @Test fun profileImeOrderEndsAtPhoneAndKeepsSaveReachable() {
        api.profile = exampleProfile(); open(useProfile = true)
        compose.waitUntil(10000) { profiles.state.value.loaded }
        click("Upraviť profil")
        compose.onNode(hasSetTextAction() and hasText("Meno")).performScrollTo().performClick().performImeAction()
        compose.onNode(hasSetTextAction() and hasText("Priezvisko")).assertIsFocused().performImeAction()
        val phone = compose.onNode(hasSetTextAction() and hasText("Telefón"))
        phone.assertIsFocused()
        // Keep the no-write case invalid now that Done uses Save.
        phone.performTextClearance()
        phone.performImeAction()
        compose.waitUntil(5000) { ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) == false }
        compose.onNodeWithText("Uložiť profil").performScrollTo().assertIsDisplayed()
        assertEquals(0, api.profileWrites)
        assertTrue(profiles.state.value.errors.containsKey("phoneNumber"))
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
