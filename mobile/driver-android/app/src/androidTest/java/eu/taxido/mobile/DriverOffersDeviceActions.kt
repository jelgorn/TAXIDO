package eu.taxido.mobile

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.semantics.SemanticsActions
import eu.taxido.mobile.feature.driver.*

/** A pinned offer action has no scrolling ancestor. Offscreen content still must scroll into view. */
fun SemanticsNodeInteraction.reveal(): SemanticsNodeInteraction {
    if (generateSequence(fetchSemanticsNode().parent) { it.parent }.any { SemanticsActions.ScrollBy in it.config })
        performScrollTo()
    return assertIsDisplayed()
}

fun ComposeTestRule.openDriverOffersMenu() {
    val offers = hasText("Ponuky jázd") and hasClickAction() and isEnabled()
    waitUntil(30_000) { onAllNodes(offers).fetchSemanticsNodes().isNotEmpty() }
    onNode(offers).reveal().performClick()
}

/** A button that shows the spinner next to one natural label. */
val isLoadingButton = SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.ProgressBarRangeInfo,
    androidx.compose.ui.semantics.ProgressBarRangeInfo.Indeterminate)

/** A tab of the navigation pill. Section headings use the same words, so only the selectable node counts. */
fun ComposeTestRule.driverTab(label: String) = onNode(hasText(label) and isSelectable())

fun ComposeTestRule.openDriverSection(label: String) {
    val tab = hasText(label) and isSelectable() and isEnabled()
    waitUntil(30_000) { onAllNodes(tab).fetchSemanticsNodes().isNotEmpty() }
    onNode(tab).assertIsDisplayed().performClick()
}

fun ComposeTestRule.assertNoDriverNavigation() = onNodeWithTag("driver-navigation").assertDoesNotExist()

/** The production pill, its host and its visibility rule around a synthetic screen. */
@Composable
internal fun DriverScreenWithNavigation(ui: DriverUiState, actions: DriverActions, modifier: Modifier = Modifier) {
    val destination = when (ui.page) {
        DriverPage.OFFLINE, DriverPage.ONLINE -> DriverDestination.HOME
        DriverPage.PROFILE -> DriverDestination.PROFILE
        DriverPage.VEHICLE -> DriverDestination.VEHICLE
        DriverPage.EARNINGS -> DriverDestination.EARNINGS
        DriverPage.HISTORY -> DriverDestination.HISTORY
        DriverPage.HELP -> DriverDestination.HELP
        DriverPage.OFFER -> DriverDestination.OFFERS
        else -> DriverDestination.ACTIVE_RIDE
    }
    val now = java.time.Instant.EPOCH
    val state = DriverState(fresh = true, profile = DriverView(java.util.UUID(0, 1), java.util.UUID(0, 2),
        Approval.APPROVED, false, now, now, now))
    // Tests draw into a box of their own size, so the device insets must not move the pill inside it.
    DriverNavigationHost(state.navigationSection(destination), ui.busy.isEmpty(), { section ->
        actions.navigate(when (section) {
            DriverDestination.HISTORY -> DriverPage.HISTORY
            DriverDestination.EARNINGS -> DriverPage.EARNINGS
            DriverDestination.PROFILE -> DriverPage.PROFILE
            else -> DriverPage.OFFLINE
        })
    }, Modifier.consumeWindowInsets(WindowInsets.safeDrawing)) { inset -> DriverScreen(ui, actions, modifier, bottomInset = inset) }
}
