package eu.taxido.mobile

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.mobile.app.MainActivity
import eu.taxido.mobile.app.TaxidoApplication
import eu.taxido.mobile.core.auth.SessionStatus
import eu.taxido.mobile.feature.earnings.formatEarnings
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

/** Actual workspace, bearer transport and PostgreSQL ledger through the owned disposable gate. */
class LiveEarningsDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val auth get() = (context.applicationContext as TaxidoApplication).auth!!

    @Test fun recordedThenConfirmed() = runBlocking<Unit> {
        val fixture = fixture()
        val amount = formatEarnings(control(fixture, "/earnings-prepare").getString("amount").toBigDecimal())
        await("Prihlásenie vodiča")
        auth.login(fixture.getString("email"), fixture.getString("password"))
        openEarnings()
        compose.onNodeWithTag("earnings-total").assertTextEquals(amount)
        assertAmount("earnings-pending", amount)
        reveal("Čaká na potvrdenie").assertIsDisplayed()
        reveal("Hotovosť").assertIsDisplayed()
        assertTrue(control(fixture, "/earnings-settle").getBoolean("confirmed"))
        refreshAction().performClick()
        await("Za celé obdobie")
        assertAmount("earnings-confirmed", amount)
        val confirmed = hasText("Potvrdené") and hasAnyAncestor(hasTestTag("earnings-entry"))
        compose.onNodeWithTag("earnings-list").performScrollToNode(confirmed)
        compose.onNode(confirmed).assertIsDisplayed()
        refreshAction().assertIsDisplayed()
    }

    @Test fun restoredSessionLoadsConfirmedEarnings() = runBlocking<Unit> {
        val fixture = fixture()
        openEarnings()
        reveal("1 dokončená jazda").assertIsDisplayed()
        val confirmed = hasText("Potvrdené") and hasAnyAncestor(hasTestTag("earnings-entry"))
        compose.onNodeWithTag("earnings-list").performScrollToNode(confirmed)
        compose.onNode(confirmed).assertIsDisplayed()
        auth.logout()
        await("Prihlásenie vodiča")
        compose.onNodeWithTag("earnings-list").assertDoesNotExist()
        auth.login(fixture.getString("otherEmail"), fixture.getString("password"))
        openEarnings()
        reveal("Zatiaľ bez zárobkov").assertIsDisplayed()
        assertTrue(control(fixture, "/earnings-verify").getBoolean("foreignOwnerIsolated"))
    }

    private fun fixture(): JSONObject {
        assumeTrue("Isolated EARN-02 gate only", InstrumentationRegistry.getArguments().getString("earn02") == "yes")
        return JSONObject(File(context.noBackupFilesDir, "earn02-test-fixture.json").readText())
    }

    private fun control(fixture: JSONObject, path: String): JSONObject {
        val connection = URL("http://127.0.0.1:18131$path").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 2000
            connection.readTimeout = 40000
            connection.setRequestProperty("Authorization", "Bearer " + fixture.getString("controlKey"))
            assertEquals("Isolated fixture rejected the scenario (details redacted)", 200, connection.responseCode)
            return JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
        } finally { connection.disconnect() }
    }

    private fun openEarnings() {
        await("Ste offline")
        assertEquals(SessionStatus.AUTHENTICATED, auth.state.value.status)
        compose.openDriverSection("Zárobky")
        await("Za celé obdobie")
    }

    private fun await(text: String) = compose.waitUntil(30_000) {
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    private fun refreshAction(): SemanticsNodeInteraction {
        compose.onNodeWithTag("earnings-list").performScrollToNode(hasContentDescription("Obnoviť zárobky"))
        return compose.onNodeWithContentDescription("Obnoviť zárobky")
    }

    private fun reveal(text: String): SemanticsNodeInteraction {
        compose.onNodeWithTag("earnings-list").performScrollToNode(hasText(text))
        return compose.onNodeWithText(text)
    }

    private fun assertAmount(tag: String, amount: String) {
        if (tag != "earnings-total" && compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty()) {
            compose.onNodeWithTag("earnings-list").performScrollToNode(hasText("Rozpis zárobkov"))
            compose.onNodeWithText("Rozpis zárobkov").performClick()
        }
        compose.onNodeWithTag("earnings-list").performScrollToNode(hasTestTag(tag))
        compose.onNode(hasText(amount) and hasAnyAncestor(hasTestTag(tag))).assertIsDisplayed()
    }
}
