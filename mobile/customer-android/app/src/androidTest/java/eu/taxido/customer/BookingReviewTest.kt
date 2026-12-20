package eu.taxido.customer

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.customer.core.ui.design.TaxidoDesignTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class BookingReviewTest {
    @get:Rule(order = 0) val privacy = CustomerPrivacyRule()
    @get:Rule(order = 1) val compose = createComposeRule()

    private data class Frame(val page: BookingCase, val width: Int, val dark: Boolean, val scale: Float) {
        val height = when (width) {
            320 -> 680
            360 -> 760
            else -> 850
        }
    }

    @Test fun matrix() = review(BookingCase.entries)

    @Test fun completionMatrix() = review(BookingCase.entries.filter {
        it >= BookingCase.Assigned || it == BookingCase.Searching || it == BookingCase.MapHome
    })

    private fun review(pages: List<BookingCase>) {
        val frame = mutableStateOf(Frame(BookingCase.MapHome, 393, false, 1f))
        val capture = InstrumentationRegistry.getArguments().getString("taxido.capture") == "true"
        compose.setContent {
            val item = frame.value
            key(item) {
                CompositionLocalProvider(LocalDensity provides Density(2f, item.scale)) {
                    TaxidoDesignTheme(item.dark) {
                        Surface(Modifier.size(item.width.dp, item.height.dp).testTag("review")) {
                            Box(Modifier.padding(top = 24.dp, bottom = 24.dp)) {
                                BookingDemo(item.page, focusDestination = false)
                            }
                        }
                    }
                }
            }
        }
        val issues = mutableListOf<String>()
        for (width in listOf(393, 320, 360, 430)) for (scale in listOf(1f, 1.5f)) {
            for (dark in listOf(false, true)) for (page in pages) {
                val id = "$page-$width-$dark-$scale"
                privacy.stage = id
                compose.runOnIdle { frame.value = Frame(page, width, dark, scale) }
                val root = compose.onNodeWithTag("review")
                assertEquals(width * 2, root.fetchSemanticsNode().size.width)
                assertEquals(frame.value.height * 2, root.fetchSemanticsNode().size.height)
                compose.onAllNodes(hasClickAction()).fetchSemanticsNodes().forEach {
                    if (it.size.width < 96 || it.size.height < 96) issues += "$id target " + it.size
                }
                compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult),
                    useUnmergedTree = true).fetchSemanticsNodes().forEach {
                    val layouts = mutableListOf<TextLayoutResult>()
                    it.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
                    layouts.forEach { result ->
                        if (result.didOverflowHeight || (0 until result.lineCount).any { line ->
                            result.isLineEllipsized(line) || result.getLineRight(line) - result.getLineLeft(line) > result.size.width
                        }) issues += "$id overflow " + result.size
                    }
                }
                if (page in BookingCase.Checkout..BookingCase.QuoteExpired) {
                    val footer = compose.onNodeWithTag("checkout-footer")
                    footer.assertIsDisplayed()
                    val bottom = footer.fetchSemanticsNode().boundsInRoot.bottom
                    if (page == BookingCase.LongRoute) {
                        compose.onNodeWithText("Upraviť trasu").performScrollTo().assertIsDisplayed()
                        assertEquals(bottom, footer.fetchSemanticsNode().boundsInRoot.bottom, 1f)
                    }
                    if (page == BookingCase.CheckingPrice) compose.onNodeWithText("Overujeme cenu…").assertIsNotEnabled()
                }
                if (page in listOf(BookingCase.Offline, BookingCase.Unknown, BookingCase.Restore, BookingCase.Expired)) {
                    compose.onNodeWithText("Pokračovať k platbe").assertDoesNotExist()
                }
                if (page == BookingCase.Assigned || page == BookingCase.Arrived) {
                    compose.onNodeWithContentDescription("EČV A A 0 0 0 A A").assertIsDisplayed()
                    if (page == BookingCase.Assigned) compose.onNodeWithText("Príchod o 4 min").assertIsDisplayed()
                }
                if (page == BookingCase.Searching) compose.onNodeWithText("Zrušiť jazdu").assertIsDisplayed()
                if (page in BookingCase.Settling..BookingCase.PaymentUnclear ||
                    page in BookingCase.Completed..BookingCase.ReceiptError) {
                    val footer = compose.onNodeWithTag("completion-footer").assertIsDisplayed()
                    val bottom = footer.fetchSemanticsNode().boundsInRoot.bottom
                    if (page != BookingCase.Paid) compose.onNodeWithText("Zobraziť účtenku").assertDoesNotExist()
                    if (page in listOf(BookingCase.Completed, BookingCase.Settling, BookingCase.PaymentUnclear, BookingCase.CaptureFailed))
                        compose.onNodeWithText("Späť na domov").assertDoesNotExist()
                    if (page == BookingCase.Paid) {
                        compose.onNodeWithText("Zobraziť účtenku").performScrollTo().assertIsDisplayed()
                        assertEquals(bottom, footer.fetchSemanticsNode().boundsInRoot.bottom, 1f)
                    }
                }
                if (page == BookingCase.MapActive) compose.onNodeWithText("Kam cestujete?").assertDoesNotExist()
                if (page == BookingCase.Expired) compose.onNodeWithText("Business").assertIsSelected().assertIsNotEnabled()
                if (width == 393 && scale == 1f && capture) {
                    val context = InstrumentationRegistry.getInstrumentation().targetContext
                    java.io.File(context.noBackupFilesDir, "checkout-$page-$dark.png").outputStream().use {
                        root.captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                    }
                }
                if (page == BookingCase.HistoryLong) {
                    compose.onNodeWithTag("ride-list").performScrollToIndex(29)
                    val last = compose.onNodeWithText("1. 11. 2026", substring = true).assertIsDisplayed()
                    val pill = compose.onNode(hasText("Moje jazdy") and isSelectable())
                    assertTrue(last.fetchSemanticsNode().boundsInRoot.bottom + 32 <= pill.fetchSemanticsNode().boundsInRoot.top)
                }
                if (page == BookingCase.Expanded || page == BookingCase.Prices) {
                    compose.onNodeWithText("XXL").performScrollTo().assertIsDisplayed().performClick()
                    compose.onNodeWithText("Vybrať XXL").assertIsDisplayed()
                    compose.onNodeWithTag("sheet").performClick()
                    compose.onNodeWithText("Comfort").performScrollTo().assertIsDisplayed()
                }
            }
        }
        privacy.stage = issues.distinctBy { it.substringBefore("-") }.joinToString()
        assertTrue(issues.isEmpty())
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Test fun keyboard() {
        val frame = mutableStateOf(Frame(BookingCase.GPS, 393, false, 1f))
        var visible = false
        compose.setContent {
            val item = frame.value
            val ime = WindowInsets.isImeVisible
            SideEffect { visible = ime }
            Box(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
                CompositionLocalProvider(LocalDensity provides Density(2f, item.scale)) {
                    TaxidoDesignTheme(item.dark) {
                        Box(Modifier.width(item.width.dp)) { BookingDemo(BookingCase.GPS) }
                    }
                }
            }
        }
        compose.onNodeWithText("Cieľ").performClick()
        compose.waitUntil(10000) { visible }
        for (width in listOf(320, 360, 393, 430)) for (scale in listOf(1f, 1.5f)) {
            for (dark in listOf(false, true)) {
                privacy.stage = "IME $width $scale $dark"
                compose.runOnIdle { frame.value = Frame(BookingCase.GPS, width, dark, scale) }
                compose.onNodeWithText("Cieľ").assertIsFocused().performScrollTo().assertIsDisplayed()
                compose.onNodeWithText("Hlavná stanica").performScrollTo().assertIsDisplayed()
                compose.runOnIdle { assertTrue(visible) }
            }
        }
    }

    @Test fun priceReviewAndRecovery() {
        val scene = mutableStateOf(BookingCase.ChangedPrice)
        compose.setContent {
            TaxidoDesignTheme(false) { BookingDemo(scene.value, focusDestination = false) }
        }
        privacy.stage = "changed price"
        compose.onNodeWithText("Pokračovať k platbe").assertDoesNotExist()
        compose.onNodeWithText("Odsúhlasiť novú cenu").performClick()
        compose.onNodeWithText("9,60 €").assertIsDisplayed()
        compose.onNodeWithContentDescription("Späť").performClick()
        compose.onNodeWithText("Comfort").assertIsSelected()
        compose.onNodeWithText("9,60 €").assertIsDisplayed()
        privacy.stage = "expired offer"
        compose.runOnIdle { scene.value = BookingCase.Expired }
        compose.onNodeWithText("Obnoviť ceny").performClick()
        compose.onNodeWithText("Business").assertIsSelected()
        compose.onNodeWithText("Vybrať Business").assertIsEnabled()
        for (page in listOf(BookingCase.Unknown, BookingCase.Offline)) {
            privacy.stage = page.name
            compose.runOnIdle { scene.value = page }
            compose.onNodeWithText("Overiť stav platby").performClick()
            compose.onNodeWithText("Overujeme platbu").assertIsDisplayed()
            compose.onNodeWithText("Pokračovať k platbe").assertDoesNotExist()
        }
    }

    @Test fun interaction() {
        val scene = mutableStateOf(BookingCase.MapHome)
        compose.setContent {
            TaxidoDesignTheme(false) {
                Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
                    Surface(color = androidx.compose.ui.graphics.Color(0xFFFFD200)) {
                        androidx.compose.material3.Text("Izolovaný UI návrh bez backendu a platby",
                            Modifier.fillMaxWidth().padding(8.dp), color = androidx.compose.ui.graphics.Color.Black)
                    }
                    BookingDemo(scene.value)
                }
            }
        }
        fun tap(label: String) {
            privacy.stage = label
            compose.onNodeWithText(label).assertIsDisplayed().performClick()
            compose.waitForIdle()
            Thread.sleep(800)
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        try {
            for (label in listOf("Moje jazdy", "Účet", "Domov")) {
                privacy.stage = label
                val tab = compose.onNode(hasText(label) and isSelectable())
                tab.performClick()
                val start = android.os.SystemClock.elapsedRealtime()
                val clock = compose.mainClock.currentTime
                while (android.os.SystemClock.elapsedRealtime() - start < 900) {
                    val delta = android.os.SystemClock.elapsedRealtime() - start - (compose.mainClock.currentTime - clock)
                    if (delta > 0) compose.mainClock.advanceTimeBy(delta, ignoreFrameDuration = true)
                    Thread.sleep(12)
                }
                tab.assertIsSelected()
            }
        } finally {
            compose.mainClock.autoAdvance = true
        }
        tap("Kam cestujete?")
        compose.onNodeWithText("Cieľ").assertIsFocused()
        tap("Hlavná stanica")
        tap("Vybrať vozidlo")
        tap("Vyberte si jazdu")
        tap("Business")
        compose.onNodeWithText("Business").assertIsSelected()
        compose.onNodeWithText("XXL").performScrollTo()
        tap("XXL")
        tap("Vybrať XXL")
        compose.onNodeWithText("XXL").assertIsDisplayed()
        tap("Pokračovať k platbe")
        compose.onNodeWithText("Otvárame platobnú bránu").assertIsDisplayed()
        Thread.sleep(900)
        compose.runOnIdle { scene.value = BookingCase.Verifying }
        compose.onNodeWithText("Overujeme platbu").assertIsDisplayed()
        Thread.sleep(1800)
        compose.runOnIdle { scene.value = BookingCase.Searching }
        compose.onNodeWithText("Hľadáme vodiča").assertIsDisplayed()
        Thread.sleep(2000)
    }

    @Test fun afterRideNavigation() {
        compose.setContent {
            Box(Modifier.safeDrawingPadding()) {
                TaxidoDesignTheme(false) { BookingDemo(BookingCase.Paid, focusDestination = false) }
            }
        }
        privacy.stage = "receipt"
        compose.onNodeWithText("Zobraziť účtenku").performScrollTo().performClick()
        compose.onNodeWithText("Spolu  8,90 €").assertIsDisplayed()
        compose.onNodeWithContentDescription("Späť").performClick()
        compose.onNodeWithText("Späť na domov").performClick()
        privacy.stage = "history"
        compose.onNode(hasText("Moje jazdy") and isSelectable()).performClick()
        compose.onNodeWithText("Eurovea").performClick()
        compose.onNodeWithText("Zobraziť účtenku").assertDoesNotExist()
        compose.onNodeWithContentDescription("Späť").performClick()
        compose.onNode(hasText("Účet") and isSelectable()).performClick()
        compose.onNodeWithText("Odhlásiť sa").performScrollTo().assertIsDisplayed()
        compose.onNode(hasText("Domov") and isSelectable()).performClick()
        compose.onNodeWithText("Kam cestujete?").assertDoesNotExist()
        compose.onNodeWithText("Obnovujeme stav jazdy").assertIsDisplayed()
    }

    @Test fun activeRideActions() {
        val scene = mutableStateOf(BookingCase.HomeSearch)
        compose.setContent {
            Box(Modifier.safeDrawingPadding()) {
                TaxidoDesignTheme(false) { BookingDemo(scene.value, focusDestination = false) }
            }
        }
        for ((page, title) in listOf(
            BookingCase.HomeSearch to "Hľadáme vodiča", BookingCase.MapActive to "Vodič je na ceste",
            BookingCase.HomeArrived to "Vodič je na mieste", BookingCase.HomeRiding to "Prebieha jazda",
            BookingCase.HomeResume to "Obnovujeme stav jazdy"
        )) {
            privacy.stage = page.name
            compose.runOnIdle { scene.value = page }
            compose.onNodeWithText(title).performClick()
            val sheet = compose.onNodeWithTag("ride-sheet").assertIsDisplayed()
            if (page != BookingCase.HomeResume) {
                sheet.performClick()
                compose.onNodeWithText("Platobná karta · GoPay").performScrollTo().assertIsDisplayed()
            } else sheet.assertHasNoClickAction()
            if (page != BookingCase.HomeSearch) compose.onNodeWithText("Zrušiť jazdu").assertDoesNotExist()
            if (page == BookingCase.MapActive) {
                compose.onNodeWithText("Príchod o 4 min").performScrollTo().assertIsDisplayed()
                compose.onNodeWithContentDescription("EČV A A 0 0 0 A A").assertIsDisplayed()
            }
            compose.onNodeWithContentDescription("Späť").performClick()
            compose.onNodeWithText(title).assertIsDisplayed()
        }
        privacy.stage = "cancel"
        compose.runOnIdle { scene.value = BookingCase.Searching }
        compose.onNodeWithText("Zrušiť jazdu").performScrollTo().performClick()
        compose.onNodeWithText("Pokračovať v hľadaní").performScrollTo().performClick()
        compose.onNodeWithText("Zrušiť jazdu").performScrollTo().performClick()
        compose.onNodeWithText("Potvrdiť zrušenie").performScrollTo().performClick()
        compose.onNodeWithText("Rušíme jazdu").assertIsDisplayed()
        compose.onNodeWithText("Potvrdiť zrušenie").assertDoesNotExist()
    }

    @Test fun rideRecoveryBoundaries() {
        val scene = mutableStateOf(BookingCase.CancelUnknown)
        compose.setContent {
            TaxidoDesignTheme(false) { BookingDemo(scene.value, focusDestination = false) }
        }
        for (page in listOf(BookingCase.CancelUnknown, BookingCase.Reconnecting, BookingCase.Stale,
            BookingCase.NoPosition, BookingCase.NoEta, BookingCase.RideNoMap, BookingCase.Settling,
            BookingCase.PaymentUnclear, BookingCase.DriverCancelled, BookingCase.NoDriver)) {
            privacy.stage = page.name
            compose.runOnIdle { scene.value = page }
            compose.onNodeWithText("Pokračovať k platbe").assertDoesNotExist()
            compose.onNodeWithText("Kam cestujete?").assertDoesNotExist()
            compose.onNodeWithText("Platba potvrdená", substring = true).assertDoesNotExist()
            compose.onNodeWithText("Zaplatené kartou", substring = true).assertDoesNotExist()
            compose.onNodeWithText("Rezervácia sumy bola uvoľnená.").assertDoesNotExist()
            if (page in BookingCase.Reconnecting..BookingCase.NoEta) {
                compose.onNodeWithText("Vodič je na ceste").assertIsDisplayed()
                compose.onNodeWithText("Príchod o 4 min").assertDoesNotExist()
            }
            if (page == BookingCase.RideNoMap) {
                compose.onNodeWithText("Mapa nie je dostupná").assertIsDisplayed()
                compose.onNodeWithText("Nivy").performScrollTo().assertIsDisplayed()
            }
        }
        for (page in listOf(BookingCase.Failed, BookingCase.Cancelled)) {
            privacy.stage = page.name
            compose.runOnIdle { scene.value = page }
            compose.onNodeWithText("Späť k objednávke").performClick()
            compose.onNodeWithText("Overiť cenu znova").assertIsDisplayed()
        }
    }
}
