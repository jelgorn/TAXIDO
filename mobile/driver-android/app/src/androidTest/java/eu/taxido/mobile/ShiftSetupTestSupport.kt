package eu.taxido.mobile

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.mobile.app.TaxidoApplication
import eu.taxido.mobile.core.location.LocationDisclosure
import eu.taxido.mobile.core.security.AndroidAtomicBlob
import java.io.File

/** Existing isolated fixtures grant OS permissions separately; acknowledgement is always exercised through UI. */
fun activateTestShift(compose: ComposeTestRule, shareWithCustomer: Boolean = false, action: () -> Unit) {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val app = context.applicationContext as TaxidoApplication
    val account = requireNotNull(app.auth?.state?.value?.identity).accountId
    val firstSetup = LocationDisclosure(AndroidAtomicBlob(File(context.noBackupFilesDir, "location-disclosure-$account.json")),
        account, BuildConfig.DEBUG && BuildConfig.RIDE_TRACKING_ENABLED).choice() == null
    action()
    if (firstSetup) {
        compose.waitUntil(15000) { compose.onAllNodesWithText("Rozumiem, pokračovať ONLINE").fetchSemanticsNodes().isNotEmpty() }
        if (shareWithCustomer) compose.onNodeWithText("Zdieľať polohu aj so zákazníkom aktívnej jazdy (voliteľné)").reveal().performClick()
        compose.onNodeWithText("Rozumiem, pokračovať ONLINE").reveal().performClick()
    }
    compose.waitUntil(25000) { app.currentShift?.state?.value?.active == true }
    compose.onNodeWithText("Rozumiem, pokračovať ONLINE").assertDoesNotExist()
    compose.onNodeWithText("Zdieľať polohu počas jazdy").assertDoesNotExist()
}
