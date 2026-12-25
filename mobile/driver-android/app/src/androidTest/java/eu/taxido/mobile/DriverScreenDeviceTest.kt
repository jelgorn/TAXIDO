package eu.taxido.mobile

import android.content.res.Configuration
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.mobile.core.ui.*
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.login.*
import eu.taxido.mobile.feature.session.*
import eu.taxido.mobile.feature.settings.*
import eu.taxido.mobile.core.auth.*
import org.junit.*
import org.junit.Assert.*

/** Source fixtures are isolated here; production always maps authenticated repository state. */
class DriverScreenDeviceTest {
    @get:Rule val compose = createComposeRule()
    private fun fixture(page: DriverPage) = DriverUiState(page, "Martin Kováč", "martin@example.sk", "Schválený vodič",
        DriverVehicleUi("Škoda Octavia","BA-123XY","Economy",true),
        listOf(DriverVehicleUi("Toyota Corolla","BA-456CD","Economy",true),DriverVehicleUi("Volkswagen Passat","","Economy",false)),
        "Šancová 12, Bratislava", "Námestie SNP 28, Bratislava", "Lucia", pickupMetric = "3 min · 1,2 km k zákazníkovi",
        tripMetric = "8 min · 2,6 km jazdy", eta = if(page==DriverPage.ACTIVE) "6 min · 2,1 km do cieľa" else "3 min · 1,2 km k zákazníkovi",
        instruction = if(page==DriverPage.ACTIVE) "Odbočte doprava" else "Pokračujte rovno",
        instructionDetail = if(page==DriverPage.ACTIVE) "120 m · Kollárovo námestie" else "350 m · Šancová", enabled = true,
        completedAt = "9:41", vehicleLocked = false)
    private fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("captureScreenshots") != "true") return
        if (InstrumentationRegistry.getArguments().getString("polishCapture") == "true" && name !in setOf("offline","online","offer","pickup","arrived","active","completed","profile","vehicle","history","login","navigation")) return
        compose.waitForIdle()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        java.io.File(context.noBackupFilesDir,"driver-ui-$name.png").outputStream().use {
            compose.onNodeWithTag("driver-ui-root").captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)
        }
    }

    @Test fun availabilityUsesOneActionAndKeepsItReachableWithLargeText() {
        var ui by mutableStateOf(fixture(DriverPage.OFFLINE))
        var shortLandscape by mutableStateOf(false)
        var changes = 0
        var vehicleOpened = false
        val padding = java.util.concurrent.atomic.AtomicReference(0 to 0)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                Box(Modifier.size(if (shortLandscape) 350.dp else 288.dp, if (shortLandscape) 230.dp else 310.dp)) {
                    DriverScreen(ui, DriverActions(presence = { changes++ }, offers = {}, recenter = {},
                        navigate = { vehicleOpened = it == DriverPage.VEHICLE }),
                        map = { modifier, bottom, right -> Box(modifier); SideEffect { padding.set(bottom to right) } })
                }
            }
        }
        val action = compose.onNodeWithTag("driver-availability-action")
        val loading = isLoadingButton
        compose.onNodeWithContentDescription("Otvoriť menu").assertDoesNotExist()
        compose.onNodeWithText("Ste offline").assertIsDisplayed()
        compose.onNodeWithText("Škoda Octavia").assertDoesNotExist()
        compose.onNodeWithText("Ponuky jázd").assertDoesNotExist()
        action.assertIsDisplayed().assertHeightIsAtLeast(48.dp).assertTextEquals("Prejsť online").performClick()
        compose.runOnIdle {
            assertEquals(1, changes)
            assertTrue(padding.get().first > 0)
            assertEquals(0, padding.get().second)
            ui = ui.copy(busy = "Pripájame vás…", enabled = false)
        }
        action.assert(loading).assertIsNotEnabled().assertTextEquals("Pripájame vás…")
        compose.onNodeWithText("Ste online").assertDoesNotExist()
        compose.runOnIdle { ui = ui.copy(busy = "", availabilityNotice = "Prijímanie jázd sa skončilo.") }
        compose.onNodeWithText("Ste offline").assertIsDisplayed()
        compose.onNodeWithText("Prijímanie jázd sa skončilo.").assertExists()
        compose.runOnIdle {
            ui = ui.copy(busy = "", homeReadinessIssue = HomeReadinessIssue("Priradené vozidlo nie je schválené.", ReadinessAction.VEHICLE))
        }
        action.assertIsDisplayed().assertTextEquals("Moje vozidlo").performClick()
        compose.runOnIdle {
            assertTrue(vehicleOpened)
            shortLandscape = true
            ui = fixture(DriverPage.ONLINE)
        }
        compose.onNodeWithText("Čakáte na objednávky").assertIsDisplayed()
        action.assertIsDisplayed().assertHeightIsAtLeast(48.dp).assertTextEquals("Prejsť offline").performClick()
        compose.runOnIdle {
            assertEquals(2, changes)
            assertEquals(0, padding.get().first)
            assertTrue(padding.get().second > 0)
        }
    }

    @Test fun availabilityScreensInLightAndDark() {
        var dark by mutableStateOf(false)
        var ui by mutableStateOf(fixture(DriverPage.OFFLINE))
        compose.setContent {
            val config = Configuration(LocalConfiguration.current).apply {
                val nightMode = if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or nightMode
            }
            CompositionLocalProvider(LocalConfiguration provides config) {
                Box(Modifier.fillMaxSize().testTag("driver-ui-root")) {
                    DriverScreen(ui, DriverActions(recenter = {}), Modifier.safeDrawingPadding(), map = { modifier, bottom, _ ->
                        Canvas(modifier) {
                            // Schematic test map. No map SDK or external data.
                            drawRect(if (dark) Color(0xFF262626) else Color(0xFFE5E5E5))
                            val road = if (dark) Color(0xFF404040) else Color.White
                            repeat(5) { index ->
                                val offset = index * size.width / 4
                                drawLine(road, Offset(offset, 0f), Offset(offset - size.width / 4, size.height), 9.dp.toPx())
                                drawLine(road, Offset(0f, offset), Offset(size.width, offset + size.height / 4), 9.dp.toPx())
                            }
                            if (ui.page == DriverPage.ONLINE)
                                drawCircle(Color(0xFF2563EB), 7.dp.toPx(), Offset(size.width / 2, (size.height - bottom) / 2))
                        }
                    })
                }
            }
        }
        val samples = listOf(
            Triple("offline", fixture(DriverPage.OFFLINE), "Prejsť online"),
            Triple("online", fixture(DriverPage.ONLINE), "Prejsť offline"),
            Triple("vehicle", fixture(DriverPage.OFFLINE).copy(enabled = false,
                homeReadinessIssue = HomeReadinessIssue("Priradené vozidlo nie je schválené.", ReadinessAction.VEHICLE)), "Moje vozidlo"),
            Triple("location", fixture(DriverPage.OFFLINE).copy(enabled = false,
                homeReadinessIssue = HomeReadinessIssue("Povolená je iba približná poloha.", ReadinessAction.PERMISSION)), "Povoliť presnú polohu"),
        )
        for (night in listOf(false, true)) {
            for ((name, sample, label) in samples) {
                compose.runOnIdle { dark = night; ui = sample }
                compose.onNodeWithTag("driver-availability-action").assertIsDisplayed().assertTextEquals(label).assertIsEnabled()
                capture("availability-${if (night) "dark" else "light"}-$name")
            }
        }
    }
    @Test fun brandScreensInBothSystemThemes() {
        var dark by mutableStateOf(false)
        var page by mutableStateOf<DriverPage?>(null)
        compose.setContent {
            val config = Configuration(LocalConfiguration.current).apply {
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
                    if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
            }
            CompositionLocalProvider(LocalConfiguration provides config) {
                TaxidoTheme {
                    androidx.compose.material3.Surface(Modifier.fillMaxSize().testTag("driver-ui-root")) {
                        val modifier = Modifier.fillMaxSize().safeDrawingPadding()
                        val current = page
                        if (current == null) LoginScreen(SessionState(SessionStatus.ANONYMOUS), { _, _ -> }, modifier)
                        else DriverScreenWithNavigation(fixture(current), DriverActions(), modifier)
                    }
                }
            }
        }
        for (night in listOf(false, true)) {
            val tone = if (night) "dark" else "light"
            compose.runOnIdle { dark = night; page = null }
            compose.onNodeWithText("Prihlásiť sa").assertIsDisplayed()
            capture("brand-$tone-login")
            compose.runOnIdle { page = DriverPage.OFFLINE }
            for (label in listOf("Jazdiť", "História", "Zárobky", "Účet")) compose.driverTab(label).assertIsDisplayed().assertHeightIsAtLeast(48.dp)
            compose.driverTab("Jazdiť").assertIsSelected()
            compose.runOnIdle { page = DriverPage.PROFILE }
            compose.driverTab("Účet").assertIsSelected()
            compose.onNodeWithText(if (night) "Tmavý · podľa systému" else "Svetlý · podľa systému").assertExists()
            compose.runOnIdle { page = DriverPage.OFFER }
            compose.onNodeWithText("Prijať jazdu").assertIsDisplayed()
            capture("brand-$tone-offer")
            compose.runOnIdle { page = DriverPage.ACTIVE }
            compose.onNodeWithText("Dokončiť jazdu").assertIsDisplayed()
            capture("brand-$tone-active")
            compose.runOnIdle { page = DriverPage.EARNINGS }
            compose.onNode(hasText("Zárobky") and isHeading()).assertIsDisplayed()
            compose.driverTab("Zárobky").assertIsSelected()
        }
    }

    @Test fun captureAllSourceScreensAndDialogs() {
        var page by mutableStateOf(DriverPage.OFFLINE)
        var width by mutableIntStateOf(393)
        var height by mutableIntStateOf(792)
        var font by mutableFloatStateOf(1f)
        var ui by mutableStateOf(fixture(page))
        var authentication by mutableStateOf(false)
        var register by mutableStateOf(false)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f,font)) {
                Box(Modifier.requiredSize(width.dp,height.dp).testTag("driver-ui-root")) {
                    if(authentication) key(register) { LoginScreen(SessionState(SessionStatus.ANONYMOUS),{_,_->},initialRegistration=register) }
                    else DriverScreenWithNavigation(ui,DriverActions(navigate={page=it;ui=fixture(it)},back={page=DriverPage.OFFLINE;ui=fixture(page)}))
                }
            }
        }
        for(p in listOf(DriverPage.OFFLINE,DriverPage.ONLINE,DriverPage.OFFER,DriverPage.PICKUP,DriverPage.ARRIVED,DriverPage.ACTIVE,DriverPage.COMPLETED,DriverPage.PROFILE,DriverPage.VEHICLE,DriverPage.EARNINGS,DriverPage.HISTORY,DriverPage.CANCELLED,DriverPage.SESSION)) {
            compose.runOnIdle { page=p;ui=fixture(p) };capture(p.name.lowercase())
        }
        compose.runOnIdle { authentication=true;register=false };capture("login")
        compose.runOnIdle { register=true };capture("registration")
        compose.runOnIdle { authentication=false;page=DriverPage.OFFLINE;ui=fixture(page) }
        compose.driverTab("Jazdiť").assertIsDisplayed().assertIsSelected();capture("navigation")
        compose.runOnIdle { page=DriverPage.ACTIVE;ui=fixture(page) };capture("complete-protected")
        compose.runOnIdle { page=DriverPage.OFFER;ui=fixture(page).copy(feedback="connection",enabled=false) };capture("connection")
        for(w in listOf(360,412)) for(f in listOf(1f,1.25f)) {
            compose.runOnIdle { width=w;font=f;page=DriverPage.OFFER;ui=fixture(page) }
            compose.onNodeWithText("Prijať jazdu").assertIsDisplayed();capture("offer-$w-$f")
        }
        compose.runOnIdle { width=640;height=420;font=1f;page=DriverPage.PICKUP;ui=fixture(page) };capture("landscape")
    }
    @Test fun sourceNavigationDocumentsAndLargeTextRemainReachable() {
        var ui by mutableStateOf(fixture(DriverPage.OFFLINE));var width by mutableIntStateOf(360);var font by mutableFloatStateOf(1f)
        var backed=0;var recentered=0
        compose.setContent { CompositionLocalProvider(LocalDensity provides Density(1f,font)) {
            Box(Modifier.requiredSize(width.dp,792.dp)) {
                DriverScreenWithNavigation(ui,DriverActions(navigate={ui=fixture(it)},back={backed++;ui=fixture(DriverPage.OFFLINE)},recenter={recentered++}))
            }
        } }
        for (page in listOf(DriverPage.EARNINGS, DriverPage.HISTORY, DriverPage.PROFILE, DriverPage.HELP)) {
            compose.openDriverSection(when (page) {
                DriverPage.EARNINGS -> "Zárobky"
                DriverPage.HISTORY -> "História"
                else -> "Účet"
            })
            if (page == DriverPage.HELP) compose.onNodeWithText("Pomoc").performScrollTo().performClick()
            compose.onNode(hasText(when (page) {
                DriverPage.EARNINGS -> "Zárobky"
                DriverPage.HISTORY -> "História jázd"
                DriverPage.PROFILE -> "Môj účet"
                else -> "Pomoc"
            }) and isHeading()).assertIsDisplayed()
            if (page == DriverPage.EARNINGS) {
                compose.onNodeWithContentDescription("Načítavame zárobky…").assertIsDisplayed()
                compose.onNodeWithText("Tento týždeň").assertDoesNotExist()
                compose.onNodeWithText("Dnes").assertDoesNotExist()
            }
            if (page == DriverPage.HELP) {
                compose.assertNoDriverNavigation()
                compose.onNodeWithContentDescription("Späť").performClick()
            } else {
                compose.onNodeWithContentDescription("Späť").assertDoesNotExist()
                androidx.test.espresso.Espresso.pressBack()
            }
        }
        assertEquals(4,backed)
        compose.onNodeWithContentDescription("Vycentrovať mapu na vozidlo").performClick();assertEquals(1,recentered)
        for(w in listOf(360,393,412)) for(f in listOf(1f,1.25f,2f)) {
            compose.runOnIdle { width=w;font=f;ui=fixture(DriverPage.OFFER) }
            compose.onNodeWithText("Prijať jazdu").assertIsDisplayed().assertIsEnabled()
            compose.runOnIdle { ui=fixture(DriverPage.PROFILE) }
            compose.onNodeWithText("Osobné údaje a doklady spravuje správca.").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("Vybrať doklad").assertDoesNotExist()
            compose.onNodeWithText("Uložiť údaje").assertDoesNotExist()
            compose.onAllNodes(hasSetTextAction()).assertCountEquals(0)
        }
    }
    @Test fun actionsDoNotChangeServerPhaseAndCriticalScreensHaveNoMenu() {
        var ui by mutableStateOf(fixture(DriverPage.OFFER));var accepts=0;var confirms=0
        compose.setContent { CompositionLocalProvider(LocalDensity provides Density(1f,1f)) {
            Box(Modifier.requiredSize(393.dp,792.dp)) { DriverScreenWithNavigation(ui,DriverActions(accept={accepts++},complete={confirms++})) }
        } }
        compose.onNodeWithText("Prijať jazdu").performClick();assertEquals(1,accepts)
        compose.onNodeWithText("Nová ponuka jazdy").assertIsDisplayed()
        androidx.test.espresso.Espresso.pressBack()
        compose.onNodeWithText("Použite Prijať jazdu alebo Odmietnuť").assertIsDisplayed()
        compose.assertNoDriverNavigation()
        compose.runOnIdle { ui=ui.copy(enabled=false,busy="Prijímame jazdu…") }
        compose.onNodeWithText("Prijímame jazdu…").assertIsNotEnabled();assertEquals(1,accepts)
        compose.runOnIdle { ui=fixture(DriverPage.ACTIVE) }
        compose.assertNoDriverNavigation()
        compose.confirmCompletion();assertEquals(1,confirms)
        compose.onNodeWithText("Dokončiť jazdu?").assertDoesNotExist()
        compose.onNodeWithText("Jazda dokončená").assertDoesNotExist()
    }
    @Test fun startedRideOffersOnlyASecondaryProblemReportWithReasonAndConfirmation() {
        var ui by mutableStateOf(fixture(DriverPage.ACTIVE).copy(canAbort = true))
        var confirmed: eu.taxido.mobile.feature.ride.AbortReason? = null
        compose.setContent {
            DriverScreen(ui, DriverActions(
                abort = { ui = ui.copy(abortBookingId = java.util.UUID.randomUUID()) },
                cancel = { ui = ui.copy(abortBookingId = null) },
                confirmAbort = { confirmed = it; ui = ui.copy(abortBookingId = null, canAbort = false) }))
        }
        compose.onNodeWithText("Zrušiť jazdu").assertDoesNotExist()
        compose.onNodeWithText("Nahlásiť problém s jazdou").performScrollTo().performClick()
        compose.onNodeWithText("Ukončiť jazdu").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText("Bezpečnostný dôvod").performScrollTo().performClick()
        compose.runOnIdle { assertNull(confirmed) }
        compose.onNodeWithText("Ukončiť jazdu").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(eu.taxido.mobile.feature.ride.AbortReason.SAFETY_INCIDENT, confirmed) }
    }
    @Test fun abortRequiresAReasonAndExplicitConfirmationAtTwoHundredPercent() {
        var ui by mutableStateOf(fixture(DriverPage.ARRIVED).copy(canAbort = true))
        val id = java.util.UUID.randomUUID()
        var confirmed: eu.taxido.mobile.feature.ride.AbortReason? = null
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
                Box(Modifier.requiredSize(360.dp, 640.dp)) {
                    DriverScreen(ui, DriverActions(
                        abort = { ui = ui.copy(abortBookingId = id) },
                        cancel = { ui = ui.copy(abortBookingId = null) },
                        confirmAbort = { confirmed = it; ui = ui.copy(abortBookingId = null, busy = "Overujeme stav jazdy…", canAbort = false) }))
                }
            }
        }
        compose.onNodeWithText("Zrušiť jazdu").performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithText("Potvrdiť zrušenie").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText("Porucha vozidla").performScrollTo().assertHeightIsAtLeast(48.dp).performClick().assertIsSelected()
        compose.runOnIdle { assertNull(confirmed) }
        compose.onNodeWithText("Potvrdiť zrušenie").performScrollTo().assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(eu.taxido.mobile.feature.ride.AbortReason.VEHICLE_BREAKDOWN, confirmed) }
        compose.onNodeWithText("Zrušenie potvrdené").assertDoesNotExist()
        compose.runOnIdle { ui = fixture(DriverPage.ABORTED) }
        compose.onNodeWithText("Zrušenie potvrdené").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Zrušiť jazdu").assertDoesNotExist()
    }
}
