package eu.taxido.customer

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.customer.core.auth.AuthRepository
import eu.taxido.customer.core.network.*
import eu.taxido.customer.core.security.*
import eu.taxido.customer.core.ui.design.*
import eu.taxido.customer.feature.booking.*
import eu.taxido.customer.feature.profile.*
import eu.taxido.customer.feature.quote.*
import eu.taxido.customer.feature.route.*
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Synthetic composition/capture, never a real credential. */
class BookingConfirmationDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val state = mutableStateOf(BookingState(ready = true, cardAvailable = true))
    private val dark = mutableStateOf(false)
    private val font = mutableFloatStateOf(1f)
    private val route = mutableStateOf(RouteState())
    private lateinit var model: BookingViewModel
    private val profileState = mutableStateOf(ProfileState())
    private var backs = 0; private var profileOpens = 0; private var profileReloads = 0; private var renewals = 0
    private fun open() {
        val api = RouteDeviceApi(); val auth = AuthRepository(api, RouteTestStore()); runBlocking { auth.login("synthetic@example.test", "synthetic-password") }
        val store = object : PendingBookingStore { override fun load(account: UUID): PendingBooking? = null; override fun save(value: PendingBooking) {}; override fun clear(account: UUID) {} }
        model = BookingViewModel(auth, BookingCommands(auth, store))
        val now = Instant.now(); val id = UUID.fromString("43e4567e-e89b-12d3-a456-426614174000")
        val draft = RouteDraft(syntheticPoint(), syntheticPoint("48.2", "17.2"), quoteReference = id)
        val quote = QuoteView(id, auth.state.value.identity!!.accountId, draft.vehicleCategory, 2000.toBigDecimal(), 120.toBigDecimal(),
            "2.46".toBigDecimal(), "2.00".toBigDecimal(), "0.46".toBigDecimal(), 23.toBigDecimal(), now, now.plusSeconds(300))
        route.value = RouteState(draft = draft, quote = quote, epoch = auth.state.value.epoch)
        val profile = CustomerProfile(UUID.randomUUID(), auth.state.value.identity!!.accountId, "Žofia", "Testová", "+421900000025", "sk", now, now)
        profileState.value = ProfileState(profile, profile.form(), loaded = true, epoch = auth.state.value.epoch)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, font.floatValue)) {
                TaxidoDesignTheme(dark.value) {
                    Surface(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding(), color = LocalTaxidoColors.current.background) {
                        BookingScreen(state.value, route.value, profileState.value, model, { backs++ }, { profileOpens++ }, null, { profileReloads++ }, { renewals++ })
                    }
                }
            }
        }
    }
    private fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("taxido.capture") != "true") return
        if (InstrumentationRegistry.getArguments().getString("polishCapture") == "true" && name !in setOf("confirmation-light-font100","unknown")) return
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val config = context.resources.configuration
        java.io.File(context.noBackupFilesDir, "cust03-a-${config.screenWidthDp}x${config.screenHeightDp}-$name.png").outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }
    @Test fun cardConfirmationRecoveryAndExpiredQuoteRemainAccessible() {
        open()
        for (isDark in listOf(false, true)) for (scale in listOf(1f, 2f)) {
            compose.runOnIdle { dark.value = isDark; font.floatValue = scale }
            val suffix = "${if (isDark) "dark" else "light"}-font${(scale * 100).toInt()}"
            compose.onNodeWithText("Pokračovať k platbe").performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
            compose.onNodeWithText("Platba kartou cez GoPay").assertExists()
            capture("confirmation-$suffix")
        }
        compose.runOnIdle { route.value = route.value.copy(expired = true) }
        // One reason and one action: the expired price is renewed, payment is not offered next to it.
        compose.onNodeWithText("Pokračovať k platbe").assertDoesNotExist()
        compose.onNodeWithText("Obnoviť cenu").performScrollTo().assertHeightIsAtLeast(48.dp).performClick(); capture("expired")
        assertEquals(1, renewals)
        compose.runOnIdle { state.value = BookingState(ready = true, pending = PendingBooking(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID().toString(), Instant.now(),
            intentId = UUID.randomUUID(), customerId = UUID.randomUUID(), amount = "2.46".toBigDecimal())) }
        compose.onNodeWithText("Overiť pôvodnú objednávku opätovným odoslaním").performScrollTo().performClick()
        compose.onNodeWithText("Overiť pôvodnú objednávku?").assertExists()
        compose.onNodeWithText("Späť").performClick()
        compose.onNodeWithText("Načítať stav objednávky").performScrollTo().assertIsDisplayed(); capture("unknown")
        compose.runOnIdle { state.value = BookingState(failure = Failure.STORAGE) }
        compose.onNodeWithText("Uložená objednávka sa nedá overiť, preto teraz nemôžete objednať ďalšiu.", substring = true).performScrollTo().assertExists(); capture("storage-blocker")
    }
    @Test fun compactCheckoutShowsVehicleRouteVatAndOnePaymentActionWithLoadingInsideIt() {
        open()
        compose.onNodeWithText("Economy").assertExists()
        compose.onNodeWithText("Miesto nástupu").assertExists(); compose.onNodeWithText("Cieľ jazdy").assertExists()
        compose.onNodeWithText("2,46\u00A0€ s DPH").assertExists()
        compose.onNodeWithText("z toho DPH 0,46\u00A0€ (23 %)").assertExists()
        compose.onNodeWithText("Platba kartou cez GoPay").assertExists()
        compose.onNodeWithText("Objednávka vznikne až po overenej autorizácii", substring = true).assertDoesNotExist()
        // The arrow is the way back to the route; there is no second one in the content.
        compose.onNodeWithText("Upraviť trasu").assertDoesNotExist()
        compose.onNodeWithContentDescription("Späť").assertHeightIsAtLeast(48.dp).performClick()
        assertEquals(1, backs)
        compose.onNodeWithText("Pokračovať k platbe").performScrollTo().assertIsEnabled()
        // Creating the payment shows its progress inside the action; a second click cannot start another command.
        compose.runOnIdle { state.value = BookingState(ready = true, cardAvailable = true, busy = true, committing = true) }
        compose.onNodeWithText("Overujeme objednávku", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Pripravujeme platbu…").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithContentDescription("Späť").performClick()
        assertEquals("no way out while the payment is being created", 1, backs)
    }
    @Test fun everyBlockedCheckoutShowsOneReasonAndTheStepThatSolvesIt() {
        open()
        val complete = profileState.value
        compose.runOnIdle { state.value = BookingState(busy = true) }
        // The first check keeps the title and content; only the action waits.
        compose.onNodeWithText("Potvrďte svoju jazdu").assertIsDisplayed()
        compose.onNodeWithText("Overujeme objednávku…").performScrollTo().assertIsNotEnabled()
        compose.runOnIdle { state.value = BookingState(ready = true, cardAvailable = false); profileState.value = complete.copy(profile = null, editing = true) }
        compose.onNodeWithText("Platba kartou teraz nie je dostupná", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Doplniť profil").performScrollTo().performClick(); assertEquals(1, profileOpens)
        compose.runOnIdle { profileState.value = ProfileState(failure = Failure.NETWORK, epoch = complete.epoch) }
        compose.onNodeWithText("Skúsiť znova").performScrollTo().performClick(); assertEquals(1, profileReloads)
        compose.runOnIdle { profileState.value = ProfileState(busy = true, epoch = complete.epoch) }
        compose.onNodeWithText("Načítavame profil…").performScrollTo().assertIsNotEnabled()
        compose.runOnIdle { profileState.value = complete }
        compose.onNodeWithText("Platba kartou teraz nie je dostupná. Trasa zostáva pripravená.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Pokračovať k platbe").assertDoesNotExist()
        compose.onNodeWithText("Skúsiť znova").performScrollTo().assertIsEnabled()
        compose.runOnIdle { state.value = state.value.copy(cardAvailable = true) }
        compose.onNodeWithText("Pokračovať k platbe").performScrollTo().assertIsEnabled()
    }
    @Test fun backgroundCheckKeepsThePendingOrderInPlaceAndOnlyACommandLocksIt() {
        open()
        val pending = PendingBooking(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID().toString(), Instant.now(),
            intentId = UUID.randomUUID(), customerId = UUID.randomUUID(), amount = "2.46".toBigDecimal())
        val idle = BookingState(ready = true, pending = pending, failure = Failure.NETWORK)
        compose.runOnIdle { state.value = idle }
        val action = compose.onNodeWithText("Načítať stav objednávky").performScrollTo()
        val before = action.getUnclippedBoundsInRoot()
        // The checkout polls every three seconds; that read must not replace what the customer is reading or tapping.
        compose.runOnIdle { state.value = idle.copy(busy = true) }
        action.assertIsDisplayed().assertIsEnabled()
        assertEquals(before, action.getUnclippedBoundsInRoot())
        compose.onNodeWithText("Výsledok pôvodnej objednávky nie je potvrdený.", substring = true).assertExists()
        compose.onNodeWithText("Overiť pôvodnú objednávku opätovným odoslaním").performScrollTo().assertIsEnabled().performClick()
        // A command is never dropped silently: it waits until the read has ended.
        compose.onNodeWithText("Opätovne odoslať pôvodnú objednávku").assertIsNotEnabled()
        compose.runOnIdle { state.value = idle }
        compose.onNodeWithText("Opätovne odoslať pôvodnú objednávku").assertIsEnabled()
        compose.onNodeWithText("Späť").performClick()
        compose.runOnIdle { state.value = idle.copy(busy = true) }
        compose.onNodeWithContentDescription("Späť").performClick(); assertEquals(1, backs)
        compose.runOnIdle { state.value = idle.copy(busy = true, committing = true, failure = null) }
        compose.onNodeWithText("Overujeme objednávku…").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText("Načítať stav objednávky").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithContentDescription("Späť").performClick(); assertEquals(1, backs)
    }
    @Test fun authorizedCardIsNeverPresentedAsPaidOrAsAConfirmedRide() {
        open()
        val now = Instant.now()
        fun intent(status: PaymentIntentStatus, provider: String? = null) = PaymentIntent(UUID.randomUUID(), UUID.randomUUID(), "2.46".toBigDecimal(), status,
            now, now.plusSeconds(600), null, null, 1, null, "SANDBOX", provider)
        compose.runOnIdle { state.value = BookingState(ready = true, cardAvailable = true, payment = intent(PaymentIntentStatus.AUTHORIZED)) }
        compose.onNodeWithText("Karta je overená. Vytvárame objednávku…").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Zaplatené", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Objednávka je potvrdená").assertDoesNotExist()
        compose.runOnIdle { state.value = BookingState(ready = true, cardAvailable = true, payment = intent(PaymentIntentStatus.UNKNOWN)) }
        compose.onNodeWithText("Overujeme výsledok platby. Neplaťte znova, pôvodná platba zostáva zachovaná.").performScrollTo().assertIsDisplayed()
        compose.runOnIdle { state.value = BookingState(ready = true, cardAvailable = true, payment = intent(PaymentIntentStatus.REJECTED, "CANCELED")) }
        compose.onNodeWithText("Platba bola zrušená. Objednávka nevznikla.").performScrollTo().assertIsDisplayed()
    }
    @Test fun unreadableAndLostKeyIntentsRemainRecoveryBlockers() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val account = UUID.randomUUID(); val intent = PendingBooking(account, UUID.randomUUID(), UUID.randomUUID().toString(), Instant.now(),
            intentId = UUID.randomUUID(), customerId = UUID.randomUUID(), amount = "2.46".toBigDecimal())
        val store = androidBookingStore(context); store.save(intent)
        val name = java.security.MessageDigest.getInstance("SHA-256").digest(account.toString().toByteArray()).joinToString("") { "%02x".format(it) }
        val file = java.io.File(context.noBackupFilesDir, "booking-intents.v1/$name")
        try {
            assertTrue(file.setReadable(false, true))
            try { store.load(account); fail("Unreadable intent treated as absent") } catch (error: AuthException) { assertEquals(Failure.STORAGE, error.failure) }
            assertTrue(file.exists())
        } finally { file.setReadable(true, true); store.clear(account) }
        val keys = AndroidSecretKeyProvider("taxido.customer.instrumentation.booking.only")
        val privateFile = java.io.File(context.noBackupFilesDir, "instrumentation-booking-only")
        val encrypted = EncryptedBookingStore({ AndroidAtomicBlob(privateFile) }, keys)
        try {
            encrypted.save(intent); assertNull(keys.get().encoded); keys.delete()
            try { encrypted.load(account); fail("Missing key treated as absent") } catch (error: AuthException) { assertEquals(Failure.STORAGE, error.failure) }
            assertTrue(privateFile.exists())
        } finally { encrypted.clear(account); keys.delete() }
    }
}
