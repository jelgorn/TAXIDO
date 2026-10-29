package eu.taxido.customer

import android.content.res.Configuration
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import eu.taxido.customer.core.ui.design.*
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** Separate host gate requires real emulator landscape and OS font_scale=2. */
class TaxidoLandscapeDeviceTest {
    @get:Rule val compose = createComposeRule()
    @Test fun landscapeAtRealSystem200PercentFontKeepsActionsReachable() {
        var dark by mutableStateOf(false)
        var clicks = 0
        compose.setContent {
            assertTrue(LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE)
            assertTrue(LocalDensity.current.fontScale >= 1.99f)
            TaxidoDesignTheme(dark) { TaxidoSurface(Modifier.fillMaxSize()) {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.base)) {
                    Text("TAXIDO · landscape 200 %", style = TaxidoType.stepHeading)
                    TaxidoButton("Potvrdiť výber zastávky s veľmi dlhou slovenskou adresou", { clicks++ })
                    TaxidoButton("Čakajte", {}, loading = true)
                    TaxidoButton("Nedostupné", {}, enabled = false)
                }
            } }
        }
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        for (theme in listOf(false, true)) {
            compose.runOnIdle { dark = theme }
            compose.onNodeWithText("Nedostupné").performScrollTo().assertIsDisplayed().assertIsNotEnabled()
            compose.onNodeWithText("Čakajte · Načítava sa").performScrollTo().assertIsDisplayed().assertIsNotEnabled()
            compose.onNodeWithText("Potvrdiť výber zastávky s veľmi dlhou slovenskou adresou").performScrollTo().assertIsDisplayed().performClick()
            java.io.File(context.noBackupFilesDir, "ds01-landscape-200-" + (if (theme) "dark" else "light") + ".png").outputStream().use {
                compose.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
        }
        compose.runOnIdle { assertEquals(2, clicks) }
    }
}
