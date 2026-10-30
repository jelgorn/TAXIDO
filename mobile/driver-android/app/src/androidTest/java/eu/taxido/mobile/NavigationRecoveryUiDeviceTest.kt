package eu.taxido.mobile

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
import eu.taxido.mobile.core.navigation.*
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.core.ui.design.*
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.home.*
import eu.taxido.mobile.feature.navigation.*
import eu.taxido.mobile.feature.offers.*
import eu.taxido.mobile.feature.recovery.*
import eu.taxido.mobile.feature.ride.*
import java.io.File
import java.time.Instant
import java.util.UUID
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Synthetic Compose only: no contacts, credentials, GPS samples, HTTP or live Google viewport. */
class NavigationRecoveryUiDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val a = UUID.fromString("23e4567e-e89b-12d3-a456-426614174000")
    private val b = UUID.fromString("23e4567e-e89b-12d3-a456-426614174001")
    private val time = Instant.parse("2026-10-30T12:00:00Z")
    private val profile = DriverView(a, a, Approval.APPROVED, false, time, time, time)
    private fun intent(op: DriverOperation = DriverOperation.COMPLETE) = PendingCommand(a, a, op, time,
        offerId = a.takeIf { op == DriverOperation.ACCEPT || op == DriverOperation.DECLINE },
        bookingId = a.takeUnless { op == DriverOperation.PRESENCE }, vehicleId = a.takeUnless { op == DriverOperation.PRESENCE },
        online = false.takeIf { op == DriverOperation.PRESENCE })
    private fun state(op: DriverOperation = DriverOperation.COMPLETE) = DriverState(pending = intent(op), profile = profile)
    private fun plan() = NavigationPlan.from(ActiveRide(a, RideStatus.IN_PROGRESS, time, time, a, a,
        listOf(RideStop(0, "PICKUP", 0.0, 0.0), RideStop(1, "VIA", 0.0, 0.1), RideStop(2, "DROPOFF", 0.0, 0.2))),
        a, 1, 1, a, a, a)
    private fun capture(name: String, dialog: Boolean = false) {
        compose.waitForIdle()
        val c = InstrumentationRegistry.getInstrumentation().targetContext
        val m = c.resources.displayMetrics
        File(c.noBackupFilesDir, "drv02c-${m.widthPixels}x${m.heightPixels}-$name.png").outputStream().use {
            (if (dialog) compose.onNode(isDialog()) else compose.onRoot()).captureToImage().asAndroidBitmap()
                .compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
    }
    @Test fun navigationMatrixHasReachableActionsAndUnobscuredSeparateTestViewport() {
        var nav by mutableStateOf(NavigationState())
        var phase by mutableStateOf(RideStatus.IN_PROGRESS)
        var dark by mutableStateOf(false); var font by mutableFloatStateOf(1f)
        var starts = 0; var stops = 0; var advances = 0; var mutes = 0
        compose.setContent { CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, font)) {
            TaxidoDesignTheme(dark) { Surface(Modifier.fillMaxSize()) {
                DriverNavigationScreen(nav, phase, true, { starts++ }, { stops++ }, { advances++ }, { mutes++ }) {
                    Surface(it, color = LocalTaxidoColors.current.surfaceAlt) {
                        Text("TEST · FAKE ENGINE VIEWPORT\nBez živej mapy, GPS a Google pokynov.", Modifier.padding(16.dp))
                    }
                }
            } }
        } }
        for (theme in listOf(false, true)) for (scale in listOf(1f, 2f)) {
            val label = "${if (theme) "dark" else "light"}-${(scale * 100).toInt()}"
            for (status in NavigationStatus.entries) {
                compose.runOnIdle {
                    dark = theme; font = scale; phase = RideStatus.IN_PROGRESS
                    nav = NavigationState(status, if (status in setOf(NavigationStatus.GUIDING, NavigationStatus.ARRIVED_AT_WAYPOINT)) plan() else null)
                }
                compose.onNodeWithTag("navigation-status").reveal().assert(hasStateDescription(status.name))
                capture("$label-nav-${status.name.lowercase()}")
                if (status == NavigationStatus.STOPPED) {
                    compose.runOnIdle { phase = RideStatus.ASSIGNED }
                    compose.onNodeWithText("Navigovať k zákazníkovi").reveal().assertIsEnabled().assertHeightIsAtLeast(48.dp)
                    compose.onNodeWithTag("navigation-status").reveal(); capture("$label-nav-pickup-prestart")
                    compose.runOnIdle { phase = RideStatus.ARRIVED }
                    compose.onNodeWithText("Navigovať do cieľa").reveal().assertIsNotEnabled()
                    compose.onNodeWithTag("navigation-status").reveal(); capture("$label-nav-arrived-no-plan")
                    compose.runOnIdle { phase = RideStatus.IN_PROGRESS }
                }
                if (status == NavigationStatus.GUIDING) {
                    val view = compose.onNodeWithTag("navigation-viewport").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                    val controls = compose.onNodeWithTag("navigation-status").fetchSemanticsNode().boundsInRoot
                    assertFalse("Native region must not overlap controls", view.overlaps(controls))
                    compose.onNodeWithText("Stíšiť hlasové pokyny").reveal().assertHeightIsAtLeast(48.dp).performClick()
                } else if (status != NavigationStatus.ARRIVED_AT_WAYPOINT)
                    compose.onNodeWithTag("navigation-viewport").assertDoesNotExist()
                compose.onNodeWithText("Zastaviť navigáciu a späť").reveal().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
                if (status == NavigationStatus.ARRIVED_AT_WAYPOINT) {
                    compose.onNodeWithText("Pokračovať na ďalšiu zastávku").reveal().performClick()
                    compose.runOnIdle { nav = nav.copy(waypointIndex = 1) }
                    compose.onNodeWithText("Dorazili ste do cieľa.", substring = true).reveal().assertIsDisplayed()
                    capture("$label-nav-dropoff")
                    compose.onNodeWithText("Pokračovať na ďalšiu zastávku").assertDoesNotExist()
                }
            }
        }
        assertEquals(0, starts); assertEquals(0, stops); assertEquals(4, advances); assertEquals(4, mutes)
    }
    @Test fun recoveryMatrixDoesNotExposeForeignOrCorruptIntentAndKeepsAllActionsReachable() {
        var s by mutableStateOf(state()); var dark by mutableStateOf(false); var font by mutableFloatStateOf(1f)
        var account by mutableStateOf(a); var reads = 0; var retries = 0
        compose.setContent { CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, font)) {
            TaxidoDesignTheme(dark) { Surface(Modifier.fillMaxSize()) { DriverRecoveryScreen(s, account, { reads++ }, { retries++ }) } }
        } }
        val scenes = listOf("pending-accept" to state(DriverOperation.ACCEPT), "pending-complete-a" to state(),
            "still-pending" to state().copy(fresh = true), "verifying" to state().copy(busy = true),
            "network" to state().copy(failure = Failure.NETWORK), "server" to state().copy(failure = Failure.UNAVAILABLE),
            "protocol" to state().copy(failure = Failure.PROTOCOL), "storage" to state().copy(failure = Failure.STORAGE),
            "auth" to state().copy(failure = Failure.UNAUTHORIZED),
            "confirmed" to DriverState(completion = CompletionView(a, "COMPLETED", time, time, time, a, a, true)),
            "empty" to DriverState())
        for (theme in listOf(false, true)) for (scale in listOf(1f, 2f)) {
            val label = "${if (theme) "dark" else "light"}-${(scale * 100).toInt()}"
            for ((name, value) in scenes) {
                compose.runOnIdle { dark = theme; font = scale; account = a; s = value }
                compose.onNodeWithText(if (value.pending != null || name !in listOf("empty", "confirmed"))
                    "Výsledok posledného príkazu zatiaľ nevieme potvrdiť." else if (name == "confirmed") "Potvrdený výsledok" else "Obnova príkazu")
                    .reveal().assertIsDisplayed()
                capture("$label-recovery-$name-heading")
                compose.onNodeWithTag("recovery-status").reveal().assertIsDisplayed()
                capture("$label-recovery-$name")
                if (value.canShowRecoveryIntent(a)) {
                    compose.onNodeWithText("Zopakovať pôvodný príkaz").reveal().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
                    capture("$label-recovery-$name-actions")
                } else compose.onNodeWithText("Zopakovať pôvodný príkaz").assertDoesNotExist()
                if (name in listOf("storage", "auth")) compose.onNodeWithText("Pôvodná jazda: $a").assertDoesNotExist()
            }
            compose.runOnIdle { s = state(); account = b }
            compose.onNodeWithText("Pôvodná jazda: $a").assertDoesNotExist()
            compose.onNodeWithText("Zopakovať pôvodný príkaz").assertDoesNotExist()
            compose.onNodeWithTag("recovery-status").reveal()
            capture("$label-recovery-account-blocker")
        }
        assertEquals(0, reads); assertEquals(0, retries)
    }
    @Test fun allSixRetriesRequireOriginalIdentityConfirmationAndBackNeverSubmits() {
        var s by mutableStateOf(state()); var retries = 0; var reads = 0
        compose.setContent { TaxidoDesignTheme { Surface(Modifier.fillMaxSize()) {
            DriverRecoveryScreen(s, a, { reads++ }, { retries++ })
        } } }
        for (operation in DriverOperation.entries) {
            compose.runOnIdle { s = state(operation) }
            compose.onNodeWithText("Overiť výsledok").reveal().performClick()
            assertEquals(0, retries)
            compose.onNodeWithText("Zopakovať pôvodný príkaz").reveal().performClick()
            compose.onNode(hasText("Presná referencia pôvodnej operácie: $operation") and hasAnyAncestor(isDialog())).assertExists()
            androidx.test.espresso.Espresso.onView(androidx.test.espresso.matcher.ViewMatchers.isRoot())
                .inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog())
                .perform(androidx.test.espresso.action.ViewActions.pressBack())
            assertEquals(0, retries)
            compose.onNodeWithText("Zopakovať pôvodný príkaz").reveal().performClick()
            compose.onNodeWithText("Späť").reveal().performClick()
        }
        assertEquals(6, reads)
        compose.onNodeWithText("Zopakovať pôvodný príkaz").reveal().performClick()
        compose.runOnIdle { s = state().copy(pending = intent().copy(bookingId = b)) }
        compose.onNodeWithTag("recovery-retry-confirmation").assertDoesNotExist()
        compose.onNodeWithText("Zopakovať pôvodný príkaz").reveal().performClick()
        compose.onNodeWithText("Áno, zopakovať pôvodný príkaz").reveal().performClick()
        assertEquals(1, retries)
        assertEquals(b, s.pending!!.bookingId)
    }
    @Test fun shellRecoveryBackAndRecompositionNeverSubmitAndPreservePendingA() {
        var destination by mutableStateOf(DriverDestination.RECOVERY)
        var renders by mutableIntStateOf(0); var commands = 0; var backs = 0
        val s = state().copy(active = ActiveBooking(b, "ASSIGNED", null, null, a, a))
        compose.setContent { TaxidoDesignTheme {
            DriverAppShell(destination, s, { destination = it }, { backs++; destination = DriverDestination.HOME },
                home = { Text("Domov test $renders") }, profile = {}, operations = {}, legacy = {}, recovery = {
                    DriverRecoveryScreen(s.copy(refreshing = renders % 2 == 0), a, { commands++ }, { commands++ })
                })
        } }
        repeat(10) { compose.runOnIdle { renders++ } }
        androidx.test.espresso.Espresso.pressBack()
        compose.onNodeWithText("Domov test 10").assertExists()
        assertEquals(1, backs); assertEquals(0, commands); assertEquals(a, s.pending!!.bookingId); assertEquals(b, s.active!!.bookingId)
    }
    @Test fun retryConfirmationUsesRealSystemFontAndAllContentAndControlsScrollTogether() {
        var dark by mutableStateOf(false)
        compose.setContent { TaxidoDesignTheme(dark) { Surface(Modifier.fillMaxSize()) { DriverRecoveryScreen(state(), a, {}, {}) } } }
        val scale = InstrumentationRegistry.getInstrumentation().targetContext.resources.configuration.fontScale
        for (theme in listOf(false, true)) {
            compose.runOnIdle { dark = theme }
            compose.onNodeWithText("Zopakovať pôvodný príkaz").reveal().performClick()
            val label = "${if (theme) "dark" else "light"}-${(scale * 100).toInt()}-retry-confirmation"
            compose.onNodeWithText("Zopakovať pôvodný príkaz?").reveal().assertIsDisplayed()
            capture(label, true)
            compose.onNode(hasText("Pôvodná jazda: $a") and hasAnyAncestor(isDialog())).reveal().assertIsDisplayed()
            compose.onNodeWithText("Áno, zopakovať pôvodný príkaz").reveal().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
            capture("$label-actions", true)
            compose.onNodeWithText("Späť").reveal().performClick()
        }
    }
}
