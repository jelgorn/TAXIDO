package eu.taxido.customer

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.customer.app.*
import eu.taxido.customer.core.ui.design.*
import eu.taxido.customer.core.maps.GoogleCustomerMapAdapter
import eu.taxido.customer.core.network.BookingScope
import eu.taxido.customer.feature.home.HomeScreen
import eu.taxido.customer.feature.profile.*
import eu.taxido.customer.feature.booking.*
import eu.taxido.customer.feature.places.PlaceSearchState
import eu.taxido.customer.feature.route.AddressPicker
import org.junit.Rule
import org.junit.Test

/** Synthetic native previews, never production runtime captures. */
class UxPolishDeviceTest {
    @get:Rule val compose=createComposeRule()
    private fun capture(name:String) {
        if(InstrumentationRegistry.getArguments().getString("polishCapture")!="true")return
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        java.io.File(context.noBackupFilesDir,"polish-customer-$name.png").outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)
        }
    }
    @Test fun mainEmptyAndSupplementaryScreensKeepRealActionsAtLargeFont() {
        val page=mutableStateOf("home");val font=mutableFloatStateOf(1f);val dark=mutableStateOf(false)
        compose.setContent {
            val density=LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density,font.floatValue)) {
                TaxidoDesignTheme(dark.value) { Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
                        Box(Modifier.weight(1f)) { when(page.value) {
                            "home" -> HomeScreen(GoogleCustomerMapAdapter(false),HomeSheet.COLLAPSED,{}, {}, {}, locate={})
                            "rides" -> RideListScreen(RideState(loaded=true,overview=true),BookingScope.ACTIVE,{},{},{},{},{})
                            "account" -> AccountOverview(ProfileState(),{}, {})
                            "search" -> Column(Modifier.padding(20.dp)) { AddressPicker(PlaceSearchState("Test",noResults=true),{},{},false) }
                            else -> CustomerAccountPage(when(page.value) { "notifications" -> CustomerDestination.NOTIFICATIONS; "settings" -> CustomerDestination.SETTINGS; else -> CustomerDestination.SUPPORT },{},{},{})
                        } }
                        if(page.value in listOf("home","rides","account"))CustomerBottomNavigation(when(page.value) { "rides" -> CustomerDestination.ACTIVE_BOOKINGS; "account" -> CustomerDestination.ACCOUNT; else -> CustomerDestination.HOME },{},{},{})
                    }
                } }
            }
        }
        for(scene in listOf("home","rides","account","notifications","settings","support","search")) {
            compose.runOnIdle { page.value=scene };capture(scene)
            if(scene=="rides")compose.onNodeWithText("Objednať jazdu").performScrollTo().assertHasClickAction().assertHeightIsAtLeast(48.dp)
            if(scene=="notifications")compose.onNodeWithText("Otvoriť moje jazdy").performScrollTo().assertHasClickAction()
        }
        compose.runOnIdle { page.value="rides";font.floatValue=2f;dark.value=true }
        compose.onNodeWithText("Objednať jazdu").performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        capture("rides-dark-large")
    }
}
