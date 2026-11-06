package eu.taxido.mobile

import android.view.WindowManager
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import eu.taxido.mobile.app.MainActivity
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Real production entry point on the isolated emulator; no authenticated-backend claim. */
class DriverEntryDeviceTest {
    @get:Rule val compose=createAndroidComposeRule<MainActivity>()
    private fun loginVisible() {
        compose.waitUntil(20000) {compose.onAllNodesWithText("Prihlásenie vodiča").fetchSemanticsNodes().isNotEmpty()}
        compose.onNodeWithContentDescription("E-mail").assertExists()
        compose.onNodeWithContentDescription("Heslo").assertExists()
        assertTrue(compose.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
    }
    @Test fun productionEntryRecreatesWithTheDriverLoginAndSecureWindow() {
        loginVisible()
        compose.activityRule.scenario.recreate()
        loginVisible()
    }
}
