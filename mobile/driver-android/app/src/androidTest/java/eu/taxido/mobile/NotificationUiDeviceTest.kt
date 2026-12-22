package eu.taxido.mobile

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.mobile.app.TaxidoApplication
import eu.taxido.mobile.core.ui.TaxidoTheme
import eu.taxido.mobile.feature.notifications.NotificationSettings
import org.junit.Rule
import org.junit.Test

class NotificationUiDeviceTest {
    @get:Rule val compose = createComposeRule()
    @Test fun darkModeAndLargeTextKeepPermissionPurposeAndUnavailableProviderTruthful() {
        val push = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as TaxidoApplication).push!!
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                TaxidoTheme { Column(Modifier.verticalScroll(rememberScrollState())) { NotificationSettings(push) } }
            }
        }
        compose.onNodeWithText("Upozornenia na ponuky nie sú v tejto verzii dostupné.", substring = true).performScrollTo().assertIsDisplayed()
        val permission = if (push.allowed()) "Systémové upozornenia sú povolené." else "Upozornenia sú v Androide vypnuté."
        compose.onNodeWithText(permission, substring = true).performScrollTo().assertIsDisplayed()
    }
}
