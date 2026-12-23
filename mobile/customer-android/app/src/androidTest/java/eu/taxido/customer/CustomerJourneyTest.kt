package eu.taxido.customer

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.customer.BookingCase.*
import eu.taxido.customer.core.auth.*
import eu.taxido.customer.core.ui.design.*
import eu.taxido.customer.feature.authentication.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Only system events change the fixture externally. Navigation uses the mounted UI. */
class CustomerJourneyTest {
    @get:Rule(order = 0) val privacy = CustomerPrivacyRule()
    @get:Rule(order = 1) val ui = createComposeRule()
    private val page = mutableStateOf(MapHome)
    private val args = InstrumentationRegistry.getArguments()
    private val filming = args.getString("film") == "true"
    private val gateway = mutableStateOf(false)

    private fun pause(ms: Long = 1100) {
        ui.waitForIdle()
        if (filming) Thread.sleep(ms)
    }

    private fun start(login: Boolean = false) {
        val api = CustomerUiDeviceTest.Api()
        val auth = AuthRepository(api, CustomerUiDeviceTest.Store())
        runBlocking { auth.bootstrap() }
        val model = AccountViewModel(auth, AccountRepository(api))
        ui.setContent {
            val session by model.session.collectAsState()
            TaxidoDesignTheme(args.getString("night") == "true") {
                var pointer by remember { mutableStateOf<Offset?>(null) }
                LaunchedEffect(pointer) {
                    if (pointer != null) {
                        kotlinx.coroutines.delay(360)
                        pointer = null
                    }
                }
                Surface(Modifier.fillMaxSize().pointerInput(filming) {
                    if (filming) awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (event.type == PointerEventType.Press) pointer = event.changes.first().position
                        }
                    }
                }.drawWithContent {
                    drawContent()
                    pointer?.let {
                        drawCircle(Color.Black.copy(alpha = .45f), 17.dp.toPx(), it)
                        drawCircle(Color(0xFFFFD200), 17.dp.toPx(), it, style = Stroke(2.dp.toPx()))
                    }
                }) {
                    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
                        Surface(color = Color(0xFFFFD200)) {
                            Text(if (gateway.value) "DEBUG · Syntetická autorizácia karty" else "TAXIDO · Debug ukážka bez backendu",
                                Modifier.fillMaxWidth().padding(8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                                style = TaxidoType.supporting, color = Color.Black)
                        }
                        if (login && session.status != SessionStatus.AUTHENTICATED) {
                            val form by model.form.collectAsState()
                            AccountScreen(form, session, model)
                        } else BookingDemo(MapHome, focusDestination = login, events = page, logout = model::logout)
                    }
                }
            }
        }
        pause()
    }

    private fun text(label: String) = ui.onNodeWithText(label)
    private fun touch(node: SemanticsNodeInteraction) {
        node.assertIsDisplayed().assertIsEnabled()
        if (filming) ui.mainClock.autoAdvance = false
        try {
            node.performTouchInput { click() }
            if (filming) {
                val start = android.os.SystemClock.elapsedRealtime()
                val clock = ui.mainClock.currentTime
                while (android.os.SystemClock.elapsedRealtime() - start < 700) {
                    val delta = android.os.SystemClock.elapsedRealtime() - start - (ui.mainClock.currentTime - clock)
                    if (delta > 0) ui.mainClock.advanceTimeBy(delta, ignoreFrameDuration = true)
                    Thread.sleep(14)
                }
            }
        } finally {
            ui.mainClock.autoAdvance = true
        }
        pause(620)
    }
    private fun tap(label: String) {
        privacy.stage = label
        touch(text(label))
    }
    private fun arrow() = touch(ui.onNodeWithContentDescription("Späť"))
    private fun back() {
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        pause()
    }
    private fun tab(label: String) {
        privacy.stage = label
        touch(ui.onNode(hasText(label) and isSelectable()))
        ui.onNode(hasText(label) and isSelectable()).assertIsSelected()
    }
    private fun event(next: BookingCase) {
        privacy.stage = next.name
        ui.runOnIdle { page.value = next }
        pause(1750)
    }
    private fun checkPage(expected: BookingCase) = ui.runOnIdle { assertEquals(expected, page.value) }

    @Test fun journey() {
        start(login = true)
        privacy.stage = "login"
        ui.onNode(hasText("E-mail") and hasSetTextAction()).performTextInput("synthetic@example.test")
        ui.onNode(hasText("Heslo") and hasSetTextAction()).performTextInput("synthetic-password")
        pause()
        ui.onNode(hasText("Heslo") and hasSetTextAction()).performImeAction()
        ui.waitUntil(10000) { ui.onAllNodesWithText("Kam cestujete?").fetchSemanticsNodes().isNotEmpty() }
        pause()
        tap("Kam cestujete?")
        text("Cieľ").assertIsFocused()
        touch(ui.onNodeWithContentDescription("Vymazať · Cieľ"))
        text("Cieľ").performTextInput("Hlav")
        pause()
        tap("Hlavná stanica")
        tap("Nástup")
        touch(ui.onNodeWithContentDescription("Vymazať · Nástup"))
        text("Nástup").performTextInput("Niv")
        pause()
        tap("Nivy")
        tap("Vybrať vozidlo")
        ui.onNodeWithTag("fares").performTouchInput { swipeUp() }
        pause()
        ui.onNodeWithTag("fares").performTouchInput { swipeDown() }
        pause()
        touch(ui.onNodeWithTag("sheet"))
        tap("Business")
        text("Business").assertIsSelected()
        tap("Economy")
        text("Economy").assertIsSelected()
        tap("Vybrať Economy")
        text("8,90 €").assertIsDisplayed()
        tap("Pokračovať k platbe")
        checkPage(Opening)
        ui.runOnIdle { gateway.value = true }
        pause(1700)
        ui.runOnIdle { gateway.value = false }
        event(Verifying)
        event(Searching)
        event(Assigned)
        ui.onNodeWithContentDescription("EČV A A 0 0 0 A A").assertIsDisplayed()
        event(Arrived)
        event(Riding)
        touch(ui.onNodeWithTag("ride-sheet"))
        text("Martin").performScrollTo().assertIsDisplayed()
        pause()
        event(Completed)
        text("Zaplatené kartou").assertDoesNotExist()
        event(Settling)
        text("Zobraziť účtenku").assertDoesNotExist()
        event(Paid)
        text("Zaplatené kartou").assertIsDisplayed()
        tap("Zobraziť účtenku")
        text("Spolu  8,90 €").assertIsDisplayed()
        arrow()
        tap("Späť na domov")
        tab("Moje jazdy")
        tap("Hlavná stanica")
        text("Nivy").assertIsDisplayed()
        text("Economy").assertIsDisplayed()
        text("8,90 €").assertIsDisplayed()
        back()
        tab("Účet")
        touch(text("Odhlásiť sa").performScrollTo())
        tap("Potvrdiť odhlásenie")
        ui.waitUntil(10000) { ui.onAllNodesWithText("Prihlásiť sa").fetchSemanticsNodes().isNotEmpty() }
        text("Osobné údaje").assertDoesNotExist()
        pause()
    }

    @Test fun recentDestinationCheckout() {
        start()
        tap("Hlavná stanica")
        checkPage(Confirmed)
        tap("Vybrať vozidlo")
        tap("Vybrať Economy")
        checkPage(Checkout)
        text("Pokračovať k platbe").assertIsDisplayed().assertIsEnabled()
    }

    @Test fun statusAnnouncements() {
        start()
        val polite = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        event(Assigned)
        ui.onNode(polite and hasText("Vodič je na ceste"), useUnmergedTree = true).assertIsDisplayed()
        ui.onNodeWithContentDescription("EČV A A 0 0 0 A A").assertIsDisplayed()
        event(Paid)
        ui.onNode(polite and hasAnyDescendant(hasText("Zaplatené kartou")), useUnmergedTree = true).assertIsDisplayed()
        text("Zaplatené kartou").assertIsDisplayed()
    }

    @Test fun searchCheckout() {
        start()
        tap("Kam cestujete?")
        tap("Hlavná stanica")
        tap("Vybrať vozidlo")
        tap("Vybrať Economy")
        checkPage(Checkout)
        text("Pokračovať k platbe").assertIsDisplayed().assertIsEnabled()
    }

    @Test fun recoveries() {
        start()
        for (scenario in listOf(GPSOff, Denied, NoMap)) {
            event(scenario)
            tap("Hlavná stanica")
            if (scenario != NoMap) {
                tap("Nástup")
                text("Nástup").performTextInput("Niv")
                tap("Nivy")
            }
            touch(ui.onNodeWithContentDescription("Vymeniť miesta"))
            text("Nástup").assertTextContains("Hlavná stanica")
            touch(ui.onNodeWithContentDescription("Vymeniť miesta"))
            tap("Vybrať vozidlo")
            checkPage(Prices)
            tap("Vybrať Economy")
            checkPage(Checkout)
            back()
            checkPage(Prices)
            arrow()
            checkPage(Confirmed)
        }
        event(QuoteExpired)
        tap("Overiť cenu znova")
        checkPage(CheckingPrice)
        event(ChangedPrice)
        tap("Odsúhlasiť novú cenu")
        text("9,60 €").assertIsDisplayed()
        tap("Pokračovať k platbe")
        event(Cancelled)
        tap("Späť k objednávke")
        checkPage(QuoteExpired)
        event(Unknown)
        tap("Overiť stav platby")
        back()
        checkPage(Verifying)
        event(NoDriver)
        tap("Overiť stav jazdy")
        checkPage(ResumeRide)
        event(Searching)
        touch(text("Zrušiť jazdu").performScrollTo())
        tap("Potvrdiť zrušenie")
        checkPage(Cancelling)
        event(CustomerCancelled)
        tap("Späť na domov")
        for (scenario in listOf(Reconnecting, Stale, NoPosition, RideNoMap)) {
            event(scenario)
            text("Zrušiť jazdu").assertDoesNotExist()
            if (scenario == RideNoMap) ui.onNodeWithTag("ride-sheet").assertHasNoClickAction()
            arrow()
            tap("Obnovujeme stav jazdy")
            checkPage(ResumeRide)
        }
        event(Assigned)
        arrow()
        tap("Vodič je na ceste")
        checkPage(Assigned)
        touch(ui.onNodeWithTag("ride-sheet"))
        touch(ui.onNodeWithTag("ride-sheet"))
        event(PaymentUnclear)
        text("Zaplatené kartou").assertDoesNotExist()
        tap("Skontrolovať stav")
        checkPage(ResumeRide)
        event(ReceiptMissing)
        text("Zobraziť účtenku").assertDoesNotExist()
        tap("Späť na domov")
        event(HistoryEmpty)
        text("Zatiaľ žiadne jazdy").assertIsDisplayed()
        tab("Účet")
        tab("Domov")
    }
}
