package eu.taxido.mobile

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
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
        if (InstrumentationRegistry.getArguments().getString("polishCapture") == "true" && name !in setOf("offline","online","offer","pickup","arrived","active","completed","profile","vehicle","history","login","drawer")) return
        compose.waitForIdle()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        java.io.File(context.noBackupFilesDir,"driver-ui-$name.png").outputStream().use {
            compose.onNodeWithTag("driver-ui-root").captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)
        }
    }
    @Test fun captureAllSourceScreensAndDialogs() {
        var page by mutableStateOf(DriverPage.OFFLINE)
        var width by mutableIntStateOf(393)
        var height by mutableIntStateOf(792)
        var font by mutableFloatStateOf(1f)
        var ui by mutableStateOf(fixture(page))
        var authentication by mutableStateOf(false)
        var registrationResult by mutableStateOf(false)
        var register by mutableStateOf(false)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f,font)) {
                Box(Modifier.requiredSize(width.dp,height.dp).testTag("driver-ui-root")) {
                    if(authentication) key(register) { LoginScreen(SessionState(SessionStatus.ANONYMOUS),{_,_->},initialRegistration=register) }
                    else if(registrationResult) RegistrationResultScreen {}
                    else DriverScreen(ui,DriverActions(navigate={page=it;ui=fixture(it)},back={page=DriverPage.OFFLINE;ui=fixture(page)}))
                }
            }
        }
        for(p in listOf(DriverPage.OFFLINE,DriverPage.ONLINE,DriverPage.OFFER,DriverPage.PICKUP,DriverPage.ARRIVED,DriverPage.ACTIVE,DriverPage.COMPLETED,DriverPage.PROFILE,DriverPage.VEHICLE,DriverPage.EARNINGS,DriverPage.HISTORY,DriverPage.CANCELLED,DriverPage.SESSION)) {
            compose.runOnIdle { page=p;ui=fixture(p) };capture(p.name.lowercase())
        }
        compose.runOnIdle { registrationResult=true };capture("registration_complete")
        compose.runOnIdle { registrationResult=false;authentication=true;register=false };capture("login")
        compose.runOnIdle { register=true };capture("registration")
        compose.runOnIdle { authentication=false;page=DriverPage.OFFLINE;ui=fixture(page) }
        compose.onNodeWithContentDescription("Otvoriť menu").performClick();capture("drawer");androidx.test.espresso.Espresso.pressBack()
        compose.runOnIdle { page=DriverPage.ACTIVE;ui=fixture(page).copy(confirmation="Dokončiť jazdu?") };capture("complete-dialog")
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
                DriverScreen(ui,DriverActions(navigate={ui=fixture(it)},back={backed++;ui=fixture(DriverPage.OFFLINE)},recenter={recentered++}))
            }
        } }
        for(page in listOf(DriverPage.EARNINGS,DriverPage.PROFILE,DriverPage.VEHICLE)) {
            compose.onNodeWithContentDescription("Otvoriť menu").performClick()
            compose.onNodeWithText(when(page) { DriverPage.EARNINGS -> "Zárobky"; DriverPage.PROFILE -> "Môj profil"; else -> "Moje vozidlo" }).performClick()
            if (page == DriverPage.EARNINGS) {
                compose.onNodeWithText("Načítavame zárobky…").assertIsDisplayed()
                compose.onNodeWithText("Tento týždeň").assertDoesNotExist()
                compose.onNodeWithText("Dnes").assertDoesNotExist()
            }
            compose.onNodeWithContentDescription("Späť").performClick()
        }
        assertEquals(3,backed)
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
            Box(Modifier.requiredSize(393.dp,792.dp)) { DriverScreen(ui,DriverActions(accept={accepts++},confirm={confirms++})) }
        } }
        compose.onNodeWithText("Prijať jazdu").performClick();assertEquals(1,accepts)
        compose.onNodeWithText("Nová ponuka jazdy").assertIsDisplayed()
        androidx.test.espresso.Espresso.pressBack()
        compose.onNodeWithText("Použite Prijať jazdu alebo Odmietnuť").assertIsDisplayed()
        compose.onNodeWithContentDescription("Otvoriť menu").assertDoesNotExist()
        compose.runOnIdle { ui=ui.copy(enabled=false,busy="Prijímame jazdu…") }
        compose.onNodeWithText("Prijímame jazdu…").assertIsNotEnabled();assertEquals(1,accepts)
        compose.runOnIdle { ui=fixture(DriverPage.ACTIVE).copy(confirmation="Dokončiť jazdu?") }
        compose.onNodeWithText("Potvrdiť dokončenie").performClick();assertEquals(1,confirms)
        compose.onNodeWithText("Jazda dokončená").assertDoesNotExist()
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
